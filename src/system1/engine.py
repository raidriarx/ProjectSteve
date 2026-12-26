"""
System 1 Laya Decision Engine Runner.

Provides low-latency forward pass inference (<35ms) for tick-level
Minecraft reflex decisions.
"""

import time
import logging
from typing import Optional, Dict, Any
from .schemas import SYSTEM1_QUESTIONS, BotState, ReflexDecision, format_state_for_laya

logger = logging.getLogger("system1.engine")

class System1Engine:
    """
    Wraps the Laya System 1 Router to execute fast single-forward-pass
    threat assessment, immediate reflex selection, and macro-plan invalidation.
    """
    
    def __init__(
        self,
        use_laya: bool = True,
        fallback_to_heuristic: bool = True,
        model_name: Optional[str] = None
    ):
        self.use_laya = use_laya
        self.fallback_to_heuristic = fallback_to_heuristic
        self.model_name = model_name
        self.router = None
        self._is_ready = False
        
        if self.use_laya:
            self._init_engine()

    def _init_engine(self):
        try:
            logger.info("Initializing Laya Router...")
            from laya import Router
            self.router = Router(preload=False)
            self._is_ready = True
            logger.info("Laya Router initialized successfully.")
        except Exception as e:
            logger.warning(f"Could not load Laya Router: {e}. Fallback enabled={self.fallback_to_heuristic}")
            if not self.fallback_to_heuristic:
                raise

    @property
    def is_ready(self) -> bool:
        return self._is_ready and self.router is not None

    def predict_reflex(self, state: BotState) -> ReflexDecision:
        """
        Executes a single forward pass over the formatted bot state.
        Returns immediate action choice, continuous threat score, and invalidation flag.
        """
        state_text = format_state_for_laya(state)
        start_time = time.perf_counter()

        if self.use_laya and self.is_ready:
            try:
                res = self.router.predict(state_text, SYSTEM1_QUESTIONS)
                elapsed_ms = (time.perf_counter() - start_time) * 1000.0
                
                answers = res.get("answers", {})
                action_ans = answers.get("immediate_action", {}).get("choice", "continue_macro")
                threat_ans = answers.get("threat_score", {}).get("score", 0.0)
                noul_ans = answers.get("invalidate_plan", {}).get("noul", False)
                
                # Normalize threat_score if it's rubric index vs float
                if isinstance(threat_ans, (int, float)):
                    threat_val = float(threat_ans)
                else:
                    threat_val = 0.5

                return ReflexDecision(
                    immediate_action=action_ans,
                    threat_score=threat_val,
                    invalidate_plan=bool(noul_ans),
                    latency_ms=round(elapsed_ms, 2),
                    raw_answers=answers
                )
            except Exception as e:
                logger.error(f"Laya predict failed: {e}. Falling back to deterministic reflex.")
                if not self.fallback_to_heuristic:
                    raise

        # Deterministic heuristic fallback (ensures 0ms downtime during model download or testing)
        elapsed_ms = (time.perf_counter() - start_time) * 1000.0
        return self._heuristic_fallback(state, elapsed_ms)

    def _heuristic_fallback(self, state: BotState, elapsed_ms: float) -> ReflexDecision:
        """Deterministic reflex evaluator used as safety redundancy."""
        immediate_action = "continue_macro"
        threat_score = 0.0
        invalidate_plan = False

        # Environmental hazards
        if state.is_falling and state.fall_distance > 4 and state.has_water_bucket:
            return ReflexDecision(
                immediate_action="water_bucket_clutch",
                threat_score=4.5,
                invalidate_plan=True,
                latency_ms=round(elapsed_ms, 2)
            )

        # Creeper exploding
        for ent in state.nearby_entities:
            if "creeper" in ent.name.lower():
                if ent.is_ignited or ent.distance < 4.0:
                    return ReflexDecision(
                        immediate_action="flee",
                        threat_score=5.0,
                        invalidate_plan=True,
                        latency_ms=round(elapsed_ms, 2)
                    )

        # Health emergency
        if state.health <= 6.0:
            immediate_action = "flee" if state.nearby_entities else "eat_food"
            threat_score = 4.0
            invalidate_plan = True
            return ReflexDecision(
                immediate_action=immediate_action,
                threat_score=threat_score,
                invalidate_plan=invalidate_plan,
                latency_ms=round(elapsed_ms, 2)
            )

        # Hostile close range combat
        hostiles_close = [e for e in state.nearby_entities if e.is_hostile and e.distance <= 3.5]
        if hostiles_close:
            closest = min(hostiles_close, key=lambda e: e.distance)
            if "skeleton" in closest.name.lower() and state.off_hand == "minecraft:shield":
                immediate_action = "raise_shield"
            else:
                immediate_action = "attack"
            threat_score = 3.0
            invalidate_plan = len(hostiles_close) > 2
            return ReflexDecision(
                immediate_action=immediate_action,
                threat_score=threat_score,
                invalidate_plan=invalidate_plan,
                latency_ms=round(elapsed_ms, 2)
            )

        # Hunger
        if state.food < 12 and state.has_food and not state.nearby_entities:
            immediate_action = "eat_food"
            threat_score = 1.0

        return ReflexDecision(
            immediate_action=immediate_action,
            threat_score=threat_score,
            invalidate_plan=invalidate_plan,
            latency_ms=round(elapsed_ms, 2)
        )
