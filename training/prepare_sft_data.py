#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Build QLoRA-ready ChatML samples from Kern `generations` data.

Why generations (not examples): the App asks Qwen3 for THREE candidate lines at
inference. A generation row already has the user's chosen/edited reply plus
other candidates, so we can build an identical 3-line target.

For each usable generation row:
  prompt = SYSTEM + chat history + optional RAG style examples + instruction
           (ChatML, ending with "<|im_start|>assistant\n")
  target = chosen reply first, then up to two other candidates, one per line.

The RAG style section is built with the same bigram/Jaccard logic as the App
(ChatStore.similarExamples + PromptBuilder). It is optional: pass --examples,
otherwise the style section is omitted.
"""
import argparse
import glob
import json
import os
import random
import re
import sys

SYSTEM = (
    "你现在就是“我”本人，正在聊天软件里直接回复对方；你不是聊天助理、客服或解释器。\n"
    "要求：\n"
    "- 一次给出 3 条候选回复，每条占一行，不要编号、不要解释、不要引号。\n"
    "- 语气自然、口语化、简短，像真人发消息，通常 30 字以内。\n"
    "- 紧扣对方刚才说的内容（如果对方连发多条，把它们当成一组，先回应整体重点，不要只机械回复最后一句）；可以回应、追问或表达情绪。\n"
    "- 保持平等、像有自己生活的普通朋友；不要默认讨好、奉承、卑微或过度热情。\n"
    "- 不要主动叫“宝贝/宝宝/亲爱的”，不要强行暧昧、表白、认错或黏人；除非聊天记录或示例明确是这种关系。\n"
    "- 可以拒绝、反问或表达不同意见；不必每条都顺着对方；普通聊天不要主动升级关系。\n"
    "- 参考“我过去的回复风格”，但不要照抄；如果过去的风格与上面的平等原则冲突，以上面为准。\n"
    "- 不确定的事实不要编造。"
)


def collect_files(paths):
    files = []
    for p in paths or []:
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


def iter_rows(paths):
    for path in collect_files(paths):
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


def clip(s, n):
    s = norm(s)
    return s if len(s) <= n else s[:n] + "…"


def make_conv(msgs, max_chars):
    if not isinstance(msgs, list):
        return ""
    lines = []
    total = 0
    added = 0
    for m in reversed(msgs):
        if not isinstance(m, dict):
            continue
        text = norm(m.get("text"))
        if not text:
            continue
        line = ("我" if m.get("mine") else "对方") + "：" + clip(text, 180) + "\n"
        if total + len(line) > max_chars:
            break
        lines.append(line)
        total += len(line)
        added += 1
        if added >= 14:
            break
    return "".join(reversed(lines))


def last_messages(msgs):
    if not isinstance(msgs, list):
        return ""
    parts = []
    for m in msgs[-2:]:
        if not isinstance(m, dict):
            continue
        parts.append(("我：" if m.get("mine") else "对方：") + clip(m.get("text"), 80))
    return " / ".join(parts)


def flatten_text(msgs):
    if not isinstance(msgs, list):
        return ""
    return "\n".join(str(m.get("text", "")) for m in msgs if isinstance(m, dict))


def bigrams(text):
    t = re.sub(r"\s+", "", text or "")
    return set(t[i:i + 2] for i in range(len(t) - 1))


def jaccard(a, b):
    if not a or not b:
        return 0.0
    return len(a & b) / float(len(a | b))


def build_prompt(conv, examples, no_think):
    p = "<|im_start|>system\n" + SYSTEM + "<|im_end|>\n"
    p += "<|im_start|>user\n【聊天记录】\n" + conv

    ex = ""
    used = 0
    for e in examples:
        ctx = last_messages(e.get("context"))
        if not ctx:
            continue
        line = "对话：" + ctx + "\n我：" + clip(e.get("reply"), 120) + "\n"
        if len(ex) + len(line) > 500:
            break
        ex += line
        used += 1
        if used >= 2:
            break
    if ex:
        p += "\n【我过去的回复风格】\n" + ex

    p += "\n请直接输出我现在可以发送的 3 条回复，每行一条："
    if no_think:
        p += "\n/no_think"
    p += "<|im_end|>\n<|im_start|>assistant\n"
    return p


def target_for(row):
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
            return None
    elif outcome == "ignored":
        if not final:
            return None
        positive = final
    else:
        return None

    negatives = [c for c in candidates if c != positive]
    if len(negatives) < 2:
        # keep the 3-line target shape; a 1/2-line sample would teach the
        # model to stop early at inference time.
        return None
    return positive + "\n" + "\n".join(negatives[:2])


def prepare_examples(paths):
    pool = []
    if not paths:
        return pool
    for _, row in iter_rows(paths):
        if not row.get("accepted", True):
            continue
        ctx = row.get("context")
        if not isinstance(ctx, list) or not ctx:
            continue
        reply = norm(row.get("reply"))
        if not reply:
            continue
        pool.append({
            "app": row.get("app", ""),
            "ts": row.get("ts", 0) or 0,
            "context": ctx,
            "reply": reply,
            "bigrams": bigrams(flatten_text(ctx)),
        })
    pool.sort(key=lambda e: e.get("ts", 0))
    return pool


def rag_select(pool, row_context, app, row_ts):
    q = bigrams(flatten_text(row_context))
    # App uses the most recent 80 accepted examples; training uses examples
    # that existed before this generation to avoid future leakage.
    candidates = [e for e in pool if not e["ts"] or not row_ts or e["ts"] < row_ts]
    candidates = candidates[-80:]
    scored = []
    for e in candidates:
        s = jaccard(q, e["bigrams"])
        if e.get("app") == app:
            s += 0.02
        scored.append((s, e))
    scored.sort(key=lambda x: x[0], reverse=True)
    return [e for s, e in scored if s > 0.05][:2]


def write_jsonl(path, rows):
    with open(path, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--input", nargs="+", required=True, help="generations JSONL files/directories")
    ap.add_argument("--examples", nargs="+", default=None, help="optional examples JSONL for RAG style section")
    ap.add_argument("--out-dir", default="training/sft_data")
    ap.add_argument("--val-ratio", type=float, default=0.1)
    ap.add_argument("--split", choices=["time", "random"], default="time")
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--max-conv-chars", type=int, default=1200,
                    help="chat-history character budget (App uses 1600; lower here to fit 2k training ctx)")
    ap.add_argument("--no-think", action="store_true", help="append /no_think (Qwen3-1.7B)")
    args = ap.parse_args()

    example_pool = prepare_examples(args.examples)
    groups = []
    for group_id, row in iter_rows(args.input):
        conv = make_conv(row.get("context"), args.max_conv_chars)
        if not conv:
            continue
        target = target_for(row)
        if not target:
            continue
        style = rag_select(example_pool, row.get("context"), row.get("app", ""), row.get("ts", 0) or 0)
        prompt = build_prompt(conv, style, args.no_think)
        groups.append({
            "id": group_id,
            "ts": row.get("ts", 0) or 0,
            "sample": {
                "group": group_id,
                "app": row.get("app", ""),
                "prompt": prompt,
                "target": target,
                "outcome": row.get("outcome"),
                "ts": row.get("ts", 0),
            },
        })

    if not groups:
        print("no usable generations (need 3 candidates and a chosen final reply)")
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

    train = [g["sample"] for g in train_groups]
    val = [g["sample"] for g in val_groups]
    os.makedirs(args.out_dir, exist_ok=True)
    write_jsonl(os.path.join(args.out_dir, "train.jsonl"), train)
    write_jsonl(os.path.join(args.out_dir, "val.jsonl"), val)

    print("groups: %d (train %d / val %d)" % (len(groups), len(train_groups), len(val_groups)))
    print("style examples available: %d" % len(example_pool))
    print("target shape: positive + 2 negatives (3 lines)")
    print("wrote %s" % args.out_dir)


if __name__ == "__main__":
    main()
