"""Exports the real Bedrock Airship block plans to Java block-state blueprints.

Source of truth: bedrock-airship/tools/starter_skiff.py (Fighter) and fleet_ships.py (Corvette, Frigate); never hand-edit the JSON files.
Usage: python tools/export_blueprints.py [path/to/bedrock-airship]

Output: src/main/resources/data/airship/blueprint/<class>.json
  {"class", "palette": [{"Name", "Properties"?}], "blocks": [[x, y, z, paletteIndex], ...]}
Coordinates are relative to the helm (0,0,0), the ship faces north (-Z), deck planks at y = -1. The helm itself is added by the kit.
"""
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else r"C:\Users\Nkara\bedrock-airship")
sys.path.insert(0, str(SRC / "tools"))
import fleet_ships  # noqa: E402
import starter_skiff  # noqa: E402

# Bedrock-only block ids -> the Java block that plays the same part
RENAMES = {
    "airship:horizontal_hatch_panel": ("minecraft:oak_trapdoor", {"half": "bottom", "open": "false"}),
}


def java_state(block_id, states):
    props = {}
    for key, value in (states or {}).items():
        if key == "minecraft:cardinal_direction":
            props["facing"] = str(value)
        elif key == "pillar_axis":
            props["axis"] = str(value)
        elif key == "hanging":
            props["hanging"] = "true" if value else "false"
        else:
            raise SystemExit(f"unmapped Bedrock state {key}={value} on {block_id}")
    if block_id in RENAMES:
        block_id, extra = RENAMES[block_id]
        props.update(extra)
    return block_id, props


def export(name, plan):
    palette, index, blocks = [], {}, []
    for block in plan["blocks"]:
        x, y, z, bid = block[:4]
        key = json.dumps(java_state(bid, block[4] if len(block) > 4 else None), sort_keys=True)
        if key not in index:
            index[key] = len(palette)
            bid2, props = json.loads(key)
            palette.append({"Name": bid2, **({"Properties": props} if props else {})})
        blocks.append([x, y, z, index[key]])
    blocks.sort()
    out = ROOT / "src/main/resources/data/airship/blueprint" / f"{name}.json"
    out.write_text(json.dumps({"class": name, "palette": palette, "blocks": blocks}, separators=(",", ":")) + "\n", encoding="utf-8", newline="\n")
    print(f"{name}: {len(blocks)} blocks, {len(palette)} palette entries -> {out.name}")


export("fighter", starter_skiff.skiff())
export("corvette", fleet_ships.corvette())
export("frigate", fleet_ships.frigate())
