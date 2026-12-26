"""
Schematic Parser for Minecraft (.schem, .schematic, and .litematic).

Reads voxel geometry and block state palettes from WorldEdit and Litematica files.
"""

import gzip
import io
import math
from typing import Dict, List, Tuple, Optional, Any
from dataclasses import dataclass, field

@dataclass
class VoxelBlock:
    x: int
    y: int
    z: int
    name: str
    properties: Dict[str, str] = field(default_factory=dict)

@dataclass
class SchematicData:
    name: str
    width: int   # X size
    height: int  # Y size
    length: int  # Z size
    blocks: List[VoxelBlock] = field(default_factory=list)
    palette: Dict[str, int] = field(default_factory=dict)
    metadata: Dict[str, Any] = field(default_factory=dict)

class SchematicParser:
    """
    Parses Sponge/WorldEdit (.schem), legacy (.schematic), and Litematica (.litematic)
    into standard 3D voxel coordinate arrays.
    """

    @classmethod
    def load(cls, file_path: str) -> SchematicData:
        """Loads and parses a schematic file based on its extension."""
        import nbtlib
        nbt = nbtlib.load(file_path)

        if file_path.endswith(".litematic"):
            return cls._parse_litematic(nbt, file_path)
        else:
            return cls._parse_sponge_schem(nbt, file_path)

    @classmethod
    def _parse_sponge_schem(cls, nbt: Any, filename: str) -> SchematicData:
        """Parses Sponge (.schem) WorldEdit format."""
        width = int(nbt.get("Width", 0))
        height = int(nbt.get("Height", 0))
        length = int(nbt.get("Length", 0))

        palette_data = nbt.get("Palette", {})
        # Map integer index -> block state string
        idx_to_block: Dict[int, str] = {}
        for block_state, idx in palette_data.items():
            idx_to_block[int(idx)] = str(block_state)

        block_data = nbt.get("BlockData", b"")
        if isinstance(block_data, (list, memoryview)):
            block_data = bytes(block_data)

        # Decode varint block array
        parsed_blocks: List[VoxelBlock] = []
        idx_in_data = 0

        for y in range(height):
            for z in range(length):
                for x in range(width):
                    if idx_in_data >= len(block_data):
                        break
                    # Varint read
                    val = 0
                    shift = 0
                    while idx_in_data < len(block_data):
                        b = block_data[idx_in_data]
                        idx_in_data += 1
                        val |= (b & 0x7F) << shift
                        if (b & 0x80) == 0:
                            break
                        shift += 7

                    block_name = idx_to_block.get(val, "minecraft:air")
                    if block_name != "minecraft:air":
                        name, props = cls._split_block_state(block_name)
                        parsed_blocks.append(VoxelBlock(x=x, y=y, z=z, name=name, properties=props))

        return SchematicData(
            name=filename,
            width=width,
            height=height,
            length=length,
            blocks=parsed_blocks,
            palette={str(k): int(v) for k, v in palette_data.items()},
            metadata={"total_blocks": len(parsed_blocks)}
        )

    @classmethod
    def _parse_litematic(cls, nbt: Any, filename: str) -> SchematicData:
        """Parses Litematica (.litematic) bit-packed format."""
        regions = nbt.get("Regions", {})
        parsed_blocks: List[VoxelBlock] = []
        max_x = max_y = max_z = 0

        for reg_name, reg in regions.items():
            size = reg.get("Size", {})
            sx = abs(int(size.get("x", 0)))
            sy = abs(int(size.get("y", 0)))
            sz = abs(int(size.get("z", 0)))
            max_x = max(max_x, sx)
            max_y = max(max_y, sy)
            max_z = max(max_z, sz)

            palette_list = reg.get("BlockStatePalette", [])
            palette_map: Dict[int, Tuple[str, Dict[str, str]]] = {}
            for idx, entry in enumerate(palette_list):
                b_name = str(entry.get("Name", "minecraft:air"))
                props = {str(k): str(v) for k, v in entry.get("Properties", {}).items()}
                palette_map[idx] = (b_name, props)

            # BlockStates is a list of 64-bit longs
            block_states = reg.get("BlockStates", [])
            bits_per_block = max(2, math.ceil(math.log2(max(len(palette_list), 2))))
            
            # Unpack bit-packed longs
            indices = cls._unpack_bit_stream(block_states, bits_per_block, sx * sy * sz)
            
            idx = 0
            for y in range(sy):
                for z in range(sz):
                    for x in range(sx):
                        if idx < len(indices):
                            palette_idx = indices[idx]
                            b_name, props = palette_map.get(palette_idx, ("minecraft:air", {}))
                            if b_name != "minecraft:air":
                                parsed_blocks.append(VoxelBlock(x=x, y=y, z=z, name=b_name, properties=props))
                        idx += 1

        return SchematicData(
            name=filename,
            width=max_x,
            height=max_y,
            length=max_z,
            blocks=parsed_blocks,
            metadata={"regions_count": len(regions)}
        )

    @staticmethod
    def _unpack_bit_stream(long_array: List[int], bits: int, count: int) -> List[int]:
        """Unpacks 64-bit integer stream into block palette indices."""
        indices = []
        mask = (1 << bits) - 1
        bit_buf = 0
        bits_in_buf = 0
        long_idx = 0

        for _ in range(count):
            while bits_in_buf < bits:
                if long_idx < len(long_array):
                    val = long_array[long_idx]
                    # Treat signed 64-bit as unsigned
                    if val < 0:
                        val += (1 << 64)
                    bit_buf |= (val << bits_in_buf)
                    bits_in_buf += 64
                    long_idx += 1
                else:
                    break
            
            indices.append(bit_buf & mask)
            bit_buf >>= bits
            bits_in_buf -= bits

        return indices

    @staticmethod
    def _split_block_state(block_state_str: str) -> Tuple[str, Dict[str, str]]:
        """Splits 'minecraft:chest[facing=north,waterlogged=false]' into base name and property dict."""
        if "[" in block_state_str and block_state_str.endswith("]"):
            base, prop_part = block_state_str[:-1].split("[", 1)
            props = {}
            for item in prop_part.split(","):
                if "=" in item:
                    k, v = item.split("=", 1)
                    props[k.strip()] = v.strip()
            return base.strip(), props
        return block_state_str.strip(), {}
