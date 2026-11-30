"""Build tv.m3u from the public channel database, keeping only streams that respond."""
import csv, glob, json, os, re, sys, urllib.request
from concurrent.futures import ThreadPoolExecutor

SRC = sys.argv[1]          # folder with the cloned stream list and channel database
OUT = sys.argv[2]
MAX_PER_CHANNEL = 2
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"

# group -> channel ids in the channel database, in display order. Edit scripts/channels.json to change.
CHANNELS = json.load(open(os.path.join(os.path.dirname(__file__), "channels.json"), encoding="utf-8"))
# drop foreign-language versions of the same channel
SKIP = re.compile(r"Latin America|Spain|Italy|Turkiye|Thailand|Espa|Arabia|Anim\u00e9", re.I)

db = os.path.join(SRC, "database/data")
names = {r["id"]: r["name"] for r in csv.DictReader(open(f"{db}/channels.csv", encoding="utf-8"))}
def logo_score(r):
    """Prefer clean transparent logos (Gracenote/Wikimedia), PNG/WebP, landscape, reasonably large."""
    url, fmt = r["url"], r["format"].upper()
    try:
        w, h = int(r["width"] or 0), int(r["height"] or 0)
    except ValueError:
        w = h = 0
    if fmt in ("JPEG", "JPG", "SVG") or "LANDSCAPE_169" in url:
        return -1
    s = 0
    if "tmsimg.com" in url: s += 4
    if "wikimedia.org" in url or "logopedia" in url: s += 3
    if r.get("in_use", "TRUE") == "TRUE": s += 1
    if h and 1.0 <= w / h <= 3.2: s += 2
    return s + min(w, 800) / 800

logos = {}
for r in csv.DictReader(open(f"{db}/logos.csv", encoding="utf-8")):
    sc = logo_score(r)
    if sc >= 0 and sc > logos.get(r["channel"], (-1, ""))[0]:
        logos[r["channel"]] = (sc, r["url"])
logos = {k: v[1] for k, v in logos.items()}

def parse(path):
    cur = None
    for ln in open(path, encoding="utf-8", errors="ignore").read().splitlines():
        if ln.startswith("#EXTINF"):
            cur = {"inf": ln, "opts": []}
        elif ln.startswith("#") and cur and not ln.startswith("#EXTM3U"):
            cur["opts"].append(ln)
        elif ln.strip() and cur:
            cur["url"] = ln.strip(); yield cur; cur = None

streams = {}
for f in sorted(glob.glob(f"{SRC}/list/streams/*.m3u")):
    for e in parse(f):
        m = re.search(r'tvg-id="([^"@]*)(@[^"]*)?"', e["inf"])
        if m:
            e["name"] = e["inf"].split(",", 1)[1].strip()
            streams.setdefault(m.group(1), []).append(e)
            if m.group(2):  # also index by feed, e.g. "WOWKidz.in@Tamil", to pick one language
                streams.setdefault(m.group(1) + m.group(2), []).append(e)

def works(e):
    headers = {"User-Agent": UA}
    for o in e["opts"]:
        m = re.match(r"#EXTVLCOPT:http-(user-agent|referrer)=(.*)", o)
        if m:
            headers["User-Agent" if m.group(1) == "user-agent" else "Referer"] = m.group(2)
    try:
        req = urllib.request.Request(e["url"], headers=headers)
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status == 200 and b"#EXTM3U" in r.read(4096)
    except Exception:
        return False

wanted = [(g, cid, e) for g, ids in CHANNELS.items() for cid in ids for e in streams.get(cid, [])]
with ThreadPoolExecutor(32) as ex:
    ok = list(ex.map(lambda x: works(x[2]), wanted))

lines, report, count = ["#EXTM3U"], [], {}
listed = {g: [] for g in CHANNELS}
from urllib.parse import urlparse


def sri_lanka_only(e):
    """Streams locked to Sri Lankan connections (e.g. PEO TV). GitHub's US servers can't test them,
    but they play on the TV at home, so they're kept untested; ZED.TV checks them itself."""
    return "Geo-blocked" in e["name"] and (urlparse(e["url"]).hostname or "").endswith(".lk")


# Keep channel order, but within a channel put tested streams before the untested Sri Lanka-only ones.
first_seen = {}
items = []
for i, ((g, cid, e), good) in enumerate(zip(wanted, ok)):
    first_seen.setdefault(cid, i)
    items.append((first_seen[cid], sri_lanka_only(e), i, g, cid, e, good))
items.sort()

for _, local, _, g, cid, e, good in items:
    report.append(f"{'LK  ' if local else 'OK  ' if good else 'DEAD'} {g:18} {e['name']}  {e['url']}")
    if count.get(cid, 0) >= MAX_PER_CHANNEL or SKIP.search(e["name"]):
        continue
    if not local and (not good or "Geo-blocked" in e["name"]):
        continue
    count[cid] = count.get(cid, 0) + 1
    name = re.sub(r"\s*\[.*?\]", "", e["name"]).strip()
    if count[cid] == 1:
        listed[g].append(names.get(cid.split("@")[0], name))
    lines.append(f'#EXTINF:-1 tvg-id="{cid}" tvg-logo="{logos.get(cid.split("@")[0], "")}" group-title="{g}",{name}')
    lines += e["opts"] + [e["url"]]

open(OUT, "w", encoding="utf-8").write("\n".join(lines) + "\n")
open(os.path.join(os.path.dirname(OUT) or ".", "report.txt"), "w", encoding="utf-8").write("\n".join(report) + "\n")
print(f"{sum(count.values())} working streams for {len(count)} channels (tested {len(wanted)})")

# README with the current channel list
from datetime import datetime, timezone, timedelta
now = datetime.now(timezone(timedelta(hours=5, minutes=30))).strftime("%d %b %Y, %I:%M %p")
md = ["# ZED.TV", "",
      "Channel list and Android TV app for ZED.TV.", "",
      "## Playlist URL", "", "```", "https://raw.githubusercontent.com/mohamedzakee/zedtv/main/tv.m3u", "```", "",
      "Paste this link into VLC (Media \u2192 Open Network Stream).", "",
      "## Android TV app", "",
      "Download: [zedtv.apk](https://github.com/mohamedzakee/zedtv/releases/download/app/zedtv.apk) "
      "(built automatically from the `android/` folder). Install it on the TV with the Downloader app.", "",
      f"## Channels ({sum(len(v) for v in listed.values())} working)", "",
      f"_Last checked: {now} (Sri Lanka time). Updated automatically every day; dead streams are dropped "
      "and up to 2 working streams are kept per channel._", ""]
for g, chs in listed.items():
    md += [f"### {g} ({len(chs)})", ""]
    md += [f"- {c}" for c in chs] if chs else ["_No working streams right now._"]
    md.append("")
md += ["## Notes", "",
       "- These are free public streams. Some may stop working or play only at certain hours.",
       "- See [report.txt](report.txt) for the result of every stream tested. `LK` streams only play from a Sri Lankan connection, so they are kept without testing.",
       "- Channel list is set in [scripts/build.py](scripts/build.py)."]
open(os.path.join(os.path.dirname(OUT) or ".", "README.md"), "w", encoding="utf-8").write("\n".join(md) + "\n")
