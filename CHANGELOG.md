# 更新记录

遵循 [Semantic Versioning](https://semver.org/)：`vX.Y.Z` 是 Git tag，`Kern-vX.Y.Z.apk` 是对应 APK。

## 0.4.2 — 2026-12-30

- 固定 release 签名：构建改用 `assembleRelease`，使用 GitHub Actions Secrets 中的固定 keystore；之后版本可覆盖安装，不再每次换 debug key。
- 0.4.0/0.4.1 是临时 debug 签名，升级到 0.4.2 需最后一次卸载重装（会清本地模型/设置）；此后更新不再因签名丢数据。
- 构建流水线增加 release APK 签名校验。
- 手动回复自动学习：不选 AI 候选、自己打字发送后，输入框清空会被识别为真实回复，自动写入 RAG 风格样本；剪贴板模式下同时补 `我：...`。
- 新增键盘「发送」按钮；AI 候选改为**轻点发送、长按编辑**（点发可在设置 → 发送关闭）。长按只插入，不回采原始候选；编辑/重新输入的最终发送文本才进风格样本。微信按显式 `IME_ACTION_SEND` 尝试；App 不接受时只插入并提示。
- 拼音输入从“整串精确查词”改为音节/词格 Viterbi 整句切分：`nizaiganmane` 可出「你在干吗呢 / 你在干嘛呢」等候选；候选数从 24 收到 16 以减少渲染开销。仍是启发式，不是神经语言模型。
- README 补充 Moss `Connection refused` 的排查：服务未启动、本地代理/ VPN 把 18080 转走、或不在同一 Android 用户空间。

## 0.4.1 — 2026-12-30

- 设置页本地 API 信息拆分为 Base URL、API Key、Model 三行，每行提供独立「复制」按钮；移除合并的「复制配置」。
- 明确模型列表接口为标准 `GET /v1/models`（复数）；Base URL 仍为 `http://127.0.0.1:18080/v1`。
- 新增「回复风格」：6 个语气预设、自定义风格要求、示例对话 few-shot；默认加入平等、不讨好、不卑微、不强行暧昧的约束。
- 新增剪贴板多轮上下文：每次复制的内容按 App 累计、去重，选中候选后把“我”的回复补进去；设置页可查看/清空。
- Prompt 的人设从“聊天助理”改为“替本人直接发消息”，减少客服腔和 AI 味。
- 上下文管理新增「打开键盘时自动收集剪贴板（微信兜底）」开关，默认关闭；开启后逐条复制再重新打开键盘即可累计多条，最后点一次 AI 统一回复。

## 0.4.0 — 2026-12-30

- 品牌与代码全量改名为 **Kern**：`applicationId`/`namespace` → `com.kern.app`，Java 包、JNI、资源、日志、DB、偏好、导出文件名全部去旧名。
- 新 logo：深色底 + K monogram + 酸绿色节点；Android adaptive icon 和通知图标同步替换。
- 版本化资产改为 `Kern-vX.Y.Z.apk`，邮件/Release 标题同步改为 Kern；GitHub 仓库改名为 `kern`。
- 0.4.0 是全新包名，旧版数据/模型不迁移；旧版需卸载后重装，4B 模型重新下载，API Key 重新生成。

## 0.3.0 — 2026-12-30

- Kern新增本机 OpenAI 兼容 LLM API（仅 `127.0.0.1`）：`GET /v1/models`、`POST /v1/chat/completions`，支持 SSE 流式和非流式。
- 前台服务 + 设置页「本地 API（给 Moss）」：启动/停止、自动生成的 API Key、复制 Base URL/Key/Model 配置。
- 模型和 llama.cpp 仍只在Kern中，使用当前选中的 Qwen3-4B/1.7B GGUF；Moss 只做 API 客户端，不需要再带 Qwen3-0.6B-MNN 或 MNN。
- Kern不接管 ASR/TTS/超分；这些仍留在 Moss。

## 0.2.0 — 2026-12-30

- 新增Kern logo 与 Android adaptive icon（靛紫渐变 + 白色对话气泡 + 三点 + 金色星火）。
- 发布改用语义化版本：tag `vX.Y.Z` 才创建 Release，资产名 `Kern-vX.Y.Z.apk`；不再使用 `build-N` 和 `app-debug.apk`。
- `versionName`、`versionCode`、README、设置页版本号和本文件同步维护。

## 0.1.4 — 2026-12-30

- 设置页增加「清除全部本地数据」：模型、`reranker.onnx`、聊天快照/样本/候选组、偏好设置。
- 区分「清空学习记录」与「清除全部本地数据」；不会删除导出的 JSONL 或手动导入的原始文件。
- 清除时取消进行中的模型下载并释放已加载的 llama 会话。

## 0.1.3 — 2026-12-30

- 上下文抓取改用 `getWindows()` 选择聊天 App 的窗口，避开输入法窗口。
- 顶部状态区分「无障碍未开启」和「无上下文」；诊断页增加窗口类型/包名。
- 修复使用输入法时可能读到错误窗口、导致回复像随机的问题。

## 0.1.2 — 2026-12-29

- 接入可选 ONNX 候选重排：导入 `reranker.onnx` 后对 3 条候选打分排序。
- 新增纯 Java Bert WordPiece 分词器、免 Android 依赖的 ONNX Runtime Android 依赖；设置页新增重排导入/启用/测试。
- 模型下载与 GGUF 导入、拼音词典、无障碍抓取、候选级数据采集均保持可用。

## 0.1.1 — 2026-12-29

- 记录每次生成的 3 条候选（selected / edited / ignored）作为候选组，支持导出 `kern_generations_*.jsonl`。
- 候选组可用于训练 30M 重排器或后续 DPO。

## 0.1.0 — 2026-12-28

- 首个可用版本：Android IME、手绘键盘、拼音词典、无障碍读取聊天、本地 Qwen3（llama.cpp JNI）生成 3 条候选、插入输入框。
- 本地 SQLite 学习样本与 JSONL 导出、模型下载/导入、设置与诊断页。
