"""
Demonstration Mode Recorder ("Watch & Learn").

Records player interactions with modded GUIs, redstone machines, and custom items,
compiling them into reusable SkillDefinition objects.
"""

import time
import logging
from typing import List, Optional, Dict, Any
from .models import SkillDefinition, ActionStep, Precondition, Postcondition
from ..bridge.protocol import BotTelemetry, WindowState

logger = logging.getLogger("skills.recorder")

class SkillRecorder:
    """
    Records interactive sequences demonstrated by a player or executed during exploration.
    Automatically captures timing delays (for redstone machines) and window slot selections.
    """

    def __init__(self):
        self.is_recording: bool = False
        self.active_skill_id: Optional[str] = None
        self.active_skill_name: Optional[str] = None
        self.target_trigger: Optional[str] = None
        self.start_time: float = 0.0
        self.last_step_time: float = 0.0
        self.start_telemetry: Optional[BotTelemetry] = None
        self.recorded_steps: List[ActionStep] = []

    def start_recording(self, skill_id: str, skill_name: str, current_telemetry: BotTelemetry):
        """Starts recording user or bot actions."""
        self.is_recording = True
        self.active_skill_id = skill_id
        self.active_skill_name = skill_name
        self.start_time = time.perf_counter()
        self.last_step_time = self.start_time
        self.start_telemetry = current_telemetry
        self.recorded_steps.clear()
        self.target_trigger = None
        logger.info(f"[SkillRecorder] Started recording demonstration for skill '{skill_name}' ({skill_id})")

    def record_action(self, action_type: str, parameters: Dict[str, Any], description: str = ""):
        """Records a single motor or GUI action, inserting timed wait_ticks if needed."""
        if not self.is_recording:
            return

        now = time.perf_counter()
        elapsed_since_last = now - self.last_step_time
        self.last_step_time = now

        # If more than 200ms elapsed since previous step, record wait_ticks (crucial for redstone machines)
        if len(self.recorded_steps) > 0 and elapsed_since_last > 0.2:
            ticks = max(1, int(elapsed_since_last * 20))
            self.recorded_steps.append(ActionStep(
                action_type="wait_ticks",
                parameters={"ticks": ticks},
                description=f"Wait {ticks} ticks ({elapsed_since_last:.1f}s) for machine/piston cycle"
            ))

        # Infer target trigger if this was a block interaction
        if action_type == "interact_block" and not self.target_trigger:
            b_name = parameters.get("block_name")
            if b_name:
                self.target_trigger = b_name

        self.recorded_steps.append(ActionStep(
            action_type=action_type,
            parameters=parameters,
            description=description or f"Action: {action_type}"
        ))

    def stop_recording(self, end_telemetry: BotTelemetry) -> Optional[SkillDefinition]:
        """Finalizes the recorded steps, infers postconditions, and returns the SkillDefinition."""
        if not self.is_recording:
            return None

        self.is_recording = False
        start_tel = self.start_telemetry or end_telemetry

        # Inferred postconditions based on what happened
        expect_teleport = False
        min_tp_dist = 0.0
        dx = end_telemetry.x - start_tel.x
        dy = end_telemetry.y - start_tel.y
        dz = end_telemetry.z - start_tel.z
        total_dist = (dx*dx + dy*dy + dz*dz)**0.5

        if total_dist > 15.0:
            expect_teleport = True
            min_tp_dist = round(total_dist * 0.8, 1)

        post = Postcondition(
            expect_teleport=expect_teleport,
            min_teleport_distance=min_tp_dist,
            expect_window_close=True if start_tel.active_window and not end_telemetry.active_window else False
        )

        # Categorize skill
        category = "custom"
        if any(s.action_type == "click_window_slot" for s in self.recorded_steps):
            category = "modded_gui"
        elif any(s.action_type == "wait_ticks" for s in self.recorded_steps):
            category = "redstone_machine"

        skill = SkillDefinition(
            id=self.active_skill_id or f"skill_{int(time.time())}",
            name=self.active_skill_name or "Demonstrated Skill",
            description=f"Skill demonstrated by player with {len(self.recorded_steps)} steps.",
            category=category,
            target_trigger=self.target_trigger,
            preconditions=Precondition(target_block=self.target_trigger),
            steps=list(self.recorded_steps),
            postconditions=post,
            created_via="demonstration",
            verified=True,
            success_count=1
        )

        logger.info(f"[SkillRecorder] Successfully compiled demonstrated skill '{skill.name}' with {len(skill.steps)} steps.")
        return skill
