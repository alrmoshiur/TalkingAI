"""Builds Marin's animation sprites from the base picture.

Run: python3 tools/make_sprites.py <full-res candle image> <out res dir> [preview dir]
Produces: marin_base.jpg, eyes_closed.png, eyes_happy.png, mouth_clean.png
(all overlays are full-size transparent layers cut to a small box; the app
reads their placement from FaceRig in code).
"""
import sys, json
import numpy as np, cv2
from PIL import Image, ImageDraw, ImageFilter

src, out = sys.argv[1], sys.argv[2]
prev = sys.argv[3] if len(sys.argv) > 3 else None
im = Image.open(src).convert("RGB")
W, H = im.size
arr = np.array(im)

LASH = (58, 30, 30)

def feather(mask, r):
    return mask.filter(ImageFilter.GaussianBlur(r))

def inpaint(box_mask_pts, radius=9):
    m = Image.new("L", (W, H), 0)
    ImageDraw.Draw(m).polygon(box_mask_pts, fill=255)
    bgr = cv2.cvtColor(arr, cv2.COLOR_RGB2BGR)
    res = cv2.inpaint(bgr, np.array(m), radius, cv2.INPAINT_TELEA)
    return Image.fromarray(cv2.cvtColor(res, cv2.COLOR_BGR2RGB)), m

def ellipse_pts(cx, cy, rx, ry, rot=0, n=48, top_flat=0.0):
    pts = []
    a = np.deg2rad(rot)
    for i in range(n):
        t = 2 * np.pi * i / n
        x, y = rx * np.cos(t), ry * np.sin(t)
        pts.append((cx + x * np.cos(a) - y * np.sin(a), cy + x * np.sin(a) + y * np.cos(a)))
    return pts

def draw_arc(draw, pts, width):
    draw.line(pts, fill=LASH + (255,), width=width, joint="curve")
    for p in (pts[0], pts[-1]):
        r = width / 2
        draw.ellipse((p[0] - r, p[1] - r, p[0] + r, p[1] + r), fill=LASH + (255,))

def curve(x0, x1, ymid, depth, tilt, n=24):
    """Points along a parabola from x0 to x1; depth>0 bows downward."""
    pts = []
    for i in range(n + 1):
        u = i / n
        x = x0 + (x1 - x0) * u
        y = ymid + depth * (1 - (2 * u - 1) ** 2) + tilt * (u - 0.5)
        pts.append((x, y))
    return pts

# ---- eye geometry (full-res image coordinates) ----
EYES = [
    # opening polygon centre/size, closed-lid line
    dict(cx=742, cy=640, rx=88, ry=66, rot=6, x0=662, x1=820, ymid=668, tilt=10),
    dict(cx=1022, cy=660, rx=92, ry=70, rot=4, x0=940, x1=1110, ymid=690, tilt=6),
]

EYE_SEARCH = [
    # generous region around each eye; only eye-coloured pixels inside are replaced
    ellipse_pts(728, 640, 118, 72, 8),
    ellipse_pts(1030, 668, 112, 76, 6),
]

def eye_mask():
    a = arr.astype(float) / 255
    r, g = a[..., 0], a[..., 1]
    v = a.max(-1); mn = a.min(-1)
    s = np.where(v > 0, (v - mn) / np.maximum(v, 1e-6), 0)
    eyeish = (v < 0.45) | ((r - g > 0.18) & (v < 0.85)) | ((s < 0.13) & (v > 0.55))
    region = Image.new("L", (W, H), 0)
    for pts in EYE_SEARCH:
        ImageDraw.Draw(region).polygon(pts, fill=255)
    m = (eyeish & (np.array(region) > 0)).astype(np.uint8) * 255
    k = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (15, 15))
    m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, k)
    # fill holes (iris highlights etc.)
    cnts, _ = cv2.findContours(m, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    big = [c for c in cnts if cv2.contourArea(c) > 2500]
    filled = np.zeros_like(m)
    cv2.drawContours(filled, big, -1, 255, -1)
    filled = cv2.dilate(filled, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (9, 9)))
    filled = np.minimum(filled, np.array(region))
    return filled

def eye_layer(happy):
    S = 4
    m = eye_mask()
    bgr = cv2.cvtColor(arr, cv2.COLOR_RGB2BGR)
    res = cv2.inpaint(bgr, m, 15, cv2.INPAINT_TELEA)
    res = cv2.cvtColor(res, cv2.COLOR_BGR2RGB)
    blur = cv2.GaussianBlur(res, (0, 0), 6)
    skin = np.where(m[..., None] > 0, blur, arr).astype(np.uint8)
    m_total = Image.fromarray(m)
    alpha = feather(m_total.filter(ImageFilter.MaxFilter(5)), 3)
    layer = Image.fromarray(skin).convert("RGBA"); layer.putalpha(alpha)
    # lashes drawn supersampled
    lines = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
    d = ImageDraw.Draw(lines)
    for e in EYES:
        if happy:
            pts = curve(e["x0"] + 12, e["x1"] - 12, e["ymid"] - 4, -26, e["tilt"])
            draw_arc(d, [(x * S, y * S) for x, y in pts], 9 * S)
        else:
            pts = curve(e["x0"], e["x1"], e["ymid"], 16, e["tilt"])
            draw_arc(d, [(x * S, y * S) for x, y in pts], 10 * S)
            # a few lashes at the outer corner
            outer = pts[-1] if e["cx"] > 900 else pts[0]
            sgn = 1 if e["cx"] > 900 else -1
            for k in range(3):
                bx, by = outer[0] - sgn * (10 + 14 * k), outer[1] + 4 + 3 * k
                d.line([(bx * S, by * S), ((bx + sgn * 12) * S, (by + 14) * S)], fill=LASH + (255,), width=4 * S)
    lines = lines.resize((W, H), Image.LANCZOS)
    layer.alpha_composite(lines)
    return layer

def crop_save(layer, name, pad=6):
    bbox = layer.getchannel("A").getbbox()
    x0, y0, x1, y1 = bbox[0] - pad, bbox[1] - pad, bbox[2] + pad, bbox[3] + pad
    layer.crop((x0, y0, x1, y1)).save(f"{out}/{name}.png", optimize=True)
    return [x0, y0, x1, y1]

boxes = {}
blink = eye_layer(False)
boxes["eyes_closed"] = crop_save(blink, "marin_eyes_closed")
happy = eye_layer(True)
boxes["eyes_happy"] = crop_save(happy, "marin_eyes_happy")

# ---- mouth clean patch ----
MOUTH = dict(cx=836, cy=880, rot=17)
mpts = ellipse_pts(MOUTH["cx"], MOUTH["cy"] + 3, 42, 24, MOUTH["rot"])
res, m = inpaint(mpts, 9)
res = res.filter(ImageFilter.GaussianBlur(2))
layer = res.convert("RGBA")
layer.putalpha(feather(m.filter(ImageFilter.MaxFilter(7)), 3))
boxes["mouth_clean"] = crop_save(layer, "marin_mouth_clean")

# ---- head layer mask (soft ellipse around the face, used for head tilt/nod) ----
HEAD_BOX = (400, 180, 1350, 1180)
hm = Image.new("L", (W, H), 0)
ImageDraw.Draw(hm).ellipse((560, 330, 1190, 1020), fill=255)
hm = hm.filter(ImageFilter.GaussianBlur(60)).crop(HEAD_BOX)
hm.resize((hm.width // 4, hm.height // 4), Image.LANCZOS).save(f"{out}/marin_head_mask.png", optimize=True)
boxes["head"] = list(HEAD_BOX)

im.save(f"{out}/marin_base.jpg", quality=88, optimize=True)
info = dict(width=W, height=H, boxes=boxes, mouth=MOUTH)
print(json.dumps(info))

if prev:
    for name, lay in (("blink", blink), ("happy", happy)):
        p = im.convert("RGBA"); p.alpha_composite(lay)
        p.crop((560, 480, 1200, 1000)).save(f"{prev}/prev_{name}.png")
    p = im.convert("RGBA"); p.alpha_composite(layer)
    p.crop((700, 760, 980, 1000)).resize((560, 480)).save(f"{prev}/prev_mouth_clean.png")
