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
sys.path.insert(0, os.path.dirname(__file__))
import logos as logo_store
import quality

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

def headers_for(e):
    headers = {"User-Agent": UA}
    for o in e["opts"]:
        m = re.match(r"#EXTVLCOPT:http-(user-agent|referrer)=(.*)", o)
        if m:
            headers["User-Agent" if m.group(1) == "user-agent" else "Referer"] = m.group(2)
    return headers

def works(e):
    try:
        req = urllib.request.Request(e["url"], headers=headers_for(e))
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

logo_urls = logo_store.update(db, sorted({x[4] for x in items}), os.path.join(os.path.dirname(OUT) or ".", "logos"))
logo_colours = logo_store.colours(os.path.join(os.path.dirname(OUT) or ".", "logos"), logo_urls)

usable = {}
for _, local, _, g, cid, e, good in items:
    if not SKIP.search(e["name"]) and (local or (good and "Geo-blocked" not in e["name"])):
        usable.setdefault((g, cid), []).append(e)
# Which qualities each stream offers.
to_probe = [e for es in usable.values() for e in es]
with ThreadPoolExecutor(12) as ex:
    offers = {id(e): q for e, q in zip(to_probe, ex.map(lambda e: quality.probe(e["url"], headers_for(e)), to_probe))}
order = {id(e): n for es in usable.values()
         for n, (e, _) in enumerate(quality.choose([(e, offers[id(e)]) for e in es], MAX_PER_CHANNEL))}
items.sort(key=lambda x: (x[0], order.get(id(x[5]), 99)))

for _, local, _, g, cid, e, good in items:
    offer = offers.get(id(e), [])
    shown = ", ".join(f"{h}p {k}k" if h else f"{k}k" for h, k in offer)
    report.append(f"{'LK  ' if local else 'OK  ' if good else 'DEAD'} {g:18} {e['name']}  {e['url']}" + (f"  [{shown}]" if shown else ""))
    if id(e) not in order:
        continue
    count[cid] = count.get(cid, 0) + 1
    name = re.sub(r"\s*\[.*?\]", "", e["name"]).strip()
    # Streams are often named after a regional feed ("BBC Earth Czechia"): show the channel's own name.
    title = names.get(cid.split("@")[0], name)
    size = re.search(r"\(\d+[pi]\)", name)
    name = f"{title} {size.group(0)}" if size else title
    if count[cid] == 1:
        listed[g].append(title)
    # The speed the stream's lightest and best pictures need, so the app can match your connection.
    rates = [k for _, k in offer if k]
    needs = f' low-kbps="{min(rates)}" top-kbps="{max(rates)}"' if rates else ""
    lines.append(f'#EXTINF:-1 tvg-id="{cid}" tvg-logo="{logo_urls.get(cid, "")}" group-title="{g}" tile-color="{logo_colours.get(cid, logo_store.DEFAULT_COLOUR)}"{needs},{name}')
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
       "- Channels adjust their picture to your internet speed where the broadcaster offers more than one quality.",
       "- See [report.txt](report.txt) for the result of every stream tested. `LK` streams only play from a Sri Lankan connection, so they are kept without testing.",
       "- Channel list is set in [scripts/build.py](scripts/build.py)."]
open(os.path.join(os.path.dirname(OUT) or ".", "README.md"), "w", encoding="utf-8").write("\n".join(md) + "\n")
