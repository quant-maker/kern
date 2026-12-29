#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Smoke-test a reranker ONNX file without torch/transformers.

Usage: python training/check_onnx.py training/smoke_rr_out/reranker.onnx
Prints the input/output contract and runs one dummy forward pass.
"""
import argparse
import numpy as np
import onnxruntime as ort


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("model")
    ap.add_argument("--seq", type=int, default=8)
    args = ap.parse_args()

    sess = ort.InferenceSession(args.model, providers=["CPUExecutionProvider"])
    inputs = sess.get_inputs()
    print("inputs:", [(i.name, i.shape, i.type) for i in inputs])

    feed = {}
    for i in inputs:
        if i.name == "input_ids":
            feed[i.name] = np.random.randint(1, 100, size=(1, args.seq), dtype=np.int64)
        elif i.name == "attention_mask":
            feed[i.name] = np.ones((1, args.seq), dtype=np.int64)
        elif i.name == "token_type_ids":
            arr = np.zeros((1, args.seq), dtype=np.int64)
            arr[0, args.seq // 2:] = 1
            feed[i.name] = arr
        else:
            raise SystemExit("unexpected ONNX input: %s" % i.name)

    out = sess.run(None, feed)
    print("outputs:", [(o.shape, o.dtype) for o in out])
    if out[0].shape[-1] != 2:
        raise SystemExit("expected 2 logits, got %s" % (out[0].shape,))
    names = [i.name for i in inputs]
    if "token_type_ids" not in names:
        print("note: this model does not expose token_type_ids input")
    else:
        print("token_type_ids input present")
    print("ONNX check OK")


if __name__ == "__main__":
    main()
