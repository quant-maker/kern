# Kern · 本地 AI

<p align="center"><img src="docs/logo.svg" alt="Kern：本地 AI" width="420"></p>

一个从本地 AI 输入法开始、正在变成可被其他 App 调用的本地 LLM 引擎。Android 版本读取当前聊天窗口，默认用手机上的 Qwen3 生成 3 条“像我”的回复，轻点发送、长按编辑。也可显式启用第三方 OpenAI 兼容 API；启用后，回复所需的上下文和风格样本会发往所配置的服务。

> 0.6.0 增加会话隔离、上下文查看编辑、API 服务商预设与配置记忆，以及样本导出预览，详见 [CHANGELOG](CHANGELOG.md)。

> 0.4.0 起包名改为 `com.kern.app`，旧版不兼容覆盖升级；请先卸载旧版再安装 Kern，本地模型需重新下载，API Key 会重新生成。
>
> 0.4.2 起使用固定 release keystore 签名，之后可以直接覆盖升级。0.4.0/0.4.1 是临时 debug key 签名，升级到 0.4.2 需要最后一次卸载重装；这一步会清本地模型和设置。

> APK 由 GitHub Actions 构建。在仓库 **Releases** 页面下载最新版本的 `Kern-vX.Y.Z.apk`。发布使用 `vX.Y.Z` tag，不再使用 build 编号或 `app-debug.apk`。

## 当前源码能力

- 中文拼音输入（自建 34.5 万词条的轻量词典）+ 英文输入 + 符号/数字面板
- 整句拼音：支持连写多音节，如 `nizaiganmane` →「你在干吗呢 / 你在干嘛呢」；不再要求一次只输入一个完整词
- 简拼和未完成音节候选：`hhhh` →「哈哈哈哈」、`nh` 可选「你好」；连续输入时自动补全末尾音节，拼错时保留可转换前缀
- 无障碍服务自动读取当前聊天窗口（微信、QQ、小红书、抖音、飞书、Soul）
- 本地 Qwen3 推理（llama.cpp，JNI；arm64 CPU，Q4_K_M）
- 一次生成 3 条候选；**轻点即发送**、**长按放入聊天输入框编辑**；不增加候选确认按钮
- **回复风格**：默认平等自然，不刻意讨好；可选 6 个语气预设（自然/克制/直接/幽默/温柔/正式），也能写自定义风格要求或粘贴示例对话，让模型从示例里推断口吻
- 打开键盘自动生成（可在设置里关）
- 没读到聊天记录时，点键盘上下文条 → 导入剪贴板 → 核对说话人后保存，再生成
- 会话隔离：快照、导入内容和自动检索的历史回复都按独立会话 ID 存；新聊天不使用旧版 App 级缓存
- 上下文条可查看/编辑：显示原文、来源、最近实际请求和已学习的最终回复；支持清空、恢复抓取或明确选择已有会话继续
- 手动回复自动学习：不选候选自己打字、或长按候选编辑后发送，输入框清空会把**最终发送文本**识别为真实回复，自动进入 RAG 风格样本；不需要专门去设置里写风格示例
- 发送：AI 候选轻点发送、长按编辑；自己输入可用键盘右下角发送键或原 App 发送按钮。编辑器动作无效时尝试当前草稿旁的发送控件，失败保留文本
- 第三方 API：设置 → **第三方 API**，填写 HTTPS Base URL、API Key、Model，勾选使用并保存；关闭后切回本地模型
- 分级设置：首页只展示分类，详细配置进入对应页面
- 本地学习数据采集：发送/采纳样本（上下文 → 我的回复）+ 候选组（3 条候选的选中/改写/忽略），分别导出 JSONL，供电脑上做 LoRA 微调或重排器训练
- 训练闭环脚手架：`training/` 提供候选组→pairwise 数据、30M 重排器训练脚本、`generations`→3 行 SFT 数据 + QLoRA 脚本
- 模型管理：ModelScope 国内直连下载（Qwen3-4B-Instruct-2507 / Qwen3-1.7B），也支持导入 GGUF
- **可选候选重排**：导入 `reranker.onnx` 后，3 条 AI 候选会先经过 30M 级 ONNX 重排器打分再排序（不导入则保持原顺序）
- 密码框/隐私输入框自动禁用 AI 生成和记录
- **本地 API（给 Moss）**：Kern 作为本地推理引擎，设置里可启动本机 OpenAI 兼容 API（默认 `http://127.0.0.1:18080/v1`，随机 API Key），Moss 直接填 Base URL/Key/Model 调用；模型和 llama.cpp 仍只留在 Kern
- 一键清除全部本地数据：模型、`reranker.onnx`、聊天快照/样本/候选组、全部设置；不会删除你导出的 JSONL 或手动导入的原始文件

## 安装与首次设置

1. 从 Releases 下载最新 `Kern-vX.Y.Z.apk` 安装（需要允许该来源安装）。
2. 打开「Kern」：
   - 进入 **启用与权限**，① 点“输入法设置”→ 启用“Kern输入法”
   - ② 点“选择输入法”→ 选“Kern”
   - ③ 点“无障碍设置”→ 开启“Kern · 读取聊天上下文”
   - 如果 ③ 的开关是灰的 / 点不动：这是 Android 13+ 对侧载 APK 的限制，去 设置 → 应用 → Kern → 右上角 ⋮ → “允许受限制的设置”，再回来开启无障碍。
3. 在「本地模型」下载 **Qwen3-4B-Instruct-2507**（约 2.38GB；网络/内存吃紧选 1.7B），下载完成后点“使用”；也可在「第三方 API」配置兼容服务，无需下载本地模型。
4. 打开微信聊天 → 点输入框 → 切到Kern键盘。键盘上方会出现 AI 候选；**轻点一条直接发送，长按一条只插入输入框供编辑**。

没有读到聊天记录时，点键盘「联系人 · 0 条 · 查看/编辑」，可手动输入对话或将剪贴板放入编辑区，核对联系人及「我/对方」后保存。生成不会自动读取旧剪贴板。

对方连发多条时：窗口模式按顺序纳入最近 14 条/1600 字；剪贴板模式最多读最近 12 行。键盘已经弹出后对方再补发，自动生成不会重跑，再点一次「✨ AI 回复」即可。

## 回复风格

设置 → **回复风格与操作** → **回复风格**：

- 6 个语气预设：自然平等、克制少话、直接有主见、轻松幽默、温柔有分寸、正式简洁；
- 「我的风格要求」可以直接写反馈，例如：`别叫我宝贝；不要总顺着对方；可以拒绝；少用感叹号`；
- 「示例」每行一条，写 `对方：...` / `我：...`；模型会在生成时参考这些示例推断口吻；
- 改完点「保存风格」。下次生成生效；只改 prompt，不会立刻改模型权重。

默认 SYSTEM 已经加入“平等、不讨好、不卑微、不强行暧昧”的约束；如果你的历史回复风格与它冲突，以当前风格要求和这些约束为准。真正的个性化权重更新仍然走导出 JSONL → LoRA 的离线闭环。

## 会话与上下文查看编辑

点键盘「联系人 · N 条 · 查看/编辑」进入上下文页。这里显示当前会话的原文、来源以及最近一次生成实际使用的请求文本（包含检索样本）。可逐条编辑说话人与文字、保存、清空、恢复实时抓取；手动保存后自动抓取不会覆盖，直到选择恢复抓取。

按「我：…」「对方：…」每条一行输入；同一条内换行用两个空格开头。导入剪贴板只填入编辑区，核对后保存才使用。发送后的最终回复会补进手动上下文，并在页面底部列出最近 5 条学习记录。

新会话使用随机独立 ID。窗口标题变化或新的聊天输入会话会切换作用域，取消旧生成和待发送动作；不凭同名联系人恢复旧内容。要继续之前的上下文，在页面中选择已有会话，可备注「工作号 · 小王」。普通输入法拿不到稳定联系人/登录账号 ID，因此这种明确恢复比按显示名自动匹配更可靠。标题未暴露且聊天 App 不触发任何窗口/输入会话变化的情况仍无法可靠识别，需点「开始新会话」。旧版按 App 共享的数据保留在本地，但不再自动回填或检索。

生成仍按最近 14 条、约 1600 字的预算选取上下文；自定义要求较多时预算会收缩。上下文页显示全部可用消息，并展示最近实际请求，便于核对真正送入模型的内容。

## 手动回复与发送

- 不选 AI 候选、自己打字并发送：Kern 监听输入框清空，把刚输入的内容作为 `accepted` 样本写入 RAG；下次生成时参与 few-shot。剪贴板模式下还会补成 `我：...`。
- 轻点候选会立即发送并把最终文本记为样本；长按候选只插入输入框，不发送也不把原始候选当作最终样本。你编辑或重新输入后真正发送的最终文本，才作为风格样本。
- 不喜欢任何候选时直接输入，再用键盘右下角发送键或原 App 发送；最终文本进入本机样本，下一次生成会检索相似场景作为参考。
- 直接把一段文字粘贴到聊天 App 输入框也可被读取，来源不必是 Kern 按键；检测到发送后记录最终版本。仅复制到剪贴板、粘贴但未发送不算采纳。需要 Kern 仍是该输入框的输入法，且 App 暴露输入文本。
- 自动识别发送仍使用“同一输入框从有内容变空”的启发式。Kern 删除草稿、尚未完成的拼音、读取输入连接失败会跳过记录；剪切或目标 App 自行清空仍可能误记。
- 工具栏不再添加独立的发送按钮；生成期间「AI 回复」原位显示「生成中…」，再点可取消。再次点「AI 回复」可以换一批。
- 轻点推荐的目标是把消息发送到对话区，内部仍需通过 App 输入框和发送控件完成；优先点击与当前完整草稿相邻的唯一发送控件，没找到才尝试键盘发送指令。Kern 无法绕过聊天 App 直接写消息。发送失败保留草稿并提示，不报告发送成功；兼容性需真机验证。

## 第三方 API

设置 → **第三方 API**：填写服务商的 HTTPS Base URL（例如 `https://api.example.com/v1`，保留服务前缀）、API Key 和 Model，勾选「使用第三方 API 生成键盘回复」，点「保存并应用」。关闭并保存可切回本地。支持 OpenAI 兼容的 `POST /chat/completions` 文本响应，配置中也可填完整的 `/chat/completions` 地址。

可点「选择常用服务商」自动填入 DeepSeek、通义千问（北京）、月之暗面（中国）、智谱、硅基流动（中国）或 OpenAI 的 Base URL，仍可手动修改或使用自定义地址。API Key 和 Model 按服务地址分别保存，选回 DeepSeek 等服务会恢复该服务已有配置；旧版保存的一套配置也会迁移。点「保存并应用」后才切换实际调用的服务。

正常同签名覆盖升级保留配置，不需要每次更新重填。卸载、系统清除应用数据或 Kern「清除全部本地数据」会删除配置；「清空学习记录」保留 API 配置。

第三方请求包含当前聊天上下文、风格要求和检索到的历史回复样本；默认不开启。API Key 保存在 App 私有设置中，界面遮罩显示。请求使用 HTTPS，不跟随重定向；错误不会回显服务商响应正文。远程模式不需要 GGUF，也不会改变下述提供给 Moss 的本地服务。

## 本地 API（给 Moss）

Moss 不重复存 Qwen3-4B，也不重复带 llama.cpp：

1. Kern → 设置 → **高级设置** → **本地 API（给 Moss）** → 「启动本地 API」；
2. 页面里 Base URL、API Key、Model 各占一行；每行右侧有独立的「复制」按钮，分别复制到 Moss 对应栏（不再使用合并的“复制配置”）；
3. Moss 里新增一个 OpenAI 兼容 API 配置：Base URL 填 `http://127.0.0.1:18080/v1`，API Key 填 Kern 显示的 Key，Model 填显示值（也可以由 `GET /v1/models` 拉取）；
4. Moss 仍需允许访问 `127.0.0.1` 的明文 HTTP（如果它默认拦截 HTTP，需要在 Moss 的 Android 网络配置里放行 localhost）；
5. 服务是前台服务，会显示常驻通知；可在通知或设置里停止。

### 连接被拒时先看这三处

- Kern 设置里必须是 **状态: 运行中**，通知栏有「Kern本地 API 正在运行」。重装/重启后不会自动启动，需要重新点「启动本地 API」。
- 报错通常是 `address = 127.0.0.1` 但出现的端口不是 18080（例如 44288），这像请求被转给了本地代理；关闭 VPN/Clash/AdGuard，或在 Moss 的代理规则里排除 `127.0.0.1`。
- 用手机浏览器打开 `http://127.0.0.1:18080/health`：能返回内容说明 Kern 在监听；打不开说明服务没启动或被系统杀掉。确认 Kern 和 Moss 在同一个 Android 用户/分身空间。

接口实现：`GET /v1/models`（复数，标准 OpenAI 路径）、`POST /v1/chat/completions`（流式 SSE 和非流式）。支持 `Authorization: Bearer <key>`，绑定 `127.0.0.1`，不对局域网开放。Kern 自己的 AI 候选仍直接调用同一个 `ReplyEngine`；Moss 请求也复用同一份模型和 llama.cpp，但两边同时生成时会出现“本地模型正忙”。

**边界**：Kern 只提供输入法和 LLM；Moss 的 ASR、TTS、超分仍留在 Moss。Moss 侧应移除 Qwen3-0.6B-MNN 和 MNN 本地聊天，改调用本 API；语音/超分模型不迁移。

## 模型与速度说明

| 模型 | 文件 | 大小 | 特点 |
|---|---|---|---|
| Qwen3-4B-Instruct-2507 Q4_K_M | `Qwen3-4B-Instruct-2507-Q4_K_M.gguf` | 2.38 GB | 默认推荐，回复质量更好 |
| Qwen3-1.7B Q4_K_M | `Qwen3-1.7B-Q4_K_M.gguf` | 1.06 GB | 更快、更省电；会关闭 thinking |

两者都从 ModelScope 的 `unsloth` 仓库下载，国内网络无需代理。模型下载到 App 专属目录，不经过任何服务器。

首次加载模型需要几秒到十几秒；生成 3 条候选一般需要十几秒（取决于机型和模型）。之后会复用已加载的模型。

## 候选重排（可选）

设置 → 高级设置 → 候选重排 → 导入 `reranker.onnx` → 勾选“启用候选重排”。之后每次生成的 3 条 AI 候选会先用 30M 级中文编码器打分，再按 `logits[1] - logits[0]` 从高到低排序展示；不导入或加载失败时保持原顺序，不影响基础输入法。

App 内置 BERT 中文词表（21128 词，Chinese-LERT/UER/MiniRBT 共用同一份 `vocab.txt`）。**Chinese-LERT 默认分词小写开启；如果训练用 UER（tokenizer `do_lower_case=false`），请在设置里关闭“分词时小写”。** 重排模型输出契约是 `input_ids` + `attention_mask`（BERT 系还含 `token_type_ids`），与 `training/check_onnx.py` 校验的一致。

## 隐私

- 默认本地模式下，聊天文本、输入文本、生成结果、学习样本都在本机；本地 API 只绑定 `127.0.0.1`。
- 显式启用第三方 API 后，生成所需上下文、风格要求和检索样本会发至用户配置的 HTTPS 服务；第三方 API Key 只用于该地址，不跟随重定向。
- 无障碍服务在配置里**限定了 6 个包名**，并且只有在Kern键盘处于该 App 的输入框时才抓取当前窗口。
- 密码框、隐私输入框（`IME_FLAG_NO_PERSONALIZED_LEARNING`）会跳过 AI。
- 只有轻点候选、按键盘发送键或原 App 发送按钮才会发送；长按候选只放入输入框编辑。

## 项目结构

```
android/                         Android 工程（Java，无 AndroidX/Compose 依赖）
  app/src/main/java/com/kern/app/
    ImeService.java              键盘服务、AI 候选、输入法交互
    KeyboardView.java            自绘键盘
    PinyinEngine.java            拼音词典引擎（assets/pinyin_dict.bin，gzip）
    ChatReaderService.java       无障碍读取聊天窗口
    ChatStore.java               SQLite：snapshots / examples / generations
    PromptBuilder.java           聊天记录 → ChatML prompt；解析 3 条候选
    Reranker.java                可选 30M ONNX 重排器（ONNX Runtime）
    WordPieceTokenizer.java      纯 Java BERT WordPiece 分词 + 中文词表
    ReplyEngine.java             llama 单线程队列、加载/取消/流式
    LlamaBridge.java             JNI 声明
    ModelManager.java            ModelScope 下载 / GGUF 导入
    SettingsActivity.java        设置、诊断、导出
  app/src/main/cpp/
    llama_jni.cpp                llama.cpp JNI
    llama.cpp/                   裁剪后的 llama.cpp 源码（MIT）
.github/workflows/android.yml    GitHub Actions：tag vX.Y.Z 构建并发布版本化 APK
docs/logo.svg                    品牌 logo（README 用）
docs/logo-icon.svg               图标源文件
CHANGELOG.md                     版本记录
docs/ARCHITECTURE.md             设计、数据流、学习闭环
training/                        重排器数据整理 / Colab 训练脚本 / 数据格式说明
.bootstrap/                      词典生成与（可选）本地工具链脚本
```

## 自己构建

本项目不需要本地 Android 环境。push 到 `main` 或手动触发 `Android APK` workflow 只会构建 artifact，不会发 Release；打 `vX.Y.Z` tag 才会发布对应版本，资产名为 `Kern-vX.Y.Z.apk`。workflow 会安装 JDK 17 / Android SDK 34 / NDK r27c / CMake 3.22.1，用 Gradle 8.7 构建。

0.4.2 起使用固定 release keystore 签名（0.4.0/0.4.1 的临时 debug 签名需要最后一次卸载重装）；从 0.4.2 开始，同签名版本可以直接覆盖安装。

## 版本与发布

- 版本号遵循 SemVer：`versionName` 形如 `0.6.0`，Git tag 为 `v0.6.0`，APK 资产为 `Kern-v0.6.0.apk`。
- 发版前同步修改：`android/app/build.gradle` 的 `versionName`/`versionCode`、设置页版本号、本文件、[CHANGELOG.md](CHANGELOG.md)。
- `main` 的 push / 手动触发只构建 artifact；推送 `vX.Y.Z` tag 才会创建对应 Release。
- workflow 会校验 tag（去掉 `v`）必须等于 `versionName`，避免发错版本。

## 持续学习路线

当前版本在手机上做**采集 + 检索记忆**：每次发送或采纳候选时记录（上下文 JSON → 我的回复）样本；每次生成 3 条候选时再记录一组候选（`selected` / `edited` / `ignored`），供后续训练重排器或做 DPO。生成时用字符 bigram 相似度检索相似样本注入 prompt，模仿你的语气。

设置 → **记忆与学习** 有「预览 / 导出样本」和「预览 / 导出候选组」。先显示本次范围、总条数、时间范围、会话来源和结果统计，每页 10 条可翻看全部记录，逐条展示聊天上下文、最终回复；候选组还显示全部候选、点选项和结果。可查看每条原始 JSON。预览使用固定快照，点导出后写出的就是同一份内容，新记录不会混进文件。

两个文件的格式保持不变：

- `kern_training_*.jsonl`：`context + reply` 的 SFT 样本，用于 LoRA；
- `kern_generations_*.jsonl`：`context + candidates[3] + selected + final + outcome` 的候选组，用于 30M 重排器（chosen/rejected）或 DPO。

训练脚本、Colab 用法和数据格式见 [training/README.md](training/README.md)。30M 重排器和 QLoRA 两条路线的数据准备/训练脚本都已提供；QLoRA 采用 `generations` 的 3 行目标，与 App 的 prompt 对齐。数据→训练→合并→ONNX 的 CPU smoke test 已跑通（tiny 模型）；真实 Qwen3/30M 训练和 GGUF 转换仍需在 Colab 用小子集验证。

真正的权重更新走离线闭环：导出 JSONL → 电脑上用 llama.cpp / PEFT 对 Qwen3 做 LoRA → 合并/转换 GGUF → 手机导入切换。后续会补上训练脚本和适配器加载（llama.cpp 的 LoRA 支持）。在手机上直接训练 4B 模型并不现实，所以“在线”指持续采集与检索记忆，不是在线反向传播。

## 已知限制 / 下一步

- 无障碍节点读取依赖各聊天 App 的控件结构。微信/飞书/小红书可能在不同版本改布局；如果抓不到，先用剪贴板兜底，后续加无障碍截图 + OCR。
- 拼音引擎用音节/词格切分 + 频率启发式生成整句候选；还不是神经语言模型，所以同音歧义排序（如“先/西安”“向/想”）仍可能不理想，也还没有模糊音和云输入。
- 直接发送优先点击当前草稿旁的可访问发送控件，未发现时才尝试编辑器动作；自绘或不暴露控件的界面可能仍需点原 App 发送。手动回复采集使用输入框清空判断；Kern 键盘删除已排除，剪切或 App 自行清空仍可能误记。
- 首次上真机后需要看 `诊断` 卡片里的“最近抓取”来确认各 App 的无障碍输出。
- 30M 重排器 / QLoRA 训练脚本已备（`training/`）；重排器已接进 App（设置里导入 `reranker.onnx` 即可启用）。DPO 脚本尚未写；这些训练脚本需要先在 Colab 实跑验证。

## 致谢 / 许可

- [llama.cpp](https://github.com/ggml-org/llama.cpp)（MIT），本仓库内置了裁剪后的源码
- Qwen3 模型：遵循其各自许可
- 重排器 BERT 中文词表来自 [hfl/chinese-lert-small](https://huggingface.co/hfl/chinese-lert-small)（Apache-2.0）
- 词典构建使用 [jieba](https://github.com/fxsjy/jieba) 词频和 [pypinyin](https://github.com/mozillazg/python-pinyin) 读音

本仓库代码采用 MIT License，见 `LICENSE`。
