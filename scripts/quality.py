"""Find out which picture qualities a stream offers and how fast an internet connection it needs."""
import re, time, urllib.request
from urllib.parse import urljoin

MAX_SEGMENT = 12_000_000


def _get(url, headers, limit, timeout=15):
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.geturl(), r.read(limit), r.headers.get("Content-Length")


def variants(text):
    """[(height, kbps)] from a master playlist, lightest first. Height is 0 when it isn't stated."""
    found = set()
    for attrs, uri in re.findall(r"#EXT-X-STREAM-INF:([^\r\n]*)[\r\n]+(?:#[^\r\n]*[\r\n]+)*([^#\s][^\r\n]*)", text):
        rate = re.search(r"(?<![A-Z-])BANDWIDTH=(\d+)", attrs)
        size = re.search(r"RESOLUTION=\d+x(\d+)", attrs)
        codecs = re.search(r'CODECS="([^"]*)"', attrs)
        if not size and codecs and not re.search(r"avc|hvc|hev|mp4v|av01|vp9", codecs.group(1)):
            continue  # sound only
        found.add((int(size.group(1)) if size else 0, int(rate.group(1)) // 1000 if rate else 0, uri.strip()))
    return sorted(found, key=lambda v: (v[1], v[0]))


def measured(url, headers, text):
    """kbps of a single-quality stream, from the size of its latest video piece."""
    pieces = re.findall(r"#EXTINF:([\d.]+)[^\r\n]*[\r\n]+(?:#[^\r\n]*[\r\n]+)*([^#\s][^\r\n]*)", text)
    if not pieces or "#EXT-X-BYTERANGE" in text:
        return 0
    seconds, uri = pieces[-1]
    _, body, length = _get(urljoin(url, uri.strip()), headers, MAX_SEGMENT, 20)
    size = int(length) if length and length.isdigit() else len(body)
    return int(size * 8 / max(float(seconds), 1) / 1000)


def probe(url, headers):
    """[(height, kbps)] on offer, lightest first; [] when unknown."""
    try:
        base, body, _ = _get(url, headers, 400_000)
        text = body.decode("utf-8", "ignore")
        found = variants(text)
        if len(found) > 1:
            return [(h, k) for h, k, _ in found]
        height = found[0][0] if found else 0
        if found:
            base, body, _ = _get(urljoin(base, found[0][2]), headers, 400_000)
            text = body.decode("utf-8", "ignore")
        rate = measured(base, headers, text)
        return [(height, rate or (found[0][1] if found else 0))] if (rate or found) else []
    except Exception:
        return []
