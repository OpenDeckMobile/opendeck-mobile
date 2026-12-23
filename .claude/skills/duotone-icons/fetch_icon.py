"""Gets a real icon to recolour: the largest one a website offers, or an app's store artwork.

  python fetch_icon.py https://www.youtube.com youtube.png
  python fetch_icon.py app:Twitch twitch.png
  python fetch_icon.py some/local/icon.ico out.png

Writes a 144 px square PNG, the size of a key and what the duotone code is tuned for. Needs Pillow.
"""
import io, json, re, sys, urllib.parse, urllib.request
from pathlib import Path

from PIL import Image

SIZE = 144
SMALL = 96  # a source under this comes out soft
# Some sites answer unknown clients with an error page.
UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"}


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=20) as r:
        return r.read(16 << 20)


def attributes(tag):
    return {k.lower(): a or b or c for k, a, b, c in re.findall(r"""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", tag)}


def of_site(url):
    """Addresses of every icon the page names, its web app manifest's included."""
    out = [urllib.parse.urljoin(url, p) for p in ("/apple-touch-icon.png", "/favicon.ico")]
    for tag in re.findall(r"<link\b[^>]*>", get(url).decode(errors="replace"), re.I):
        a = attributes(tag)
        rel, href = a.get("rel", "").lower(), urllib.parse.urljoin(url, a.get("href", "").replace("&amp;", "&"))
        if "icon" in rel and "mask" not in rel:
            out.append(href)
        elif rel == "manifest":
            try:
                icons = json.loads(get(href)).get("icons", [])
            except (OSError, ValueError):
                continue
            out += [urllib.parse.urljoin(href, i["src"]) for i in icons if "monochrome" not in i.get("purpose", "")]
    return out


def of_app(name):
    q = urllib.parse.urlencode({"term": name, "entity": "software", "limit": 1})
    found = json.loads(get(f"https://itunes.apple.com/search?{q}"))["results"]
    if not found:
        sys.exit(f"No app called {name}")
    print("App:", found[0]["trackName"], "by", found[0]["sellerName"])
    return [found[0]["artworkUrl512"]]


def decode(data):
    im = Image.open(io.BytesIO(data))  # an .ico opens as its largest picture
    im.load()
    return im.convert("RGBA")


def main(source, out):
    if source.startswith("app:"):
        urls = of_app(source[4:])
    elif re.match(r"https?://", source):
        urls = of_site(source)
    else:
        urls = None
    best = None
    for u in dict.fromkeys(urls or []):
        try:
            im = decode(get(u))
        except (OSError, ValueError):  # missing, or a format Pillow can't read (SVG)
            continue
        if best is None or min(im.size) > min(best.size):
            best = im
            print(f"{im.width}x{im.height}  {u}")
    if urls is None:
        best = decode(Path(source).read_bytes())
    if best is None:
        sys.exit("No readable icon there. Try app:NAME.")
    if min(best.size) < SMALL:
        print(f"Only {min(best.size)} px, it will look soft: try app:NAME.")
    side = max(best.size)
    square = Image.new("RGBA", (side, side))
    square.paste(best, ((side - best.width) // 2, (side - best.height) // 2))
    square.resize((SIZE, SIZE), Image.Resampling.LANCZOS).save(out)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(*sys.argv[1:])
