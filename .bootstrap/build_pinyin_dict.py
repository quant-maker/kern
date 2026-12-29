# -*- coding: utf-8 -*-
"""Build a compact pinyin -> word dictionary for the IME from jieba + pypinyin."""
import os, sys, gzip, re, json

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, ".bootstrap", "pylibs"))

import jieba  # noqa: E402
from pypinyin import lazy_pinyin, Style  # noqa: E402
from pypinyin.phrases_dict import phrases_dict  # noqa: E402

CJK = re.compile(r"^[\u4e00-\u9fff]+$")
OUT = os.path.join(ROOT, "android", "app", "src", "main", "assets", "pinyin_dict.tsv.gz")
CAP_PER_PINYIN = 24


def norm(word):
    try:
        parts = lazy_pinyin(word, style=Style.NORMAL)
    except Exception:
        return None
    py = "".join(parts)
    if not py or not all("a" <= c <= "z" for c in py):
        return None
    return py


def main():
    entries = {}
    jieba_dict = os.path.join(os.path.dirname(jieba.__file__), "dict.txt")
    n_lines = 0
    with open(jieba_dict, encoding="utf-8") as f:
        for line in f:
            parts = line.strip().split(" ")
            if len(parts) < 2:
                continue
            word, freq = parts[0], int(parts[1])
            n_lines += 1
            if not (1 <= len(word) <= 6) or not CJK.match(word):
                continue
            py = norm(word)
            if not py or len(py) > 32:
                continue
            key = (py, word)
            if entries.get(key, 0) < freq:
                entries[key] = freq
    print("jieba lines", n_lines, "unique entries", len(entries))

    added_phrases = 0
    for word, pys in phrases_dict.items():
        if not (1 <= len(word) <= 6) or not CJK.match(word):
            continue
        py = norm(word)
        if not py or len(py) > 32:
            continue
        key = (py, word)
        if key not in entries:
            entries[key] = 1
            added_phrases += 1
    print("added pypinyin phrases", added_phrases)

    # group by pinyin, cap per group
    by_py = {}
    for (py, word), freq in entries.items():
        by_py.setdefault(py, []).append((freq, word))
    rows = []
    phrase_keys = set()
    for word in phrases_dict:
        py = norm(word)
        if py:
            phrase_keys.add((py, word))
    for py, items in by_py.items():
        items.sort(key=lambda x: (-x[0], x[1]))
        for freq, word in items[:CAP_PER_PINYIN]:
            # keep frequent words plus all pypinyin phrase-dict entries, which
            # carry reliable multi-syllable phrases (e.g. 你好吗) at low freq
            if freq >= 2 or (py, word) in phrase_keys:
                rows.append((py, word, freq))
    rows.sort(key=lambda r: (r[0], -r[2], r[1]))
    print("rows", len(rows), "pinyin groups", len(by_py))

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with gzip.GzipFile(OUT, "wb", mtime=0) as gz:
        for py, word, freq in rows:
            gz.write(("%s\t%s\t%d\n" % (py, word, freq)).encode("utf-8"))
    print("wrote", OUT, os.path.getsize(OUT) // 1024, "KB")
    # quick checks
    for probe in ["nihao", "woaini", "jintian", "chifan", "lv", "hangzhou"]:
        hits = [(w, f) for (py, w, f) in rows if py.startswith(probe)][:6]
        print(probe, hits)


if __name__ == "__main__":
    main()
