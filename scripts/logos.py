"""Download one clean logo per channel and keep it in this repo (logos/<id>.png).

The TV then loads every logo from GitHub, instead of from dozens of image hosts that
block apps, go offline or serve the wrong picture."""
import csv, io, json, os, re, urllib.request

LOGO_BASE = "https://raw.githubusercontent.com/mohamedzakee/zedtv/main/logos/"
UA = "ZedTV/1.0 (https://github.com/mohamedzakee/zedtv)"
W, H, PAD = 480, 270, 20
VERSION = 4  # bump to re-process every logo after changing normalise()
INK = (15, 42, 46, 255)
SAND = (234, 223, 200)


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


def normalise(data):
    from PIL import Image
    im = Image.open(io.BytesIO(data))
    im.load()
    im = im.convert("RGBA")
    transparent = im.getchannel("A").getextrema()[0] < 250
    box = im.getchannel("A").getbbox()
    if not box:
        raise ValueError("empty image")
    im = im.crop(box)
    if im.width < 40 or im.height < 20:
        raise ValueError("too small")
    # A white logo on a transparent ground vanishes on the light tile: give it a dark plate.
    # Logos sit on a sand tile. Logos whose parts would vanish on sand (white text, light grey)
    # get a dark ink plate instead: pick whichever ground leaves fewer low-contrast pixels.
    light = False
    if transparent:
        def lum(r, g, b):
            return 0.299 * r + 0.587 * g + 0.114 * b
        px = list(im.resize((96, 96)).getdata())
        def lost(bg):
            n = 0.0
            for r, g, b, a in px:
                if a < 40:
                    continue
                t = a / 255
                seen = (r * t + bg[0] * (1 - t), g * t + bg[1] * (1 - t), b * t + bg[2] * (1 - t))
                dist = sum((x - y) ** 2 for x, y in zip(seen, bg)) ** 0.5
                n += t if dist < 75 else 0
            return n
        total = sum(a / 255 for *_, a in px if a >= 40) or 1
        on_sand, on_ink = lost(SAND), lost(INK[:3])
        light = False  # tiles are see-through glass again, so logos stay transparent
    canvas = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    if light:
        plate = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        from PIL import ImageDraw
        ImageDraw.Draw(plate).rounded_rectangle((0, 0, W - 1, H - 1), 28, fill=INK)
        canvas = plate
    s = min((W - 2 * PAD) / im.width, (H - 2 * PAD) / im.height)
    im = im.resize((max(1, round(im.width * s)), max(1, round(im.height * s))), Image.LANCZOS)
    canvas.alpha_composite(im, ((W - im.width) // 2, (H - im.height) // 2))
    buf = io.BytesIO()
    canvas.save(buf, "PNG", optimize=True)
    return buf.getvalue()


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
