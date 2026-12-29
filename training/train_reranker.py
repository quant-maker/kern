#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Train a small Chinese encoder to rerank 轻语 reply candidates.

Input: the pair JSONL produced by prepare_reranker_data.py:
  {"context": "...", "candidate": "...", "label": 1|0, ...}

Run on Colab (T4 is enough for a 15M-30M encoder):

  !git clone https://github.com/quant-maker/qingyu-ime.git
  %cd qingyu-ime
  !pip install -r training/requirements.txt
  !python training/train_reranker.py \
      --train /content/drive/MyDrive/qingyu/data/train.jsonl \
      --val   /content/drive/MyDrive/qingyu/data/val.jsonl \
      --output-dir /content/drive/MyDrive/qingyu/reranker \
      --model hfl/chinese-lert-small --export-onnx

Default model: hfl/chinese-lert-small (~15M, Apache-2.0).
A ~30M alternative is uer/chinese_roberta_L-6_H-512 (check its license first).
"""
import argparse
import inspect
import json
import math
import os
import random

import torch
from torch.utils.data import Dataset
from transformers import (AutoModelForSequenceClassification, AutoTokenizer,
                          Trainer, TrainingArguments)


def load_jsonl(path):
    rows = []
    if not path:
        return rows
    with open(path, "r", encoding="utf-8-sig") as f:
        for line in f:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


class PairDataset(Dataset):
    def __init__(self, records, tokenizer, max_length):
        self.records = records
        self.tokenizer = tokenizer
        self.max_length = max_length

    def __len__(self):
        return len(self.records)

    def __getitem__(self, i):
        r = self.records[i]
        enc = self.tokenizer(
            r["context"], r["candidate"],
            truncation=True, max_length=self.max_length,
            padding="max_length",
        )
        item = {}
        for k in ("input_ids", "attention_mask", "token_type_ids"):
            if k in enc:
                item[k] = torch.tensor(enc[k], dtype=torch.long)
        item["labels"] = torch.tensor(int(r.get("label", 0)), dtype=torch.long)
        return item


def compute_metrics(eval_pred):
    logits, labels = eval_pred
    if isinstance(logits, tuple):
        logits = logits[0]
    logits = logits.reshape(len(labels), -1)
    # softmax probability of class 1 is > 0.5 exactly when logit1 > logit0;
    # this difference is also a good ranking score.
    scores = logits[:, 1] - logits[:, 0] if logits.shape[1] > 1 else logits[:, 0]
    preds = (scores >= 0.0).astype(int)
    metrics = {"accuracy": float((preds == labels).mean())}
    try:
        from sklearn.metrics import roc_auc_score
        if len(set(labels.tolist())) > 1:
            metrics["auc"] = float(roc_auc_score(labels, scores))
    except Exception:
        pass
    return metrics


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--train", default="training/data/train.jsonl")
    ap.add_argument("--val", default="training/data/val.jsonl")
    ap.add_argument("--output-dir", default="training/reranker-out")
    ap.add_argument("--model", default="hfl/chinese-lert-small")
    ap.add_argument("--max-length", type=int, default=512)
    ap.add_argument("--epochs", type=float, default=3.0)
    ap.add_argument("--batch-size", type=int, default=16)
    ap.add_argument("--lr", type=float, default=5e-5)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--max-train-samples", type=int, default=0,
                    help="optional cap for a quick smoke test; 0 = all")
    ap.add_argument("--export-onnx", action="store_true")
    args = ap.parse_args()

    random.seed(args.seed)
    torch.manual_seed(args.seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(args.seed)

    train_records = load_jsonl(args.train)
    val_records = load_jsonl(args.val)
    if args.max_train_samples > 0:
        train_records = train_records[:args.max_train_samples]
    if not train_records:
        raise SystemExit("no training pairs in %s" % args.train)
    print("train pairs: %d, val pairs: %d" % (len(train_records), len(val_records)))

    tokenizer = AutoTokenizer.from_pretrained(args.model)
    model = AutoModelForSequenceClassification.from_pretrained(args.model, num_labels=2)
    print("model: %s (%.1fM params)" % (args.model, sum(p.numel() for p in model.parameters()) / 1e6))

    train_ds = PairDataset(train_records, tokenizer, args.max_length)
    val_ds = PairDataset(val_records, tokenizer, args.max_length) if val_records else None

    # transformers renamed evaluation_strategy -> eval_strategy around 4.41;
    # handle both so the script works on relatively old Colab images too.
    sig = inspect.signature(TrainingArguments.__init__).parameters
    eval_kw = "eval_strategy" if "eval_strategy" in sig else "evaluation_strategy"
    has_val = val_ds is not None
    # Transformers 5 removed warmup_ratio; warmup_steps works in both 4.x and 5.x.
    steps_per_epoch = math.ceil(len(train_records) / float(args.batch_size))
    warmup_steps = max(1, int(steps_per_epoch * args.epochs * 0.1))
    training_kwargs = dict(
        output_dir=args.output_dir,
        num_train_epochs=args.epochs,
        per_device_train_batch_size=args.batch_size,
        per_device_eval_batch_size=args.batch_size,
        learning_rate=args.lr,
        weight_decay=0.01,
        warmup_steps=warmup_steps,
        logging_steps=20,
        save_strategy="epoch",
        save_total_limit=2,
        fp16=torch.cuda.is_available(),
        report_to="none",
        seed=args.seed,
    )
    training_kwargs[eval_kw] = "epoch" if has_val else "no"
    if has_val:
        training_kwargs.update(
            load_best_model_at_end=True,
            metric_for_best_model="accuracy",
            greater_is_better=True,
        )
    training_args = TrainingArguments(**training_kwargs)

    trainer_kwargs = dict(
        model=model,
        args=training_args,
        train_dataset=train_ds,
        eval_dataset=val_ds,
    )
    if has_val:
        trainer_kwargs["compute_metrics"] = compute_metrics
    trainer_sig = inspect.signature(Trainer.__init__).parameters
    if "processing_class" in trainer_sig:
        trainer_kwargs["processing_class"] = tokenizer
    else:
        trainer_kwargs["tokenizer"] = tokenizer
    trainer = Trainer(**trainer_kwargs)

    trainer.train()
    if has_val:
        print("eval:", trainer.evaluate())
    os.makedirs(args.output_dir, exist_ok=True)
    trainer.save_model(args.output_dir)
    tokenizer.save_pretrained(args.output_dir)
    print("saved model + tokenizer to %s" % args.output_dir)

    if args.export_onnx:
        onnx_path = os.path.join(args.output_dir, "reranker.onnx")
        model_to_export = trainer.model.to("cpu").eval()
        dummy = tokenizer("对方：你好\n我：你好\n候选回复：今天怎么样", "今天怎么样",
                          return_tensors="pt", truncation=True, max_length=64)
        # BERT-family models (Chinese-LERT / MiniRBT / UER) use segment ids to
        # tell context from candidate. Keep them in the exported graph.
        input_names = ["input_ids", "attention_mask"]
        inputs = [dummy["input_ids"], dummy["attention_mask"]]
        dynamic_axes = {
            "input_ids": {0: "batch", 1: "seq"},
            "attention_mask": {0: "batch", 1: "seq"},
            "logits": {0: "batch"},
        }
        if "token_type_ids" in dummy:
            input_names.append("token_type_ids")
            inputs.append(dummy["token_type_ids"])
            dynamic_axes["token_type_ids"] = {0: "batch", 1: "seq"}
        torch.onnx.export(
            model_to_export, tuple(inputs), onnx_path,
            input_names=input_names,
            output_names=["logits"],
            dynamic_axes=dynamic_axes,
            opset_version=14,
        )
        print("exported ONNX: %s (ranking score = logits[:, 1] - logits[:, 0])" % onnx_path)


if __name__ == "__main__":
    main()
