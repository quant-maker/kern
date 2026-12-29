# 训练闭环

App 已经能把两类数据导出成 JSONL：

- **样本** `qingyu_training_*.jsonl`：`context + reply`，适合做 SFT / LoRA；
- **候选组** `qingyu_generations_*.jsonl`：`context + candidates[3] + selected + final + outcome`，适合训练 30M 重排器或 DPO。

导出位置：手机「轻语」设置 → 持续学习 → **导出样本** / **导出候选组**。

> 这些文件包含真实聊天内容。上传到 Colab/Drive 前请先脱敏（手机号、地址、人名、账号等）。训练脚本本身不联网上传数据；联网只发生在你手动上传文件和下载模型时。

## 路线 A：30M 重排器（已提供脚本）

先把候选组转成 pairwise 数据：

```bash
python training/prepare_reranker_data.py \
  --input /path/to/qingyu_generations_*.jsonl \
  --out-dir training/data \
  --val-ratio 0.1 --split time
```

规则：

- `outcome=selected` / `edited`：最终文本（或选中的候选）作为正样本，其余候选作为负样本；
- `outcome=ignored` 且 `final` 非空：用户手打的最终文本作为正样本，所有候选作为负样本（强偏好信号）；
- `pending`、`ignored` 且没有 `final`：跳过；
- 按“一次生成”分组切分 train/val，避免同一组候选泄漏到两边；
- 默认按时间切分，验证集是最近 10% 的候选组。

Colab 上训练（Free T4 足够）：

```bash
!git clone https://github.com/quant-maker/qingyu-ime.git
%cd qingyu-ime
!pip install -r training/requirements.txt

!python training/train_reranker.py \
  --train /content/drive/MyDrive/qingyu/data/train.jsonl \
  --val   /content/drive/MyDrive/qingyu/data/val.jsonl \
  --output-dir /content/drive/MyDrive/qingyu/reranker \
  --model hfl/chinese-lert-small \
  --export-onnx
```

- 默认 `hfl/chinese-lert-small`：约 15M 参数，中文 ELECTRA 系，Apache-2.0，T4 上几秒一个 step。
- 如果你坚持要接近 30M：`--model uer/chinese_roberta_L-6_H-512`（约 29.7M，输入 512 token 的 RoBERTa-6 层）。它的模型卡片没声明 license，分发前自行确认；也可以换成 `hfl/minirbt-h288`（约 12M，Apache-2.0）。
- 结论：**0.03B 重排器足够了；甚至 15M 就够。** 这个任务只需要判断“这条候选是否像我/是否该被选中”，不需要生成知识。

输出目录里会有：

- `pytorch_model.bin` / `config.json` / tokenizer 文件：以后继续训练或导出；
- `reranker.onnx`：输入 `input_ids`、`attention_mask`，输出 `logits`；排序分数用 `logits[:, 1] - logits[:, 0]`（正样本概率 > 0.5 当且仅当该差 > 0；只排序时用 `logits[:, 1]` 也等价）。

**还没做的手机端衔接**：App 需要加载 ONNX 模型 + 实现 BERT WordPiece 分词，然后对 Qwen3 生成的 3 条候选逐条打分并重排。这是下一步；训练脚本和 ONNX 先就绪。

## 路线 B：QLoRA（下一步，先不对齐完成）

QLoRA 的技术路线是可行的：

- Free T4 16GB：Qwen3-1.7B 4-bit QLoRA 比较稳；4B 也可以但 batch/seq 要保守；
- 产物是几十到几百 MB 的 adapter，或者合并后转 GGUF；
- 现在 App 的 prompt 是 **一次输出 3 行候选**，而 `examples` 里只有一条真实回复。直接拿 examples 做单条 SFT 会训练和推理 prompt 格式不一致。因此在写训练脚本前要先定：

  1. **按 `generations` 训练 3 行目标**（正样本放第一行 + 另外两条候选），与当前 App prompt 完全一致；
  2. 或者把 App 改成“单条回复模式”，一次生成 3 条（更慢，且需要改 JNI/共享 prompt cache）。

目前倾向方案 1。等这个格式定了再写 QLoRA / DPO 脚本，避免训出一个和 App 对不上的模型。

## 数据格式

`examples` 一行：

```json
{"app":"com.tencent.mm","context":[{"mine":false,"text":"今晚有空吗？"}],"reply":"有啊，怎么了","accepted":true,"ts":1767000000000}
```

`generations` 一行：

```json
{"app":"com.tencent.mm","context":[{"mine":false,"text":"今晚有空吗？"}],"candidates":["可以，几点？","我看看安排","今晚可能不行"],"selected":0,"final":"可以，几点？","outcome":"selected","ts":1767000000000}
```

`outcome` 取值：

- `pending`：刚生成，用户还没操作；
- `selected`：点了某条候选并原样发送；
- `edited`：点了候选，但发送前改过文本；
- `ignored`：没选候选（换一批/切输入框）或直接手打发送；`final` 可能是手打文本或 `null`。

## 本地自测数据转换

```bash
python training/prepare_reranker_data.py \
  --input training/sample_generations.jsonl \
  --out-dir training/sample_out \
  --val-ratio 0.34 --split time
```

样本文件里 3 个可用组 + 1 个 ignored 无 final + 1 个 pending，预期输出 11 对（3 正 8 负），train 7 / val 4。`sample_out/` 是生成物，不提交。
