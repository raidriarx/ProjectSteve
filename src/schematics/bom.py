"""
Bill of Materials (BOM) Calculator for Schematic Construction.

Computes exact block counts, translates blocks to inventory items,
and calculates missing material shortages.
"""

from typing import Dict, List, Any
from dataclasses import dataclass, field
from collections import Counter
from .parser import SchematicData

# Translation table from block states to physical inventory items
BLOCK_TO_ITEM_MAP: Dict[str, str] = {
    "minecraft:water": "minecraft:water_bucket",
    "minecraft:lava": "minecraft:lava_bucket",
    "minecraft:wheat": "minecraft:wheat_seeds",
    "minecraft:carrots": "minecraft:carrot",
    "minecraft:potatoes": "minecraft:potato",
    "minecraft:beetroots": "minecraft:beetroot_seeds",
    "minecraft:melon_stem": "minecraft:melon_seeds",
    "minecraft:pumpkin_stem": "minecraft:pumpkin_seeds",
    "minecraft:attached_melon_stem": "minecraft:melon_seeds",
    "minecraft:attached_pumpkin_stem": "minecraft:pumpkin_seeds",
    "minecraft:wall_torch": "minecraft:torch",
    "minecraft:redstone_wall_torch": "minecraft:redstone_torch",
    "minecraft:soul_wall_torch": "minecraft:soul_torch",
    "minecraft:redstone_wire": "minecraft:redstone",
    "minecraft:tripwire": "minecraft:string",
    "minecraft:cocoa": "minecraft:cocoa_beans",
    "minecraft:sweet_berry_bush": "minecraft:sweet_berries",
    "minecraft:cake": "minecraft:cake",
    "minecraft:bamboo_sapling": "minecraft:bamboo",
}

@dataclass
class MaterialEntry:
    item_id: str
    required_count: int
    available_count: int = 0
    missing_count: int = 0

    @property
    def stacks(self) -> str:
        full_stacks = self.required_count // 64
        remainder = self.required_count % 64
        if full_stacks > 0 and remainder > 0:
            return f"{full_stacks}x64 + {remainder}"
        elif full_stacks > 0:
            return f"{full_stacks}x64"
        return f"{self.required_count}"

@dataclass
class BillOfMaterials:
    schematic_name: str
    total_blocks: int
    items_required: Dict[str, MaterialEntry] = field(default_factory=dict)
    is_complete: bool = False

    def get_missing_items(self) -> Dict[str, int]:
        """Returns dict of item_id -> missing count."""
        return {item_id: entry.missing_count for item_id, entry in self.items_required.items() if entry.missing_count > 0}

    def summary(self) -> str:
        lines = [f"=== Bill of Materials: {self.schematic_name} (Total: {self.total_blocks} blocks) ==="]
        for item, entry in sorted(self.items_required.items(), key=lambda x: -x[1].required_count):
            status = "OK" if entry.missing_count == 0 else f"MISSING {entry.missing_count}"
            lines.append(f" - {item}: {entry.required_count} ({entry.stacks}) | [{status}]")
        return "\n".join(lines)


class BOMCalculator:
    """Calculates bills of materials from parsed schematics."""

    @classmethod
    def calculate(cls, schematic: SchematicData, current_inventory: Dict[str, int] = None) -> BillOfMaterials:
        if current_inventory is None:
            current_inventory = {}

        block_counts = Counter(b.name for b in schematic.blocks)
        items_dict: Dict[str, MaterialEntry] = {}

        for block_name, count in block_counts.items():
            # Translate block to inventory item
            item_id = BLOCK_TO_ITEM_MAP.get(block_name, block_name)
            available = current_inventory.get(item_id, 0)
            missing = max(0, count - available)

            if item_id in items_dict:
                existing = items_dict[item_id]
                existing.required_count += count
                existing.missing_count = max(0, existing.required_count - existing.available_count)
            else:
                items_dict[item_id] = MaterialEntry(
                    item_id=item_id,
                    required_count=count,
                    available_count=available,
                    missing_count=missing
                )

        all_met = all(entry.missing_count == 0 for entry in items_dict.values())

        return BillOfMaterials(
            schematic_name=schematic.name,
            total_blocks=len(schematic.blocks),
            items_required=items_dict,
            is_complete=all_met
        )
