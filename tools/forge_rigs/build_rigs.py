"""Generate the six Airship block rigs (scene_tree + geo + CanonicalRig) for the bedrock-forge-mcp minecraft_java export.

Units are model px (16 = 1 block). X/Z centred on 0, floor at Y = 0, FRONT / muzzle faces -Z (north).
Run: python build_rigs.py <out_dir>     (needs bedrock-forge-mcp on PYTHONPATH)
"""
import json
import sys
from pathlib import Path

from bedrock_forge_mcp import scene_tree as st
from bedrock_forge_mcp.mesh_core.schema import CanonicalRig, Part

R = []  # (id, origin, size, material)


def box(pid, x, y, z, mat):
    """x, y, z are (lo, hi) ranges."""
    R.append((pid, [x[0], y[0], z[0]], [x[1] - x[0], y[1] - y[0], z[1] - z[0]], mat))


def mirror_x(pid, x, y, z, mat):
    box(pid + "_l", x, y, z, mat)
    box(pid + "_r", (-x[1], -x[0]), y, z, mat)


def helm():
    box("base", (-6, 6), (0, 3), (-6, 6), "wood")
    box("column", (-2, 2), (3, 13), (-2, 2), "wood")
    box("cap", (-3, 3), (13, 15), (-3, 3), "gold")
    box("hub", (-1.5, 1.5), (9.5, 12.5), (-5, -2), "gold")
    zr = (-4.5, -2.5)
    cy = 11
    box("rim_top", (-2.5, 2.5), (cy + 3.5, cy + 5), zr, "wood")
    box("rim_bot", (-2.5, 2.5), (cy - 5, cy - 3.5), zr, "wood")
    mirror_x("rim_side", (-5, -3.5), (cy - 2.5, cy + 2.5), zr, "wood")
    for sx, sn in ((1, "r"), (-1, "l")):
        for sy, sm in ((1, "t"), (-1, "b")):
            lo, hi = sorted((sx * 2.5, sx * 4))
            ylo, yhi = sorted((cy + sy * 2.5, cy + sy * 4))
            box(f"rim_corner_{sm}{sn}", (lo, hi), (ylo, yhi), zr, "wood")
            lo, hi = sorted((sx * 1.5, sx * 2.5))
            ylo, yhi = sorted((cy + sy * 1.5, cy + sy * 2.5))
            box(f"spoke_d_{sm}{sn}", (lo, hi), (ylo, yhi), zr, "gold")
    box("spoke_h_r", (1.5, 3.5), (cy - 0.5, cy + 0.5), zr, "gold")
    box("spoke_h_l", (-3.5, -1.5), (cy - 0.5, cy + 0.5), zr, "gold")
    box("spoke_v_t", (-0.5, 0.5), (cy + 1.5, cy + 3.5), zr, "gold")
    box("spoke_v_b", (-0.5, 0.5), (cy - 3.5, cy - 1.5), zr, "gold")
    zk = (-5.5, -4.5)
    for n, x, y in (("t", 0, cy + 4.25), ("b", 0, cy - 4.25), ("l", -4.25, cy), ("r", 4.25, cy)):
        box(f"knob_{n}", (x - 0.5, x + 0.5), (y - 0.5, y + 0.5), zk, "gold")
    for sx, sn in ((1, "r"), (-1, "l")):
        for sy, sm in ((1, "t"), (-1, "b")):
            x, y = sx * 3.25, cy + sy * 3.25
            box(f"knob_{sm}{sn}", (x - 0.5, x + 0.5), (y - 0.5, y + 0.5), zk, "gold")


def cannon():
    box("carriage_base", (-5, 5), (0, 2), (-5, 5), "wood")
    box("cheek_l", (-4.5, -2.5), (2, 6), (-4, 4), "wood")
    box("cheek_r", (2.5, 4.5), (2, 6), (-4, 4), "wood")
    for zn, z in (("f", (-4, -1)), ("b", (1, 4))):
        box(f"wheel_l_{zn}", (-7, -5), (0, 4), z, "wood")
        box(f"wheel_r_{zn}", (5, 7), (0, 4), z, "wood")
        box(f"hubcap_l_{zn}", (-7.5, -7), (1, 3), (z[0] + 1, z[1] - 1), "steel")
        box(f"hubcap_r_{zn}", (7, 7.5), (1, 3), (z[0] + 1, z[1] - 1), "steel")
    box("breech", (-2.5, 2.5), (3, 8), (2, 6), "steel")
    box("reinforce", (-3, 3), (2.5, 8.5), (-1, 2), "steel")
    box("chase", (-2.5, 2.5), (3, 8), (-5, -1), "steel")
    box("swell", (-3, 3), (2.5, 8.5), (-7, -5), "steel")
    box("lip_top", (-3, 3), (7, 8.5), (-8, -7), "gold")
    box("lip_bot", (-3, 3), (2.5, 4), (-8, -7), "gold")
    box("lip_l", (-3, -1.5), (4, 7), (-8, -7), "gold")
    box("lip_r", (1.5, 3), (4, 7), (-8, -7), "gold")
    box("cascabel", (-1, 1), (4.5, 6.5), (6, 8), "gold")
    box("fuse", (-0.5, 0.5), (8, 9.5), (3, 4), "cloth")


def telegraph():
    box("base", (-4, 4), (0, 1.5), (-4, 4), "steel")
    box("pillar", (-1.5, 1.5), (1.5, 5.5), (-1.5, 1.5), "gold")
    box("housing", (-4, 4), (5.5, 14), (-2, 2), "steel")
    box("bezel_top", (-4, 4), (13, 14), (-3, -2), "gold")
    box("bezel_bot", (-4, 4), (5.5, 7), (-3, -2), "gold")
    box("bezel_l", (-4, -3), (7, 13), (-3, -2), "gold")
    box("bezel_r", (3, 4), (7, 13), (-3, -2), "gold")
    box("face", (-3, 3), (7, 13), (-3, -2), "stone")
    box("hub", (-1, 1), (9, 11), (-3.5, -3), "gold")
    box("pointer_up", (-0.5, 0.5), (11, 13), (-3.5, -3), "cloth")
    box("pointer_tail", (-0.5, 0.5), (8, 9), (-3.5, -3), "cloth")
    for n, x, y in (("a", -2.2, 12), ("b", -1.2, 12.5), ("c", 1.2, 12.5), ("d", 2.2, 12), ("e", -2.5, 10), ("f", 2.5, 10)):
        box(f"tick_{n}", (x - 0.25, x + 0.25), (y - 0.25, y + 0.25), (-3.5, -3), "emissive_rune")
    box("handle_stem", (4, 5.5), (9.5, 10.5), (-0.5, 0.5), "steel")
    box("handle_knob", (5.5, 7), (9, 11), (-1, 1), "gold")


def crew_seat():
    for n, x, z in (("fl", (-5, -3.5), (-5, -3.5)), ("fr", (3.5, 5), (-5, -3.5)), ("bl", (-5, -3.5), (3.5, 5)), ("br", (3.5, 5), (3.5, 5))):
        box(f"leg_{n}", x, (0, 5), z, "wood")
    box("seat", (-5, 5), (5, 7), (-5, 5), "wood")
    box("cushion", (-4, 4), (7, 8), (-4, 3), "cloth")
    box("backrest", (-5, 5), (7, 16), (3, 5), "wood")
    box("strap", (-4, 4), (11, 12.5), (2.5, 3), "cloth")
    for n, x in (("l", (-5, -4)), ("r", (4, 5))):
        box(f"arm_post_{n}", x, (7, 10), (-3, -1.5), "wood")
        box(f"arm_rail_{n}", x, (10, 11), (-3, 3), "wood")
    box("brace_f", (-3.5, 3.5), (2, 3), (-4.5, -4), "steel")


def landing_slab():
    box("base_plate", (-8, 8), (0, 2), (-8, 8), "steel")
    for i in range(4):
        box(f"plank_{i}", (-7, 7), (2, 6), (-8 + 4 * i, -4 + 4 * i), "wood")
    box("band_l", (-8, -7), (2, 6), (-8, 8), "steel")
    box("band_r", (7, 8), (2, 6), (-8, 8), "steel")
    box("hazard_f", (-7, 7), (6, 6.5), (-8, -6), "cloth")
    box("hazard_b", (-7, 7), (6, 6.5), (6, 8), "cloth")
    for n, x, z in (("a", -6.5, -4), ("b", 5.5, -4), ("c", -6.5, 3), ("d", 5.5, 3)):
        box(f"rivet_{n}", (x, x + 1), (6, 6.5), (z, z + 1), "gold")


def landing_clamp():
    box("base", (-8, 8), (0, 4), (-8, 8), "steel")
    box("stripe_f", (-8, 8), (4, 4.5), (-8, -6), "cloth")
    box("stripe_b", (-8, 8), (4, 4.5), (6, 8), "cloth")
    box("housing", (-3, 3), (4.5, 8), (-3, 3), "steel")
    box("piston_l", (-5.5, -3), (5, 7), (-1, 1), "gold")
    box("piston_r", (3, 5.5), (5, 7), (-1, 1), "gold")
    box("claw_l", (-7, -5.5), (4.5, 13), (-2, 2), "steel")
    box("claw_r", (5.5, 7), (4.5, 13), (-2, 2), "steel")
    box("hook_l", (-7, -3.5), (13, 15), (-2, 2), "steel")
    box("hook_r", (3.5, 7), (13, 15), (-2, 2), "steel")
    box("brace_l", (-5.5, -3), (7, 8), (-1, 1), "gold")
    box("brace_r", (3, 5.5), (7, 8), (-1, 1), "gold")
    box("lamp", (-1, 1), (8, 9.5), (-1, 1), "emissive_rune")


RIGS = {"helm": helm, "airship_cannon": cannon, "ship_telegraph": telegraph, "crew_seat": crew_seat,
        "landing_slab": landing_slab, "landing_clamp": landing_clamp}


def main(out: Path):
    out.mkdir(parents=True, exist_ok=True)
    for name, fn in RIGS.items():
        R.clear()
        fn()
        tree = st.new_tree(name, [{"id": i, "kind": "primitive", "origin": o, "size": s, "pivot": [o[k] + s[k] / 2 for k in range(3)], "material": m} for i, o, s, m in R])
        st.save(str(out / f"{name}.scene_tree.json"), tree)
        geo = st.to_geo(tree, identifier=name)
        (out / f"{name}.geo.json").write_text(json.dumps(geo, indent=2), encoding="utf-8")
        parts = [Part(id=i, origin=o, size=s, pivot=[o[k] + s[k] / 2 for k in range(3)], uv_box=[0, 0, 0, 0], material=m) for i, o, s, m in R]
        rig = CanonicalRig(name=name, kind="prop", parts=parts, meta={"source": "build_rigs.py"})
        (out / f"{name}.rig.json").write_text(rig.to_json(), encoding="utf-8")
        print(name, len(R), "parts")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
