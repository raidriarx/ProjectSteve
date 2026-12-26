"""
Unit tests for Schematic Parsing, Bill of Materials (BOM), and Build Planner.
"""

import pytest
from src.schematics.parser import SchematicData, VoxelBlock
from src.schematics.bom import BOMCalculator
from src.schematics.build_planner import BuildPlanner

def test_bom_calculator():
    # Construct a synthetic schematic for an automated wheat farm
    voxels = [
        VoxelBlock(x=0, y=0, z=0, name="minecraft:dirt"),
        VoxelBlock(x=1, y=0, z=0, name="minecraft:dirt"),
        VoxelBlock(x=0, y=1, z=0, name="minecraft:farmland"),
        VoxelBlock(x=1, y=1, z=0, name="minecraft:water"),
        VoxelBlock(x=0, y=2, z=0, name="minecraft:wheat"),
        VoxelBlock(x=1, y=2, z=0, name="minecraft:torch"),
    ]
    schem = SchematicData(name="micro_farm.schem", width=2, height=3, length=1, blocks=voxels)
    
    # Calculate BOM with empty inventory
    bom = BOMCalculator.calculate(schem)
    assert bom.total_blocks == 6
    assert bom.is_complete is False
    
    # Check item translations
    missing = bom.get_missing_items()
    assert missing["minecraft:wheat_seeds"] == 1
    assert missing["minecraft:water_bucket"] == 1
    assert missing["minecraft:torch"] == 1
    assert missing["minecraft:dirt"] == 2

def test_bom_with_inventory_shortage():
    voxels = [
        VoxelBlock(x=0, y=0, z=0, name="minecraft:stone_bricks"),
        VoxelBlock(x=1, y=0, z=0, name="minecraft:stone_bricks"),
        VoxelBlock(x=2, y=0, z=0, name="minecraft:stone_bricks"),
    ]
    schem = SchematicData(name="wall.schem", width=3, height=1, length=1, blocks=voxels)
    
    # Bot has 2 stone bricks in inventory
    inv = {"minecraft:stone_bricks": 2}
    bom = BOMCalculator.calculate(schem, current_inventory=inv)
    
    assert bom.is_complete is False
    missing = bom.get_missing_items()
    assert missing["minecraft:stone_bricks"] == 1
    
    # Summary string formatting
    summary = bom.summary()
    assert "MISSING 1" in summary

def test_build_planner_layer_ordering():
    voxels = [
        VoxelBlock(x=0, y=2, z=0, name="minecraft:torch"),         # Layer 2: attached block
        VoxelBlock(x=0, y=0, z=0, name="minecraft:cobblestone"),   # Layer 0: foundation
        VoxelBlock(x=0, y=1, z=0, name="minecraft:sand"),          # Layer 1: gravity block
        VoxelBlock(x=1, y=1, z=0, name="minecraft:stone"),         # Layer 1: solid block
    ]
    schem = SchematicData(name="tower.schem", width=2, height=3, length=1, blocks=voxels)
    
    steps = BuildPlanner.plan_sequence(schem, origin_x=100, origin_y=64, origin_z=200)
    assert len(steps) == 4
    
    # Step 0 should be at Y=64 (layer 0)
    assert steps[0].world_y == 64
    assert steps[0].block_name == "minecraft:cobblestone"
    
    # Step 1 should be the solid stone on layer 1 (before gravity sand on layer 1)
    assert steps[1].world_y == 65
    assert steps[1].block_name == "minecraft:stone"
    
    # Step 2 should be the sand on layer 1
    assert steps[2].world_y == 65
    assert steps[2].block_name == "minecraft:sand"
    
    # Step 3 should be the torch on layer 2
    assert steps[3].world_y == 66
    assert steps[3].block_name == "minecraft:torch"

def test_baritone_command_generation():
    cmd = BuildPlanner.to_baritone_command("auto_farm.schem", 100, 64, -200)
    assert cmd == "#build auto_farm.schem 100 64 -200"
