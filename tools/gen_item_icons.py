"""Deterministic 32x32 binary-alpha item icons for the airship mod (ship_telegraph, navigator_map, holo_helm, corner_marker).
Run: python tools/gen_item_icons.py  -> src/main/resources/assets/airship/textures/item/*.png. Never hand-edit the outputs."""
from pathlib import Path
from PIL import Image, ImageDraw

OUT = Path(__file__).resolve().parent.parent / "src/main/resources/assets/airship/textures/item"
OUTLINE = (24, 28, 38, 255)
BRASS, BRASS_D, BRASS_L = (214, 168, 70, 255), (150, 108, 40, 255), (250, 222, 130, 255)
CYAN, CYAN_D, CYAN_L = (92, 225, 230, 255), (30, 130, 150, 255), (200, 250, 252, 255)
PAPER, PAPER_D = (230, 214, 170, 255), (190, 170, 120, 255)
RED = (214, 64, 56, 255)


def canvas():
    im = Image.new("RGBA", (32, 32), (0, 0, 0, 0))
    return im, ImageDraw.Draw(im)


def outline(im):
    """1px dark outline around every opaque pixel (4-neighbour), keeps alpha binary."""
    px, out = im.load(), im.copy()
    po = out.load()
    for y in range(32):
        for x in range(32):
            if px[x, y][3] == 0:
                for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    nx, ny = x + dx, y + dy
                    if 0 <= nx < 32 and 0 <= ny < 32 and px[nx, ny][3] == 255 and px[nx, ny] != OUTLINE:
                        po[x, y] = OUTLINE
                        break
    return out


def telegraph():
    im, d = canvas()
    d.ellipse((6, 6, 25, 25), fill=BRASS, outline=BRASS_D)
    d.ellipse((9, 9, 22, 22), fill=(40, 48, 64, 255))
    d.line((15, 10, 15, 16), fill=BRASS_L)          # lever pointing up
    d.line((15, 16, 20, 19), fill=RED)
    d.rectangle((14, 4, 17, 6), fill=BRASS_D)
    d.rectangle((14, 25, 17, 27), fill=BRASS_D)
    return outline(im)


def navigator_map():
    im, d = canvas()
    d.rectangle((5, 5, 26, 26), fill=PAPER, outline=PAPER_D)
    d.rectangle((8, 8, 23, 23), fill=(13, 27, 42, 255))
    for r in (3, 6):
        d.ellipse((16 - r, 16 - r, 15 + r, 15 + r), outline=CYAN_D)
    d.line((16, 8, 16, 23), fill=CYAN_D)
    d.line((8, 16, 23, 16), fill=CYAN_D)
    d.rectangle((19, 11, 21, 13), fill=(255, 209, 102, 255))   # waypoint
    d.rectangle((15, 15, 16, 16), fill=CYAN_L)                 # ship
    return outline(im)


def holo_helm():
    im, d = canvas()
    d.rectangle((9, 24, 22, 27), fill=(70, 78, 92, 255), outline=(40, 46, 58, 255))
    d.ellipse((8, 5, 23, 20), outline=CYAN, fill=(30, 130, 150, 255))
    for a in ((15, 3, 16, 7), (15, 18, 16, 22), (6, 11, 10, 12), (21, 11, 25, 12)):
        d.rectangle(a, fill=CYAN)                              # wheel spokes
    d.ellipse((13, 10, 18, 15), fill=CYAN_L)
    d.line((15, 20, 16, 24), fill=CYAN_D)
    return outline(im)


def corner_marker():
    im, d = canvas()
    d.rectangle((14, 8, 17, 28), fill=(150, 108, 40, 255), outline=BRASS_D)
    d.polygon([(16, 3), (24, 8), (16, 13)], fill=RED)
    d.rectangle((14, 26, 17, 28), fill=BRASS_L)
    d.line((15, 9, 15, 25), fill=BRASS)
    return outline(im)


def wrench():
    im, d = canvas()
    d.line((8, 24, 21, 11), fill=(120, 126, 140, 255), width=4)     # shaft
    d.line((9, 23, 20, 12), fill=(176, 182, 196, 255), width=1)
    d.ellipse((17, 3, 28, 14), fill=(176, 182, 196, 255))            # jaw
    d.ellipse((20, 6, 25, 11), fill=(0, 0, 0, 0))
    d.polygon([(22, 3), (28, 3), (28, 9), (24, 9)], fill=(0, 0, 0, 0))
    d.rectangle((5, 23, 9, 27), fill=BRASS)                          # grip
    return outline(im)


def kit(hull, pips):
    def make():
        im, d = canvas()
        d.rectangle((4, 12, 27, 27), fill=(120, 84, 48, 255), outline=(78, 52, 28, 255))   # crate
        d.line((4, 19, 27, 19), fill=(78, 52, 28, 255))
        d.line((15, 12, 15, 27), fill=(78, 52, 28, 255))
        d.polygon([(16, 3), (22, 10), (10, 10)] if False else [(16, 2), (24, 11), (8, 11)], fill=hull)   # ship prow
        d.rectangle((14, 11, 17, 14), fill=hull)
        for i in range(pips):
            d.rectangle((7 + i * 5, 22, 9 + i * 5, 24), fill=BRASS_L)
        return outline(im)
    return make


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    for name, fn in (("ship_telegraph", telegraph), ("navigator_map", navigator_map), ("holo_helm", holo_helm), ("corner_marker", corner_marker), ("assembler_wrench", wrench),
                     ("fighter_kit", kit((92, 160, 232, 255), 1)), ("corvette_kit", kit((70, 190, 120, 255), 2)), ("frigate_kit", kit((230, 170, 60, 255), 3))):
        fn().save(OUT / f"{name}.png")
        print("wrote", name)
