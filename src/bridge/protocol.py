"""
Communication Protocol between Python Brain and Minecraft Bot.

Defines serialized JSON payloads for bidirectional WebSocket communication,
including sensory telemetry, modded GUI screen states, and multi-step action commands.
"""

from typing import List, Dict, Optional, Any, Literal
from pydantic import BaseModel, Field

# ----------------- GUI & Window Data -----------------

class WindowSlot(BaseModel):
    slot: int
    item_name: Optional[str] = None
    display_name: Optional[str] = None
    count: int = 0
    lore: List[str] = Field(default_factory=list)
    custom_nbt: Dict[str, Any] = Field(default_factory=dict)

class WindowState(BaseModel):
    window_id: int
    window_type: str
    title: str
    total_slots: int
    slots: List[WindowSlot] = Field(default_factory=list)
    properties: Dict[str, Any] = Field(default_factory=dict)


# ----------------- Inbound Telemetry (Bot -> Python) -----------------

class EntityTelemetry(BaseModel):
    id: int
    name: str
    x: float
    y: float
    z: float
    distance: float
    is_hostile: bool = False
    is_approaching: bool = False
    in_line_of_sight: bool = True
    is_ignited: bool = False

class BotTelemetry(BaseModel):
    type: Literal["telemetry"] = "telemetry"
    tick: int = 0
    health: float = 20.0
    food: float = 20.0
    saturation: float = 5.0
    oxygen: float = 20.0
    is_burning: bool = False
    is_in_water: bool = False
    is_falling: bool = False
    fall_distance: float = 0.0
    
    # Position & Look
    x: float = 0.0
    y: float = 64.0
    z: float = 0.0
    yaw: float = 0.0
    pitch: float = 0.0
    dimension: str = "minecraft:overworld"
    
    # Inventory & Equipment
    main_hand: Optional[str] = None
    off_hand: Optional[str] = None
    inventory: Dict[str, int] = Field(default_factory=dict)
    
    # Active Screen / GUI Window (None if in first-person HUD)
    active_window: Optional[WindowState] = None
    
    # Sensory
    nearby_entities: List[EntityTelemetry] = Field(default_factory=list)
    
    # Execution State
    is_moving: bool = False
    current_action: str = "idle"

class BotEvent(BaseModel):
    type: Literal["event"] = "event"
    event_name: str  # "damaged", "death", "goal_reached", "goal_failed", "chat", "window_opened", "window_closed"
    data: Dict[str, Any] = Field(default_factory=dict)


# ----------------- Outbound Commands (Python -> Bot) -----------------

class ActionCommand(BaseModel):
    """Immediate reflex, GUI interaction, or macro command sent to the bot."""
    command_type: Literal[
        "reflex_override",
        "goto",
        "mine",
        "place_block",
        "interact_block",
        "click_window_slot",
        "close_window",
        "type_text",
        "use_item_continuous",
        "attack_entity",
        "use_item",
        "equip",
        "craft",
        "baritone_cmd",
        "wait_ticks",
        "stop"
    ]
    parameters: Dict[str, Any] = Field(default_factory=dict)
