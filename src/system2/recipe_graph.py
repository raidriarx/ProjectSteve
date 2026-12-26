"""
Recipe Graph and Crafting Tree Decomposition.

Models Minecraft crafting, smelting, and gathering dependency trees
(compatible with vanilla and JEI/EMI modded recipe dumps).
"""

from typing import Dict, List, Optional, Set, Tuple
from dataclasses import dataclass, field

@dataclass
class Recipe:
    output_item: str
    output_count: int
    inputs: Dict[str, int]  # item -> count required
    station: str = "crafting_table"  # "crafting_table", "furnace", "inventory", "gather"

# Common base recipes (vanilla subset + extensible for JEI/EMI)
DEFAULT_RECIPES: Dict[str, Recipe] = {
    "minecraft:iron_ingot": Recipe(
        output_item="minecraft:iron_ingot",
        output_count=1,
        inputs={"minecraft:raw_iron": 1, "minecraft:coal": 1},
        station="furnace"
    ),
    "minecraft:chest": Recipe(
        output_item="minecraft:chest",
        output_count=1,
        inputs={"minecraft:oak_planks": 8},
        station="crafting_table"
    ),
    "minecraft:hopper": Recipe(
        output_item="minecraft:hopper",
        output_count=1,
        inputs={"minecraft:iron_ingot": 5, "minecraft:chest": 1},
        station="crafting_table"
    ),
    "minecraft:oak_planks": Recipe(
        output_item="minecraft:oak_planks",
        output_count=4,
        inputs={"minecraft:oak_log": 1},
        station="inventory"
    ),
    "minecraft:stick": Recipe(
        output_item="minecraft:stick",
        output_count=4,
        inputs={"minecraft:oak_planks": 2},
        station="inventory"
    ),
    "minecraft:iron_pickaxe": Recipe(
        output_item="minecraft:iron_pickaxe",
        output_count=1,
        inputs={"minecraft:iron_ingot": 3, "minecraft:stick": 2},
        station="crafting_table"
    ),
    "minecraft:furnace": Recipe(
        output_item="minecraft:furnace",
        output_count=1,
        inputs={"minecraft:cobblestone": 8},
        station="crafting_table"
    ),
    "minecraft:crafting_table": Recipe(
        output_item="minecraft:crafting_table",
        output_count=1,
        inputs={"minecraft:oak_planks": 4},
        station="inventory"
    ),
    "minecraft:bucket": Recipe(
        output_item="minecraft:bucket",
        output_count=1,
        inputs={"minecraft:iron_ingot": 3},
        station="crafting_table"
    ),
}

@dataclass
class DecomposedTask:
    action_type: str  # "mine", "craft", "smelt", "retrieve"
    target_item: str
    quantity: int
    station: Optional[str] = None


class RecipeGraph:
    """Solves multi-step dependency trees to reach target item quantities."""

    def __init__(self, recipes: Optional[Dict[str, Recipe]] = None):
        self.recipes = recipes if recipes is not None else dict(DEFAULT_RECIPES)

    def register_recipe(self, recipe: Recipe):
        self.recipes[recipe.output_item] = recipe

    def decompose_target(
        self,
        target_item: str,
        needed_count: int,
        inventory: Optional[Dict[str, int]] = None
    ) -> List[DecomposedTask]:
        """
        Recursively resolves dependencies and returns an ordered list of tasks
        to obtain the required item count.
        """
        inv = dict(inventory) if inventory else {}
        tasks: List[DecomposedTask] = []

        def resolve(item: str, count: int):
            have = inv.get(item, 0)
            if have >= count:
                inv[item] -= count
                return

            missing = count - have
            inv[item] = 0

            recipe = self.recipes.get(item)
            if recipe is None:
                # Raw gatherable item (mine or forage)
                tasks.append(DecomposedTask(action_type="mine", target_item=item, quantity=missing))
                return

            # How many crafts needed?
            crafts_needed = (missing + recipe.output_count - 1) // recipe.output_count
            for input_item, input_qty in recipe.inputs.items():
                resolve(input_item, input_qty * crafts_needed)

            action = "smelt" if recipe.station == "furnace" else "craft"
            tasks.append(DecomposedTask(
                action_type=action,
                target_item=item,
                quantity=crafts_needed * recipe.output_count,
                station=recipe.station
            ))

        resolve(target_item, needed_count)
        return tasks
