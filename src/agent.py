"""
Autonomous Minecraft Agent Master Orchestrator.

Integrates Tier 1 (System 1 Laya reflexes), Tier 2 (System 2 LLM/Macro-planner),
Deterministic Execution (Baritone/Motor control), and the Lifelong Skill Learning System.
"""

import asyncio
import logging
from typing import Optional, Dict, Any, List

from .system1.schemas import BotState, ThreatEntity, ReflexDecision
from .system1.engine import System1Engine
from .system2.planner import System2Planner, MacroTask
from .bridge.protocol import BotTelemetry, BotEvent, ActionCommand, WindowState
from .bridge.server import MinecraftBridgeServer
from .skills.library import SkillLibrary
from .skills.executor import SkillExecutor, SkillExecutionResult
from .skills.recorder import SkillRecorder
from .skills.synthesizer import SkillSynthesizer

logger = logging.getLogger("agent.orchestrator")

class MinecraftSteveAgent:
    """
    Hierarchical System 1 / System 2 Minecraft Autonomous Agent
    with Lifelong Skill Acquisition (Modded GUIs, Redstone Machines, Custom Items).
    """

    def __init__(
        self,
        bridge_host: str = "127.0.0.1",
        bridge_port: int = 8765,
        use_laya: bool = True,
        use_fallback_heuristic: bool = True,
        skills_dir: str = "skills_storage"
    ):
        self.bridge = MinecraftBridgeServer(host=bridge_host, port=bridge_port)
        self.system1 = System1Engine(use_laya=use_laya, fallback_to_heuristic=use_fallback_heuristic)
        self.system2 = System2Planner()
        
        # Skill Learning Subsystem
        self.skills = SkillLibrary(storage_dir=skills_dir)
        self.skill_executor = SkillExecutor(self.bridge.send_command)
        self.skill_recorder = SkillRecorder()
        
        # State tracking
        self.last_decision: Optional[ReflexDecision] = None
        self.latest_telemetry: Optional[BotTelemetry] = None
        self.is_running: bool = False
        
        # Wire callbacks
        self.bridge.on_telemetry_callback = self.handle_telemetry
        self.bridge.on_event_callback = self.handle_event

    async def start(self):
        """Starts the agent and bridge server."""
        self.is_running = True
        logger.info("Starting Minecraft Steve Autonomous Agent with Skill Engine...")
        await self.bridge.start()

    async def stop(self):
        """Stops the agent and bridge server."""
        self.is_running = False
        await self.bridge.stop()
        logger.info("Minecraft Steve Agent stopped.")

    def telemetry_to_bot_state(self, tel: BotTelemetry) -> BotState:
        """Converts incoming telemetry into System 1 BotState."""
        threats = []
        for ent in tel.nearby_entities:
            threats.append(ThreatEntity(
                name=ent.name,
                distance=ent.distance,
                is_hostile=ent.is_hostile,
                is_approaching=ent.is_approaching,
                in_line_of_sight=ent.in_line_of_sight,
                is_ignited=ent.is_ignited
            ))

        has_food = any("cooked" in k or "bread" in k or "apple" in k or "carrot" in k for k in tel.inventory.keys())
        has_water = "water_bucket" in tel.inventory or "minecraft:water_bucket" in tel.inventory

        return BotState(
            health=tel.health,
            food=tel.food,
            saturation=tel.saturation,
            oxygen=tel.oxygen,
            is_burning=tel.is_burning,
            is_in_water=tel.is_in_water,
            is_falling=tel.is_falling,
            fall_distance=tel.fall_distance,
            pos_x=tel.x,
            pos_y=tel.y,
            pos_z=tel.z,
            dimension=tel.dimension,
            active_macro_goal=self.system2.current_task.description if self.system2.current_task else "idle",
            is_macro_pathing=tel.is_moving,
            main_hand=tel.main_hand,
            off_hand=tel.off_hand,
            has_food=has_food,
            has_water_bucket=has_water,
            nearby_entities=threats
        )

    async def handle_telemetry(self, tel: BotTelemetry):
        """
        Executed on every tick (~10Hz) for rapid reflex assessment.
        System 1 evaluates state in <35ms.
        """
        self.latest_telemetry = tel
        bot_state = self.telemetry_to_bot_state(tel)
        
        # Single forward-pass System 1 inference
        decision = self.system1.predict_reflex(bot_state)
        self.last_decision = decision

        # 1. Check for immediate reflex action
        if decision.immediate_action != "continue_macro":
            logger.info(
                f"[System 1 REFLEX] Action: {decision.immediate_action} | "
                f"Threat: {decision.threat_score:.1f} | Latency: {decision.latency_ms}ms"
            )
            reflex_cmd = ActionCommand(
                command_type="reflex_override",
                parameters={"action": decision.immediate_action}
            )
            await self.bridge.send_command(reflex_cmd)

        # 2. Check for macro-plan invalidation
        if decision.invalidate_plan:
            logger.warning("[System 1 -> System 2] Invalidation detected. Requesting replan.")
            self.system2.on_invalidation_signal(
                reason=f"Threat score {decision.threat_score:.1f}, reflex: {decision.immediate_action}",
                telemetry=tel
            )
            # Immediately halt conflicting motor movement
            await self.bridge.send_command(ActionCommand(command_type="stop"))

        # 3. If safe and macro task ready, ensure macro command dispatched
        if decision.immediate_action == "continue_macro" and not tel.is_moving:
            cmd = self.system2.get_action_for_current_task()
            if cmd:
                await self.bridge.send_command(cmd)

    async def handle_event(self, event: BotEvent):
        """Handles asynchronous game events (task completed, chat, damaged, death, window events)."""
        logger.info(f"[Game Event] {event.event_name}: {event.data}")

        # Record event if in demonstration mode
        if self.skill_recorder.is_recording:
            if event.event_name == "window_opened":
                win_data = event.data.get("window", {})
                self.skill_recorder.record_action(
                    action_type="wait_ticks",
                    parameters={"ticks": 5},
                    description=f"Window opened: {win_data.get('title', 'GUI')}"
                )

        if event.event_name == "goal_reached":
            logger.info("[System 2] Current macro task completed successfully.")
            next_task = self.system2.advance_task()
            if next_task:
                cmd = self.system2.get_action_for_current_task()
                if cmd:
                    await self.bridge.send_command(cmd)

        elif event.event_name == "goal_failed":
            logger.warning("[System 2] Macro goal failed. Replanning...")
            self.system2.on_invalidation_signal("Goal execution failed in game.")

        elif event.event_name == "chat":
            await self._handle_chat_command(event.data.get("message", ""))

    async def _handle_chat_command(self, msg: str):
        """Processes user chat commands for goal setting and skill management."""
        if msg.startswith("!goal "):
            goal_text = msg[6:].strip()
            self.system2.set_goal(goal_text, self.latest_telemetry)
            cmd = self.system2.get_action_for_current_task()
            if cmd:
                await self.bridge.send_command(cmd)

        elif msg.startswith("!stop"):
            self.system2.task_queue.clear()
            self.system2.current_task = None
            await self.bridge.send_command(ActionCommand(command_type="stop"))

        # ----------------- Skill Commands -----------------
        elif msg.startswith("!record_skill "):
            parts = msg[14:].strip().split(" ", 1)
            skill_id = parts[0]
            skill_name = parts[1] if len(parts) > 1 else skill_id
            if self.latest_telemetry:
                self.skill_recorder.start_recording(skill_id, skill_name, self.latest_telemetry)
                await self.bridge.send_command(ActionCommand(
                    command_type="type_text",
                    parameters={"text": f"[Steve] Started recording '{skill_name}'! Perform actions now, then '!stop_record'."}
                ))

        elif msg.startswith("!stop_record"):
            if self.skill_recorder.is_recording and self.latest_telemetry:
                skill = self.skill_recorder.stop_recording(self.latest_telemetry)
                if skill:
                    self.skills.save_skill(skill)
                    await self.bridge.send_command(ActionCommand(
                        command_type="type_text",
                        parameters={"text": f"[Steve] Learned skill '{skill.name}' with {len(skill.steps)} steps!"}
                    ))
                else:
                    await self.bridge.send_command(ActionCommand(
                        command_type="type_text",
                        parameters={"text": "[Steve] Recording cancelled (no steps recorded)."}
                    ))

        elif msg.startswith("!use_skill "):
            skill_query = msg[11:].strip()
            skill = self.skills.find_skill_by_query(skill_query)
            if skill and self.latest_telemetry:
                await self.bridge.send_command(ActionCommand(
                    command_type="type_text",
                    parameters={"text": f"[Steve] Executing skill '{skill.name}'..."}
                ))
                res = await self.skill_executor.execute_skill(
                    skill=skill,
                    current_telemetry=self.latest_telemetry,
                    get_latest_telemetry=lambda: self.latest_telemetry
                )
                msg_out = f"[Steve] Skill '{skill.name}' succeeded!" if res.success else f"[Steve] Skill failed: {res.message}"
                await self.bridge.send_command(ActionCommand(
                    command_type="type_text",
                    parameters={"text": msg_out}
                ))
            else:
                await self.bridge.send_command(ActionCommand(
                    command_type="type_text",
                    parameters={"text": f"[Steve] Skill '{skill_query}' not found."}
                ))

        elif msg.startswith("!list_skills"):
            skills = self.skills.list_skills()
            summary = ", ".join(f"{s.name} ({s.id})" for s in skills) or "None"
            await self.bridge.send_command(ActionCommand(
                command_type="type_text",
                parameters={"text": f"[Steve] Available skills: {summary}"}
            ))
