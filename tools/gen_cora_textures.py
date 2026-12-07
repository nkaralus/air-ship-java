"""Paints Cora's textures from the concept sheets' palette (java-forge-mcp docs/assets/cora/cora_bot.jpg and cora_human_form_holograph.jpg).

Deterministic (seeded): re-running leaves unchanged files byte-identical. Run from the repo root:  python tools/gen_cora_textures.py
Outputs under src/main/resources/assets/airship/textures/:
  entity/cora/cora_bot.png                 drone shell, 4x texel density (model declares 64x32, PNG is 256x128)
  entity/cora/cora_bot_visor_<mood>.png    emissive dot-matrix visor per CoraStateMachine.Mood (same UV layout, transparent elsewhere)
  entity/cora/cora_hologram.png            64x64 slim humanoid skin, translucent cyan with amber piping
  entity/cora/holo_panel.png               floating data panel
  block/forge_holo_emitter_{side,top,top_active,bottom}.png, item/cora_drone.png
The UV boxes below must match client/CoraBotModel.java.
"""
import os
import random
from PIL import Image

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "main", "resources", "assets", "airship", "textures")
S = 4  # texels per model unit on the drone

WHITE = (230, 230, 226)
WHITE_SHADE = (196, 198, 198)
STEEL = (143, 150, 156)
STEEL_DARK = (90, 96, 102)
GOLD = (184, 145, 58)
GOLD_DARK = (128, 96, 40)
VISOR = (14, 20, 24)
VISOR_EDGE = (34, 46, 54)
CYAN = (63, 224, 208)
AMBER = (255, 176, 32)
RED = (255, 80, 48)

# box name -> (u, v, w, h, d) in model units, matching CoraBotModel
BOXES = {
    "core": (0, 0, 8, 8, 8),
    "band": (32, 0, 8, 1, 8),
    "cap_top": (0, 16, 6, 1, 6),
    "cap_bottom": (24, 16, 6, 1, 6),
    "cap_front": (0, 24, 6, 5, 1),
    "cap_back": (16, 24, 6, 6, 1),
    "hub_left": (48, 16, 1, 4, 4),
    "hub_right": (48, 24, 1, 4, 4),
}


def faces(u, v, w, h, d):
    """Face rectangles (x, y, width, height) in model units, Minecraft's box UV layout."""
    return {
        "top": (u + d, v, w, d),
        "bottom": (u + d + w, v, w, d),
        "side_a": (u, v + d, d, h),
        "front": (u + d, v + d, w, h),
        "side_b": (u + d + w, v + d, d, h),
        "back": (u + 2 * d + w, v + d, w, h),
    }


def save(img, *path):
    out = os.path.join(ROOT, *path)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    tmp = out + ".tmp"
    img.save(tmp, format="PNG", optimize=False)
    with open(tmp, "rb") as f:
        new = f.read()
    if os.path.exists(out):
        with open(out, "rb") as f:
            if f.read() == new:
                os.remove(tmp)
                return
    os.replace(tmp, out)
    print("wrote", os.path.relpath(out, ROOT))


def shade(c, k):
    return tuple(max(0, min(255, int(x * k))) for x in c[:3])


def fill(img, rect, color_fn):
    x0, y0, w, h = rect
    for y in range(y0 * S, (y0 + h) * S):
        for x in range(x0 * S, (x0 + w) * S):
            c = color_fn(x - x0 * S, y - y0 * S, w * S, h * S)
            img.putpixel((x, y), c + (255,) if len(c) == 3 else c)


def brushed(base, rng):
    """Horizontal brushed-metal streaks."""
    rows = {}

    def fn(x, y, w, h):
        if y not in rows:
            rows[y] = rng.uniform(0.9, 1.06)
        return shade(base, rows[y] * rng.uniform(0.98, 1.02))
    return fn


def panel(base, edge, rng):
    """A white shell panel with a darker seam around it."""
    def fn(x, y, w, h):
        if x < 1 or y < 1 or x >= w - 1 or y >= h - 1:
            return edge
        return shade(base, rng.uniform(0.97, 1.02) * (1.0 - 0.06 * y / max(1, h)))
    return fn


def drone_shell():
    rng = random.Random(7)
    img = Image.new("RGBA", (64 * S, 32 * S), (0, 0, 0, 0))
    steel = brushed(STEEL, rng)
    for name in ("core",):
        f = faces(*BOXES[name])
        for key in ("top", "bottom", "side_a", "side_b", "back"):
            fill(img, f[key], panel(WHITE, STEEL_DARK, rng) if key in ("side_a", "side_b", "back") else steel)

        def visor_frame(x, y, w, h):
            if x < 2 or x >= w - 2 or y < 2 or y >= h - 3:
                return GOLD if (y < 2 or y >= h - 3) else STEEL
            return VISOR if (x + y) % 9 else VISOR_EDGE
        fill(img, f["front"], visor_frame)
    f = faces(*BOXES["band"])
    for key, rect in f.items():
        fill(img, rect, lambda x, y, w, h: GOLD if (x // 2 + y) % 7 else GOLD_DARK)
    for name in ("cap_top", "cap_bottom"):
        for key, rect in faces(*BOXES[name]).items():
            fill(img, rect, panel(WHITE, STEEL_DARK, rng) if key in ("top", "bottom") else steel)
    f = faces(*BOXES["cap_front"])
    for key, rect in f.items():
        if key == "front":
            fill(img, rect, lambda x, y, w, h: VISOR_EDGE if (y == 0 or y == h - 1 or x == 0 or x == w - 1) else VISOR)
        else:
            fill(img, rect, lambda x, y, w, h: GOLD)
    for key, rect in faces(*BOXES["cap_back"]).items():
        fill(img, rect, panel(WHITE, STEEL_DARK, rng) if key == "back" else steel)
    for name in ("hub_left", "hub_right"):
        for key, rect in faces(*BOXES[name]).items():
            def hub(x, y, w, h):
                cx, cy = (w - 1) / 2.0, (h - 1) / 2.0
                r = max(abs(x - cx), abs(y - cy))
                if r > w / 2.0 - 2:
                    return GOLD
                if r > w / 2.0 - 4:
                    return GOLD_DARK
                return shade(STEEL, 0.85 + 0.1 * ((x + y) % 3))
            fill(img, rect, hub if key in ("side_a", "side_b") else lambda x, y, w, h: GOLD_DARK)
    return img


# 12 x 10 dot-matrix faces (each dot is 2 x 2 texels on the 24 x 20 visor), one per CoraStateMachine.Mood
FACES = {
    "idle_smile": ["            ", "  XX    XX  ", " X  X  X  X ", " X  X  X  X ", "            ",
                   "            ", "    X  X    ", "     XX     ", "            ", "            "],
    "curious": ["            ", "  XX    XXX ", " X  X  X   X", " X  X  X   X", "  XX    XXX ",
                "            ", "            ", "     XX     ", "            ", "            "],
    "focused_scan": ["            ", "            ", " XXXX  XXXX ", "            ", "            ",
                     "XXXXXXXXXXXX", "            ", "    XXXX    ", "            ", "            "],
    "building_hyped": ["            ", "  X      X  ", " XXX    XXX ", "  X      X  ", "            ",
                       "   X    X   ", "   XXXXXX   ", "    XXXX    ", "            ", "            "],
    "proud": ["            ", "  XX    XX  ", " X  X  X  X ", "            ", "            ",
              "  X      X  ", "   XXXXXX   ", "            ", "            ", "            "],
    "alert_warning": ["            ", "   X    X   ", "   X    X   ", "   X    X   ", "            ",
                      "   X    X   ", "            ", "   XXXXXX   ", "            ", "            "],
}


def visor(mood):
    img = Image.new("RGBA", (64 * S, 32 * S), (0, 0, 0, 0))
    color = RED if mood == "alert_warning" else AMBER
    x0, y0, w, h = faces(*BOXES["cap_front"])["front"]
    ox, oy = x0 * S, y0 * S
    for r, row in enumerate(FACES[mood]):
        for c, ch in enumerate(row):
            if ch == "X":
                px, py = ox + 2 * c, oy + 2 * r
                img.putpixel((px, py), color + (255,))
                img.putpixel((px + 1, py), shade(color, 0.8) + (230,))
                img.putpixel((px, py + 1), shade(color, 0.8) + (230,))
                img.putpixel((px + 1, py + 1), shade(color, 0.55) + (200,))
    # cyan accent lights in the visor's lower corners (core front) and a faint hover wash under the drone
    cx, cy, cw, ch_ = faces(*BOXES["core"])["front"]
    for (px, py) in ((cx * S + 1, (cy + ch_) * S - 3), ((cx + cw) * S - 3, (cy + ch_) * S - 3)):
        for dx in range(2):
            img.putpixel((px + dx, py), CYAN + (255,))
    bx, by, bw, bh = faces(*BOXES["cap_bottom"])["bottom"]
    for y in range(by * S, (by + bh) * S):
        for x in range(bx * S, (bx + bw) * S):
            dx, dy = x - (bx + bw / 2.0) * S, y - (by + bh / 2.0) * S
            d = (dx * dx + dy * dy) ** 0.5
            if 4 <= d <= 9:
                img.putpixel((x, y), CYAN + (90,))
    return img


# ---------------------------------------------------------------------------------------------- hologram skin (64 x 64 slim)

HOLO = (95, 232, 240)
HOLO_DEEP = (40, 150, 170)
HOLO_SKIN = (170, 245, 245)
HOLO_HAIR = (205, 250, 245)
RIM = (255, 176, 64)


def box_faces_px(u, v, w, h, d):
    return faces(u, v, w, h, d)


def paint(img, rect, fn, alpha=170):
    x0, y0, w, h = rect
    for y in range(y0, y0 + h):
        for x in range(x0, x0 + w):
            c = fn(x - x0, y - y0, w, h)
            if c is None:
                continue
            a = alpha - (25 if y % 2 else 0)  # projector scanlines
            img.putpixel((x, y), c + (a,))


def hologram():
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    hf = box_faces_px(0, 0, 8, 8, 8)
    paint(img, hf["top"], lambda x, y, w, h: HOLO_HAIR)
    paint(img, hf["bottom"], lambda x, y, w, h: HOLO_SKIN)
    paint(img, hf["back"], lambda x, y, w, h: HOLO_HAIR if y < 7 else HOLO_SKIN)
    for side in ("side_a", "side_b"):
        paint(img, hf[side], lambda x, y, w, h: HOLO_HAIR if (y < 3 or x > 4 or y > 5) else HOLO_SKIN)

    def face(x, y, w, h):
        if y < 2 or (y < 3 and x in (0, 7)) or (x in (0, 7) and y < 7):
            return HOLO_HAIR                                   # fringe and side locks
        if y == 3 and x in (2, 5):
            return (20, 90, 110)                               # eyes
        if y == 5 and 2 <= x <= 5:
            return RIM if x in (3, 4) else HOLO_DEEP           # smile
        return HOLO_SKIN
    paint(img, hf["front"], face)
    # hat layer: hair volume, wavy ends past the jaw
    hat = box_faces_px(32, 0, 8, 8, 8)
    paint(img, hat["top"], lambda x, y, w, h: HOLO_HAIR if (x + y) % 3 else RIM, 150)
    for side in ("side_a", "side_b"):
        paint(img, hat[side], lambda x, y, w, h: (HOLO_HAIR if x > 2 or y < 2 else None), 140)
    paint(img, hat["back"], lambda x, y, w, h: HOLO_HAIR if y < 8 else None, 140)

    # body: cropped jacket over a vest, amber piping on the zip and collar, belt
    bf = box_faces_px(16, 16, 8, 12, 4)

    def torso(x, y, w, h):
        if y == 9:
            return RIM if x in (3, 4) else HOLO_DEEP           # belt and buckle
        if x in (3, 4) and y < 9:
            return RIM if x == 3 else HOLO_DEEP                # zip piping
        if y < 2 and x in (1, 2, 5, 6):
            return RIM                                         # collar
        return HOLO if x < 3 or x > 4 else (HOLO_DEEP if y % 3 else HOLO)
    paint(img, bf["front"], torso)
    paint(img, bf["back"], lambda x, y, w, h: HOLO_DEEP if y == 9 else HOLO)
    for k in ("side_a", "side_b", "top", "bottom"):
        paint(img, bf[k], lambda x, y, w, h: HOLO_DEEP if y == 9 else HOLO)
    jf = box_faces_px(16, 32, 8, 12, 4)
    paint(img, jf["front"], lambda x, y, w, h: RIM if (y < 8 and x in (2, 5)) else None, 160)

    def arm(cuff_row):
        def fn(x, y, w, h):
            if y >= cuff_row + 1:
                return HOLO_SKIN                                # hands
            if y == cuff_row:
                return RIM                                      # amber cuff
            return HOLO
        return fn
    for (u, v) in ((40, 16), (32, 48)):
        for k, rect in box_faces_px(u, v, 3, 12, 4).items():
            paint(img, rect, arm(9) if k not in ("top", "bottom") else (lambda x, y, w, h: HOLO))

    def leg(outer_left):
        def fn(x, y, w, h):
            if y >= 11:
                return HOLO_DEEP                                # boots
            if (x == 0 and outer_left) or (x == w - 1 and not outer_left):
                return RIM                                      # piping down the outer seam
            if 3 <= y <= 6 and ((x <= 1) if outer_left else (x >= w - 2)):
                return HOLO_DEEP                                # thigh pocket
            return HOLO
        return fn
    for (u, v, left) in ((0, 16, False), (16, 48, True)):
        for k, rect in box_faces_px(u, v, 4, 12, 4).items():
            plain = (lambda x, y, w, h: HOLO_DEEP if y >= 11 else HOLO)
            paint(img, rect, leg(left) if k == "front" else (plain if k != "top" and k != "bottom" else (lambda x, y, w, h: HOLO_DEEP)))
    return img


def holo_panel():
    img = Image.new("RGBA", (32, 24), (0, 0, 0, 0))
    rng = random.Random(11)
    for y in range(24):
        for x in range(32):
            edge = x in (0, 31) or y in (0, 23)
            if edge:
                img.putpixel((x, y), HOLO + (200,))
            elif y in (3, 4) and 2 <= x <= 20:
                img.putpixel((x, y), RIM + (190,))
            elif 7 <= y <= 20 and x % 4 == 2 and y >= 20 - int(10 * abs(((x * 7919) % 13) / 13.0)):
                img.putpixel((x, y), HOLO + (170,))
            elif y in (8, 12, 16) and 22 <= x <= 29:
                img.putpixel((x, y), HOLO_SKIN + (150,))
            else:
                img.putpixel((x, y), HOLO_DEEP + (rng.choice((40, 55, 70)),))
    return img


# ---------------------------------------------------------------------------------------------- emitter block and item

def emitter(kind):
    rng = random.Random({"side": 1, "top": 2, "top_active": 3, "bottom": 4}[kind])
    img = Image.new("RGBA", (16, 16))
    for y in range(16):
        for x in range(16):
            c = shade(STEEL, rng.uniform(0.9, 1.05))
            if kind == "side":
                if y < 13:
                    c = (0, 0, 0)
                elif y == 13:
                    c = GOLD
                elif x in (4, 11) and y == 14:
                    c = CYAN
                else:
                    c = shade(STEEL_DARK, rng.uniform(0.9, 1.1))
                img.putpixel((x, y), c + ((0,) if y < 13 else (255,)))
                continue
            d = ((x - 7.5) ** 2 + (y - 7.5) ** 2) ** 0.5
            if kind in ("top", "top_active"):
                if 4.5 <= d <= 5.8:
                    c = (255, 236, 190) if kind == "top_active" else shade(GOLD, 0.9)
                elif 5.8 < d <= 6.6:
                    c = GOLD_DARK
                elif d < 4.5:
                    c = (120, 240, 240) if kind == "top_active" else shade(STEEL_DARK, rng.uniform(0.9, 1.1))
            img.putpixel((x, y), c + (255,))
    return img


def item_icon():
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for y in range(16):
        for x in range(16):
            d = ((x - 7.5) ** 2 + (y - 7.5) ** 2) ** 0.5
            if d > 7.0:
                continue
            c = WHITE if d > 5.2 else STEEL
            if 3 <= y <= 9 and 3 <= x <= 12:
                c = VISOR
            if y in (2, 10) and 3 <= x <= 12:
                c = GOLD
            if d > 6.3:
                c = STEEL_DARK
            img.putpixel((x, y), c + (255,))
    for (x, y) in ((5, 5), (6, 4), (7, 5), (9, 5), (10, 4), (11, 5), (7, 8), (8, 8)):
        img.putpixel((x, y), AMBER + (255,))
    img.putpixel((4, 9), CYAN + (255,))
    img.putpixel((11, 9), CYAN + (255,))
    return img


if __name__ == "__main__":
    save(drone_shell(), "entity", "cora", "cora_bot.png")
    for mood in FACES:
        save(visor(mood), "entity", "cora", "cora_bot_visor_" + mood + ".png")
    save(hologram(), "entity", "cora", "cora_hologram.png")
    save(holo_panel(), "entity", "cora", "holo_panel.png")
    for kind in ("side", "top", "top_active", "bottom"):
        save(emitter(kind), "block", "forge_holo_emitter_" + kind + ".png")
    save(item_icon(), "item", "cora_drone.png")
