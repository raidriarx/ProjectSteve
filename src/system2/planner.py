"""
System 2 Deliberate Macro-Planner.

Responsible for long-horizon goal setting, recipe decomposition,
schematic site selection, and replanning on interrupt.
"""

import logging
from typing import List, Dict, Optional, Any
from dataclasses import dataclass, field
from collections import deque

from .recipe_graph import RecipeGraph, DecomposedTask
from ..schematics.bom import BillOfMaterials
from ..schematics.parser import SchematicData
from ..schematics.build_planner import BuildPlanner
from ..bridge.protocol import ActionCommand, BotTelemetry

logger = logging.getLogger("system2.planner")

@dataclass
class MacroTask:
    task_id: str
    action: str  # "mine", "craft", "smelt", "goto", "build", "deposit"
    description: str
    target: Any
    quantity: int = 1
    parameters: Dict[str, Any] = field(default_factory=dict)
    is_completed: bool = False

class System2Planner:
    """
    Tier 2 Macro-Planner.
    Only triggered when a macro-task completes, fails, or is interrupted by System 1.
    """

    def __init__(self, recipe_graph: Optional[RecipeGraph] = None):
        self.recipe_graph = recipe_graph or RecipeGraph()
        self.active_goal: Optional[str] = None
        self.task_queue: deque[MacroTask] = deque()
        self.current_task: Optional[MacroTask] = None
        self.replan_count: int = 0

    def set_goal(self, goal_description: str, telemetry: Optional[BotTelemetry] = None):
        """Sets a new overarching high-level objective."""
        self.active_goal = goal_description
        logger.info(f"[System 2] New high-level goal received: '{goal_description}'")
        self.task_queue.clear()
        self.current_task = None
        self._decompose_goal(goal_description, telemetry)

    def _decompose_goal(self, goal: str, telemetry: Optional[BotTelemetry] = None):
        """Decomposes goals into a sequential execution queue."""
        inv = telemetry.inventory if telemetry else {}
        goal_lower = goal.lower()

        # Goal parsing: e.g. "Acquire 64 iron_ingot" or "Craft 5 hopper"
        if "hopper" in goal_lower:
            tasks = self.recipe_graph.decompose_target("minecraft:hopper", 5, inv)
            for i, t in enumerate(tasks):
                self.task_queue.append(MacroTask(
                    task_id=f"macro_{i}",
                    action=t.action_type,
                    description=f"{t.action_type.upper()} {t.quantity}x {t.target_item}",
                    target=t.target_item,
                    quantity=t.quantity
                ))
        elif "iron" in goal_lower:
            tasks = self.recipe_graph.decompose_target("minecraft:iron_ingot", 16, inv)
            for i, t in enumerate(tasks):
                self.task_queue.append(MacroTask(
                    task_id=f"macro_{i}",
                    action=t.action_type,
                    description=f"{t.action_type.upper()} {t.quantity}x {t.target_item}",
                    target=t.target_item,
                    quantity=t.quantity
                ))
        else:
            # Generic goal or explorer
            self.task_queue.append(MacroTask(
                task_id="macro_0",
                action="explore",
                description=f"Execute: {goal}",
                target=goal
            ))

        self.advance_task()

    def plan_schematic_build(
        self,
        schematic: SchematicData,
        origin_x: int,
        origin_y: int,
        origin_z: int,
        current_inventory: Optional[Dict[str, int]] = None
    ):
        """Creates macro plan for gathering missing materials and constructing schematic."""
        from ..schematics.bom import BOMCalculator
        bom = BOMCalculator.calculate(schematic, current_inventory)
        
        self.task_queue.clear()
        self.active_goal = f"Build schematic {schematic.name} at ({origin_x}, {origin_y}, {origin_z})"

        # 1. Resolve missing materials
        step_idx = 0
        for item_id, missing_qty in bom.get_missing_items().items():
            tasks = self.recipe_graph.decompose_target(item_id, missing_qty, current_inventory)
            for t in tasks:
                self.task_queue.append(MacroTask(
                    task_id=f"bom_gather_{step_idx}",
                    action=t.action_type,
                    description=f"Gather required material: {t.quantity}x {t.target_item}",
                    target=t.target_item,
                    quantity=t.quantity
                ))
                step_idx += 1

        # 2. Navigate to construction site
        self.task_queue.append(MacroTask(
            task_id=f"nav_site_{step_idx}",
            action="goto",
            description=f"Navigate to construction site ({origin_x}, {origin_y}, {origin_z})",
            target=(origin_x, origin_y, origin_z),
            parameters={"x": origin_x, "y": origin_y, "z": origin_z}
        ))
        step_idx += 1

        # 3. Baritone Build command
        self.task_queue.append(MacroTask(
            task_id=f"build_{step_idx}",
            action="build",
            description=f"Construct {schematic.name}",
            target=schematic.name,
            parameters={
                "schematic_name": schematic.name,
                "x": origin_x,
                "y": origin_y,
                "z": origin_z
            }
        ))

        self.advance_task()

    def advance_task(self) -> Optional[MacroTask]:
        """Moves to the next task in the queue."""
        if self.task_queue:
            self.current_task = self.task_queue.popleft()
            logger.info(f"[System 2] Active task now: {self.current_task.description}")
        else:
            self.current_task = None
            logger.info("[System 2] All macro-tasks completed! Agent is idle.")
        return self.current_task

    def on_invalidation_signal(self, reason: str, telemetry: Optional[BotTelemetry] = None):
        """
        Called when System 1 detects an interrupt (noul == True).
        Re-evaluates the environment and adapts the plan.
        """
        self.replan_count += 1
        logger.warning(f"[System 2] INTERRUPT received from System 1: {reason} (replan #{self.replan_count})")
        
        # Preserve current task back on queue if not finished
        if self.current_task and not self.current_task.is_completed:
            self.task_queue.appendleft(self.current_task)
            self.current_task = None

    def get_action_for_current_task(self) -> Optional[ActionCommand]:
        """Converts active macro-task into an ActionCommand for the bot."""
        if not self.current_task:
            return None

        task = self.current_task
        if task.action == "goto":
            p = task.parameters
            return ActionCommand(command_type="goto", parameters=p)
        elif task.action == "mine":
            return ActionCommand(
                command_type="baritone_cmd",
                parameters={"command": f"#mine {task.target.replace('minecraft:', '')}"}
            )
        elif task.action == "build":
            p = task.parameters
            return ActionCommand(
                command_type="baritone_cmd",
                parameters={"command": f"#build {p['schematic_name']} {p['x']} {p['y']} {p['z']}"}
            )
        return None
