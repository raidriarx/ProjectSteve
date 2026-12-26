"""
Unit tests for System 2 Recipe Graph and Macro-Planner.
"""

import pytest
from src.system2.recipe_graph import RecipeGraph, Recipe
from src.system2.planner import System2Planner

def test_recipe_graph_hopper_decomposition():
    graph = RecipeGraph()
    # To craft 1 hopper with empty inventory:
    # 1 hopper requires 5 iron ingots and 1 chest.
    # 1 chest requires 8 oak planks -> 2 oak logs.
    # 5 iron ingots require 5 raw iron + 5 coal.
    tasks = graph.decompose_target("minecraft:hopper", 1, inventory={})
    
    actions = [t.action_type for t in tasks]
    targets = [t.target_item for t in tasks]
    
    assert "minecraft:oak_log" in targets
    assert "minecraft:raw_iron" in targets
    assert "minecraft:chest" in targets
    assert "minecraft:iron_ingot" in targets
    assert targets[-1] == "minecraft:hopper"

def test_recipe_graph_with_existing_inventory():
    graph = RecipeGraph()
    # If the bot already has 1 chest and 5 iron ingots:
    inventory = {
        "minecraft:chest": 1,
        "minecraft:iron_ingot": 5
    }
    tasks = graph.decompose_target("minecraft:hopper", 1, inventory=inventory)
    
    # Should only need to craft the hopper directly
    assert len(tasks) == 1
    assert tasks[0].action_type == "craft"
    assert tasks[0].target_item == "minecraft:hopper"

def test_system2_planner_set_goal_and_advance():
    planner = System2Planner()
    planner.set_goal("Craft 5 hoppers")
    
    first_task = planner.current_task
    assert first_task is not None
    assert first_task.action in ["mine", "craft", "smelt"]
    
    # Advance task
    second_task = planner.advance_task()
    assert second_task is not None
    assert second_task.task_id != first_task.task_id

def test_system2_planner_invalidation():
    planner = System2Planner()
    planner.set_goal("Craft 5 hoppers")
    current = planner.current_task
    assert current is not None
    
    planner.on_invalidation_signal("Creeper attack")
    assert planner.replan_count == 1
    assert planner.current_task is None
    # The interrupted task was pushed back onto the front of the queue
    assert planner.task_queue[0].task_id == current.task_id
