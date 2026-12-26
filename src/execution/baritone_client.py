"""
Baritone Deterministic Execution Client.

Dispatches motor and voxel control commands (#build, #mine, #goto, #farm, #stop)
via the bot chat interface or mod RPC.
"""

from typing import Optional, List, Dict, Any
from ..bridge.protocol import ActionCommand

class BaritoneClient:
    """Client for controlling Baritone deterministic execution."""

    @staticmethod
    def goto(x: int, y: int, z: int) -> ActionCommand:
        """Navigates to exact 3D coordinates."""
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": f"#goto {x} {y} {z}"}
        )

    @staticmethod
    def mine(block_name: str) -> ActionCommand:
        """Finds and mines the specified block type."""
        # Normalize block name (strip minecraft: prefix if present)
        clean_name = block_name.replace("minecraft:", "")
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": f"#mine {clean_name}"}
        )

    @staticmethod
    def build(schematic_name: str, origin_x: int, origin_y: int, origin_z: int) -> ActionCommand:
        """Commands Baritone to build the schematic at the designated world coordinates."""
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": f"#build {schematic_name} {origin_x} {origin_y} {origin_z}"}
        )

    @staticmethod
    def farm() -> ActionCommand:
        """Commands Baritone to automatically harvest and replant crops."""
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": "#farm"}
        )

    @staticmethod
    def surface() -> ActionCommand:
        """Pathfinds up to the surface."""
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": "#surface"}
        )

    @staticmethod
    def stop() -> ActionCommand:
        """Stops Baritone immediately."""
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": "#stop"}
        )

    @staticmethod
    def pause() -> ActionCommand:
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": "#pause"}
        )

    @staticmethod
    def resume() -> ActionCommand:
        return ActionCommand(
            command_type="baritone_cmd",
            parameters={"command": "#resume"}
        )
