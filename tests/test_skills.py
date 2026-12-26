"""
Unit tests for Lifelong Skill Learning System (Modded GUIs, Redstone Machines, Dynamic Predicates).
"""

import pytest
import os
import shutil
from pathlib import Path
from src.skills.models import SkillDefinition, ActionStep, Precondition, Postcondition
from src.skills.library import SkillLibrary
from src.skills.executor import SkillExecutor
from src.skills.recorder import SkillRecorder
from src.skills.synthesizer import SkillSynthesizer
from src.bridge.protocol import BotTelemetry, WindowState, WindowSlot, ActionCommand

@pytest.fixture
def temp_skills_dir(tmp_path):
    skills_dir = tmp_path / "skills_test"
    skills_dir.mkdir()
    yield str(skills_dir)
    shutil.rmtree(skills_dir, ignore_errors=True)

def test_skill_library_crud(temp_skills_dir):
    lib = SkillLibrary(storage_dir=temp_skills_dir)
    assert len(lib.list_skills()) == 0

    skill = SkillDefinition(
        id="test_skill",
        name="Test Warp",
        description="Teleports somewhere",
        category="modded_gui",
        target_trigger="mod:warp_stone",
        steps=[ActionStep(action_type="interact_block", parameters={"x": 1, "y": 2, "z": 3})]
    )

    lib.save_skill(skill)
    assert len(lib.list_skills()) == 1

    # Query tests
    found = lib.find_skill_for_trigger("mod:warp_stone")
    assert found is not None
    assert found.id == "test_skill"

    found_by_name = lib.find_skill_by_query("warp")
    assert found_by_name is not None
    assert found_by_name.id == "test_skill"

    # Reload from disk
    new_lib = SkillLibrary(storage_dir=temp_skills_dir)
    assert len(new_lib.list_skills()) == 1
    assert new_lib.get_skill("test_skill").name == "Test Warp"

@pytest.mark.asyncio
async def test_skill_executor_dynamic_slot_resolution():
    dispatched_commands = []
    def mock_send(cmd: ActionCommand):
        dispatched_commands.append(cmd)

    executor = SkillExecutor(mock_send)

    # Simulated modded Waystone GUI window with 3 waypoints
    window = WindowState(
        window_id=12,
        window_type="waystones:waystone",
        title="Select Waystone",
        total_slots=3,
        slots=[
            WindowSlot(slot=0, item_name="minecraft:paper", display_name="Old Mine"),
            WindowSlot(slot=1, item_name="minecraft:paper", display_name="Spawn Square"),
            WindowSlot(slot=2, item_name="minecraft:paper", display_name="Castle Base"),
        ]
    )

    start_tel = BotTelemetry(x=0.0, y=64.0, z=0.0, active_window=window)
    # End telemetry after teleport
    end_tel = BotTelemetry(x=500.0, y=70.0, z=-300.0, active_window=None)

    skill = SkillDefinition(
        id="warp_spawn",
        name="Warp to Spawn",
        description="Clicks spawn waypoint",
        category="modded_gui",
        steps=[
            ActionStep(
                action_type="click_window_slot",
                parameters={"slot_predicate": {"name_contains": "spawn"}, "mouse_button": 0}
            )
        ],
        postconditions=Postcondition(
            expect_teleport=True,
            min_teleport_distance=50.0,
            expect_window_close=True
        )
    )

    # Dynamic supplier returns start_tel initially, then end_tel
    tel_container = [start_tel]
    def get_latest():
        return tel_container[0]

    async def advance_tel_later():
        await pytest.importorskip("asyncio").sleep(0.05)
        tel_container[0] = end_tel

    import asyncio
    asyncio.create_task(advance_tel_later())

    res = await executor.execute_skill(
        skill=skill,
        current_telemetry=start_tel,
        get_latest_telemetry=get_latest
    )

    assert res.success is True
    # Verify the executor dynamically clicked slot 1 (Spawn Square), not slot 0
    slot_cmd = [c for c in dispatched_commands if c.command_type == "click_window_slot"][0]
    assert slot_cmd.parameters["slot"] == 1
    assert skill.verified is True
    assert skill.success_count == 1

def test_skill_recorder_demonstration():
    recorder = SkillRecorder()
    start_tel = BotTelemetry(x=10.0, y=64.0, z=10.0)

    recorder.start_recording("rec_elevator", "Demonstrated Elevator", start_tel)
    
    # Record button press
    recorder.record_action("interact_block", {"x": 10, "y": 65, "z": 12, "block_name": "minecraft:stone_button"})
    
    # Simulate wait for piston swap
    recorder.record_action("wait_ticks", {"ticks": 15}, "Wait for bubble column swap")
    
    # Simulate step into elevator
    recorder.record_action("goto", {"x": 10, "y": 64, "z": 11})

    end_tel = BotTelemetry(x=10.0, y=90.0, z=11.0) # rose 26 blocks
    skill = recorder.stop_recording(end_tel)

    assert skill is not None
    assert skill.id == "rec_elevator"
    assert skill.target_trigger == "minecraft:stone_button"
    assert len(skill.steps) >= 3
    assert skill.postconditions.expect_teleport is True

def test_skill_synthesizer_gui():
    window = WindowState(
        window_id=5,
        window_type="waystones:waystone",
        title="Waystones",
        total_slots=2,
        slots=[
            WindowSlot(slot=0, display_name="Spawn"),
            WindowSlot(slot=1, display_name="Iron Outpost"),
        ]
    )

    skill = SkillSynthesizer.synthesize_gui_skill(
        goal_intent="warp to outpost",
        block_name="waystones:waystone",
        block_pos=(100, 64, 200),
        window=window
    )

    assert skill.target_trigger == "waystones:waystone"
    assert skill.postconditions.expect_teleport is True
    # Step 3 should have selected slot predicate for Outpost
    assert skill.steps[2].parameters["slot_predicate"]["name_contains"] == "Iron Outpost"

def test_skill_synthesizer_redstone():
    skill = SkillSynthesizer.synthesize_redstone_machine_skill(
        machine_name="Double Piston Extender",
        trigger_pos=(10, 64, 10),
        cycle_delay_ticks=25,
        destination_pos=(10, 66, 10)
    )

    assert skill.category == "redstone_machine"
    assert len(skill.steps) == 3
    assert skill.steps[1].parameters["ticks"] == 25
