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
- `reranker.onnx`：输入 `input_ids`、`attention_mask`；BERT 系模型（Chinese-LERT / MiniRBT / UER）还会多一个 `token_type_ids`（context=0，candidate=1），手机端 tokenizer 要按同样分段给出。输出 `logits`，排序分数用 `logits[:, 1] - logits[:, 0]`（正样本概率 > 0.5 当且仅当该差 > 0；只排序时用 `logits[:, 1]` 也等价）。

**手机端导入**：轻语设置 → 候选重排 → 导入 `reranker.onnx` → 启用。App 内置 BERT 中文词表（与 Chinese-LERT/UER/MiniRBT 相同）；Chinese-LERT 分词小写默认开，UER 需要关闭“分词时小写”。重排器可随时关闭；关闭/加载失败时 App 保持原来的候选顺序。手机会用 ONNX Runtime Android（1.23.2）执行它。

## 路线 B：QLoRA（已提供数据整理 + 训练脚本）

采用方案 1：**按 `generations` 训练 3 行目标**。`examples` 只有一条真实回复，直接做单条 SFT 会和 App 的“3 行候选”prompt 不一致，所以只用于 RAG / 重排器，不用于这版 SFT。

准备数据（在本地或 Colab 都可以，纯 CPU）：

```bash
python training/prepare_sft_data.py \
  --input   /path/to/qingyu_generations_*.jsonl \
  --examples /path/to/qingyu_training_*.jsonl \
  --out-dir training/sft_data \
  --val-ratio 0.1 --split time \
  --no-think
```

- `--examples` 可选；传了就和 App 一样，用字符 bigram 相似度取最相似的 2 条历史回复注入“我过去的回复风格”段。不传则省略该段。
- `--no-think` 只对 Qwen3-1.7B 用（追加 `/no_think`）；Qwen3-4B-Instruct-2507 不要加。
- 目标永远是 3 行：用户最终文本第一行 + 另外两条候选；不足 3 条的组会被跳过。
- 训练 prompt 的聊天记录预算默认 1200 字符（App 推理时是 1600），为了稳妥装进 2048 token 训练上下文；需要更长可以调 `--max-conv-chars` 和 `--max-length`。

Colab 训练（Free T4 推荐 Qwen3-1.7B；4B 也可以但 batch/seq 要保守）：

```bash
!git clone https://github.com/quant-maker/qingyu-ime.git
%cd qingyu-ime
!pip install -r training/requirements.txt

!python training/train_lora.py \
  --train /content/drive/MyDrive/qingyu/sft/train.jsonl \
  --val   /content/drive/MyDrive/qingyu/sft/val.jsonl \
  --model Qwen/Qwen3-1.7B \
  --output-dir /content/drive/MyDrive/qingyu/lora-1.7b
```

- 默认 4-bit NF4 QLoRA：LoRA r=16、alpha=32、lr 2e-4、2 epochs、batch 1 + grad accum 8、max_length 2048、T4 用 fp16；1.7B 较稳，4B 需要更保守或换大显存。
- 输出是 PEFT adapter。加 `--merge` 会额外用 fp16 重新加载基座并合并到 `output-dir/merged`（1.7B 在 T4 可行；4B 可能 OOM，建议在 A100/本地做合并）。
- 手机端目前只能导入 GGUF，所以合并后还需要转 GGUF。可以在同一 Colab 里用上游 llama.cpp 的转换器（本仓库为瘦身裁掉了 conversion 脚本）：

```bash
!git clone https://github.com/ggml-org/llama.cpp
%cd llama.cpp
!pip install -r requirements.txt
!python convert_hf_to_gguf.py /content/drive/MyDrive/qingyu/lora-1.7b/merged \
  --outtype q4_k_m \
  --outfile /content/drive/MyDrive/qingyu/qingyu-1.7b-q4.gguf
```

然后把 GGUF 导回手机：轻语设置 → 本地模型 → 导入 GGUF → 使用。训练/合并/ONNX 导出流程已通过仓库里的 CPU smoke test（`Training smoke (CPU)`，tiny Qwen2.5 / tiny BERT）；真实 Qwen3-1.7B QLoRA、30M 重排器与 GGUF 转换仍需在 Colab 用小子集实跑验证。

> 说明：App 当前推理 prompt 会带“我过去的回复风格”段（如果 DB 里有相似样本）。要用 LoRA 模型得到最一致的推理条件，导出时记得把 `--examples` 也提供给 `prepare_sft_data.py`；否则训练时没有该段，推理时多了该段。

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

## 训练脚本的 CI smoke test

GitHub Actions 里有一个手动 workflow `Training smoke (CPU)`（`.github/workflows/training-smoke.yml`）。它用 tiny Qwen2.5 走通 `prepare_sft_data → train_lora（含 --merge）`，用 tiny BERT 走通 `prepare_reranker_data → train_reranker（含 --export-onnx）`，不占 GPU。它还会跑 `training/check_onnx.py`，确认 ONNX 的输入/输出契约（`input_ids`/`attention_mask`，BERT 系还含 `token_type_ids`，输出 logits 形状正确）。另外用 `training/TokenizerCheck.java` 把 App 里的 Java WordPiece 分词器与 HuggingFace tokenizer 逐 ID/`token_type_ids` 对比（`hfl/chinese-lert-small` lower=true、`uer/chinese_roberta_L-6_H-512` lower=false，10 组用例），并用真实的 `hfl/chinese-lert-small`（15.1M）在样本上训练+导出 ONNX；最后用 `training/OnnxJavaCheck.java` 在 JVM 上加载这个真实 ONNX 并用 App 同一份分词器打分，验证 Android 侧同一套 ONNX Runtime Java API 的输入名、输出类型和分值提取（`ONNX JAVA OK`）。改训练脚本后可以在 Actions 页面手动跑一次，防止把数据/训练/导出流程改坏。当前该 workflow 已跑通。

## 本地自测数据转换

```bash
python training/prepare_reranker_data.py \
  --input training/sample_generations.jsonl \
  --out-dir training/sample_out \
  --val-ratio 0.34 --split time
```

样本文件里 3 个可用组 + 1 个 ignored 无 final + 1 个 pending，预期输出 11 对（3 正 8 负），train 7 / val 4。`sample_out/` 是生成物，不提交。

SFT 自测：

```bash
python training/prepare_sft_data.py \
  --input training/sample_generations.jsonl \
  --examples training/sample_examples.jsonl \
  --out-dir training/sample_sft \
  --val-ratio 0.34 --no-think
```

预期 3 个组（train 2 / val 1），目标都是 3 行；第 1 组会命中相似的风格示例（`今晚有空吗？`），带 `【我过去的回复风格】` 段和 `/no_think`。`sample_sft/` 是生成物，不提交。
