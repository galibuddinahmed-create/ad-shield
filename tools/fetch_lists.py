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
        name = re.search(r'"(\w+)"', block).group(1)
        minimum = int(re.search(r",\s*([0-9_]+),", block).group(1).replace("_", ""))
        urls = re.findall(r'"(https://[^"]+)"', block)
        yield name, minimum, urls


def count_rules(data):
    return sum(1 for line in data.decode("utf-8", "replace").splitlines() if line.strip() and not line.lstrip().startswith(("#", "!")))


def fetch(urls, minimum):
    for _ in range(3):
        for url in urls:
            try:
                data = urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "curl/8"}), timeout=90).read()
                if count_rules(data) >= minimum:
                    return url, data
            except OSError as error:
                print(f"  {url}: {error}")
        time.sleep(5)
    raise SystemExit("couldn't fetch a blocklist")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    found = list(sources())
    if len(found) != 5:
        raise SystemExit(f"expected 5 lists in Lists.kt, found {len(found)}")
    for name, minimum, urls in found:
        url, data = fetch(urls, minimum)
        packed = gzip.compress(data, 9, mtime=0)
        (OUT / f"{name}.list").write_bytes(packed)
        print(f"{name}: {len(data):,} bytes ({len(packed):,} packed) from {url}")
    (OUT / "built.txt").write_text(str(int(time.time())))


if __name__ == "__main__":
    main()
