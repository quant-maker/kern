#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Convert 轻语's `qingyu_generations_*.jsonl` into pairwise reranker data.

A generation row contains:
  context: [{"mine": bool, "text": str}, ...]
  candidates: [str, str, str]
  selected: int      (index of the clicked candidate, -1 if none)
  final: str | null  (what was actually sent, if known)
  outcome: "selected" | "edited" | "ignored" | "pending"

For each usable row:
  - selected/edited: final (or the selected candidate) is the positive;
  - ignored + final: the manually typed final is the positive;
  - pending / ignored without final / no candidates: skipped.

Output is flat pairs for a binary sequence classifier:
  {"group": "...", "app": "...", "context": "...", "candidate": "...",
   "label": 1|0, "outcome": "..."}
Groups (one original generation row) are kept together in train or val to
avoid leakage.
"""
import argparse
import glob
import json
import os
import random
import sys


def collect_files(paths):
    files = []
    for p in paths:
        if os.path.isdir(p):
            files.extend(sorted(glob.glob(os.path.join(p, "**", "*.jsonl"), recursive=True)))
        else:
            matches = sorted(glob.glob(p))
            files.extend(matches if matches else [p])
    seen = set()
    out = []
    for f in files:
        if f not in seen:
            seen.add(f)
            out.append(f)
    return out


def iter_rows(files):
    for path in files:
        if not os.path.isfile(path):
            print("skip missing: %s" % path, file=sys.stderr)
            continue
        with open(path, "r", encoding="utf-8-sig") as f:
            for lineno, line in enumerate(f, 1):
                line = line.strip()
                if not line:
                    continue
                try:
                    row = json.loads(line)
                except Exception as e:
                    print("skip bad json %s:%d: %s" % (path, lineno, e), file=sys.stderr)
                    continue
                if isinstance(row, dict):
                    yield "%s:%d" % (os.path.basename(path), lineno), row


def norm(s):
    return " ".join(str(s or "").split())


def make_context(msgs, max_chars):
    if not isinstance(msgs, list):
        return ""
    lines = []
    for m in msgs[-14:]:
        if not isinstance(m, dict):
            continue
        text = norm(m.get("text"))
        if not text:
            continue
        if len(text) > 200:
            text = text[:200] + "…"
        lines.append(("我：" if m.get("mine") else "对方：") + text)
    text = "\n".join(lines)
    if len(text) > max_chars:
        text = text[-max_chars:]
    return text


def pairs_for_row(row, context, max_negatives):
    outcome = row.get("outcome")
    candidates = []
    for c in (row.get("candidates") or []):
        c = norm(c)
        if c and c not in candidates:
            candidates.append(c)
    final = norm(row.get("final"))
    try:
        selected = int(row.get("selected", -1))
    except Exception:
        selected = -1

    if outcome in ("selected", "edited"):
        positive = final
        if not positive and 0 <= selected < len(candidates):
            positive = candidates[selected]
        if not positive:
            return []
    elif outcome == "ignored":
        # A manual message sent while candidate cards were open is a strong
        # positive and all shown candidates are negatives.
        if not final:
            return []
        positive = final
    else:
        return []

    negatives = []
    for c in candidates:
        if c != positive and c not in negatives:
            negatives.append(c)
    negatives = negatives[:max_negatives]
    if not negatives:
        return []

    base = {
        "group": row.get("_group"),
        "app": row.get("app", ""),
        "context": context,
        "outcome": outcome,
        "ts": row.get("ts", 0),
    }
    out = []
    for cand, label in [(positive, 1)] + [(c, 0) for c in negatives]:
        item = dict(base)
        item["candidate"] = cand
        item["label"] = label
        out.append(item)
    return out


def write_jsonl(path, rows):
    with open(path, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--input", nargs="+", required=True,
                    help="generations JSONL file(s), or directories containing them")
    ap.add_argument("--out-dir", default="training/data")
    ap.add_argument("--val-ratio", type=float, default=0.1)
    ap.add_argument("--split", choices=["time", "random"], default="time")
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--max-negatives", type=int, default=4)
    ap.add_argument("--max-context-chars", type=int, default=600)
    args = ap.parse_args()

    files = collect_files(args.input)
    groups = []
    for group_id, row in iter_rows(files):
        row["_group"] = group_id
        context = make_context(row.get("context"), args.max_context_chars)
        if not context:
            continue
        pairs = pairs_for_row(row, context, args.max_negatives)
        if not pairs:
            continue
        groups.append({
            "id": group_id,
            "ts": row.get("ts", 0) or 0,
            "pairs": pairs,
        })

    if not groups:
        print("no usable groups (need outcome selected/edited/ignored+final, facts, candidates)")
        sys.exit(1)

    val_ratio = max(0.0, min(0.5, args.val_ratio))
    n_val = 0
    if val_ratio > 0 and len(groups) > 1:
        n_val = int(round(len(groups) * val_ratio))
        n_val = max(1, min(n_val, len(groups) - 1))

    if args.split == "random":
        rng = random.Random(args.seed)
        rng.shuffle(groups)
        val_groups = groups[:n_val]
        train_groups = groups[n_val:]
    else:
        groups.sort(key=lambda g: (g["ts"], g["id"]))
        val_groups = groups[-n_val:] if n_val else []
        train_groups = groups[:-n_val] if n_val else groups

    train = [p for g in train_groups for p in g["pairs"]]
    val = [p for g in val_groups for p in g["pairs"]]
    os.makedirs(args.out_dir, exist_ok=True)
    write_jsonl(os.path.join(args.out_dir, "train.jsonl"), train)
    write_jsonl(os.path.join(args.out_dir, "val.jsonl"), val)

    print("files: %d" % len(files))
    print("usable groups: %d (train %d / val %d)" % (len(groups), len(train_groups), len(val_groups)))
    print("pairs: %d (train %d / val %d)" % (len(train) + len(val), len(train), len(val)))
    print("positives: %d, negatives: %d" % (
        sum(1 for r in train + val if r["label"] == 1),
        sum(1 for r in train + val if r["label"] == 0)))
    print("outcomes:", {k: sum(1 for r in train + val if r["outcome"] == k and r["label"] == 1)
                        for k in ("selected", "edited", "ignored")})
    print("wrote %s" % args.out_dir)


if __name__ == "__main__":
    main()
