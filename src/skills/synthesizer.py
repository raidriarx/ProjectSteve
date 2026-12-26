"""
Autonomous Skill Synthesizer.

Synthesizes executable SkillDefinition candidates for unfamiliar modded blocks,
custom menus (Waystones/JEI), and redstone machine sequences.
"""

import logging
from typing import Optional, Dict, Any, List
from .models import SkillDefinition, ActionStep, Precondition, Postcondition
from ..bridge.protocol import WindowState, BotTelemetry

logger = logging.getLogger("skills.synthesizer")

class SkillSynthesizer:
    """
    Synthesizes candidate skill definitions from observed environment states,
    GUI windows, and high-level natural language intent.
    """

    @classmethod
    def synthesize_gui_skill(
        cls,
        goal_intent: str,
        block_name: str,
        block_pos: tuple[int, int, int],
        window: WindowState
    ) -> SkillDefinition:
        """
        Synthesizes a skill to navigate a modded GUI window (e.g., Waystones or custom server menus).
        """
        steps: List[ActionStep] = []
        x, y, z = block_pos
        
        # Step 1: Open the block/container
        steps.append(ActionStep(
            action_type="interact_block",
            parameters={"x": x, "y": y, "z": z, "sneak": False},
            description=f"Interact with {block_name} at ({x}, {y}, {z})"
        ))

        # Step 2: Brief tick wait for window to open on network
        steps.append(ActionStep(
            action_type="wait_ticks",
            parameters={"ticks": 5},
            description="Wait for container window to open"
        ))

        # Step 3: Match destination/action from window slots based on goal intent
        goal_lower = goal_intent.lower()
        matched_slot = None
        matched_display = ""

        for slot in window.slots:
            disp = (slot.display_name or "").lower()
            raw = (slot.item_name or "").lower()
            if any(term in disp or term in raw for term in goal_lower.split()):
                matched_slot = slot.slot
                matched_display = slot.display_name or slot.item_name
                break

        # If a specific match was found, use predicate; otherwise default to first action slot
        if matched_slot is not None:
            steps.append(ActionStep(
                action_type="click_window_slot",
                parameters={"slot_predicate": {"name_contains": matched_display}, "mouse_button": 0},
                description=f"Click slot matching '{matched_display}'"
            ))
        else:
            steps.append(ActionStep(
                action_type="click_window_slot",
                parameters={"slot": 0, "mouse_button": 0},
                description="Click primary action slot 0"
            ))

        # Postcondition inference
        is_teleport_intent = any(w in goal_lower for w in ["tp", "teleport", "warp", "home", "spawn"])
        post = Postcondition(
            expect_teleport=is_teleport_intent,
            min_teleport_distance=20.0 if is_teleport_intent else 0.0,
            expect_window_close=True
        )

        skill_id = f"auto_gui_{block_name.replace(':', '_')}_{matched_display.replace(' ', '_').lower() or 'default'}"
        return SkillDefinition(
            id=skill_id,
            name=f"Use {block_name} for '{goal_intent}'",
            description=f"Autonomously synthesized skill to interact with {block_name} and click '{matched_display}'",
            category="modded_gui",
            target_trigger=block_name,
            preconditions=Precondition(target_block=block_name),
            steps=steps,
            postconditions=post,
            created_via="llm_synthesis",
            verified=False
        )

    @classmethod
    def synthesize_redstone_machine_skill(
        cls,
        machine_name: str,
        trigger_pos: tuple[int, int, int],
        cycle_delay_ticks: int = 20,
        destination_pos: Optional[tuple[int, int, int]] = None
    ) -> SkillDefinition:
        """
        Synthesizes a timed redstone machine interaction skill (e.g. piston elevator or flying machine).
        """
        x, y, z = trigger_pos
        steps = [
            ActionStep(
                action_type="interact_block",
                parameters={"x": x, "y": y, "z": z},
                description=f"Activate {machine_name} trigger (button/lever) at ({x}, {y}, {z})"
            ),
            ActionStep(
                action_type="wait_ticks",
                parameters={"ticks": cycle_delay_ticks},
                description=f"Wait {cycle_delay_ticks} ticks ({cycle_delay_ticks*0.05:.1f}s) for pistons and redstone to cycle"
            )
        ]

        if destination_pos:
            dx, dy, dz = destination_pos
            steps.append(ActionStep(
                action_type="goto",
                parameters={"x": dx, "y": dy, "z": dz},
                description=f"Step into machine destination ({dx}, {dy}, {dz})"
            ))

        return SkillDefinition(
            id=f"redstone_{machine_name.lower().replace(' ', '_')}",
            name=f"Operate {machine_name}",
            description=f"Timed redstone choreography to operate {machine_name}",
            category="redstone_machine",
            steps=steps,
            postconditions=Postcondition(),
            created_via="manual",
            verified=True
        )
