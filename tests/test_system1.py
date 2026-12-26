"""
Unit tests for System 1 Laya Decision Engine and Reflex Logic.
"""

import pytest
import time
from src.system1.schemas import BotState, ThreatEntity, format_state_for_laya
from src.system1.engine import System1Engine

def test_state_formatting():
    state = BotState(
        health=18.0,
        food=19.0,
        main_hand="minecraft:iron_sword",
        off_hand="minecraft:shield",
        nearby_entities=[
            ThreatEntity(name="Creeper", distance=5.5, is_hostile=True, is_ignited=True),
            ThreatEntity(name="Zombie", distance=12.0, is_hostile=True)
        ]
    )
    formatted = format_state_for_laya(state)
    assert "Health=18.0/20" in formatted
    assert "Creeper at 5.5m (PRIMING/HISSING" in formatted
    assert "MainHand='minecraft:iron_sword'" in formatted

def test_reflex_flee_from_ignited_creeper():
    engine = System1Engine(use_laya=False)
    state = BotState(
        health=20.0,
        food=20.0,
        nearby_entities=[
            ThreatEntity(name="Creeper", distance=3.0, is_hostile=True, is_ignited=True)
        ]
    )
    decision = engine.predict_reflex(state)
    assert decision.immediate_action == "flee"
    assert decision.threat_score >= 4.0
    assert decision.invalidate_plan is True

def test_reflex_raise_shield_against_skeleton():
    engine = System1Engine(use_laya=False)
    state = BotState(
        health=16.0,
        food=18.0,
        off_hand="minecraft:shield",
        nearby_entities=[
            ThreatEntity(name="Skeleton", distance=2.5, is_hostile=True)
        ]
    )
    decision = engine.predict_reflex(state)
    assert decision.immediate_action == "raise_shield"
    assert decision.threat_score >= 2.5

def test_reflex_water_bucket_clutch():
    engine = System1Engine(use_laya=False)
    state = BotState(
        health=20.0,
        is_falling=True,
        fall_distance=6.0,
        has_water_bucket=True
    )
    decision = engine.predict_reflex(state)
    assert decision.immediate_action == "water_bucket_clutch"
    assert decision.threat_score >= 4.0
    assert decision.invalidate_plan is True

def test_reflex_safe_continues_macro():
    engine = System1Engine(use_laya=False)
    state = BotState(
        health=20.0,
        food=20.0,
        active_macro_goal="Mine iron at Y=16",
        is_macro_pathing=True,
        nearby_entities=[]
    )
    decision = engine.predict_reflex(state)
    assert decision.immediate_action == "continue_macro"
    assert decision.threat_score <= 1.0
    assert decision.invalidate_plan is False

def test_latency_within_tick_budget():
    """Verify that System 1 executes well within the 50ms Minecraft tick budget."""
    engine = System1Engine(use_laya=False)
    state = BotState(health=15.0, food=12.0)
    
    t0 = time.perf_counter()
    decision = engine.predict_reflex(state)
    elapsed_ms = (time.perf_counter() - t0) * 1000.0

    assert elapsed_ms < 35.0, f"Latency {elapsed_ms:.2f}ms exceeds target 35ms"
    assert decision.latency_ms is not None
