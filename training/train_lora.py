#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""QLoRA SFT for 轻语.

Input: `training/sft_data/train.jsonl` + `val.jsonl` produced by
`prepare_sft_data.py`. Each row has `prompt` (ChatML ending in the assistant
header) and `target` (3 candidate lines, the chosen reply first).

Colab (Free T4; Qwen3-1.7B recommended, 4B is possible but tight):

  !git clone https://github.com/quant-maker/qingyu-ime.git
  %cd qingyu-ime
  !pip install -r training/requirements.txt
  !python training/train_lora.py \
      --train /content/drive/MyDrive/qingyu/sft/train.jsonl \
      --val   /content/drive/MyDrive/qingyu/sft/val.jsonl \
      --model Qwen/Qwen3-1.7B \
      --output-dir /content/drive/MyDrive/qingyu/lora-1.7b

For Qwen3-1.7B add `--no-think` to prepare_sft_data (it appends /no_think).
Qwen3-4B-Instruct-2507 does not need /no_think.

Output is a PEFT adapter. `--merge` additionally loads the base model in fp16
and merges the adapter, producing a directory that can be converted to GGUF
with llama.cpp's convert_hf_to_gguf.py (see training/README.md).
"""
import argparse
import gc
import inspect
import json
import math
import os
import random

import torch
from torch.utils.data import Dataset
from transformers import (AutoModelForCausalLM, AutoTokenizer, BitsAndBytesConfig,
                          Trainer, TrainingArguments)
from peft import LoraConfig, PeftModel, get_peft_model, prepare_model_for_kbit_training


def load_jsonl(path):
    rows = []
    if not path or not os.path.isfile(path):
        return rows
    with open(path, "r", encoding="utf-8-sig") as f:
        for line in f:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


class FeatureDataset(Dataset):
    def __init__(self, features):
        self.features = features

    def __len__(self):
        return len(self.features)

    def __getitem__(self, i):
        f = self.features[i]
        return {
            "input_ids": torch.tensor(f["input_ids"], dtype=torch.long),
            "labels": torch.tensor(f["labels"], dtype=torch.long),
            "attention_mask": torch.ones(len(f["input_ids"]), dtype=torch.long),
        }


class PadCollator:
    def __init__(self, pad_id):
        self.pad_id = pad_id

    def __call__(self, batch):
        max_len = max(len(x["input_ids"]) for x in batch)
        input_ids = torch.full((len(batch), max_len), self.pad_id, dtype=torch.long)
        labels = torch.full((len(batch), max_len), -100, dtype=torch.long)
        attention = torch.zeros((len(batch), max_len), dtype=torch.long)
        for i, x in enumerate(batch):
            n = len(x["input_ids"])
            input_ids[i, :n] = x["input_ids"]
            labels[i, :n] = x["labels"]
            attention[i, :n] = 1
        return {"input_ids": input_ids, "labels": labels, "attention_mask": attention}


def build_features(records, tokenizer, max_length):
    feats = []
    skipped = 0
    for r in records:
        prompt = r.get("prompt")
        target = r.get("target")
        if not prompt or not target:
            skipped += 1
            continue
        p_ids = tokenizer(prompt, add_special_tokens=False)["input_ids"]
        t_ids = tokenizer(target + "<|im_end|>\n", add_special_tokens=False)["input_ids"]
        if len(p_ids) + len(t_ids) > max_length:
            skipped += 1
            continue
        feats.append({
            "input_ids": p_ids + t_ids,
            "labels": [-100] * len(p_ids) + t_ids,
        })
    return feats, skipped


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--train", default="training/sft_data/train.jsonl")
    ap.add_argument("--val", default="training/sft_data/val.jsonl")
    ap.add_argument("--output-dir", default="training/lora-out")
    ap.add_argument("--model", default="Qwen/Qwen3-1.7B")
    ap.add_argument("--max-length", type=int, default=2048)
    ap.add_argument("--epochs", type=float, default=2.0)
    ap.add_argument("--batch-size", type=int, default=1)
    ap.add_argument("--grad-accum", type=int, default=8)
    ap.add_argument("--lr", type=float, default=2e-4)
    ap.add_argument("--lora-r", type=int, default=16)
    ap.add_argument("--lora-alpha", type=int, default=32)
    ap.add_argument("--lora-dropout", type=float, default=0.05)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--max-train-samples", type=int, default=0)
    ap.add_argument("--merge", action="store_true", help="also merge adapter into base (extra GPU RAM; 1.7B on T4)")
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
        raise SystemExit("no training samples in %s" % args.train)

    tokenizer = AutoTokenizer.from_pretrained(args.model)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token
    pad_id = tokenizer.pad_token_id

    train_feats, skipped = build_features(train_records, tokenizer, args.max_length)
    val_feats, skipped_val = build_features(val_records, tokenizer, args.max_length)
    if not train_feats:
        raise SystemExit("all training samples were longer than max_length=%d" % args.max_length)
    print("train=%d (skipped %d too long), val=%d (skipped %d)" % (
        len(train_feats), skipped, len(val_feats), skipped_val))

    use_cuda = torch.cuda.is_available()
    bnb = None
    if use_cuda:
        bnb = BitsAndBytesConfig(
            load_in_4bit=True,
            bnb_4bit_quant_type="nf4",
            bnb_4bit_compute_dtype=torch.float16,
            bnb_4bit_use_double_quant=True,
        )
    model = AutoModelForCausalLM.from_pretrained(
        args.model,
        quantization_config=bnb,
        device_map="auto" if use_cuda else None,
        torch_dtype=torch.float16 if use_cuda else torch.float32,
    )
    if use_cuda:
        model = prepare_model_for_kbit_training(model)
    model.config.use_cache = False
    lora = LoraConfig(
        r=args.lora_r,
        lora_alpha=args.lora_alpha,
        lora_dropout=args.lora_dropout,
        bias="none",
        task_type="CAUSAL_LM",
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj",
                        "gate_proj", "up_proj", "down_proj"],
    )
    model = get_peft_model(model, lora)
    trainable = sum(p.numel() for p in model.parameters() if p.requires_grad)
    total = sum(p.numel() for p in model.parameters())
    print("trainable params: %.3fM / %.1fM" % (trainable / 1e6, total / 1e6))

    sig = inspect.signature(TrainingArguments.__init__).parameters
    eval_kw = "eval_strategy" if "eval_strategy" in sig else "evaluation_strategy"
    has_val = len(val_feats) > 0
    # Transformers 5 removed warmup_ratio; warmup_steps works in both 4.x and 5.x.
    steps_per_epoch = math.ceil(len(train_feats) / float(args.batch_size * args.grad_accum))
    warmup_steps = max(1, int(steps_per_epoch * args.epochs * 0.03))
    training_kwargs = dict(
        output_dir=args.output_dir,
        num_train_epochs=args.epochs,
        per_device_train_batch_size=args.batch_size,
        per_device_eval_batch_size=args.batch_size,
        gradient_accumulation_steps=args.grad_accum,
        learning_rate=args.lr,
        weight_decay=0.001,
        warmup_steps=warmup_steps,
        lr_scheduler_type="cosine",
        logging_steps=5,
        save_strategy="epoch",
        save_total_limit=2,
        fp16=use_cuda,
        optim="paged_adamw_8bit" if use_cuda else "adamw_torch",
        report_to="none",
        dataloader_num_workers=0,
        seed=args.seed,
    )
    training_kwargs[eval_kw] = "epoch" if has_val else "no"
    training_args = TrainingArguments(**training_kwargs)

    trainer_kwargs = dict(
        model=model,
        args=training_args,
        train_dataset=FeatureDataset(train_feats),
        eval_dataset=FeatureDataset(val_feats) if has_val else None,
        data_collator=PadCollator(pad_id),
    )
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
    print("saved LoRA adapter to %s" % args.output_dir)

    if args.merge:
        print("merging adapter into base (fp16) ...")
        del trainer
        gc.collect()
        if use_cuda:
            torch.cuda.empty_cache()
        base = AutoModelForCausalLM.from_pretrained(
            args.model,
            torch_dtype=torch.float16 if use_cuda else torch.float32,
            device_map="auto" if use_cuda else None,
        )
        merged = PeftModel.from_pretrained(base, args.output_dir)
        merged = merged.merge_and_unload()
        merged_dir = os.path.join(args.output_dir, "merged")
        merged.save_pretrained(merged_dir)
        tokenizer.save_pretrained(merged_dir)
        print("saved merged fp16 model to %s" % merged_dir)


if __name__ == "__main__":
    main()
