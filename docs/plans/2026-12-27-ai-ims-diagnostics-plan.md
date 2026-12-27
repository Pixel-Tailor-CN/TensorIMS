# TensorIMS 受控只读 AI IMS 诊断助手实施计划

> **For agentic workers:** 本计划配合 Paseo 多智能体编排执行。所有源码写入统一由「快速程序员」执行；UI 界面与元素由「Codex UI 辅助」提案并由「架构师」最终拍板定稿；**所有单元测试用例必须先提交测试规格经「架构师」明确批准后才允许写入 `app/src/test/`（未获批准严禁添加任何测试代码）**；全部完成后经「架构师」全量审查，并在 AVD 模拟器对接 k3s `magpie`（`deepseek flash`）完成端到端实测。

**Goal:** 在 TensorIMS 内交付可选、F-Droid 友好、零特权攻击面扩张的受控只读 AI IMS 诊断助手，支持流式脱敏快照冻结、纯本地 5 工具多轮对话检索、11 项通信功能草稿建议及一次性身份绑定草稿交接。

**Architecture:** 抽离共用 `DiagnosticCaptureEngine` 实现内存中按完整 UTF-8 行流式脱敏后落盘（优先首抓 `RADIO_LOGCAT` 保留尾部最新 `4 MiB`），维护 `previous` / `current` 两代不可变快照并通过 `AiDataPolicy` 投影为不含内部身份摘要与自定义字符串明文的白名单 DTO；`ChatCompletionClient` 基于平台 `HttpURLConnection` + WHATWG SSE + 按 `index` 组装的 `ToolCallAssembler`（含 `reasoning_content` 协议历史回传）驱动纯本地 `DiagnosticToolRegistry`；配置建议经 `AiDraftPolicy` 校验后由原生 UI 渲染，点击后通过 `PendingDraftImport` 在 `ImsConfigViewModel.load()` 完成实时身份与基线核对后整组载入草稿。

**Tech Stack:** Kotlin 2.5.0, `kotlinx-serialization-json` 1.13.0, Jetpack Compose + Material 3 Expressive, Android SDK 37 (`minSdk 33`), `HttpURLConnection` (SSE), `AndroidKeyStore` (AES-256-GCM), JUnit 4.

**Spec:** [docs/plans/2026-12-27-ai-ims-diagnostics-design.md](2026-12-27-ai-ims-diagnostics-design.md)

## Global Constraints

- 代码注释使用中文，日志打印使用英文，文档与 Git 提交信息使用中文。
- 维持 `BridgePolicy.PROTOCOL_VERSION = 3` 不变，不修改现有 AIDL 签名，绝不新增任意命令字符串或通用 Binder 转发入口。
- 唯一允许新增的生产第三方依赖为 `org.jetbrains.kotlinx:kotlinx-serialization-json`（配合 `kotlin-serialization` 插件，版本统一维护在 `gradle/libs.versions.toml`）；网络协议 DTO 与领域模型（`FeatureValue`、`TargetConfigSnapshot`）严格分离，不写宽泛 `-keep` 规则，协议 DTO 不使用具名 companion object。
- F-Droid 合规与网络边界：`Base URL` 默认空、无内置商业默认端点、`API Key` 允许留空；`network_security_config.xml` 配合 `AiEndpointValidator` 强制公网 `https://`、仅本机回环（`localhost` / `127.0.0.1` / `[::1]`）与纯数字规范化 RFC1918 私网 IPv4（`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`，不做 DNS 解析放行）允许 `http://`，关闭自动重定向（`instanceFollowRedirects = false`）；API Key 与规范化 `Base URL` 绑定，变更 URL 时失效旧 Key 并重置会话上下文。
- 单元测试门禁：**未获「架构师」逐项审批通过前，严禁在 `app/src/test/` 下创建或修改任何测试文件。**
- 最终构建门禁：必须通过双 flavor 单元测试、`:app:assembleTensorDebug :app:assembleLegacyDebug`、`:app:lintTensorDebug :app:lintLegacyDebug`（`UnusedResources = 0`）及 `:app:assembleTensorRelease :app:assembleLegacyRelease`。

## Review Focus

- **跨 64 KB Binder 分块的 UTF-8 多字节字符与敏感词截断**：汉字或 IMSI/手机号/`Bearer` Token 恰好横跨两个 `onChunk` 边界，或存在 `> 16 KiB` 超长单行时，不得出现乱码、漏脱敏或 OOM（归属 Task 1 行缓冲流式脱敏器及后续获批单测）。
- **改 `Base URL` 导致旧 API Key 或旧日志历史串发至新服务器**：用户从本地 Ollama 切换到公网中转站，或从供应商 A 改填供应商 B 地址点“测试连接”时，绝不能把旧 Key 或含本地日志的旧 `messages` 发往新地址（归属 Task 2 `AiProviderRepository` 与 Task 4 `AiSessionManager`）。
- **SSE 流式 `tool_calls` 分片交错、DeepSeek `reasoning_content` 缺失及中途断流误执行**：多工具 delta 按 `index` 交错到达、无参工具返回 `arguments: ""`、思考模型第二轮缺 `reasoning_content` 报 400、或网络在参数传输中途断开时，必须准确组装或安全中止不执行残缺调用（归属 Task 3）。
- **日志 Prompt Injection 诱导突破配置范围或覆盖用户 `5G NR` 仅 SA 模式**：恶意日志诱导写入 `IMS_USER_AGENT` / `CARRIER_NAME` / 全卡 `-1`，或单独建议 `FIVE_G_NR = true` 把用户原本的仅 SA（`1`）重置为 NSA+SA（`0`），必须由 `AiDraftPolicy` 硬拦截/自动保留已知模式（归属 Task 4）。
- **跨页载入草稿时的异步 `load()` 竞态、换卡与基线漂移**：首页原选 `subId = -1` 或编辑器原停留在另一张卡/有未保存草稿时，点击载入草稿不得被 `loading` 静默吞掉、不得静默冲掉用户未保存修改，且实时值已漂移时必须拒绝导入（归属 Task 4 & Task 5 `PendingDraftImport`）。

---

### Task 1: 构建依赖、网络/FileProvider 配置、脱敏补强与共用流式采集引擎

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `build.gradle.kts`
- Modify: `app/build.gradle.kts`
- Create: `app/src/main/res/xml/network_security_config.xml`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/res/xml/logcat_filepaths.xml`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticRedactor.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticCaptureEngine.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticsExporter.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/model/TargetConfigMapper.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/model/ImsCapabilityStatus.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/privileged/ImsCapabilityReader.kt`

**Interfaces:**
- Produces:
  - `DiagnosticRedactor` 补强规则（ICCID 全掩码 `<REDACTED_ICCID>`、无 `+86` 手机号键值与上下文、SIP `Authorization`/`Proxy-Authorization` 鉴权参数移除、`Bearer` / `sk-...` / `api_key` 凭据脱敏、Wi-Fi `SSID`/`BSSID`/MAC 掩码）及有界 UTF-8 分块按行流式脱敏接收器（单行缓冲上限 `16 KiB`，支持正向限额写入与尾部环形缓冲保留最新 `4 MiB` 两种落盘模式）；
  - `ImsCapabilityStatus` 新增向后兼容字段：`val isRegistering: Boolean = false`、`val unregisteredReasonCode: Int? = null`、`val unregisteredExtraCode: Int? = null`（由 `ImsCapabilityReader.queryRegistrationTech` 从 `onRegistering` 与 `onUnregistered(ImsReasonInfo)` 填充，不读取 `extraMessage`）；
  - `DiagnosticCaptureEngine`：应用级采集互斥门禁（与 `DiagnosticsExporter` 共享忙碌态），支持优先首抓 `RADIO_LOGCAT`（尾部保留模式）→ 其余 4 路 `dumpsys` → 同一持锁协程内严格顺序读取 `SimInfo` / `ImsCapabilityStatus` / `TargetConfigSnapshot`（遇 `RECOVERY_REQUIRED` 立即停止剩余特权读取）→ 本地 `app_state` / `app_logcat`，全程边解码边脱敏直接写入目标文件，不落任何未脱敏原始临时文件；
  - `DiagnosticsExporter` 输出 ZIP 移入 `diagnostics_exports/` 子目录，与收窄后的 `logcat_filepaths.xml` 对齐。

- [ ] **Step 1: 配置 `kotlinx-serialization` 插件与依赖，配置 `network_security_config.xml` 与收窄后的 `logcat_filepaths.xml`**
- [ ] **Step 2: 补强 `DiagnosticRedactor.kt`、收敛 `TargetConfigMapper` / `ImsCapabilityReader` 日志敏感打印，并扩展 `ImsCapabilityStatus` 注册中与原因码字段**
- [ ] **Step 3: 实现 `DiagnosticCaptureEngine.kt`（含跨 chunk UTF-8 按行脱敏与 `RADIO_LOGCAT` 尾部环形缓冲）并重构 `DiagnosticsExporter.kt` 复用**
- [ ] **Step 4: 验证双 flavor 编译通过**
  Run: `.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug --stacktrace --console=plain`

---

### Task 2: AI 供应商校验、凭据绑定 Keystore 存储、白名单投影与两代不可变快照仓库

**Files:**
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiProviderConfig.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiEndpointValidator.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiProviderRepository.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiDataPolicy.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/DiagnosticSnapshotStore.kt`

**Interfaces:**
- Consumes: `DiagnosticCaptureEngine`, `DiagnosticRedactor`, `ImsCapabilityStatus`, `TargetConfigSnapshot`
- Produces:
  - `AiEndpointValidator.validateAndNormalize(rawBaseUrl: String)`：剥离误填的末尾 `/chat/completions`，拒绝 userinfo/query/fragment，校验公网 `https://` 与回环/纯数字 RFC1918 私网 `http://`，返回规范化 `baseUrl`、`isCleartextLan`、`requiresLocalNetworkPermission(sdkInt)`；
  - `AiProviderRepository`：独立 Keystore alias（`app.mystery0.ims.tensor.ai.credentials.v1`）+ `noBackupFilesDir/tensorims_ai_credentials.v1` `AtomicFile` 加密保存 `(normalizedBaseUrl, apiKey)`，Base URL 变更时自动拒绝复用旧 Key；计算 `providerSessionFingerprint` 并在首次出站前记录当前指纹的知情确认状态；
  - `AiDataPolicy`：维护 `simAlias`（`SIM_1`, `SIM_2`）到私有 `(subId, identityDigest)` 映射，生成不含 `identityDigest`、自定义字符串明文、自定义 SIM/APN 名与 `Build.FINGERPRINT` 的白名单快照 DTO，以及所有出站文本的二次脱敏方法；
  - `DiagnosticSnapshotStore`：在 `cacheDir/ai_diag_session/` 下管理 `tmp_<uuid>` 原子发布、`currentSnapshot` / `previousSnapshot` 不可变代际、冷启动孤儿目录清理、手动清空与 24h 超时兜底清理。

- [ ] **Step 1: 实现 `AiProviderConfig.kt`、`AiEndpointValidator.kt` 与 `AiProviderRepository.kt`**
- [ ] **Step 2: 实现 `AiDataPolicy.kt` 与 `DiagnosticSnapshotStore.kt`**
- [ ] **Step 3: 验证双 flavor 编译通过**
  Run: `.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug --stacktrace --console=plain`

---

### Task 3: OpenAI 兼容 HTTP/SSE 客户端、`ToolCallAssembler` 与协议历史

**Files:**
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiProtocolModels.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/SseEventParser.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/ToolCallAssembler.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/ChatCompletionClient.kt`

**Interfaces:**
- Consumes: `AiEndpointValidator`, `AiProviderConfig`, `kotlinx.serialization.json.Json`
- Produces:
  - 独立 `@Serializable` 协议 DTO（无具名 companion object，不引用 `FeatureValue`）；
  - `SseEventParser`（WHATWG SSE 事件切分、多行 `data:`、`[DONE]`、注释忽略、单行/单事件/总响应字节上限）；
  - `ToolCallAssembler`（按 `index` 独立累计 `id`/`name`/`arguments`、兼容单工具缺 `index`、无参 `"" -> "{}"`、仅流完整正常结束时产出完整调用列表）；
  - `ChatCompletionClient`（`LlmTransport` 可测抽象 + `HttpURLConnection` 默认实现，`instanceFollowRedirects = false`，`15s/60s/180s` 超时，取消时主动关闭流并 `disconnect()`，支持 `streamChat`、有限非流式回退、`fetchModels`，以及协议消息中 `reasoning_content` 不透明保留与回传）。

- [ ] **Step 1: 实现 `AiProtocolModels.kt`、`SseEventParser.kt` 与 `ToolCallAssembler.kt`**
- [ ] **Step 2: 实现 `ChatCompletionClient.kt`**
- [ ] **Step 3: 验证双 flavor 编译通过**
  Run: `.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug --stacktrace --console=plain`

---

### Task 4: 5 个本地工具、`AiDraftPolicy`、`AiSessionManager` 与 `PendingDraftImport`

**Files:**
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiDraftPolicy.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/DiagnosticToolRegistry.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiSystemPrompt.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ai/AiSessionManager.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/model/PendingDraftImport.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/viewmodel/ImsConfigViewModel.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/Application.kt`

**Interfaces:**
- Consumes: Task 1–3 产物, `TargetConfigMapper`, `CarrierConfigChoices`, `stageTargetEdits`
- Produces:
  - `AiDraftPolicy`：11 项白名单校验、单组最多 6 项、单轮最多 1 组、`supported` 与 `RESET_REQUIRED` 拦截、`FIVE_G_NR = true` 自动保留已知 `FIVE_G_NR_MODE`（`1`/`2`）、`evidence_refs` 存在性核验、`NavigationHint` 枚举；
  - `DiagnosticToolRegistry`：实现 `get_snapshot_overview`、`inspect_sim_carrier_config`、`search_diagnostic_stream`（安全多关键词 `ALL`/`ANY`、禁正则、`40` 行/`8 KiB` 上限、尾部优先、行号证据）、`compare_with_previous_snapshot`（按私有 `identityDigest` 关联与 NR 集合比较）、`propose_ims_config_draft`；
  - `AiSessionManager`：单轮预算（8 请求 / 12 工具 / 单回复 4 工具 / 总工具输出 32 KiB / 重复调用缓存限制）、供应商指纹变化自动重置会话、快照采集触发与跨页面状态保持；
  - `PendingDraftImport` & `ImsConfigViewModel`：冲突检测辅助方法、`enqueueDraftImport(PendingDraftImport)`、实时 `load()` 成功后核对 `(subId >= 0, identityDigest, backendEpoch, baselineValues)` 并一次性原子写入 `edits` 或报告无需修改/基线已过期/身份不匹配。

- [ ] **Step 1: 实现 `AiDraftPolicy.kt`、`DiagnosticToolRegistry.kt` 与 `AiSystemPrompt.kt`**
- [ ] **Step 2: 实现 `PendingDraftImport.kt` 并接入 `ImsConfigViewModel.kt`**
- [ ] **Step 3: 实现 `AiSessionManager.kt` 并挂载至 `Application.kt`**
- [ ] **Step 4: 验证双 flavor 编译通过，同时由「快速程序员」输出完整的待审批单元测试规格清单（严禁此时向 `app/src/test/` 写入文件）**
  Run: `.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug --stacktrace --console=plain`

---

### Task 5: UI 界面与元素实现（严格按「架构师」定稿 UI 方案实施）及双语资源/文档同步

**Files:**
- Create: `app/src/main/java/app/mystery0/ims/tensor/viewmodel/AiDiagnosisViewModel.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ui/screens/AiDiagnosisScreen.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ui/components/AiProviderSettingsDialog.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/ui/components/AiMessageBlocks.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/ui/navigation/TensorImsRoutes.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/ui/screens/AppSettingsScreen.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/ui/components/ImsStatusSheet.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/ui/MainActivity.kt`
- Modify: `app/src/main/res/values/strings.xml`
- Modify: `app/src/main/res/values-zh-rCN/strings.xml`
- Modify: `AGENTS.md`

**Interfaces:**
- Consumes: Task 1–4 产物 + **「架构师」最终定稿的 UI 界面与元素设计方案**
- Produces: 完整的设置页与状态面板双入口、AI 诊断主页面、供应商配置与测试拉取模型弹窗、首次出站隐私知情确认弹窗、Android 17 局域网 `ACCESS_LOCAL_NETWORK` 按需授权交互、可折叠工具轨迹与证据查看、原生配置建议卡片与未保存草稿冲突确认弹窗、中英双语字符串及更新后的 `AGENTS.md`。

- [ ] **Step 1: 按「架构师」最终定稿的 UI 规范实现 `AiDiagnosisViewModel`、页面、弹窗与轻量文本块组件**
- [ ] **Step 2: 接入 `AppSettingsScreen`、`ImsStatusSheet`、`TensorImsRoutes` 与 `MainActivity` 选卡/草稿交接弹窗，补齐双语 `strings.xml` 与 `AGENTS.md`**
- [ ] **Step 3: 验证双 flavor 编译与 Lint（`UnusedResources = 0`）**
  Run: `.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug :app:lintTensorDebug :app:lintLegacyDebug --stacktrace --console=plain`

---

### Task 6: 经「架构师」批准的单元测试落地、全量审查闭环与 AVD + k3s `magpie` 实测

**Files:**
- Test: **仅限经「架构师」逐项书面批准的 `app/src/test/java/app/mystery0/ims/tensor/...` 测试文件**

- [ ] **Step 1: 「架构师」逐项审批测试规格，驳回任何空泛/耦合实现细节/缺少边界的用例，输出正式获批清单**
- [ ] **Step 2: 「快速程序员」严格按获批清单实现单元测试，运行双 flavor Debug & Release 单元测试与 Release 混淆打包验证**
  Run: `.\gradlew.bat :app:testTensorDebugUnitTest :app:testLegacyDebugUnitTest :app:testTensorReleaseUnitTest :app:testLegacyReleaseUnitTest :app:assembleTensorRelease :app:assembleLegacyRelease --stacktrace --console=plain`
- [ ] **Step 3: 提交「架构师」进行全量代码、安全边界、UI 还原度与测试质量审查，完成所有整改项闭环**
- [ ] **Step 4: 构建支持模拟器的 Debug APK（`-PtensorimsNativeStarterEmulator=true :app:assembleTensorDebug`），在 AVD 上配置 k3s `magpie` 密钥并请求 `deepseek flash` 模型完成实测与 Antigravity 视觉 UI 审查**
