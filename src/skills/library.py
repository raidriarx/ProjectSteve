"""
Persistent Skill Library for Lifelong Learning.

Stores, indexes, and retrieves learned skills from disk.
"""

import os
import json
import logging
from pathlib import Path
from typing import Dict, List, Optional
from .models import SkillDefinition

logger = logging.getLogger("skills.library")

class SkillLibrary:
    """
    Registry of learned and verified skills.
    Persists skills to disk in JSON format so Steve retains knowledge across restarts.
    """

    def __init__(self, storage_dir: str = "skills_storage"):
        self.storage_dir = Path(storage_dir)
        self.storage_dir.mkdir(parents=True, exist_ok=True)
        self._skills: Dict[str, SkillDefinition] = {}
        self.load_all()

    def load_all(self):
        """Loads all skill definitions from the storage directory."""
        self._skills.clear()
        count = 0
        for p in self.storage_dir.glob("*.json"):
            try:
                with open(p, "r", encoding="utf-8") as f:
                    data = json.load(f)
                    skill = SkillDefinition(**data)
                    self._skills[skill.id] = skill
                    count += 1
            except Exception as e:
                logger.error(f"Failed to load skill from {p}: {e}")
        logger.info(f"Loaded {count} skills into SkillLibrary from {self.storage_dir}")

    def save_skill(self, skill: SkillDefinition):
        """Saves a skill definition to disk and updates the in-memory index."""
        self._skills[skill.id] = skill
        file_path = self.storage_dir / f"{skill.id}.json"
        with open(file_path, "w", encoding="utf-8") as f:
            f.write(skill.model_dump_json(indent=2))
        logger.info(f"Saved skill '{skill.name}' ({skill.id}) to {file_path}")

    def get_skill(self, skill_id: str) -> Optional[SkillDefinition]:
        return self._skills.get(skill_id)

    def find_skill_for_trigger(self, target_trigger: str) -> Optional[SkillDefinition]:
        """Finds a skill matching a specific block or item ID."""
        target_lower = target_trigger.lower()
        for skill in self._skills.values():
            if skill.target_trigger and skill.target_trigger.lower() in target_lower:
                return skill
        return None

    def find_skill_by_query(self, query: str) -> Optional[SkillDefinition]:
        """Searches skills by natural language query or keyword."""
        q = query.lower()
        # Exact ID match
        if q in self._skills:
            return self._skills[q]
        
        # Substring search in name or description
        for skill in self._skills.values():
            if q in skill.id.lower() or q in skill.name.lower() or q in skill.description.lower():
                return skill
        return None

    def list_skills(self) -> List[SkillDefinition]:
        return list(self._skills.values())
