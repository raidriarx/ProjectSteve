"""
Skill Executor: Runs generalized action sequences and verifies postconditions.
"""

import asyncio
import logging
import math
from typing import Optional, Dict, Any, Callable
from .models import SkillDefinition, ActionStep, Postcondition
from ..bridge.protocol import ActionCommand, BotTelemetry, WindowState

logger = logging.getLogger("skills.executor")

class SkillExecutionResult:
    def __init__(self, skill_id: str, success: bool, message: str = "", start_telemetry=None, end_telemetry=None):
        self.skill_id = skill_id
        self.success = success
        self.message = message
        self.start_telemetry = start_telemetry
        self.end_telemetry = end_telemetry


class SkillExecutor:
    """
    Executes a SkillDefinition step-by-step, resolves dynamic predicates
    (e.g., finding slots by text in modded menus), and verifies postconditions.
    """

    def __init__(self, send_command_fn: Callable[[ActionCommand], Any]):
        self.send_command_fn = send_command_fn

    async def execute_skill(
        self,
        skill: SkillDefinition,
        current_telemetry: BotTelemetry,
        get_latest_telemetry: Callable[[], Optional[BotTelemetry]],
        runtime_params: Optional[Dict[str, Any]] = None
    ) -> SkillExecutionResult:
        """
        Executes each ActionStep of the skill sequentially, then validates postconditions.
        """
        params = runtime_params or {}
        start_tel = current_telemetry
        logger.info(f"[SkillExecutor] Starting execution of skill '{skill.name}' ({skill.id})")

        for idx, step in enumerate(skill.steps):
            logger.info(f"[SkillExecutor] Step {idx+1}/{len(skill.steps)}: {step.action_type} - {step.description}")
            
            # Resolve dynamic arguments (predicates, interpolations)
            resolved_params = self._resolve_step_params(
                step=step,
                latest_tel=get_latest_telemetry() or current_telemetry,
                runtime_params=params
            )

            # Special case: wait_ticks handled in executor
            if step.action_type == "wait_ticks":
                ticks = resolved_params.get("ticks", 1)
                await asyncio.sleep(ticks * 0.05)
                continue

            # Build and dispatch ActionCommand
            cmd = ActionCommand(
                command_type=step.action_type,
                parameters=resolved_params
            )

            res = self.send_command_fn(cmd)
            if asyncio.iscoroutine(res):
                await res

            # Small inter-step delay for network/physics propagation
            await asyncio.sleep(0.1)

        # Allow final actions to settle before verifying postconditions
        await asyncio.sleep(0.3)
        end_tel = get_latest_telemetry() or current_telemetry

        # Verify postconditions
        verification = self._verify_postconditions(skill.postconditions, start_tel, end_tel)
        if verification[0]:
            logger.info(f"[SkillExecutor] Skill '{skill.name}' succeeded verification: {verification[1]}")
            skill.success_count += 1
            skill.verified = True
            return SkillExecutionResult(skill.id, True, verification[1], start_tel, end_tel)
        else:
            logger.warning(f"[SkillExecutor] Skill '{skill.name}' failed verification: {verification[1]}")
            skill.failure_count += 1
            return SkillExecutionResult(skill.id, False, verification[1], start_tel, end_tel)

    def _resolve_step_params(
        self,
        step: ActionStep,
        latest_tel: BotTelemetry,
        runtime_params: Dict[str, Any]
    ) -> Dict[str, Any]:
        """
        Dynamically resolves slot indices from text predicates, or formats
        variable strings like {x}, {y}, {z}.
        """
        resolved = dict(step.parameters)

        # 1. String interpolation from runtime_params
        for k, v in list(resolved.items()):
            if isinstance(v, str) and "{" in v:
                try:
                    resolved[k] = v.format(**runtime_params)
                except Exception:
                    pass

        # 2. Dynamic slot resolution for modded menus (e.g. Waystone / Backpacks)
        if step.action_type == "click_window_slot" and "slot_predicate" in resolved:
            predicate = resolved.pop("slot_predicate")
            slot_idx = self._find_slot_by_predicate(latest_tel.active_window, predicate)
            if slot_idx is not None:
                logger.info(f"[SkillExecutor] Dynamic predicate matched slot {slot_idx} in active window.")
                resolved["slot"] = slot_idx
            else:
                logger.warning(f"[SkillExecutor] Dynamic predicate could not match any slot: {predicate}")

        return resolved

    def _find_slot_by_predicate(self, window: Optional[WindowState], predicate: Dict[str, Any]) -> Optional[int]:
        """Inspects all open window slots and finds a slot matching criteria."""
        if not window:
            return None

        name_contains = predicate.get("name_contains", "").lower()
        item_name = predicate.get("item_name", "").lower()

        for slot in window.slots:
            display = (slot.display_name or "").lower()
            raw_name = (slot.item_name or "").lower()
            
            # Check display name (e.g., Waystone label "Home" or "Spawn")
            if name_contains and name_contains in display:
                return slot.slot
            
            # Check item ID (e.g., "minecraft:paper")
            if item_name and item_name in raw_name:
                return slot.slot

        return None

    def _verify_postconditions(
        self,
        post: Postcondition,
        start_tel: BotTelemetry,
        end_tel: BotTelemetry
    ) -> tuple[bool, str]:
        """Validates expected physical or inventory deltas."""
        # 1. Check Teleportation (e.g., Waystones or Warp Scrolls)
        if post.expect_teleport:
            dx = end_tel.x - start_tel.x
            dy = end_tel.y - start_tel.y
            dz = end_tel.z - start_tel.z
            dist = math.sqrt(dx*dx + dy*dy + dz*dz)
            if dist < post.min_teleport_distance:
                return False, f"Expected teleportation >= {post.min_teleport_distance}m, but moved only {dist:.1f}m"

        # 2. Check Window State
        if post.expect_window_open and not end_tel.active_window:
            return False, "Expected window to be open, but no window is open"
        if post.expect_window_close and end_tel.active_window:
            return False, f"Expected window to close, but window {end_tel.active_window.window_id} is still open"

        # 3. Check Inventory Gain
        for item, qty in post.expected_inventory_gain.items():
            start_qty = start_tel.inventory.get(item, 0)
            end_qty = end_tel.inventory.get(item, 0)
            if (end_qty - start_qty) < qty:
                return False, f"Expected to gain {qty}x {item}, but inventory delta was {end_qty - start_qty}"

        return True, "All postconditions satisfied"
