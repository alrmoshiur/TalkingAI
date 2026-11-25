"""Builds the extra expression poses from the two 5-panel sheets.

Run: python3 tools/make_poses.py <sheetA.png> <sheetB.png> <res drawable dir> <kotlin out file> [preview dir]
For each pose it writes the picture (1.5x), a blink overlay, a clean-mouth patch
and (for open-mouth poses) the original mouth cut-out, plus PoseData.kt with
all the coordinates the app needs.
"""
import sys
import numpy as np, cv2
from PIL import Image, ImageDraw, ImageFilter

# Usage: make_poses.py <res dir> <kotlin out> <preview dir|-> name=path ...
#   names: m1..m5 (Marin's five 6-panel sheets), shinoA, shinoB, shinoC, shinoD
out, ktfile, prev = sys.argv[1], sys.argv[2], sys.argv[3]
prev = None if prev == "-" else prev
paths = dict(a.split("=", 1) for a in sys.argv[4:])
K = 1.5  # upscale factor (Marin's sheets: chosen so every face has the same size)
E_STD = 340.0  # Marin's eye distance after scaling, in pixels
SHINO_K = 2.3  # Shinobu's scale
# Optional AI upscaling (Real-ESRGAN anime): set SR=1 and ESRGAN_WEIGHTS=<.pth>; results are cached in SR_CACHE.
import os
USE_SR = os.environ.get("SR") == "1"
SR_CACHE = os.environ.get("SR_CACHE", "/tmp/sr_cache")

def odd(v):
    v = max(1, int(round(v)))
    return v if v % 2 else v + 1

def upscale4(img, key):
    """4x anime super-resolution (cached)."""
    os.makedirs(SR_CACHE, exist_ok=True)
    f = os.path.join(SR_CACHE, key + ".png")
    if os.path.exists(f):
        return Image.open(f).convert("RGB")
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import esrgan
    big = Image.fromarray(esrgan.upscale(np.array(img.convert("RGB"))))
    big.save(f)
    return big
LASH = (58, 30, 30)

# Panel boxes (x0, y0, x1, y1) inside each sheet.
def strip(y0, y1, xs):
    return [(a, y0, b, y1) for a, b in xs]
MARIN_X = [(546 * k + 1, 546 * k + 545) for k in range(5)]
SHINO_X = [(2, 540), (551, 1087), (1097, 1633), (1644, 2179), (2190, 2728)]
def boxes(y0, y1, xs):
    return [(a + 3, y0, b - 3, y1) for a, b in xs]
SHEETS = {
    "m1": boxes(287, 1221, [(0, 452), (457, 907), (912, 1362), (1368, 1818), (1823, 2273), (2278, 2730)]),
    "m2": boxes(350, 1186, [(0, 453), (457, 908), (912, 1363), (1367, 1818), (1822, 2273), (2277, 2730)]),
    "m3": boxes(386, 1151, [(455 * k, 455 * k + 455) for k in range(6)]),
    "m4": boxes(376, 1164, [(12, 448), (466, 901), (920, 1356), (1374, 1810), (1828, 2265), (2283, 2719)]),
    "m5": boxes(388, 1157, [(51, 471), (493, 912), (934, 1353), (1376, 1796), (1817, 2237), (2259, 2679)]),
    "shinoA": strip(212, 1322, SHINO_X), "shinoB": strip(254, 1322, SHINO_X),
    "shinoC": strip(0, 1536, SHINO_X), "shinoD": strip(0, 1388, SHINO_X),
}

# Eye distance of a front-facing face on each sheet (1x) → the sheet's scale.
SHEET_EYES = {"m1": 125, "m2": 135, "m3": 127, "m4": 133, "m5": 124}
# Shinobu keeps 1.5x; her "unit" (eye distance after scaling) per sheet.
SHINO_UNIT = {"shinoA": 185, "shinoB": 185, "shinoC": 165, "shinoD": 165}  # × SHINO_K
# Arrows (white) and motion lines (dark) drawn on the sheets, removed before use.
FIX = {
    "m1_2": [(355, 360, 444, 400, "white")],
    "m1_3": [(0, 355, 60, 400, "white")],
    "m1_4": [(0, 320, 80, 415, "white"), (325, 495, 444, 560, "white")],
    "m1_6": [(368, 325, 440, 425, "dark")],
    "m2_2": [(360, 400, 445, 450, "dark")],
    "m2_6": [(0, 35, 85, 130, "dark")],
    "m5_2": [(0, 280, 50, 372, "dark")],
    "m5_3": [(0, 262, 50, 388, "dark")],
    "m5_5": [(0, 250, 62, 380, "dark"), (345, 250, 412, 372, "dark")],
}

def M(sheet, k, eyes, mouth, face, talk=True, f=(0.16, 1.0), scale=1.0):
    return dict(sheet=sheet, k=k, eyes=eyes, mouth=mouth, anchor=face, talk=talk, open=f, scale=scale)

SMALL = (0.45, 2.1)   # a small "o" mouth: opens wider than drawn when she speaks up
GRIN = (0.78, 1.0)    # talking through a grin

# Coordinates measured on the 1x panels.
#   mouth: (cx, cy, rx, ry, rot, mode, top)   eyes: [(cx, cy, rx, ry)]
CHARACTERS = {
    "marin": {
        "m1_1": M("m1", 0, [(125, 272, 22, 26)], None, (160, 280), talk=False),
        "m1_2": M("m1", 1, [(110, 277, 30, 27), (227, 285, 34, 28)], (140, 379, 9, 5, 0, "squash", 374), (168, 281), f=SMALL),
        "m1_3": M("m1", 2, [(135, 287, 32, 28), (262, 292, 34, 28)], (182, 389, 9, 5, 0, "squash", 384), (198, 289), f=SMALL),
        "m1_4": M("m1", 3, [(150, 292, 33, 28), (275, 295, 34, 28)], (202, 390, 30, 6, 0, "draw", 0), (212, 293)),
        "m1_5": M("m1", 4, [(162, 285, 34, 28), (287, 282, 34, 28)], (225, 380, 42, 21, 0, "squash", 360), (224, 283)),
        "m1_6": M("m1", 5, [(135, 345, 30, 22), (265, 307, 30, 22)], (212, 410, 42, 16, -8, "squash", 394), (200, 326)),
        "m2_1": M("m2", 0, [(272, 282, 24, 28)], (322, 387, 12, 5, 0, "draw", 0), (300, 284), talk=False),
        "m2_2": M("m2", 1, [(235, 280, 30, 28), (352, 282, 22, 26)], (297, 386, 15, 5, 0, "draw", 0), (293, 281)),
        "m2_3": M("m2", 2, [(152, 282, 34, 28), (290, 285, 34, 28)], (220, 386, 11, 6, 0, "squash", 380), (221, 283), f=SMALL),
        "m2_4": M("m2", 3, [(140, 302, 34, 28), (280, 267, 34, 28)], (229, 382, 33, 20, -18, "squash", 362), (210, 284)),
        "m2_5": M("m2", 4, [(147, 272, 34, 26), (280, 267, 34, 26)], (224, 372, 41, 20, -4, "squash", 352), (213, 270)),
        "m2_6": M("m2", 5, [(140, 342, 32, 26)], (247, 412, 44, 16, -5, "squash", 398), (190, 330), f=GRIN),
        "m3_1": M("m3", 0, [(160, 275, 34, 28), (282, 271, 34, 28)], (220, 369, 12, 5, 0, "squash", 364), (221, 273), f=SMALL),
        "m3_2": M("m3", 1, [(145, 325, 34, 28), (270, 305, 34, 28)], (215, 410, 9, 5, 0, "squash", 405), (207, 315), f=SMALL),
        "m3_3": M("m3", 2, [(156, 252, 34, 28), (284, 255, 34, 28)], (221, 352, 34, 25, 0, "squash", 329), (220, 253)),
        "m3_4": M("m3", 3, [(170, 250, 34, 27), (305, 265, 34, 27)], (235, 345, 47, 27, 4, "squash", 318), (237, 257)),
        "m3_5": M("m3", 4, [(187, 267, 34, 27), (315, 272, 34, 27)], (245, 357, 40, 16, 3, "squash", 342), (251, 269), f=GRIN),
        "m3_6": M("m3", 5, [(175, 280, 34, 27), (310, 262, 34, 27)], (271, 375, 42, 16, 0, "squash", 360), (242, 271), f=GRIN),
        "m4_1": M("m4", 0, [(142, 315, 34, 28), (275, 317, 34, 28)], (207, 405, 10, 4, 0, "draw", 0), (208, 316)),
        "m4_2": M("m4", 1, [(142, 282, 34, 28), (275, 287, 34, 28)], (195, 382, 11, 4, 0, "draw", 0), (208, 284)),
        "m4_3": M("m4", 2, [], (210, 427, 11, 4, 0, "draw", 0), (198, 338)),
        "m4_4": M("m4", 3, [(146, 297, 34, 28), (278, 296, 34, 28)], (212, 396, 11, 9, 0, "squash", 388), (212, 296), f=SMALL),
        "m4_5": M("m4", 4, [(146, 298, 34, 28), (279, 298, 34, 28)], (215, 398, 37, 21, 0, "squash", 377), (212, 298)),
        "m4_6": M("m4", 5, [(130, 332, 32, 22), (272, 302, 32, 22)], (217, 406, 35, 6, -8, "draw", 0), (201, 317), talk=False),
        "m5_1": M("m5", 0, [(122, 262, 32, 27), (235, 262, 32, 27)], (175, 350, 10, 5, 0, "squash", 345), (178, 262), f=SMALL),
        "m5_2": M("m5", 1, [(117, 292, 32, 27), (230, 285, 32, 27)], (182, 380, 11, 6, 0, "squash", 374), (173, 288), f=SMALL),
        "m5_3": M("m5", 2, [(122, 335, 30, 18), (255, 327, 30, 18)], (200, 414, 27, 5, 0, "draw", 0), (188, 331)),
        "m5_4": M("m5", 3, [(137, 253, 34, 28), (265, 254, 34, 28)], (202, 347, 9, 5, 0, "squash", 342), (201, 253), f=SMALL),
        "m5_5": M("m5", 4, [(139, 252, 34, 28), (261, 251, 34, 28)], (206, 343, 31, 5, 0, "draw", 0), (200, 251)),
        "m5_6": M("m5", 5, [(141, 255, 34, 28), (263, 253, 34, 28)], (207, 346, 35, 15, 0, "squash", 333), (202, 254)),
    },
    "shinobu": {
        "s1p1": dict(sheet="shinoA", k=0, mouth=(281, 575, 44, 12, -6, "draw", 0), eyes=[(170, 457, 52, 48), (352, 440, 55, 48)], scale=1.0),
        "s1p2": dict(sheet="shinoA", k=1, mouth=(340, 577, 22, 13, -10, "squash", 567), eyes=[(292, 442, 58, 48), (420, 482, 32, 50)], scale=0.8),
        "s1p3": dict(sheet="shinoA", k=2, mouth=(265, 627, 34, 11, 0, "draw", 0), eyes=[(172, 532, 54, 46), (365, 537, 56, 48)], scale=0.9),
        "s1p4": dict(sheet="shinoA", k=3, mouth=None, eyes=[], scale=1.0, face=(400, 560)),
        "s1p5": dict(sheet="shinoA", k=4, mouth=(192, 560, 42, 32, -10, "squash", 532), eyes=[], scale=1.0),
        "s2p1": dict(sheet="shinoB", k=0, mouth=(315, 635, 28, 11, -8, "draw", 0), eyes=[(267, 515, 50, 28), (415, 520, 32, 26)], scale=0.8),
        "s2p2": dict(sheet="shinoB", k=1, mouth=(307, 697, 46, 13, -15, "draw", 0), eyes=[(175, 570, 48, 52), (375, 550, 48, 48)], scale=1.0),
        "s2p3": dict(sheet="shinoB", k=2, mouth=(350, 565, 22, 13, -10, "squash", 556), eyes=[(292, 425, 50, 42), (432, 452, 24, 36)], scale=0.8),
        "s2p4": dict(sheet="shinoB", k=3, mouth=(395, 575, 30, 11, -5, "draw", 0), eyes=[(305, 475, 48, 42), (425, 445, 26, 40)], scale=0.8),
        "s2p5": dict(sheet="shinoB", k=4, mouth=(235, 600, 32, 11, -10, "draw", 0), eyes=[(162, 488, 44, 44), (295, 452, 48, 48)], scale=0.85),
        "s3p1": dict(sheet="shinoC", k=0, mouth=(275, 850, 38, 12, 0, "draw", 0), eyes=[(200, 737, 48, 44), (362, 737, 50, 44)], scale=0.9),
        "s3p2": dict(sheet="shinoC", k=1, mouth=(205, 845, 32, 11, -8, "draw", 0), eyes=[(138, 745, 40, 42), (272, 740, 50, 46)], scale=0.85),
        "s3p3": dict(sheet="shinoC", k=2, mouth=(332, 852, 40, 30, 0, "squash", 826), eyes=[(275, 738, 52, 44), (422, 738, 30, 44)], scale=1.0),
        "s3p4": dict(sheet="shinoC", k=3, mouth=(380, 850, 32, 10, -5, "draw", 0), eyes=[(285, 748, 48, 40), (425, 740, 30, 40)], scale=0.85),
        "s3p5": dict(sheet="shinoC", k=4, mouth=(287, 862, 40, 20, -5, "squash", 846), eyes=[(172, 742, 50, 44), (347, 740, 50, 44)], scale=1.0),
        "s4p1": dict(sheet="shinoD", k=0, mouth=(270, 777, 42, 17, 0, "squash", 762), eyes=[], scale=1.0, face=(275, 690)),
        "s4p2": dict(sheet="shinoD", k=1, mouth=(270, 752, 57, 42, 0, "squash", 714), eyes=[], scale=1.0, face=(270, 680)),
        "s4p3": dict(sheet="shinoD", k=2, mouth=(267, 765, 25, 20, 0, "squash", 748), eyes=[(185, 637, 48, 48), (355, 635, 48, 48)], scale=1.0),
        "s4p4": dict(sheet="shinoD", k=3, mouth=(270, 780, 48, 20, 0, "squash", 764), eyes=[(197, 667, 44, 32), (358, 667, 48, 32)], scale=1.0),
        "s4p5": dict(sheet="shinoD", k=4, mouth=(262, 762, 36, 12, -12, "draw", 0), eyes=[(282, 654, 52, 40)], scale=0.9),
    },
}

sheet_images = {k: Image.open(v).convert("RGB") for k, v in paths.items()}
GX, GY = 12, 20  # mesh grid the app warps (hair sway, breathing, head motion)

def ellipse_pts(cx, cy, rx, ry, rot=0, n=48):
    a = np.deg2rad(rot)
    return [(cx + rx * np.cos(t) * np.cos(a) - ry * np.sin(t) * np.sin(a),
             cy + rx * np.cos(t) * np.sin(a) + ry * np.sin(t) * np.cos(a))
            for t in np.linspace(0, 2 * np.pi, n, endpoint=False)]

def skin_fill(arr, mask, ring):
    """Fill mask with the face's own skin colour, sampled from the ring around it."""
    a = arr.astype(float) / 255
    v = a.max(-1); mn = a.min(-1)
    sat = np.where(v > 0, (v - mn) / np.maximum(v, 1e-6), 0)
    skin = (ring > 0) & (mask == 0) & (v > 0.72) & (sat > 0.05) & (sat < 0.4) & (a[..., 0] >= a[..., 2])
    if skin.sum() < 30:
        skin = (ring > 0) & (mask == 0)
    col = np.median(arr[skin], axis=0)
    out = arr.copy()
    out[mask > 0] = col
    return out

def crop_box(layer, pad=4):
    bb = layer.getchannel("A").getbbox()
    return (max(0, bb[0] - pad), max(0, bb[1] - pad), min(layer.width, bb[2] + pad), min(layer.height, bb[3] + pad))

def curve(x0, x1, ymid, depth, n=24):
    return [(x0 + (x1 - x0) * i / n, ymid + depth * (1 - (2 * i / n - 1) ** 2)) for i in range(n + 1)]

kt = []
previews = []
for char, poses in CHARACTERS.items():
  for name, p in poses.items():
    if p["sheet"] not in sheet_images:
        continue
    im = sheet_images[p["sheet"]].crop(SHEETS[p["sheet"]][p["k"]])
    # Remove arrows / motion lines drawn on the sheet.
    if name in FIX:
        a0 = np.array(im)
        hsv0 = cv2.cvtColor(a0, cv2.COLOR_RGB2HSV).astype(int)
        g0 = cv2.cvtColor(a0, cv2.COLOR_RGB2GRAY).astype(int)
        mk = np.zeros(g0.shape, np.uint8)
        for (fx0, fy0, fx1, fy1, kind) in FIX[name]:
            sub = (slice(fy0, fy1), slice(fx0, fx1))
            if kind == "white":
                hit = (hsv0[..., 2][sub] > 200) & (hsv0[..., 1][sub] < 45)
            else:
                # motion lines sit on the plain background: redo the whole box except her hair
                hh0, ss0, vv0 = hsv0[..., 0][sub], hsv0[..., 1][sub], hsv0[..., 2][sub]
                hair0 = (hh0 >= 12) & (hh0 <= 28) & (ss0 >= 70) & (vv0 >= 110)
                skin0 = (hh0 <= 22) & (ss0 >= 35) & (ss0 <= 150) & (vv0 >= 150)
                hit = ~hair0 & ~skin0
                bg = a0[sub][hit]
                fill = np.median(bg, axis=0) if len(bg) else np.array([60, 45, 35])
                soft = cv2.GaussianBlur(hit.astype(np.float32), (0, 0), 1.5)[..., None]
                blk = a0[sub].astype(np.float32)
                a0[sub] = (blk * (1 - soft) + fill * soft).astype(np.uint8)
                continue
            mk[sub] = hit.astype(np.uint8) * 255
        mk = cv2.dilate(mk, np.ones((5, 5), np.uint8))
        im = Image.fromarray(cv2.inpaint(a0, mk, 7, cv2.INPAINT_TELEA) if mk.any() else a0)
    K = E_STD / SHEET_EYES[p["sheet"]] if p["sheet"] in SHEET_EYES else SHINO_K
    R = K / 1.6  # pixel sizes below were tuned at ~1.6x
    W, H = int(im.width * K), int(im.height * K)
    if USE_SR:
        im = upscale4(im, f"{char}_{name}").resize((W, H), Image.LANCZOS)
    else:
        im = im.resize((W, H), Image.LANCZOS).filter(ImageFilter.UnsharpMask(radius=1.2, percent=60, threshold=2))
    arr = np.array(im)
    im.save(f"{out}/pose_{char}_{name}.jpg", quality=90, optimize=True)
    entry = dict(name=name, char=char, w=W, h=H)
    sc = lambda v: v * K
    entry["unit"] = E_STD if p["sheet"] in SHEET_EYES else SHINO_UNIT[p["sheet"]] * SHINO_K
    entry["talk"] = p.get("talk", True)
    entry["open"] = p.get("open", (0.16, 1.0))
    # Where the hair is, on a coarse grid, so the app can let only the hair sway.
    if char == "marin":
        hsv = cv2.cvtColor(arr, cv2.COLOR_RGB2HSV).astype(int)
        hh, ss, vv = hsv[..., 0], hsv[..., 1], hsv[..., 2]
        hm = (((hh >= 13) & (hh <= 28) & (ss >= 75) & (vv >= 95)) |
              (((hh <= 7) | (hh >= 165)) & (ss >= 70) & (vv >= 90) & (vv <= 245))).astype(np.float32)
        hm = cv2.GaussianBlur(hm, (0, 0), W / GX * 0.6)
        rows = []
        for j in range(GY + 1):
            y = min(H - 1, int(j * (H - 1) / GY))
            rows.append("".join(str(min(9, int(hm[y, min(W - 1, int(i * (W - 1) / GX))] * 10))) for i in range(GX + 1)))
        entry["hair"] = "".join(rows)

    # --- blink overlay ---
    if p["eyes"]:
        a = arr.astype(float) / 255
        r, g = a[..., 0], a[..., 1]
        v = a.max(-1); mn = a.min(-1)
        s = np.where(v > 0, (v - mn) / np.maximum(v, 1e-6), 0)
        b = a[..., 2]
        # dark lashes, red or purple irises, eye whites
        eyeish = (v < 0.45) | ((r - g > 0.18) & (v < 0.85)) | ((s < 0.13) & (v > 0.55)) | ((b - g > 0.12) & (s > 0.22))
        region = Image.new("L", (W, H), 0)
        for (cx, cy, rx, ry) in p["eyes"]:
            grow = 1.35 if char == "shinobu" else 1.0
            ImageDraw.Draw(region).polygon(ellipse_pts(sc(cx), sc(cy), sc(rx) * 1.05 * grow, sc(ry) * 1.1 * grow), fill=255)
        m = (eyeish & (np.array(region) > 0)).astype(np.uint8) * 255
        m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(13 * R), odd(13 * R))))
        cnts, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        filled = np.zeros_like(m)
        cv2.drawContours(filled, [c for c in cnts if cv2.contourArea(c) > 900 * R * R], -1, 255, -1)
        filled = cv2.dilate(filled, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(7 * R), odd(7 * R))))
        filled = np.minimum(filled, np.array(region))
        if True:  # fill with her own skin colour (clean, no grey smudge)
            ring = cv2.dilate(filled, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(41 * R), odd(41 * R))))
            res = cv2.GaussianBlur(skin_fill(arr, filled, ring), (0, 0), 3 * R)
        else:
            res = cv2.inpaint(cv2.cvtColor(arr, cv2.COLOR_RGB2BGR), filled, 13, cv2.INPAINT_TELEA)
            res = cv2.GaussianBlur(cv2.cvtColor(res, cv2.COLOR_BGR2RGB), (0, 0), 5)
        skin = np.where(filled[..., None] > 0, res, arr).astype(np.uint8)
        layer = Image.fromarray(skin).convert("RGBA")
        layer.putalpha(Image.fromarray(filled).filter(ImageFilter.MaxFilter(odd(5 * R))).filter(ImageFilter.GaussianBlur(2.5 * R)))
        SS = 4
        lines = Image.new("RGBA", (W * SS, H * SS), (0, 0, 0, 0))
        d = ImageDraw.Draw(lines)
        for (cx, cy, rx, ry) in p["eyes"]:
            x0, x1 = sc(cx - rx * 0.85), sc(cx + rx * 0.85)
            ymid = sc(cy + ry * 0.2)
            pts = [(x * SS, y * SS) for x, y in curve(x0, x1, ymid, sc(ry) * 0.22)]
            wdt = max(4, int(sc(ry) * 0.16)) * SS
            d.line(pts, fill=LASH + (255,), width=wdt, joint="curve")
            for q in (pts[0], pts[-1]):
                d.ellipse((q[0] - wdt / 2, q[1] - wdt / 2, q[0] + wdt / 2, q[1] + wdt / 2), fill=LASH + (255,))
        layer.alpha_composite(lines.resize((W, H), Image.LANCZOS))
        bx = crop_box(layer)
        layer.crop(bx).save(f"{out}/pose_{char}_{name}_blink.png", optimize=True)
        entry["blink"] = bx[:2]
        if prev:
            pv = im.convert("RGBA"); pv.alpha_composite(layer)
            previews.append((name + "_blink", pv))

    # --- mouth ---
    if p["mouth"] and p["mouth"][5] == "draw":
        # Keep her own drawn smile; the app opens a small mouth inside it while she talks.
        cx, cy, rx, ry, rot, mode, top = p["mouth"]
        # Find the drawn smile line itself (dark pixels) near the measured spot,
        # so the opening sits exactly on her lips.
        x0, x1 = int(sc(cx - rx * 1.6)), int(sc(cx + rx * 1.6))
        y0, y1 = int(sc(cy - max(ry, 10) * 2.2)), int(sc(cy + max(ry, 10) * 2.2))
        win = arr[y0:y1, x0:x1].astype(float) / 255
        dark = win.max(-1) < 0.42
        ys, xs = np.nonzero(dark)
        if len(xs) > 15:
            lx0, lx1 = np.percentile(xs, 3), np.percentile(xs, 97)
            mid = (lx0 + lx1) / 2
            near = np.abs(xs - mid) < (lx1 - lx0) * 0.2
            my = np.median(ys[near]) if near.any() else np.median(ys)
            mcx, mcy, mw = x0 + mid, y0 + my, (lx1 - lx0)
        else:
            mcx, mcy, mw = sc(cx), sc(cy), sc(rx) * 2
        mw = min(mw, 140.0 * R)
        entry["mouth"] = (mcx, mcy, rot, mode, 0.0)
        entry["mouthW"] = mw
        # --- lips sprite for the mesh mouth: lip line + lower lip + a bit of chin ---
        lx0, lx1 = int(mcx - mw * 0.62), int(mcx + mw * 0.62)
        ly0, ly1 = int(mcy - mw * 0.16), int(mcy + mw * 0.66)
        lips = im.crop((lx0, ly0, lx1, ly1)).convert("RGBA")
        LW, LH = lips.size
        # soft edges left/right/bottom so the moved lower lip blends into the skin
        mask = Image.new("L", (LW, LH), 0)
        ImageDraw.Draw(mask).ellipse((LW * 0.03, -LH * 0.9, LW * 0.97, LH * 0.97), fill=255)
        mask = mask.filter(ImageFilter.GaussianBlur(max(2, LW * 0.05)))
        lips.putalpha(mask)
        lips.save(f"{out}/pose_{char}_{name}_lips.png", optimize=True)
        # lip line: follow the dark drawn line from the middle of the mouth outwards,
        # column by column, so curved corners are tracked exactly.
        N = 28
        g = cv2.GaussianBlur(np.array(im.convert("L")).astype(np.float32), (0, 0), 0.8)
        def colv(x, y):
            x = min(max(x, 1), W - 2); y = min(max(y, 0), H - 1)
            return float(g[y, x - 1:x + 2].mean())
        # seed: the darkest bit of line near the measured mouth (the middle of a smile
        # is often light pink, so look a little to both sides too)
        win = int(14 * R)
        cands = [(colv(x, y), x, y) for x in range(int(mcx - mw * 0.3), int(mcx + mw * 0.3) + 1, 2)
                 for y in range(int(mcy) - win, int(mcy) + win + 1)]
        _, cx, seed = min(cands)
        track = {cx: seed}
        step = max(2, int(round(2.2 * R)))
        gap = max(4, int(mw * 0.35))  # may cross a light gap this wide (pink middle of the lips)
        for d in (1, -1):
            y, x, miss = seed, cx, 0
            while lx0 <= x + d <= lx1:
                x += d
                best = min(range(y - step, y + step + 1), key=lambda yy: colv(x, yy))
                if colv(x, best) > 150:
                    miss += 1
                    if miss > gap:
                        break
                    continue
                miss = 0
                y = best
                track[x] = y
        tx = sorted(track)
        ty = [track[x] for x in tx]
        def line_at(x):
            return float(np.interp(x, tx, ty))
        ys = [line_at(lx0 + (lx1 - lx0) * i / N) for i in range(N + 1)]
        entry["smile"] = (max(0.0, (tx[0] - lx0) / max(1, lx1 - lx0)), min(1.0, (tx[-1] - lx0) / max(1, lx1 - lx0)))
        ys = list(np.convolve(np.pad(ys, 1, mode="edge"), [0.25, 0.5, 0.25], mode="valid"))
        entry["lips"] = (lx0, ly0, LW, LH)
        entry["lineY"] = ys
    elif p["mouth"] and p["mouth"][5] == "squash":
        # Find the drawn open mouth exactly (outline, inside, teeth, lip shine) by colour:
        # everything around the measured spot that isn't plain skin and touches the mouth.
        cx, cy, rx, ry, rot, mode, top = p["mouth"]
        bx0, bx1 = max(0, int(sc(cx - rx * 1.9 - 6))), min(W, int(sc(cx + rx * 1.9 + 6)))
        by0, by1 = max(0, int(sc(cy - ry * 2.0 - 6))), min(H, int(sc(cy + ry * 2.4 + 8)))
        box = arr[by0:by1, bx0:bx1]
        lab = cv2.cvtColor(box, cv2.COLOR_RGB2LAB).astype(np.float32)
        # skin colour: a ring just around the mouth (cheeks / chin), not the box edge
        def ell(sx, sy):
            e_ = Image.new("L", (bx1 - bx0, by1 - by0), 0)
            ImageDraw.Draw(e_).polygon([(x - bx0, y - by0) for x, y in ellipse_pts(sc(cx), sc(cy), sc(rx) * sx, sc(ry) * sy, rot)], fill=1)
            return np.array(e_).astype(bool)
        ringm = ell(1.55, 1.9) & ~ell(1.25, 1.45)
        bhsv = cv2.cvtColor(box, cv2.COLOR_RGB2HSV).astype(int)
        skinlike = ringm & (bhsv[..., 2] > 150) & (bhsv[..., 1] > 20) & (bhsv[..., 1] < 120)
        sample = lab[skinlike] if skinlike.sum() > 30 else lab[ringm]
        skin = np.median(sample, axis=0)
        dist = np.sqrt(((lab - skin) ** 2).sum(-1))
        mk = ((dist > 14) & ell(1.5, 1.8)).astype(np.uint8)
        mk = cv2.morphologyEx(mk, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(3 * R), odd(3 * R))))
        ncomp, labels, stats, _ = cv2.connectedComponentsWithStats(mk)
        ccx, ccy = int(sc(cx)) - bx0, int(sc(cy)) - by0
        lbl = labels[ccy, ccx]
        if lbl == 0:  # centre fell on a highlight: take the nearest mouth component
            ys_, xs_ = np.nonzero(labels)
            k = np.argmin((ys_ - ccy) ** 2 + (xs_ - ccx) ** 2)
            lbl = labels[ys_[k], xs_[k]]
        main = labels == lbl
        x0m, y0m, wm, hm_, _ = stats[lbl]
        keep = main.copy()
        # bits of the lower lip (shine, shadow) just under / inside the mouth's width
        for j in range(1, ncomp):
            if j == lbl:
                continue
            x0j, y0j, wj, hj, aj = stats[j]
            if x0j >= x0m - 2 and x0j + wj <= x0m + wm + 2 and y0j >= y0m and y0j <= y0m + hm_ + sc(ry) * 0.7 and hj < hm_:
                keep |= labels == j
        # fill holes (teeth / tongue highlights inside)
        inv = (~keep).astype(np.uint8)
        ff = inv.copy()
        cv2.floodFill(ff, None, (0, 0), 2)
        keep = keep | (ff == 1)
        full = np.zeros((H, W), np.uint8)
        full[by0:by1, bx0:bx1] = keep.astype(np.uint8) * 255
        mm = Image.fromarray(cv2.dilate(full, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(5 * R), odd(5 * R)))))
        mma = np.array(mm)
        ring = cv2.dilate(mma, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(31 * R), odd(31 * R))))
        res = cv2.GaussianBlur(skin_fill(arr, mma, ring), (0, 0), 2.5 * R)
        clean = Image.fromarray(res).convert("RGBA")
        clean.putalpha(mm.filter(ImageFilter.MaxFilter(odd(5 * R))).filter(ImageFilter.GaussianBlur(2.5 * R)))
        bxc = crop_box(clean)
        clean.crop(bxc).save(f"{out}/pose_{char}_{name}_clean.png", optimize=True)
        entry["clean"] = bxc[:2]
        # The mouth closes towards its widest row (where the corners are).
        rows_w = keep.sum(axis=1)
        pivot = by0 + int(np.argmax(rows_w))
        entry["mouth"] = (bx0 + x0m + wm / 2.0, sc(cy), rot, mode, float(pivot))
        cut = im.convert("RGBA")
        cm = cv2.dilate(full, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(2 * R), odd(2 * R))))
        cut.putalpha(Image.fromarray(cm).filter(ImageFilter.GaussianBlur(1.0 * R)))
        bx2 = crop_box(cut)
        cut.crop(bx2).save(f"{out}/pose_{char}_{name}_mouth.png", optimize=True)
        entry["cut"] = bx2[:2]
        if prev:
            pv = im.convert("RGBA"); pv.alpha_composite(clean)
            previews.append((name + "_clean", pv))
    elif p["mouth"]:
        cx, cy, rx, ry, rot, mode, top = p["mouth"]
        pts = ellipse_pts(sc(cx), sc(cy), sc(rx) * 1.15, sc(ry) * 1.25, rot)
        mm = Image.new("L", (W, H), 0); ImageDraw.Draw(mm).polygon(pts, fill=255)
        if char == "shinobu":
            mma = np.array(mm)
            ring = cv2.dilate(mma, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (odd(31 * R), odd(31 * R))))
            res = cv2.GaussianBlur(skin_fill(arr, mma, ring), (0, 0), 2 * R)
        else:
            res = cv2.inpaint(cv2.cvtColor(arr, cv2.COLOR_RGB2BGR), np.array(mm), int(11 * R), cv2.INPAINT_TELEA)
            res = cv2.GaussianBlur(cv2.cvtColor(res, cv2.COLOR_BGR2RGB), (0, 0), 2 * R)
        clean = Image.fromarray(res).convert("RGBA")
        clean.putalpha(mm.filter(ImageFilter.MaxFilter(odd(7 * R))).filter(ImageFilter.GaussianBlur(3 * R)))
        bx = crop_box(clean)
        clean.crop(bx).save(f"{out}/pose_{char}_{name}_clean.png", optimize=True)
        entry["clean"] = bx[:2]
        entry["mouth"] = (sc(cx), sc(cy), rot, mode, sc(top) if top else 0.0)
        if mode == "squash":
            cut = im.convert("RGBA")
            mm2 = Image.new("L", (W, H), 0); ImageDraw.Draw(mm2).polygon(ellipse_pts(sc(cx), sc(cy), sc(rx), sc(ry) * 1.1, rot), fill=255)
            cut.putalpha(mm2.filter(ImageFilter.GaussianBlur(2 * R)))
            bx2 = crop_box(cut)
            cut.crop(bx2).save(f"{out}/pose_{char}_{name}_mouth.png", optimize=True)
            entry["cut"] = bx2[:2]
        if prev:
            pv = im.convert("RGBA"); pv.alpha_composite(clean)
            previews.append((name + "_clean", pv))
    entry["scale"] = p["scale"]
    # face anchor = between the eyes
    if "anchor" in p:
        fx, fy = p["anchor"]
    elif "face" in p:
        fx, fy = p["face"]; fy -= 60
    elif p["eyes"]:
        fx = sum(e[0] for e in p["eyes"]) / len(p["eyes"]); fy = sum(e[1] for e in p["eyes"]) / len(p["eyes"])
    elif p["mouth"]:
        fx, fy = p["mouth"][0], p["mouth"][1] - 170
    else:
        fx, fy = 300, 650
    entry["face"] = (sc(fx), sc(fy))
    kt.append(entry)

# --- Kotlin data ---
def f(v): return f"{v:.1f}f"
lines = ["package com.marin.talkingai.ui", "", "import com.marin.talkingai.R", "",
         "// Generated by tools/make_poses.py — do not edit by hand."]
for char in CHARACTERS:
    lines.append(f"internal val {char.upper()}_POSES: List<PoseSpec> = listOf(")
    for e in [x for x in kt if x["char"] == char]:
        n = e["name"]; r = f"pose_{char}_{n}"
        parts = [f'id = "{n}"', f"image = R.drawable.{r}", f"w = {e['w']}f", f"h = {e['h']}f",
                 f"faceX = {f(e['face'][0])}", f"faceY = {f(e['face'][1])}", f"mouthScale = {f(e['scale'])}",
                 f"unit = {f(e['unit'])}", f"talk = {'true' if e['talk'] else 'false'}",
                 f"openMin = {e['open'][0]:.2f}f", f"openMax = {e['open'][1]:.2f}f"]
        if "hair" in e:
            parts.append(f'hair = "{e["hair"]}"')
        if "blink" in e:
            parts += [f"blink = R.drawable.{r}_blink", f"blinkX = {e['blink'][0]}f", f"blinkY = {e['blink'][1]}f"]
        if "mouth" in e:
            mx, my, rot, mode, top = e["mouth"]
            if "clean" in e:
                parts += [f"clean = R.drawable.{r}_clean", f"cleanX = {e['clean'][0]}f", f"cleanY = {e['clean'][1]}f"]
            parts += [f"mouthX = {f(mx)}", f"mouthY = {f(my)}", f"mouthRot = {f(rot)}", f"squash = {'true' if mode == 'squash' else 'false'}",
                      f"mouthTop = {f(top)}", f"mouthW = {f(e.get('mouthW', 0.0))}", "hasMouth = true"]
            if "lips" in e:
                lx, ly, lw, lh = e["lips"]
                parts += [f"lips = R.drawable.{r}_lips", f"lipsX = {lx}f", f"lipsY = {ly}f",
                          "lineY = floatArrayOf(" + ", ".join(f(v) for v in e["lineY"]) + ")",
                          f"smileL = {e['smile'][0]:.3f}f", f"smileR = {e['smile'][1]:.3f}f"]
            if "cut" in e:
                parts += [f"cut = R.drawable.{r}_mouth", f"cutX = {e['cut'][0]}f", f"cutY = {e['cut'][1]}f"]
        lines.append("    PoseSpec(" + ", ".join(parts) + "),")
    lines.append(")")
    lines.append("")
open(ktfile, "w").write("\n".join(lines))

if prev:
    tiles = []
    for nm, pv in previews:
        e = next(x for x in kt if x["name"] == nm.rsplit("_", 1)[0])
        fx, fy = e["face"]
        t = pv.crop((int(fx - 330), int(fy - 260), int(fx + 330), int(fy + 330))).convert("RGB").resize((330, 295))
        ImageDraw.Draw(t).text((4, 4), nm, fill=(255, 0, 255))
        tiles.append(t)
    cols = 5
    sheet = Image.new("RGB", (330 * cols, 295 * ((len(tiles) + cols - 1) // cols)))
    for i, t in enumerate(tiles):
        sheet.paste(t, ((i % cols) * 330, (i // cols) * 295))
    sheet.save(f"{prev}/poses_preview.png")
print("ok", len(kt))
