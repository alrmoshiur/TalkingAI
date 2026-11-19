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
#   names: marinA, marinB, shinoA, shinoB, shinoC, shinoD (the expression sheets)
out, ktfile, prev = sys.argv[1], sys.argv[2], sys.argv[3]
prev = None if prev == "-" else prev
paths = dict(a.split("=", 1) for a in sys.argv[4:])
K = 1.5  # upscale factor
LASH = (58, 30, 30)

# Panel boxes (x0, y0, x1, y1) inside each sheet.
def strip(y0, y1, xs):
    return [(a, y0, b, y1) for a, b in xs]
MARIN_X = [(546 * k + 1, 546 * k + 545) for k in range(5)]
SHINO_X = [(2, 540), (551, 1087), (1097, 1633), (1644, 2179), (2190, 2728)]
SHEETS = {
    "marinA": strip(0, 1536, MARIN_X), "marinB": strip(0, 1536, MARIN_X),
    "shinoA": strip(212, 1322, SHINO_X), "shinoB": strip(254, 1322, SHINO_X),
    "shinoC": strip(0, 1536, SHINO_X), "shinoD": strip(0, 1388, SHINO_X),
}

# Coordinates measured on the 1x panels.
#   mouth: (cx, cy, rx, ry, rot, mode, top)   eyes: [(cx, cy, rx, ry)]
CHARACTERS = {
    "marin": {
        "a1": dict(sheet="marinA", k=0, mouth=(267, 737, 26, 15, 0, "draw", 0), eyes=[(170, 592, 66, 42), (360, 596, 70, 44)], scale=0.9),
        "a2": dict(sheet="marinA", k=1, mouth=(224, 729, 54, 17, 6, "draw", 0), eyes=[(118, 590, 54, 40), (322, 588, 72, 44)], scale=1.1),
        "a3": dict(sheet="marinA", k=2, mouth=(307, 750, 18, 11, -12, "draw", 0), eyes=[(238, 582, 62, 42), (410, 632, 46, 32)], scale=0.75),
        "a4": dict(sheet="marinA", k=3, mouth=None, eyes=[], scale=1.0),
        "a5": dict(sheet="marinA", k=4, mouth=(332, 712, 52, 38, 14, "squash", 680), eyes=[(280, 545, 64, 46), (437, 602, 38, 32)], scale=1.0),
        "b1": dict(sheet="marinB", k=0, mouth=(221, 812, 29, 13, 0, "draw", 0), eyes=[(115, 675, 46, 30), (300, 672, 64, 32)], scale=0.8),
        "b2": dict(sheet="marinB", k=1, mouth=(267, 754, 62, 40, 0, "squash", 722), eyes=[(162, 602, 62, 38), (385, 607, 64, 38)], scale=1.0),
        "b3": dict(sheet="marinB", k=2, mouth=(246, 786, 46, 19, 0, "squash", 772), eyes=[(130, 635, 60, 44), (355, 635, 74, 44)], scale=1.0),
        "b4": dict(sheet="marinB", k=3, mouth=(370, 776, 46, 29, -9, "squash", 751), eyes=[(442, 617, 42, 44)], scale=1.0),
        "b5": dict(sheet="marinB", k=4, mouth=(290, 776, 20, 13, 0, "draw", 0), eyes=[(158, 642, 66, 40), (378, 617, 70, 48)], scale=0.75),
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
    W, H = int(im.width * K), int(im.height * K)
    im = im.resize((W, H), Image.LANCZOS).filter(ImageFilter.UnsharpMask(radius=1.2, percent=60, threshold=2))
    arr = np.array(im)
    im.save(f"{out}/pose_{char}_{name}.jpg", quality=88, optimize=True)
    entry = dict(name=name, char=char, w=W, h=H)
    sc = lambda v: v * K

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
        m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (13, 13)))
        cnts, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        filled = np.zeros_like(m)
        cv2.drawContours(filled, [c for c in cnts if cv2.contourArea(c) > 900], -1, 255, -1)
        filled = cv2.dilate(filled, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (7, 7)))
        filled = np.minimum(filled, np.array(region))
        if char == "shinobu":
            ring = cv2.dilate(filled, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (41, 41)))
            res = cv2.GaussianBlur(skin_fill(arr, filled, ring), (0, 0), 3)
        else:
            res = cv2.inpaint(cv2.cvtColor(arr, cv2.COLOR_RGB2BGR), filled, 13, cv2.INPAINT_TELEA)
            res = cv2.GaussianBlur(cv2.cvtColor(res, cv2.COLOR_BGR2RGB), (0, 0), 5)
        skin = np.where(filled[..., None] > 0, res, arr).astype(np.uint8)
        layer = Image.fromarray(skin).convert("RGBA")
        layer.putalpha(Image.fromarray(filled).filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.GaussianBlur(2.5)))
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
        mw = min(mw, 140.0)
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
        # lip line: darkest pixel per column near the measured line
        N = 28
        g = np.array(im.convert("L")).astype(float)
        ys = []
        for i in range(N + 1):
            x = int(lx0 + (lx1 - lx0) * i / N)
            x = min(max(x, 0), W - 1)
            ya, yb = int(mcy - 14), int(mcy + 14)
            col = g[ya:yb, max(0, x - 2):x + 3].mean(axis=1)
            yy = ya + int(np.argmin(col))
            # far outside the smile there is no dark line: keep a smooth curve
            if col.min() > 140:
                yy = None
            ys.append(yy)
        known = [(i, y) for i, y in enumerate(ys) if y is not None]
        # where the drawn smile really starts and ends (0..1 across the sprite)
        if known:
            entry["smile"] = (max(0.0, (known[0][0] - 0.5) / N), min(1.0, (known[-1][0] + 0.5) / N))
        else:
            entry["smile"] = (0.2, 0.8)
        if len(known) < 3:
            ys = [mcy] * (N + 1)
        else:
            ki = np.array([k for k, _ in known]); kv = np.array([v for _, v in known], dtype=float)
            ys = list(np.interp(np.arange(N + 1), ki, kv))
        ys = list(np.convolve(np.pad(ys, 1, mode="edge"), [0.25, 0.5, 0.25], mode="valid"))
        entry["lips"] = (lx0, ly0, LW, LH)
        entry["lineY"] = ys
    elif p["mouth"]:
        cx, cy, rx, ry, rot, mode, top = p["mouth"]
        pts = ellipse_pts(sc(cx), sc(cy), sc(rx) * 1.15, sc(ry) * 1.25, rot)
        mm = Image.new("L", (W, H), 0); ImageDraw.Draw(mm).polygon(pts, fill=255)
        if char == "shinobu":
            mma = np.array(mm)
            ring = cv2.dilate(mma, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (31, 31)))
            res = cv2.GaussianBlur(skin_fill(arr, mma, ring), (0, 0), 2)
        else:
            res = cv2.inpaint(cv2.cvtColor(arr, cv2.COLOR_RGB2BGR), np.array(mm), 11, cv2.INPAINT_TELEA)
            res = cv2.GaussianBlur(cv2.cvtColor(res, cv2.COLOR_BGR2RGB), (0, 0), 2)
        clean = Image.fromarray(res).convert("RGBA")
        clean.putalpha(mm.filter(ImageFilter.MaxFilter(7)).filter(ImageFilter.GaussianBlur(3)))
        bx = crop_box(clean)
        clean.crop(bx).save(f"{out}/pose_{char}_{name}_clean.png", optimize=True)
        entry["clean"] = bx[:2]
        entry["mouth"] = (sc(cx), sc(cy), rot, mode, sc(top) if top else 0.0)
        if mode == "squash":
            cut = im.convert("RGBA")
            mm2 = Image.new("L", (W, H), 0); ImageDraw.Draw(mm2).polygon(ellipse_pts(sc(cx), sc(cy), sc(rx), sc(ry) * 1.1, rot), fill=255)
            cut.putalpha(mm2.filter(ImageFilter.GaussianBlur(2)))
            bx2 = crop_box(cut)
            cut.crop(bx2).save(f"{out}/pose_{char}_{name}_mouth.png", optimize=True)
            entry["cut"] = bx2[:2]
        if prev:
            pv = im.convert("RGBA"); pv.alpha_composite(clean)
            previews.append((name + "_clean", pv))
    entry["scale"] = p["scale"]
    # face centre ~ between the eyes, a bit lower
    if "face" in p:
        fx, fy = p["face"]
    elif p["eyes"]:
        fx = sum(e[0] for e in p["eyes"]) / len(p["eyes"]); fy = sum(e[1] for e in p["eyes"]) / len(p["eyes"]) + 60
    elif p["mouth"]:
        fx, fy = p["mouth"][0], p["mouth"][1] - 110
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
                 f"faceX = {f(e['face'][0])}", f"faceY = {f(e['face'][1])}", f"mouthScale = {f(e['scale'])}"]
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
