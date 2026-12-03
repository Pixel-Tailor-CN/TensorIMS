# 定向 IMS 诊断报告导出实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 移除手机端实时日志查看页与后台常驻自动日志采集，改为应用设置页一键导出定向脱敏 IMS 诊断报告（`.zip`），同时覆盖外置 Shizuku、内置服务以及后端未就绪/恢复态降级场景。

**Architecture:** 系统与基带日志（`logcat -b main,system,radio -d`）以及 4 项电信 `dumpsys` 统一在 `u:r:shell:s0` 进程中通过共享只读执行器 `ShellDiagnosticCollector` 按写死的整型白名单执行，并经 `IDiagnosticStreamCallback`（64 KB 分块）流式回传给应用，彻底规避跨 SELinux 域 FD 传递失败与 Binder 1 MB 上限；内置模式复用 `EmbeddedServer`，外置模式按需绑定极简 Shizuku `UserService` 并立即释放；所有文件经 `DiagnosticRedactor` 逐行流式自动脱敏后写入 zip 并拉起系统分享。

**Tech Stack:** Kotlin 2.4.21, Jetpack Compose + Material 3, Android SDK 37 (`minSdk 33`), AIDL, Shizuku API 13.1.5 (`UserService`), JUnit 4.

**Spec:** [docs/plans/2026-12-03-ims-diagnostics-export-design.md](2026-12-03-ims-diagnostics-export-design.md)

## Global Constraints

- 代码注释使用中文，日志打印使用英文，文档与 Git 提交信息使用中文。
- 严格禁止在 `EmbeddedServer`、`DiagnosticLogUserService` 或 `ShellDiagnosticCollector` 中接受任意命令字符串或开放通用 shell 执行；仅允许固定整型目标白名单。
- 必须同时兼容 `tensor`（`app.mystery0.ims.tensor`）和 `legacy`（`io.github.vvb2060.ims`）双 flavor，且 `proguard-rules.pro` 必须保留 `UserService` 与 AIDL。
- 诊断采集绝不写入 `OperationJournal`，不破坏现有恢复态不变量，且在后端未就绪、恢复态或存在阻塞写入时安全降级、单项失败不阻断整体打包。
- 后端未就绪时必须弹出明确警示确认弹窗（告知可能缺失重要数据进而影响问题排查），并提供「仍然导出」选项。
- 最终验证必须通过 `:app:assembleTensorDebug :app:assembleLegacyDebug`、`:app:lintTensorDebug :app:lintLegacyDebug`（`UnusedResources = 0`）及纯 Kotlin 单元测试。

## Review Focus

- **脱敏误伤排查字段**：脱敏规则误把 `mcc=460`、`mnc=00`、SIP 错误码（`403`/`503`）、`CarrierConfig` 布尔/数组键或 `subId` 替换掉，导致导出包失去排查价值（由 Task 1 `DiagnosticRedactorTest` 覆盖）。
- **非法或越界 `targetId` 注入**：`ShellDiagnosticCollector` 收到未知 `targetId`（如 `0`、`99`、`-1`）时必须直接报错拒绝并回调 `onComplete`，绝不启动子进程（由 Task 1 `DiagnosticStreamTargetTest` 与 Task 2 覆盖）。
- **流式传输截断与大输出 OOM**：单个 `dumpsys` 或 `radio` 日志超过 4 MB 时，子进程必须被及时终止且导出阶段逐行流式脱敏写 zip，不整文件读入内存（由 Task 1 & Task 2 覆盖）。
- **外置 Shizuku `UserService` 绑定失败/超时与进程残留**：用户外置 Shizuku 版本异常或服务绑定超时时，必须在 `finally` 中解绑且单项记为失败，不阻断本地日志打包导出（由 Task 2 & Task 3 覆盖）。
- **后端未就绪或恢复态下的导出交互与降级**：后端未就绪时必须弹出警示确认弹窗并允许点击「仍然导出」；恢复态下绝不调用特权后端也不修改恢复态状态机（由 Task 3 & Task 4 覆盖）。

---

### Task 1: 纯 Kotlin 诊断核心模型、白名单与自动脱敏引擎

**Files:**
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticStreamTarget.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticRedactor.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticSummary.kt`
- Test: `app/src/test/java/app/mystery0/ims/tensor/diagnostics/DiagnosticRedactorTest.kt`
- Test: `app/src/test/java/app/mystery0/ims/tensor/diagnostics/DiagnosticStreamTargetTest.kt`

**Interfaces:**
- Produces:
  - `enum class DiagnosticStreamTarget(val id: Int, val fileName: String, val command: List<String>, val timeoutMs: Long, val maxBytes: Int)`，伴生方法 `fromId(id: Int): DiagnosticStreamTarget?`
  - `object DiagnosticRedactor`:
    - `data class Result(val text: String, val replacements: Int)`
    - `fun redactLine(line: String): Result`
    - `fun redactStream(input: Reader, output: Writer, maxOutputBytes: Int = 4 * 1024 * 1024): StreamStats`（`data class StreamStats(val bytesWritten: Int, val replacements: Int, val truncated: Boolean)`）
  - `enum class DiagnosticItemStatus { OK, OK_TRUNCATED, SKIPPED_BACKEND_NOT_READY, SKIPPED_RECOVERY_REQUIRED, SKIPPED_OPERATION_IN_FLIGHT, TIMEOUT, FAILED }`
  - `data class DiagnosticItemRecord(val fileName: String, val status: DiagnosticItemStatus, val bytes: Int = 0, val replacements: Int = 0, val detail: String? = null)`
  - `object DiagnosticSummary { fun format(appVersion: String, packageName: String, backendSummary: String, durationMs: Long, items: List<DiagnosticItemRecord>): String }`

- [ ] **Step 1: 编写失败的单元测试 `DiagnosticRedactorTest.kt` 与 `DiagnosticStreamTargetTest.kt`**

测试断言覆盖：
- `DiagnosticRedactorTest`：
  - 键值脱敏：`imei=861234567890123`、`imsi=460001234567890`（保留前 5 位 `46000` + 掩码）、`iccid=89860012345678901234`（保留前 6 位 `898600` + 掩码）、`mNumber=+8613800138000`、`mIccId=8986012345678901234`、`subscriberId=460019876543210`、`mCid=12345678`、`latitude=31.2304`。
  - SIP URI 脱敏：`sip:460001234567890@ims.mnc000.mcc460.3gppnetwork.org` → `sip:<REDACTED_USER>@ims.mnc000.mcc460.3gppnetwork.org`。
  - 保留排查关键上下文：`mcc=460 mnc=00`、`carrier_nr_availabilities_int_array=[1, 2]`、`SIP/2.0 403 Forbidden`、`subId=2`、`registrationTech=3` 不被误改，替换计数为 `0`。
  - 流式上限截断：`redactStream` 超过 `maxOutputBytes` 时截断并输出 `[TRUNCATED]` 且返回 `truncated = true`。
- `DiagnosticStreamTargetTest`：
  - `fromId(1..5)` 映射到对应 5 个固定命令（无 `sh -c`、全为写死只读参数），`fromId(0)` / `fromId(-1)` / `fromId(99)` 返回 `null`。
  - `DiagnosticSummary.format(...)` 准确输出各状态与总替换计数。

- [ ] **Step 2: 运行测试确认编译失败**

Run: `.\gradlew.bat :app:testTensorDebugUnitTest --tests "app.mystery0.ims.tensor.diagnostics.*" --console=plain`
Expected: FAIL（类尚未创建）

- [ ] **Step 3: 实现 `DiagnosticStreamTarget.kt`、`DiagnosticRedactor.kt` 与 `DiagnosticSummary.kt`**

按上述接口实现 5 项白名单定义（`SYSTEM_RADIO_LOGCAT=1`, `DUMPSYS_CARRIER_CONFIG=2`, `DUMPSYS_PHONE=3`, `DUMPSYS_ISUB=4`, `DUMPSYS_TELEPHONY_REGISTRY=5`）、逐行脱敏与流式截断、以及 `summary.txt` 格式化。

- [ ] **Step 4: 运行单元测试确认全部通过**

Run: `.\gradlew.bat :app:testTensorDebugUnitTest --tests "app.mystery0.ims.tensor.diagnostics.*" :app:testLegacyDebugUnitTest --tests "app.mystery0.ims.tensor.diagnostics.*" --console=plain`
Expected: PASS

---

### Task 2: AIDL 契约、`ShellDiagnosticCollector`、内置服务端与外置 Shizuku `UserService`

**Files:**
- Create: `app/src/main/aidl/app/mystery0/ims/tensor/bridge/IDiagnosticStreamCallback.aidl`
- Create: `app/src/main/aidl/app/mystery0/ims/tensor/bridge/IDiagnosticLogService.aidl`
- Modify: `app/src/main/aidl/app/mystery0/ims/tensor/bridge/IEmbeddedServer.aidl`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/bridge/BridgeProtocol.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/ShellDiagnosticCollector.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/embedded/EmbeddedServer.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticLogUserService.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/OfficialDiagnosticClient.kt`
- Modify: `app/proguard-rules.pro`

**Interfaces:**
- Consumes: `DiagnosticStreamTarget`（Task 1）
- Produces:
  - `IDiagnosticStreamCallback`（`onChunk(byte[])`, `onComplete(boolean truncated, int exitCode, String error)`）
  - `IEmbeddedServer.collectDiagnostic(int targetId, IDiagnosticStreamCallback callback)`
  - `IDiagnosticLogService`（`collectDiagnostic(int targetId, IDiagnosticStreamCallback callback)`, `destroy()`）
  - `object ShellDiagnosticCollector { fun collect(targetId: Int, callback: IDiagnosticStreamCallback) }`
  - `class OfficialDiagnosticClient { suspend fun <T> withService(context: Context, block: suspend (IDiagnosticLogService) -> T): T }`（按需 `Shizuku.bindUserService(..., daemon = false)`，5 秒绑定超时，`finally` 中强制 `unbindUserService(..., true)`）

- [ ] **Step 1: 新增 `IDiagnosticStreamCallback.aidl`、`IDiagnosticLogService.aidl`，更新 `IEmbeddedServer.aidl` 与 `BridgeProtocol.VERSION = 2`**

- [ ] **Step 2: 实现 `ShellDiagnosticCollector.kt`**

按 `DiagnosticStreamTarget.fromId(targetId)` 校验白名单（未知 ID 直接回调 `onComplete(false, -1, "INVALID_TARGET")`）；启动 `ProcessBuilder(target.command).redirectErrorStream(true)`，以 64 KB 缓冲区循环读取并回调 `callback.onChunk(chunk)`，使用独立计时/守护线程在达到 `target.timeoutMs` 或 `target.maxBytes` 时调用 `destroyForcibly()` 并保证 `finally` 一定触发一次 `onComplete`。

- [ ] **Step 3: 接入 `EmbeddedServer.kt`**

在 `EmbeddedServer` 增加独立单线程 `diagnosticWorker` 与 `override fun collectDiagnostic(targetId: Int, callback: IDiagnosticStreamCallback)`：执行 `authenticate()` 与 `clientToken?.isBinderAlive == true` 校验，在 `diagnosticWorker` 上委托 `ShellDiagnosticCollector.collect(targetId, callback)`，不修改 `BridgePolicy.isActive`。

- [ ] **Step 4: 实现 `DiagnosticLogUserService.kt`、`OfficialDiagnosticClient.kt` 并更新 `proguard-rules.pro`**

`DiagnosticLogUserService` 继承 `IDiagnosticLogService.Stub()`，保留默认无参构造，`destroy()` 调用 `exitProcess(0)`；`proguard-rules.pro` 显式 `-keep class app.mystery0.ims.tensor.diagnostics.DiagnosticLogUserService { *; }`。

- [ ] **Step 5: 验证双 flavor 编译通过**

Run: `.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug --console=plain`
Expected: BUILD SUCCESSFUL

---

### Task 3: 协调器短超时独占、诊断路由与 ZIP 打包器（`DiagnosticsExporter`）

**Files:**
- Modify: `app/src/main/java/app/mystery0/ims/tensor/privilege/OperationCoordinator.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/privilege/PrivilegeRuntime.kt`
- Create: `app/src/main/java/app/mystery0/ims/tensor/diagnostics/DiagnosticsExporter.kt`
- Test: `app/src/test/java/app/mystery0/ims/tensor/diagnostics/DiagnosticsExporterTest.kt`

**Interfaces:**
- Consumes: `DiagnosticStreamTarget`, `DiagnosticRedactor`, `DiagnosticSummary`, `OfficialDiagnosticClient`, `EmbeddedConnection`, `ShizukuProvider`
- Produces:
  - `OperationCoordinator.tryExclusiveWithTimeout(timeoutMs: Long, block: suspend () -> T): T?`
  - `PrivilegeRuntime.collectDiagnosticStream(target: DiagnosticStreamTarget, outputFile: File, onResult: ...)` 或统一只读会话执行方法 `PrivilegeRuntime.withDiagnosticSession(timeoutMs: Long = 1_500L, block: suspend (DiagnosticSession) -> Unit): DiagnosticSessionResult`
  - `class DiagnosticsExporter(private val context: Context)`:
    - `data class ExportResult(val zipFile: File, val items: List<DiagnosticItemRecord>, val totalReplacements: Int)`
    - `suspend fun export(): ExportResult`

- [ ] **Step 1: 为 `OperationCoordinator.tryExclusiveWithTimeout` 编写单元测试并在 `OperationCoordinator.kt` 实现**

在 `DiagnosticsExporterTest.kt` 断言：
- 锁空闲时立即获得并执行、递增 `completionVersion`；
- 锁被长期占用时在短超时后返回 `null`，不抛出异常也不破坏已有锁；
- 锁在超时内释放时可成功获得。

- [ ] **Step 2: 在 `PrivilegeRuntime.kt` 增加只读诊断采集入口**

支持在短超时获取 `OperationCoordinator` 锁后：
- 若为 `RECOVERY_REQUIRED` 返回 `SKIPPED_RECOVERY_REQUIRED`；
- 若非 `READY` 返回 `SKIPPED_BACKEND_NOT_READY`；
- 若 1.5 秒内未拿到锁返回 `SKIPPED_OPERATION_IN_FLIGHT`；
- 否则在锁内按当前模式路由：
  - 内置模式直接调 `EmbeddedConnection.current().collectDiagnostic(target.id, callback)`；
  - 外置模式经 `OfficialDiagnosticClient.withService(context)` 依次拉取全部 5 项流（复用同一次临时 `UserService` 连接，减少反复 bind/unbind 耗时，完成后统一 `unbindUserService`）。
- 同步在锁内通过现有 `ShizukuProvider.getSimList(context)` + `readImsCapabilities(context, subId)` 生成 `ims_apn_summary.txt`（单卡异常独立捕获，不阻断整体）。

- [ ] **Step 3: 实现 `DiagnosticsExporter.kt`**

按设计执行：
1. 统一使用 `val cacheRoot = context.externalCacheDir ?: context.cacheDir`，清理超过 24 小时的旧 `tensorims_diag_*.zip`；
2. 采集非特权 `app_state.txt`（版本、设备、只读 `SystemProperties`、后端与恢复态元数据、配置元数据摘要）与 `app_logcat.txt`（`logcat -d -v threadtime -t 3000`，5 秒超时、2 MB 上限）；
3. 执行特权采集（或记录降级跳过原因）；
4. 逐文件经 `DiagnosticRedactor.redactStream(...)` 写入 `ZipOutputStream`，生成 `summary.txt` 写入 zip 根目录；
5. `finally` 中递归删除临时工作目录，返回 `ExportResult`。

- [ ] **Step 4: 运行单元测试并验证双 flavor 编译**

Run: `.\gradlew.bat :app:testTensorDebugUnitTest --tests "app.mystery0.ims.tensor.diagnostics.*" :app:assembleTensorDebug :app:assembleLegacyDebug --console=plain`
Expected: PASS & BUILD SUCCESSFUL

---

### Task 4: 设置页交互升级（含后端未就绪警示确认弹窗）与旧日志功能清理

**Files:**
- Modify: `app/src/main/java/app/mystery0/ims/tensor/viewmodel/AppSettingsViewModel.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/ui/screens/AppSettingsScreen.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/ui/MainActivity.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/AppSettingsRepository.kt`
- Modify: `app/src/main/java/app/mystery0/ims/tensor/Application.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/res/values/app_settings_strings.xml`
- Modify: `app/src/main/res/values-zh-rCN/app_settings_strings.xml`
- Modify: `app/src/main/res/values/strings.xml`
- Modify: `app/src/main/res/values-zh-rCN/strings.xml`
- Modify: `app/src/main/res/values/navigation_ui.xml`
- Modify: `app/src/main/res/values-zh-rCN/navigation_ui.xml`
- Delete: `app/src/main/java/app/mystery0/ims/tensor/ui/LogcatActivity.kt`
- Delete: `app/src/main/java/app/mystery0/ims/tensor/viewmodel/LogcatViewModel.kt`
- Delete: `app/src/main/java/app/mystery0/ims/tensor/LogcatRepository.kt`
- Delete: `app/src/main/java/app/mystery0/ims/tensor/LogReadCursor.kt`
- Delete: `app/src/main/java/app/mystery0/ims/tensor/model/Logcat.kt`
- Delete: `app/src/main/java/app/mystery0/ims/tensor/ui/components/Logcat.kt`
- Delete: `app/src/test/java/app/mystery0/ims/tensor/LogReadCursorTest.kt`

**Interfaces:**
- Consumes: `DiagnosticsExporter`（Task 3）、`PrivilegeRuntime.status`
- Produces:
  - `AppSettingsViewModel.exportingDiagnostics: StateFlow<Boolean>`、`exportDiagnostics()`
  - `AppSettingsScreen` 接收 `backendReady: Boolean`、`exportingDiagnostics: Boolean`、`onExportDiagnostics: () -> Unit`

- [ ] **Step 1: 更新 `AppSettingsViewModel.kt`**

移除 `autoCapture` / `setAutoCapture`；新增 `exportingDiagnostics: StateFlow<Boolean>` 与 `exportDiagnostics()`：在 `viewModelScope` 调用 `DiagnosticsExporter(application).export()`，成功后通过 `${application.packageName}.logcat_fileprovider` 以 `application/zip` 拉起 `Intent.createChooser(Intent(Intent.ACTION_SEND)...)`，失败时记录日志并弹 Toast 提示。

- [ ] **Step 2: 更新 `AppSettingsScreen.kt` 与 `MainActivity.kt`**

- 设置页「诊断与日志」分组仅保留单一入口「导出诊断报告」（`first = true, last = true`），导出进行中右侧显示 `CircularProgressIndicator` 并禁用点击。
- 点击后按 `backendReady` 弹出对应确认对话框：
  - `backendReady == true`：常规确认框，列出采集内容与自动脱敏说明，按钮「取消」/「开始导出」；
  - `backendReady == false`：后端未就绪警示确认框，明确告知当前后端未就绪，导出将缺失基带日志和系统 IMS/运营商快照等重要数据、可能影响问题排查，提供「取消」/「仍然导出」按钮。
- `MainActivity.kt` 传入 `backendReady = backendStatus.isReady`、`exportingDiagnostics`、`onExportDiagnostics = appSettingsViewModel::exportDiagnostics`，移除 `LogcatActivity` 启动代码。

- [ ] **Step 3: 清理旧日志代码、偏好读写、Manifest 与中英文字符串资源**

删除所有旧 Logcat 文件和 `LogReadCursorTest.kt`；移除 `AppSettingsRepository` 与 `Application` 中的 `autoCapture` / `LogcatRepository` 调用；从 `AndroidManifest.xml` 移除 `LogcatActivity`；双语新增诊断报告相关文案并删除不再使用的旧 Logcat 字符串资源。

- [ ] **Step 4: 验证双 flavor 编译与 Lint（`UnusedResources = 0`）**

Run: `.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug :app:lintTensorDebug :app:lintLegacyDebug --stacktrace --console=plain`
Expected: BUILD SUCCESSFUL，且 Lint 报告中 `UnusedResources` 为 0。

---

### Task 5: 文档同步与全量回归验证

**Files:**
- Modify: `AGENTS.md`

- [ ] **Step 1: 更新 `AGENTS.md` 中的包结构与设置页/诊断日志约定**

同步移除对 `LogcatRepository`、`LogcatViewModel`、自动日志开关、日志页的过时描述，补充 `diagnostics/` 诊断导出、双模式只读流式采集（内置 `EmbeddedServer` + 外置 `DiagnosticLogUserService`）及自动脱敏约束。

- [ ] **Step 2: 执行完整验证（双 flavor debug 编译、纯 Kotlin 单元测试、Lint 及 release 混淆编译检查）**

Run:
```powershell
.\gradlew.bat :app:testTensorDebugUnitTest --tests "app.mystery0.ims.tensor.diagnostics.*" :app:testLegacyDebugUnitTest --tests "app.mystery0.ims.tensor.diagnostics.*" --console=plain
.\gradlew.bat :app:assembleTensorDebug :app:assembleLegacyDebug :app:lintTensorDebug :app:lintLegacyDebug --stacktrace --console=plain
```
Expected: 全部通过，无新增编译警告或未使用资源。
