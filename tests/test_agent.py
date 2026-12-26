"""
Integrated tests for Agent Master Loop and Protocol handling.
"""

import pytest
import asyncio
from src.agent import MinecraftSteveAgent
from src.bridge.protocol import BotTelemetry, EntityTelemetry, ActionCommand
from src.schematics.parser import SchematicData, VoxelBlock

@pytest.mark.asyncio
async def test_agent_telemetry_handling_safe():
    agent = MinecraftSteveAgent(use_laya=False)
    
    tel = BotTelemetry(
        health=20.0,
        food=20.0,
        x=10.0,
        y=64.0,
        z=-5.0,
        nearby_entities=[]
    )
    
    agent.system2.set_goal("Explore surroundings")
    await agent.handle_telemetry(tel)
    
    assert agent.last_decision is not None
    assert agent.last_decision.immediate_action == "continue_macro"
    assert agent.last_decision.threat_score <= 1.0

@pytest.mark.asyncio
async def test_agent_telemetry_handling_threat_interrupt():
    agent = MinecraftSteveAgent(use_laya=False)
    agent.system2.set_goal("Acquire 64 iron for hopper farm")
    
    # Simulate an ignited creeper appearing 2 blocks away
    tel = BotTelemetry(
        health=18.0,
        food=19.0,
        nearby_entities=[
            EntityTelemetry(
                id=101,
                name="Creeper",
                x=10.0,
                y=64.0,
                z=-3.0,
                distance=2.0,
                is_hostile=True,
                is_ignited=True
            )
        ]
    )
    
    await agent.handle_telemetry(tel)
    
    assert agent.last_decision is not None
    assert agent.last_decision.immediate_action == "flee"
    assert agent.last_decision.invalidate_plan is True
    # Verify System 2 noted the replan
    assert agent.system2.replan_count >= 1

@pytest.mark.asyncio
async def test_agent_schematic_workflow():
    agent = MinecraftSteveAgent(use_laya=False)
    voxels = [
        VoxelBlock(x=0, y=0, z=0, name="minecraft:chest"),
        VoxelBlock(x=0, y=1, z=0, name="minecraft:hopper")
    ]
    schem = SchematicData(name="test_sorter.schem", width=1, height=2, length=1, blocks=voxels)
    
    # Empty inventory: bot should plan to gather iron & wood before building
    agent.system2.plan_schematic_build(schem, origin_x=50, origin_y=70, origin_z=50, current_inventory={})
    
    assert agent.system2.current_task is not None
    # First task should be to gather raw materials
    assert agent.system2.current_task.action in ["mine", "craft", "smelt"]
