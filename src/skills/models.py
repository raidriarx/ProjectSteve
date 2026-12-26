"""
Data models for Generalized Skills, Preconditions, Action Primitives, and Postconditions.
"""

from typing import List, Dict, Optional, Any, Literal
from pydantic import BaseModel, Field

class ActionStep(BaseModel):
    """A discrete motor or GUI action primitive."""
    action_type: Literal[
        "interact_block",
        "click_window_slot",
        "close_window",
        "wait_ticks",
        "use_item_continuous",
        "type_text",
        "baritone_cmd",
        "goto",
        "look_at"
    ]
    parameters: Dict[str, Any] = Field(default_factory=dict)
    description: str = ""

class Precondition(BaseModel):
    """Conditions that must be met before executing the skill."""
    target_block: Optional[str] = None
    required_item_in_hand: Optional[str] = None
    min_health: float = 0.0
    require_window_open: bool = False
    target_window_type: Optional[str] = None

class Postcondition(BaseModel):
    """Verification rules to confirm the skill succeeded."""
    expect_teleport: bool = False
    min_teleport_distance: float = 10.0
    expect_window_open: bool = False
    expect_window_close: bool = False
    expected_inventory_gain: Dict[str, int] = Field(default_factory=dict)
    expected_inventory_loss: Dict[str, int] = Field(default_factory=dict)

class SkillDefinition(BaseModel):
    """
    Generalized Skill Specification.
    Can represent modded GUI navigation, timed redstone machine operations,
    or custom item usage routines.
    """
    id: str
    name: str
    description: str
    category: Literal["modded_gui", "redstone_machine", "modded_item", "navigation", "custom"]
    target_trigger: Optional[str] = None  # Block ID (e.g. 'waystones:waystone') or Item ID
    preconditions: Precondition = Field(default_factory=Precondition)
    steps: List[ActionStep] = Field(default_factory=list)
    postconditions: Postcondition = Field(default_factory=Postcondition)
    
    # Lifelong Learning Metadata
    verified: bool = False
    success_count: int = 0
    failure_count: int = 0
    created_via: Literal["llm_synthesis", "demonstration", "manual"] = "manual"
