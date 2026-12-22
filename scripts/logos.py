"""Download one clean logo per channel and keep it in this repo (logos/<id>.png).

The TV then loads every logo from GitHub, instead of from dozens of image hosts that
block apps, go offline or serve the wrong picture."""
import csv, io, json, os, re, urllib.request

LOGO_BASE = "https://raw.githubusercontent.com/mohamedzakee/zedtv/main/logos/"
UA = "ZedTV/1.0 (https://github.com/mohamedzakee/zedtv)"
W, H, PAD = 480, 270, 20
VERSION = 5  # bump to re-process every logo after changing normalise()
DEFAULT_COLOUR = "#5C8DFF"


def score(r, feed):
    url, fmt = r["url"], r["format"].upper()
    if fmt == "SVG" or "LANDSCAPE_169" in url:
        return None
    try:
        w, h = int(r["width"] or 0), int(r["height"] or 0)
    except ValueError:
        w = h = 0
    s = 0.0
    if r["feed"] in ("", feed): s += 10      # a logo made for another feed is often another channel's
    if r.get("in_use", "TRUE") == "TRUE": s += 1
    if "tmsimg.com" in url: s += 4
    if "wikimedia.org" in url or "logopedia" in url: s += 3
    if fmt in ("JPEG", "JPG"): s -= 4         # no transparency: last resort
    if h and 1.0 <= w / h <= 3.2: s += 2
    return s + min(w, 800) / 800


def candidates(db, wanted):
    """{channel id: [urls best first]} for the given ids ("Id.cc" or "Id.cc@Feed")."""
    rows = {}
    for r in csv.DictReader(open(f"{db}/logos.csv", encoding="utf-8")):
        rows.setdefault(r["channel"], []).append(r)
    out = {}
    for cid in wanted:
        base, _, feed = cid.partition("@")
        scored = [(score(r, feed), r["url"]) for r in rows.get(base, [])]
        out[cid] = [u for s, u in sorted((x for x in scored if x[0] is not None), reverse=True)]
    return out


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=20) as r:
        if r.status != 200:
            raise ValueError(r.status)
        return r.read(8_000_000)


def lum(rgb):
    return rgb[..., 0] * 0.299 + rgb[..., 1] * 0.587 + rgb[..., 2] * 0.114


def polish(im):
    """Make a cropped RGBA logo read well on ZED.TV's see-through tiles over a dark background."""
    import numpy as np
    from PIL import Image, ImageDraw, ImageFilter
    if im.getchannel("A").getextrema()[0] >= 250:
        # A solid picture (often a white box): soften its corners so it sits in the tile like a badge.
        k = 4
        mask = Image.new("L", (im.width * k, im.height * k), 0)
        ImageDraw.Draw(mask).rounded_rectangle(
            (0, 0, im.width * k - 1, im.height * k - 1), int(min(im.size) * k * 0.13), fill=255)
        im = im.copy()
        im.putalpha(mask.resize(im.size, Image.LANCZOS))
        return im
    px = np.asarray(im).astype("float32")
    rgb, alpha = px[..., :3], px[..., 3]
    y, peak, seen = lum(rgb), rgb.max(-1), alpha > 128
    n = max(1, int(seen.sum()))
    # How far each pixel is "too dark for a dark background": near-black, or a deep blue or purple.
    # Judged by the brightest channel, so a strong red never counts.
    deep = np.where(rgb[..., 2] >= rgb[..., 0], np.clip((100 - y) / 20, 0, 1), 0)
    t = np.maximum(np.clip((125 - peak) / 25, 0, 1), deep)
    dark, pale = seen & (t > 0.7), seen & (y > 185)
    solid = Image.fromarray((dark * 255).astype("uint8")).filter(ImageFilter.MinFilter(17))
    plate = (np.asarray(solid) > 0).sum() > 0.05 * n   # pale lettering on a dark badge already reads well
    if dark.sum() > 0.06 * n and (pale.sum() < 0.03 * n or (pale.sum() < 0.12 * n and not plate)):
        # Black or navy lettering would vanish: turn just that part pale, keeping a hint of its own
        # hue. Coloured parts are left alone.
        t = t[..., None]
        hue = rgb - y[..., None]
        light = np.clip(238 + hue * 0.35, 0, 255)
        px[..., :3] = rgb * (1 - t) + light * t
        im = Image.fromarray(px.astype("uint8"), "RGBA")
    return im


def colour(im):
    """The channel's own colour (for its light in the app), as #RRGGBB."""
    import colorsys
    import numpy as np
    px = np.asarray(im.resize((72, 40))).reshape(-1, 4).astype("float32") / 255
    px = px[px[:, 3] > 0.5][:, :3]
    if not len(px):
        return DEFAULT_COLOUR
    hsv = np.array([colorsys.rgb_to_hsv(*p) for p in px])
    weight = hsv[:, 1] ** 1.5 * hsv[:, 2]
    if weight.sum() < 0.03 * len(px):
        return DEFAULT_COLOUR  # black-and-white logo: no colour of its own
    bins = (hsv[:, 0] * 24).astype(int) % 24
    score = np.bincount(bins, weights=weight, minlength=24)
    score = score + 0.5 * (np.roll(score, 1) + np.roll(score, -1))
    top = int(score.argmax())
    near = np.minimum((bins - top) % 24, (top - bins) % 24) <= 1
    ang = hsv[near, 0] * 2 * np.pi
    w = weight[near]
    h = (np.arctan2((np.sin(ang) * w).sum(), (np.cos(ang) * w).sum()) / (2 * np.pi)) % 1
    s = float(np.clip((hsv[near, 1] * w).sum() / w.sum(), 0.55, 0.9))
    r, g, b = colorsys.hsv_to_rgb(h, s, 0.95)
    return "#%02X%02X%02X" % (round(r * 255), round(g * 255), round(b * 255))


def normalise(data):
    from PIL import Image
    im = Image.open(io.BytesIO(data))
    im.load()
    im = im.convert("RGBA")
    box = im.getchannel("A").getbbox()
    if not box:
        raise ValueError("empty image")
    im = im.crop(box)
    if im.width < 40 or im.height < 20:
        raise ValueError("too small")
    s = min((W - 2 * PAD) / im.width, (H - 2 * PAD) / im.height)
    im = im.resize((max(1, round(im.width * s)), max(1, round(im.height * s))), Image.LANCZOS)
    im = polish(im)
    canvas = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    canvas.alpha_composite(im, ((W - im.width) // 2, (H - im.height) // 2))
    buf = io.BytesIO()
    canvas.save(buf, "PNG", optimize=True)
    return buf.getvalue()


def colours(folder, wanted):
    """{channel id: #RRGGBB} from the stored logos."""
    from PIL import Image
    out = {}
    for cid in wanted:
        path = os.path.join(folder, file_name(cid))
        if os.path.exists(path):
            out[cid] = colour(Image.open(path).convert("RGBA"))
    return out


def file_name(cid):
    return re.sub(r"[^A-Za-z0-9._-]", "_", cid) + ".png"


def update(db, wanted, folder):
    """Make sure logos/<id>.png exists for each id; returns {id: public url}."""
    os.makedirs(folder, exist_ok=True)
    src_path = os.path.join(folder, "sources.json")
    sources = json.load(open(src_path)) if os.path.exists(src_path) else {}
    if sources.pop("_version", None) != VERSION:
        sources = {}
    urls = {}
    for cid, cands in candidates(db, wanted).items():
        name = file_name(cid)
        path = os.path.join(folder, name)
        if os.path.exists(path) and sources.get(cid) in cands:
            urls[cid] = LOGO_BASE + name
            continue
        for u in cands[:6]:
            try:
                png = normalise(fetch(u))
            except Exception as e:  # dead link, blocked host, not an image
                print(f"logo  {cid}: skip {u[:70]} ({e})")
                continue
            open(path, "wb").write(png)
            sources[cid] = u
            urls[cid] = LOGO_BASE + name
            break
        else:
            if os.path.exists(path):  # keep yesterday's logo if every source failed today
                urls[cid] = LOGO_BASE + name
            else:
                print(f"logo  {cid}: none found")
    sources["_version"] = VERSION
    json.dump(sources, open(src_path, "w"), indent=1, sort_keys=True)
    return urls
