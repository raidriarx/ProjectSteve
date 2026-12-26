"""
Schematic Build Planner and Baritone Dispatcher.

Orders blocks logically (layer-by-layer, dependency-safe) and generates
placement commands for Baritone or direct bot execution.
"""

from typing import List, Dict, Optional, Tuple
from dataclasses import dataclass
from .parser import SchematicData, VoxelBlock

GRAVITY_BLOCKS = {
    "minecraft:sand", "minecraft:gravel", "minecraft:red_sand",
    "minecraft:white_concrete_powder", "minecraft:orange_concrete_powder",
    "minecraft:magenta_concrete_powder", "minecraft:light_blue_concrete_powder",
    "minecraft:yellow_concrete_powder", "minecraft:lime_concrete_powder",
    "minecraft:pink_concrete_powder", "minecraft:gray_concrete_powder",
    "minecraft:light_gray_concrete_powder", "minecraft:cyan_concrete_powder",
    "minecraft:purple_concrete_powder", "minecraft:blue_concrete_powder",
    "minecraft:brown_concrete_powder", "minecraft:green_concrete_powder",
    "minecraft:red_concrete_powder", "minecraft:black_concrete_powder",
    "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil"
}

ATTACHED_BLOCKS = {
    "minecraft:torch", "minecraft:wall_torch", "minecraft:redstone_torch",
    "minecraft:redstone_wall_torch", "minecraft:redstone_wire",
    "minecraft:repeater", "minecraft:comparator", "minecraft:lever",
    "minecraft:stone_button", "minecraft:oak_button", "minecraft:ladder",
    "minecraft:rail", "minecraft:powered_rail", "minecraft:detector_rail",
    "minecraft:activator_rail", "minecraft:tripwire_hook", "minecraft:string"
}

@dataclass
class BuildStep:
    step_number: int
    world_x: int
    world_y: int
    world_z: int
    block_name: str
    properties: Dict[str, str]
    is_solid: bool = True

class BuildPlanner:
    """Plans block-by-block construction sequence for deterministic execution."""

    @classmethod
    def plan_sequence(
        cls,
        schematic: SchematicData,
        origin_x: int,
        origin_y: int,
        origin_z: int
    ) -> List[BuildStep]:
        """
        Sorts schematic blocks into a safe, deterministic construction sequence:
        1. Layer by layer (ascending Y).
        2. Within each layer, solid blocks first, followed by gravity blocks,
           followed by delicate/attached blocks.
        """
        def block_priority(b: VoxelBlock) -> int:
            if b.name in ATTACHED_BLOCKS:
                return 2  # place after solid surfaces exist
            elif b.name in GRAVITY_BLOCKS:
                return 1  # place after base is solid
            return 0      # solid standard blocks first

        # Sort key: Y ascending, priority ascending, then radial distance from center
        sorted_voxels = sorted(
            schematic.blocks,
            key=lambda b: (b.y, block_priority(b), b.x, b.z)
        )

        steps = []
        for i, b in enumerate(sorted_voxels):
            steps.append(BuildStep(
                step_number=i + 1,
                world_x=origin_x + b.x,
                world_y=origin_y + b.y,
                world_z=origin_z + b.z,
                block_name=b.name,
                properties=b.properties,
                is_solid=b.name not in ATTACHED_BLOCKS
            ))
        return steps

    @classmethod
    def to_baritone_command(cls, schematic_filename: str, origin_x: int, origin_y: int, origin_z: int) -> str:
        """
        Generates the native Baritone #build command string.
        Baritone reads schematics from its schematics folder.
        """
        return f"#build {schematic_filename} {origin_x} {origin_y} {origin_z}"
