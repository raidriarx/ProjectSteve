"""
System 1 Decision Engine Schema Definitions for Laya.

Defines question templates for fast reflex triage:
- `immediate_action` (choice): fast reactive motor response
- `threat_score` (score): numerical threat rating from 0.0 to 1.0 (or rubric scale)
- `invalidate_plan` (noul): whether the active macro plan must be interrupted
"""

from typing import Dict, Any, List, Optional
from pydantic import BaseModel, Field

# Core System 1 Question Templates for Laya
SYSTEM1_QUESTIONS: Dict[str, Any] = {
    "immediate_action": {
        "type": "choice",
        "instructions": "Determine the highest priority immediate reflex action for Steve right now.",
        "criteria": {
            "continue_macro": "Environment is manageable; continue executing current high-level macro goal.",
            "flee": "Imminent lethal threat (exploding creeper, multiple hostiles, or critical low health); sprint away immediately.",
            "raise_shield": "Incoming projectile (skeleton arrow) or hostile melee attack arriving; block with offhand shield.",
            "attack": "Hostile entity within melee reach (<3.5 blocks) that should be struck or knocked back.",
            "eat_food": "Health is below 14 or hunger below 15, player is not in immediate melee strike, and food is available.",
            "water_bucket_clutch": "Falling from height > 4 blocks or burning in lava/fire; place water bucket underneath immediately.",
            "take_cover": "Taking ranged damage or overwhelmed in open area; move to cover or place barrier blocks."
        }
    },
    "threat_score": {
        "type": "score",
        "instructions": "Rate the overall survival threat level to the player on a scale from safe to critical danger.",
        "criteria": [
            "completely safe: full health, no hostiles within 20 blocks, safe environment",
            "low hazard: passive mobs, full health, hostiles far away or not aggroed",
            "moderate tension: hostile mob within 12 blocks, minor fall or hunger dip",
            "severe threat: multiple hostiles nearby, taking damage, or creeper hissing",
            "critical emergency: player health <= 6, suffocating, in lava, or creeper about to explode"
        ]
    },
    "invalidate_plan": {
        "type": "noul",
        "instructions": "Should the current high-level macro task be aborted, paused, or invalidated because circumstances have drastically changed?"
    }
}


class ThreatEntity(BaseModel):
    name: str
    distance: float
    is_hostile: bool = True
    is_approaching: bool = False
    in_line_of_sight: bool = True
    is_ignited: bool = False  # e.g. creeper priming


class BotState(BaseModel):
    """Normalized snapshot of the bot's sensory and physiological state."""
    health: float = 20.0
    food: float = 20.0
    saturation: float = 5.0
    oxygen: float = 20.0
    is_burning: bool = False
    is_in_water: bool = False
    is_falling: bool = False
    fall_distance: float = 0.0
    
    # Position & Environment
    pos_x: float = 0.0
    pos_y: float = 64.0
    pos_z: float = 0.0
    light_level: int = 15
    dimension: str = "minecraft:overworld"
    
    # Active high-level macro task
    active_macro_goal: Optional[str] = "idle"
    is_macro_pathing: bool = False
    
    # Equipment
    main_hand: Optional[str] = "minecraft:diamond_sword"
    off_hand: Optional[str] = "minecraft:shield"
    has_food: bool = True
    has_water_bucket: bool = True
    
    # Sensory threats
    nearby_entities: List[ThreatEntity] = Field(default_factory=list)


class ReflexDecision(BaseModel):
    """Output of System 1 forward pass."""
    immediate_action: str
    threat_score: float
    invalidate_plan: bool
    latency_ms: float = 0.0
    raw_answers: Dict[str, Any] = Field(default_factory=dict)


def format_state_for_laya(state: BotState) -> str:
    """
    Serializes the bot telemetry into a dense, high-signal natural language
    representation optimized for Laya's non-autoregressive encoder.
    """
    threats_desc = []
    for ent in state.nearby_entities:
        flags = []
        if ent.is_ignited:
            flags.append("PRIMING/HISSING")
        if ent.is_approaching:
            flags.append("closing in")
        if ent.in_line_of_sight:
            flags.append("visible")
        flag_str = f" ({', '.join(flags)})" if flags else ""
        threats_desc.append(f"{ent.name} at {ent.distance:.1f}m{flag_str}")
    
    threats_summary = "; ".join(threats_desc) if threats_desc else "None detected"
    
    status_flags = []
    if state.is_burning:
        status_flags.append("ON FIRE")
    if state.is_falling and state.fall_distance > 3:
        status_flags.append(f"FALLING {state.fall_distance:.1f}m")
    if state.oxygen < 10:
        status_flags.append(f"DROWNING (o2: {state.oxygen:.0f})")
    
    hazards = f" | HAZARDS: {', '.join(status_flags)}" if status_flags else ""

    return (
        f"Vitals: Health={state.health:.1f}/20, Food={state.food:.1f}/20, O2={state.oxygen:.1f}/20{hazards}. "
        f"Equipment: MainHand='{state.main_hand or 'empty'}', OffHand='{state.off_hand or 'empty'}', "
        f"HasFood={state.has_food}, HasWaterBucket={state.has_water_bucket}. "
        f"Active Macro Goal: '{state.active_macro_goal}' (Pathing={state.is_macro_pathing}). "
        f"Nearby Entities within 16m: {threats_summary}."
    )
