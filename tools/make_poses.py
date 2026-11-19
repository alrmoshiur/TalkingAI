"""Builds the extra expression poses from the two 5-panel sheets.

Run: python3 tools/make_poses.py <sheetA.png> <sheetB.png> <res drawable dir> <kotlin out file> [preview dir]
For each pose it writes the picture (1.5x), a blink overlay, a clean-mouth patch
and (for open-mouth poses) the original mouth cut-out, plus PoseData.kt with
all the coordinates the app needs.
"""
import sys
import numpy as np, cv2
from PIL import Image, ImageDraw, ImageFilter

sheetA, sheetB, out, ktfile = sys.argv[1:5]
prev = sys.argv[5] if len(sys.argv) > 5 else None
K = 1.5  # upscale factor
LASH = (58, 30, 30)

# Coordinates measured on the 1x panels (546 px wide each).
POSES = {
    #        mouth: (cx, cy, rx, ry, rot, mode, top)   eyes: [(cx, cy, rx, ry)]
    "a1": dict(sheet="A", k=0, mouth=(267, 737, 26, 15, 0, "draw", 0), eyes=[(170, 592, 66, 42), (360, 596, 70, 44)], scale=0.9),
    "a2": dict(sheet="A", k=1, mouth=(224, 729, 54, 17, 6, "draw", 0), eyes=[(118, 590, 54, 40), (322, 588, 72, 44)], scale=1.1),
    "a3": dict(sheet="A", k=2, mouth=(307, 750, 18, 11, -12, "draw", 0), eyes=[(238, 582, 62, 42), (410, 632, 46, 32)], scale=0.75),
    "a5": dict(sheet="A", k=4, mouth=(332, 712, 52, 38, 14, "squash", 680), eyes=[(280, 545, 64, 46), (437, 602, 38, 32)], scale=1.0),
    "b1": dict(sheet="B", k=0, mouth=(221, 812, 29, 13, 0, "draw", 0), eyes=[(115, 675, 46, 30), (300, 672, 64, 32)], scale=0.8),
    "b2": dict(sheet="B", k=1, mouth=(267, 754, 62, 40, 0, "squash", 722), eyes=[(162, 602, 62, 38), (385, 607, 64, 38)], scale=1.0),
    "b3": dict(sheet="B", k=2, mouth=(246, 786, 46, 19, 0, "squash", 772), eyes=[(130, 635, 60, 44), (355, 635, 74, 44)], scale=1.0),
    "b4": dict(sheet="B", k=3, mouth=(370, 776, 46, 29, -9, "squash", 751), eyes=[(442, 617, 42, 44)], scale=1.0),
    "b5": dict(sheet="B", k=4, mouth=(290, 776, 20, 13, 0, "draw", 0), eyes=[(158, 642, 66, 40), (378, 617, 70, 48)], scale=0.75),
    # profile glance (no lip-sync, no blink)
    "a4": dict(sheet="A", k=3, mouth=None, eyes=[], scale=1.0),
}

sheets = {"A": Image.open(sheetA).convert("RGB"), "B": Image.open(sheetB).convert("RGB")}

def ellipse_pts(cx, cy, rx, ry, rot=0, n=48):
    a = np.deg2rad(rot)
    return [(cx + rx * np.cos(t) * np.cos(a) - ry * np.sin(t) * np.sin(a),
             cy + rx * np.cos(t) * np.sin(a) + ry * np.sin(t) * np.cos(a))
            for t in np.linspace(0, 2 * np.pi, n, endpoint=False)]

def crop_box(layer, pad=4):
    bb = layer.getchannel("A").getbbox()
    return (max(0, bb[0] - pad), max(0, bb[1] - pad), min(layer.width, bb[2] + pad), min(layer.height, bb[3] + pad))

def curve(x0, x1, ymid, depth, n=24):
    return [(x0 + (x1 - x0) * i / n, ymid + depth * (1 - (2 * i / n - 1) ** 2)) for i in range(n + 1)]

kt = []
previews = []
for name, p in POSES.items():
    im = sheets[p["sheet"]].crop((546 * p["k"] + 1, 0, 546 * p["k"] + 545, 1536))
    W, H = int(im.width * K), int(im.height * K)
    im = im.resize((W, H), Image.LANCZOS).filter(ImageFilter.UnsharpMask(radius=1.2, percent=60, threshold=2))
    arr = np.array(im)
    im.save(f"{out}/pose_{name}.jpg", quality=88, optimize=True)
    entry = dict(name=name, w=W, h=H)
    sc = lambda v: v * K

    # --- blink overlay ---
    if p["eyes"]:
        a = arr.astype(float) / 255
        r, g = a[..., 0], a[..., 1]
        v = a.max(-1); mn = a.min(-1)
        s = np.where(v > 0, (v - mn) / np.maximum(v, 1e-6), 0)
        eyeish = (v < 0.45) | ((r - g > 0.18) & (v < 0.85)) | ((s < 0.13) & (v > 0.55))
        region = Image.new("L", (W, H), 0)
        for (cx, cy, rx, ry) in p["eyes"]:
            ImageDraw.Draw(region).polygon(ellipse_pts(sc(cx), sc(cy), sc(rx) * 1.05, sc(ry) * 1.1), fill=255)
        m = (eyeish & (np.array(region) > 0)).astype(np.uint8) * 255
        m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (13, 13)))
        cnts, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        filled = np.zeros_like(m)
        cv2.drawContours(filled, [c for c in cnts if cv2.contourArea(c) > 900], -1, 255, -1)
        filled = cv2.dilate(filled, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (7, 7)))
        filled = np.minimum(filled, np.array(region))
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
        layer.crop(bx).save(f"{out}/pose_{name}_blink.png", optimize=True)
        entry["blink"] = bx[:2]
        if prev:
            pv = im.convert("RGBA"); pv.alpha_composite(layer)
            previews.append((name + "_blink", pv))

    # --- mouth ---
    if p["mouth"]:
        cx, cy, rx, ry, rot, mode, top = p["mouth"]
        pts = ellipse_pts(sc(cx), sc(cy), sc(rx) * 1.15, sc(ry) * 1.25, rot)
        mm = Image.new("L", (W, H), 0); ImageDraw.Draw(mm).polygon(pts, fill=255)
        res = cv2.inpaint(cv2.cvtColor(arr, cv2.COLOR_RGB2BGR), np.array(mm), 11, cv2.INPAINT_TELEA)
        res = cv2.GaussianBlur(cv2.cvtColor(res, cv2.COLOR_BGR2RGB), (0, 0), 2)
        clean = Image.fromarray(res).convert("RGBA")
        clean.putalpha(mm.filter(ImageFilter.MaxFilter(7)).filter(ImageFilter.GaussianBlur(3)))
        bx = crop_box(clean)
        clean.crop(bx).save(f"{out}/pose_{name}_clean.png", optimize=True)
        entry["clean"] = bx[:2]
        entry["mouth"] = (sc(cx), sc(cy), rot, mode, sc(top) if top else 0.0)
        if mode == "squash":
            cut = im.convert("RGBA")
            mm2 = Image.new("L", (W, H), 0); ImageDraw.Draw(mm2).polygon(ellipse_pts(sc(cx), sc(cy), sc(rx), sc(ry) * 1.1, rot), fill=255)
            cut.putalpha(mm2.filter(ImageFilter.GaussianBlur(2)))
            bx2 = crop_box(cut)
            cut.crop(bx2).save(f"{out}/pose_{name}_mouth.png", optimize=True)
            entry["cut"] = bx2[:2]
        if prev:
            pv = im.convert("RGBA"); pv.alpha_composite(clean)
            previews.append((name + "_clean", pv))
    entry["scale"] = p["scale"]
    # face centre ~ between the eyes, a bit lower
    if p["eyes"]:
        fx = sum(e[0] for e in p["eyes"]) / len(p["eyes"]); fy = sum(e[1] for e in p["eyes"]) / len(p["eyes"]) + 60
    else:
        fx, fy = 300, 650
    entry["face"] = (sc(fx), sc(fy))
    kt.append(entry)

# --- Kotlin data ---
def f(v): return f"{v:.1f}f"
lines = ["package com.marin.talkingai.ui", "", "import com.marin.talkingai.R", "",
         "// Generated by tools/make_poses.py — do not edit by hand.", "internal val POSES: List<PoseSpec> = listOf("]
for e in kt:
    n = e["name"]
    parts = [f'id = "{n}"', f"image = R.drawable.pose_{n}", f"w = {e['w']}f", f"h = {e['h']}f",
             f"faceX = {f(e['face'][0])}", f"faceY = {f(e['face'][1])}", f"mouthScale = {f(e['scale'])}"]
    if "blink" in e:
        parts += [f"blink = R.drawable.pose_{n}_blink", f"blinkX = {e['blink'][0]}f", f"blinkY = {e['blink'][1]}f"]
    if "mouth" in e:
        mx, my, rot, mode, top = e["mouth"]
        parts += [f"clean = R.drawable.pose_{n}_clean", f"cleanX = {e['clean'][0]}f", f"cleanY = {e['clean'][1]}f",
                  f"mouthX = {f(mx)}", f"mouthY = {f(my)}", f"mouthRot = {f(rot)}", f"squash = {'true' if mode == 'squash' else 'false'}",
                  f"mouthTop = {f(top)}"]
        if "cut" in e:
            parts += [f"cut = R.drawable.pose_{n}_mouth", f"cutX = {e['cut'][0]}f", f"cutY = {e['cut'][1]}f"]
    lines.append("    PoseSpec(" + ", ".join(parts) + "),")
lines.append(")")
open(ktfile, "w").write("\n".join(lines) + "\n")

if prev:
    tiles = []
    for nm, pv in previews:
        e = next(x for x in kt if x["name"] == nm.split("_")[0])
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
