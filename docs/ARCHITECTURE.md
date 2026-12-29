# 架构与数据流

## 目标

做一个**真正的 Android 输入法**，在任意聊天 App 里：

1. 能像普通输入法一样打中英文；
2. 自动拿到当前聊天的上下文；
3. 用手机本地的 LLM 生成“我”的回复候选；
4. 用户点选后才插入，绝不自动发送；
5. 把（上下文，我的回复）沉淀成可导出的训练样本，形成持续学习闭环。

没有采用“悬浮窗 / 辅助功能自动点击”这类外挂形态，因为用户要的是输入法，且外挂形态在聊天 App 里权限更重、误操作风险更高。

## 模块

```
┌────────────────────────── 轻语 App 进程 ──────────────────────────┐
│                                                                    │
│  ImeService (InputMethodService)                                   │
│   ├─ KeyboardView       自绘 40 键；拼音/英文/符号/数字            │
│   ├─ PinyinEngine       assets/pinyin_dict.bin，精确拼音词典（gzip）│
│   ├─ 候选条 / AI 候选条 点选插入、换一批                          │
│   └─ ReplyEngine ──JNI── llama.cpp (libqingyu_llama.so)            │
│          ▲                    │                                     │
│          │                    └─ GGUF (Qwen3-4B/1.7B Q4_K_M)       │
│          │                                                          │
│  ChatReaderService (AccessibilityService)                          │
│   └─ 读取目标 App 当前窗口的可访问文本节点                          │
│          │                                                          │
│          ▼                                                          │
│  ChatStore (SQLite)                                                │
│   ├─ snapshots(app, ord, mine, text, ts)   最近一次会话快照         │
│   ├─ examples(app, context_json, reply, accepted, ts) 学习样本      │
│   └─ generations(context, candidates[3], selected, final, outcome) │
│                                                                    │
│  ModelManager → DownloadManager (ModelScope) / 导入 GGUF           │
│  SettingsActivity → 三步检查、模型、导出、诊断                      │
└────────────────────────────────────────────────────────────────────┘
```

### 1. 输入法

- `ImeService` 继承 `InputMethodService`，`method.xml` 注册中/英两个 subtype。
- `KeyboardView` 直接画键：4 行 QWERTY + 符号页 + 数字页。`canvas` 绘制比 40 个 Button 轻。
- 拼音输入：按键追加到 `composing`，`setComposingText` 显示；`PinyinEngine.query(pinyin)` 精确匹配（二分查找）返回 top 24；候选条最多展示 24 个；点选 `commitText` 替换 composing。词典资产故意命名为 `.bin`（内部是 gzip），因为 aapt2 会把 `.gz` 自动解压并改名成 `.tsv`，曾导致加载失败；加载时按 gzip 魔数识别。
- 英文模式直接 `commitText`；Shift 只影响下一个字母。
- “发送”键：如果编辑器声明了 `IME_ACTION_*` 就 `performEditorAction`，否则发送 Enter 键事件；是否真的发送由聊天 App 决定。用户也可以直接点 App 自己的发送按钮。
- 密码/邮箱/隐私框（`IME_FLAG_NO_PERSONALIZED_LEARNING`）会禁用 AI 生成和学习记录。

### 2. 聊天上下文（无障碍）

- `ChatReaderService` 在 `onAccessibilityEvent` 里只处理 6 个目标包名，并且只在**当前 IME 焦点就在该 App**时抓取（`App.activeImePackage` 由 `ImeService.onStartInput` 设置）。
- 遍历 `getRootInActiveWindow()` 的文本/描述节点，跳过可编辑节点（输入框本身），过滤时间戳、按钮等噪声，按遍历顺序保留最后 40 条。
- 分类“我/对方”：节点水平中心 > 屏幕宽度的 58% 视为“我”。这是启发式；不同 App 的左右留白不同。
- 保存为当前 App 的 snapshot，替换旧快照；同时把本次抓取的前 16 条写进 `debug_capture`，在设置页“诊断”里可见。
- 如果无障碍没有抓到文本（App 控件自绘/未暴露节点），用户可以复制聊天记录 → `ImeService.readClipboard()` 解析 `我：` / `对方：` 前缀，作为本次上下文。剪贴板内容不会落库。
- 安全边界：无障碍只读、只保留在进程内/本机 SQLite；不调用网络。

### 3. 生成

`PromptBuilder.build` 生成 ChatML：

```
<|im_start|>system
[角色与 5 条规则：3 行候选、口语化、30 字内、紧扣上下文、不编造]
<|im_end|>
<|im_start|>user
【聊天记录】
对方：……
我：……
……

【我过去的回复风格】
对话：对方：… / 我：…
我：……

请直接输出我现在可以发送的 3 条回复，每行一条：
<|im_end|>
<|im_start|>assistant
```

- 上下文取最近最多 14 条，总字符预算 1600；示例最多 2 条。
- `ReplyEngine` 单线程队列 → `LlamaBridge.nativeGenerate`：`n_ctx=3072`，`n_batch=512` 分块喂 prompt，`top_k=40 / top_p=0.9 / temp=0.8 / repeat_penalty=1.12`，温度采样，流式回调。
- `nativeGenerate` 做 UTF-8 边界缓冲，JNI 只把完整字符发给 Java；支持取消（原子标志 + `llama_sampler_sample` 间检查）。
- 输出解析：去掉 `<think>`、`<|im_end|>`、行首编号/引号；取 3 行。解析失败时回退为按 `|` 切分或整段。
- UI：AI 状态条（流式尾部预览）→ 3 个可点击卡片 + “换一批”。点卡片插入并记录 `accepted=1`。

### 4. 上下文组装与 RAG

`ChatStore.similarExamples`：

- 取最近 80 条 `accepted=1` 样本；
- 对当前上下文 JSON 的文本做字符 bigram Jaccard；
- 同 App 加 0.02 偏置；取相似度 > 0.05 的前 3 条；
- 取其中 2 条注入 prompt 的“过去的回复风格”。

这是零依赖的检索式“记忆”。后续可以加 ONNX 句向量（bge-small-zh 量化）提高语义召回；接口不变。

### 5. 学习闭环

手机端（现在）：

- 每次“发送”时用 `getTextBeforeCursor` 捕获最终文本，存 `examples(context_json, reply, accepted, ts)`；
- 每次点选 AI 候选时也记一条 `examples`；
- 每次生成成功时存一组 `generations(context_json, candidates_json, selected_index, final_text, outcome, ts)`：
  - 候选组刚生成时 `outcome=pending`；
  - 点选第 i 条后 `selected_index=i`、`outcome=selected`、`final_text=候选文本`；
  - 发送时若编辑框文本和选中候选不同，更新为 `outcome=edited`、`final_text=最终发送文本`；
  - 没选就换一批、切输入框或改发别的内容，记为 `outcome=ignored`；
  - 密码框/隐私框不会记录。
- 设置页可分别导出：
  - `qingyu_training_*.jsonl`：`{"app":...,"context":[{"mine":false,"text":...}],"reply":...,"accepted":true,"ts":...}`，用于 SFT/LoRA；
  - `qingyu_generations_*.jsonl`：`{"app":...,"context":[...],"candidates":["...","...","..."],"selected":0,"final":"...","outcome":"selected","ts":...}`，用于重排器/DPO（chosen = final 或 selected，rejected = 其他候选）。

电脑端（现在/规划）：

- **重排器（已提供脚本）**：`training/prepare_reranker_data.py` 把 `generations` 转成 pairwise 数据，保持同一候选组不跨 train/val；`training/train_reranker.py` 训练 15M~30M 中文编码器，默认 `hfl/chinese-lert-small`（约 15M，Apache-2.0），可换成 `uer/chinese_roberta_L-6_H-512`（约 30M，license 未声明）或 `hfl/minirbt-h288`（约 12M）。T4 可训，可导出 ONNX。
- **手机端重排（已接入，可选）**：App 用 ONNX Runtime Android 1.23.2 加载 `reranker.onnx`，内置 BERT 中文 `vocab.txt` 和纯 Java WordPiece 分词器，对 Qwen3 的 3 条候选逐条打分后重排（`logits[1]-logits[0]`）。Chinese-LERT 默认分词小写，UER 可在设置里关掉；未启用/加载失败时保持原顺序。模型由用户通过 SAF 导入，不改网络行为。
- **QLoRA（已提供脚本）**：`training/prepare_sft_data.py` 从 `generations` 生成“3 行候选”目标（选中的回复第一行 + 另外两条候选），prompt 与 App 的 ChatML/3 行指令一致，可选 `--examples` 复现 App 的 RAG 风格段；`training/train_lora.py` 做 4-bit QLoRA，输出 PEFT adapter，`--merge` 可合并为 fp16 模型，之后用 llama.cpp 转换器转 GGUF。`examples` 只用于 RAG/重排器，不做单条回复的 SFT，避免训练和推理格式不一致。
- **手机导入**：模型管理已支持导入 GGUF；后续再加上 llama.cpp LoRA adapter 加载（`llama_adapter_lora_init`），这样只需推送几十 MB 的 adapter。训练脚本与用法见 `training/README.md`。

为什么要混合：4B 模型在手机上做反向传播/优化器状态完全不可行；但“哪条回复被采纳/被改写/被忽略”是极强的偏好信号，可以在采样侧（检索示例、温度、提示词）即时使用，也可以攒够数据后做离线 LoRA 或训练重排器。当前 App 只覆盖通过轻语键盘发送的消息；使用语音/系统键盘发出的消息只能通过无障碍快照间接看到，后续可以补从快照里抽取“我”的消息来扩大语料。

### 6. 模型

- 内置两个选项，均来自 [unsloth 的 Qwen3 GGUF](https://huggingface.co/unsloth)（ModelScope 有镜像）：
  - `Qwen3-4B-Instruct-2507-Q4_K_M.gguf`（2.38GB，非 thinking，默认）；
  - `Qwen3-1.7B-Q4_K_M.gguf`（1.06GB，thinking，prompt 内加 `/no_think`）。
- 下载：Android `DownloadManager`，目的地是 App 专属外部目录 `.../files/Download/models/`，系统通知栏显示进度；完成后设置页自动刷新。
- 导入：SAF `ACTION_OPEN_DOCUMENT` 任选 `.gguf`，拷贝进 models 目录，自动出现在模型列表，可点“使用”。
- 失败/缺失：`ReplyEngine` 返回错误码，键盘上方显示“生成失败：…”；“诊断”卡片显示模型路径、加载状态、最近抓取。

### 7. 安全与风险点

- 无障碍服务配置 `packageNames` 限定 6 个包；没有全屏读屏权限。
- `canTakeScreenshot="true"` 目前没有用到，后续 OCR 兜底时使用；若不想要可以在 `accessibility_config.xml` 里关掉。
- 不自动发送；`ENTER` 只触发编辑器动作/回车。
- 剪贴板读取仅用户点“✨ AI 回复”且无快照时进行，不落库。
- 数据不加密（本机 App 私有目录 + SQLite）；如需要可加 SQLCipher，但会引入原生依赖。
- 模型/软件许可：llama.cpp MIT；Qwen3 遵循其模型许可；词典来自 jieba/pypinyin 数据（MIT 许可的项目）。

## 关键数据表

```sql
create table snapshots (
  app text not null, ord integer not null, mine integer not null,
  text text not null, ts integer not null,
  primary key(app, ord)
);
create table examples (
  id integer primary key autoincrement, app text,
  context_json text, reply text, accepted integer, ts integer
);
create table generations (
  id integer primary key autoincrement, app text,
  context_json text, candidates_json text,
  selected_index integer, final_text text, outcome text, ts integer
);
```

## 待办 / 设计决定

1. **无障碍适配**：真机需要确认微信、小红书、抖音私信、飞书、Soul 的节点结构；每个 App 可能需要自己的“消息节点 → 我/对方”规则。当前用“横坐标 > 58% 屏宽”+ 文本节点遍历。
2. **OCR 兜底**：`AccessibilityService.takeScreenshot()`（API 30+）+ ML Kit 中文文字识别。会显著增加 APK 体积和依赖，等文本节点路线确认不行再上。
3. **拼音**：精确拼音词典能满足基本输入；整句 DP / 模糊音 / 简拼后续加。当前词频来自 jieba，长尾短语会混入候选；可以在设置里加“候选数量”，或改用更干净的词频表。
4. **推理速度**：CPU 4B Q4 的 token/s 还没在 Find X10 实测；如果慢，默认切 1.7B，或尝试 `GGML_CPU_ARM_ARCH` 的 v9 微架构、Q4_0、更小 ctx。
5. **在线学习**：候选组已从 0.1.1 起落库（selected/edited/ignored + 候选文本）。30M 重排器、QLoRA 的数据准备 + Colab 训练脚本已提供，并且数据→训练→合并→ONNX 链路已通过 CPU smoke test（tiny 模型）；0.1.2 起 App 已可选加载 `reranker.onnx`（ONNX Runtime + WordPiece）对候选重排。下一步是真实模型在 Colab 实跑、DPO 脚本和真机验证。
6. **自动发送**：明确不做默认自动发送；未来可加“长按发送键 = 生成并发送”的显式选择。
