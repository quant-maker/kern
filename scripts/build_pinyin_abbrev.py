"""Build a bounded initials index from Kern's existing full-pinyin dictionary."""
import collections
import functools
import gzip
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[1] / "android/app/src/main/assets"


def build():
    with gzip.open(ASSETS / "pinyin_dict.bin", "rt", encoding="utf-8") as source:
        rows = [(py, word, int(freq)) for py, word, freq in
                (line.rstrip().split("\t") for line in source)]
    syllables = {py for py, word, _ in rows if len(word) == 1 and
                 py not in {"n", "m", "ng", "hm", "hng"} and
                 (len(py) > 1 or py in "aeiou")}

    @functools.lru_cache(maxsize=400000)
    def initials(py, count):
        if count == 0:
            return "" if not py else None
        for length in range(min(6, len(py)), 0, -1):
            if py[:length] not in syllables:
                continue
            rest = initials(py[length:], count - 1)
            if rest is not None:
                return py[0] + rest
        return None

    index = collections.defaultdict(dict)
    for py, word, freq in rows:
        if not 2 <= len(word) <= 6 or freq < 20:
            continue
        key = initials(py, len(word))
        if key:
            index[key][word] = max(freq, index[key].get(word, 0))
    count = 0
    with (ASSETS / "pinyin_abbrev.bin").open("wb") as raw:
        with gzip.GzipFile(fileobj=raw, mode="wb", mtime=0, filename="") as compressed:
            for key in sorted(index):
                for word, freq in sorted(index[key].items(), key=lambda x: (-x[1], x[0]))[:12]:
                    compressed.write(f"{key}\t{word}\t{freq}\n".encode())
                    count += 1
    print(f"Built {len(index)} initials / {count} candidates")


if __name__ == "__main__":
    build()
