"""
Utility script to generate sample schematic files for testing.
"""

import gzip
import io
import nbtlib

def create_sample_schem(output_path: str = "schematics_storage/micro_iron_farm.schem"):
    """Creates a sample Sponge-format .schem file."""
    # Create simple 3x3x3 iron farm collection chamber
    width, height, length = 3, 3, 3
    
    # Palette mapping
    palette = {
        "minecraft:air": nbtlib.Int(0),
        "minecraft:stone_bricks": nbtlib.Int(1),
        "minecraft:chest[facing=south,type=single,waterlogged=false]": nbtlib.Int(2),
        "minecraft:hopper[facing=down,enabled=true]": nbtlib.Int(3),
        "minecraft:water[level=0]": nbtlib.Int(4),
        "minecraft:oak_sign[rotation=0,waterlogged=false]": nbtlib.Int(5)
    }

    # Build 27 blocks:
    # Layer 0 (y=0): chests and hoppers
    # Layer 1 (y=1): stone brick ring, sign in center
    # Layer 2 (y=2): stone brick ring, water in corner
    block_array = bytearray(27)
    
    # y=0
    block_array[0] = 2  # chest
    block_array[1] = 3  # hopper
    block_array[2] = 3  # hopper
    
    # y=1
    for i in range(9, 18):
        block_array[i] = 1 if i != 13 else 5  # stone bricks around, sign in center

    # y=2
    for i in range(18, 27):
        block_array[i] = 1 if i != 22 else 4  # stone bricks around, water in center

    schem_compound = nbtlib.Compound({
        "Width": nbtlib.Short(width),
        "Height": nbtlib.Short(height),
        "Length": nbtlib.Short(length),
        "PaletteMax": nbtlib.Int(len(palette)),
        "Palette": nbtlib.Compound(palette),
        "BlockData": nbtlib.ByteArray(block_array),
        "Metadata": nbtlib.Compound({"Author": nbtlib.String("Steve_Agent")})
    })

    file_obj = nbtlib.File(schem_compound)
    file_obj.save(output_path, gzipped=True)
    print(f"Sample schematic successfully saved to {output_path}")

if __name__ == "__main__":
    create_sample_schem()
