"""
Asynchronous WebSocket Bridge Server for Minecraft Bot.

Handles bidirectional communication between the Minecraft client (Mineflayer or Fabric)
and the Python System 1 / System 2 decision loops.
"""

import asyncio
import json
import logging
from typing import Optional, Callable, Dict, Any, Set
import websockets
from .protocol import BotTelemetry, BotEvent, ActionCommand

logger = logging.getLogger("bridge.server")

class MinecraftBridgeServer:
    """
    WebSocket Server providing realtime telemetry ingestion and
    low-latency motor dispatch (<10ms transmission).
    """

    def __init__(self, host: str = "127.0.0.1", port: int = 8765):
        self.host = host
        self.port = port
        self.clients: Set[websockets.WebSocketServerProtocol] = set()
        self.server: Optional[websockets.WebSocketServer] = None
        self.latest_telemetry: Optional[BotTelemetry] = None
        
        # Callbacks
        self.on_telemetry_callback: Optional[Callable[[BotTelemetry], None]] = None
        self.on_event_callback: Optional[Callable[[BotEvent], None]] = None

    async def start(self):
        """Starts the WebSocket server."""
        logger.info(f"Starting Minecraft Bridge WebSocket Server on ws://{self.host}:{self.port}")
        self.server = await websockets.serve(self._handle_connection, self.host, self.port)

    async def stop(self):
        """Stops the WebSocket server."""
        if self.server:
            self.server.close()
            await self.server.wait_closed()
            logger.info("Minecraft Bridge WebSocket Server stopped.")

    async def _handle_connection(self, websocket):
        self.clients.add(websocket)
        logger.info(f"Minecraft bot connected from {websocket.remote_address}")
        try:
            async for message in websocket:
                await self._process_incoming(message)
        except websockets.exceptions.ConnectionClosed:
            logger.warning("Bot disconnected.")
        finally:
            self.clients.remove(websocket)

    async def _process_incoming(self, raw_message: str):
        """Parses incoming JSON messages from the bot."""
        try:
            data = json.loads(raw_message)
            msg_type = data.get("type")

            if msg_type == "telemetry":
                telemetry = BotTelemetry(**data)
                self.latest_telemetry = telemetry
                if self.on_telemetry_callback:
                    # Can be sync or async callback
                    res = self.on_telemetry_callback(telemetry)
                    if asyncio.iscoroutine(res):
                        await res

            elif msg_type == "event":
                event = BotEvent(**data)
                if self.on_event_callback:
                    res = self.on_event_callback(event)
                    if asyncio.iscoroutine(res):
                        await res
        except Exception as e:
            logger.error(f"Error handling message from bot: {e}")

    async def send_command(self, cmd: ActionCommand):
        """Sends an action command to all connected bot instances."""
        if not self.clients:
            logger.debug("No active bot clients to receive command.")
            return

        payload = cmd.model_dump_json()
        await asyncio.gather(
            *[client.send(payload) for client in self.clients],
            return_exceptions=True
        )

    def send_command_sync(self, cmd: ActionCommand, loop: asyncio.AbstractEventLoop):
        """Helper to dispatch command synchronously from non-async thread/caller."""
        asyncio.run_coroutine_threadsafe(self.send_command(cmd), loop)
