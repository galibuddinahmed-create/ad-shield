"""Fetches the blocklists that are built into the APK, so blocking works before the first update.

The addresses come from Lists.kt, the same ones the app updates from.
"""
import gzip
import re
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LISTS_KT = ROOT / "app/src/main/java/com/gahmed/adshield/Lists.kt"
OUT = ROOT / "app/src/main/assets/lists"


def sources():
    text = LISTS_KT.read_text(encoding="utf-8").split("enum class Strength(")[0]
    for block in re.split(r"^    [A-Z_]+\(\n", text, flags=re.M)[1:]:
        yield re.search(r'"(\w+)"', block).group(1), re.findall(r'"(https://[^"]+)"', block)


def fetch(urls):
    for _ in range(3):
        for url in urls:
            try:
                data = urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "curl/8"}), timeout=90).read()
                if len(data) > 1_000_000:
                    return url, data
            except OSError as error:
                print(f"  {url}: {error}")
        time.sleep(5)
    raise SystemExit("couldn't fetch a blocklist")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    found = list(sources())
    if len(found) != 3:
        raise SystemExit(f"expected 3 lists in Lists.kt, found {len(found)}")
    for name, urls in found:
        url, data = fetch(urls)
        packed = gzip.compress(data, 9, mtime=0)
        (OUT / f"{name}.list").write_bytes(packed)
        print(f"{name}: {len(data):,} bytes ({len(packed):,} packed) from {url}")
    (OUT / "built.txt").write_text(str(int(time.time())))


if __name__ == "__main__":
    main()
