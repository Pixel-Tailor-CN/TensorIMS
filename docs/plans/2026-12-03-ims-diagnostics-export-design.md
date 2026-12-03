# 定向 IMS 诊断报告导出设计

## 意图与目标

用户在反馈 IMS 注册失败、VoLTE/VoWiFi/VoNR 不生效或配置异常时，现有的应用内 `logcat` 仅能捕获 TensorIMS 自身日志，缺乏系统电信服务快照和基带无线电（`radio`）日志，经常无法定位根因。直接触发 Android 开发者选项中的完整系统 Bug Report 又存在耗时过长（1–3 分钟）、体积过大（30–150 MB）、App 无法直接拿回 zip 以及包含大量无关敏感隐私等问题。

本设计将现有的「应用日志查看器 + 常驻自动采集」替换为设置页的一键「导出诊断报告（`.zip`）」能力：用户需要反馈问题时，点击一次即可在数秒内完成定向采集、自动脱敏与打包，直接拉起系统分享上传，同时覆盖外置 Shizuku、内置服务以及后端未就绪三种场景。

## 范围边界

- **目标**：
  - 移除应用内实时日志查看页（`LogcatActivity` 及相关 UI/ViewModel）与设置页的「自动启用日志记录」开关及常驻后台 `logcat` 子进程（`LogcatRepository`、`LogReadCursor`）。
  - 在应用设置页保留唯一的「日志与诊断」入口：**「导出诊断报告」**，点击后弹出简洁说明确认（告知将采集的内容范围与自动脱敏说明），确认后显示采集进度并生成 `.zip` 诊断包，拉起系统分享菜单。
  - **双模式完整采集**：外置 Shizuku 与内置服务均支持采集：
    1. 系统与基带缓冲区日志（`logcat -b main,system,radio -d`）；
    2. 系统电信服务只读快照（`dumpsys carrier_config`、`dumpsys phone`、`dumpsys isub`、`dumpsys telephony.registry`）；
    3. 当前活跃 SIM 的能力状态与 APN 修改检测摘要（复用既有只读读取路径，不含密码字段）；
    4. 设备、系统、基带与关键只读系统属性，以及 TensorIMS 自身状态摘要（版本、包身份、后端状态、恢复态与本地配置/历史元数据）；
    5. TensorIMS 应用侧自身缓冲区日志（`logcat -d`，作为后端未就绪或系统日志失败时的兜底，亦单独保留便于快速阅读）。
  - **单项失败不阻断打包**：任意单项超时、权限受限或异常时，将错误原因写入报告汇总 `summary.txt` 并继续打包其余内容。
  - **后端未就绪、恢复态与在途操作安全降级**：
    - 后端未连接/未授权时仍允许导出，自动跳过特权项，保留设备信息、后端状态、本地配置摘要与应用自身 `logcat -d`。
    - 后端处于 `RECOVERY_REQUIRED`（恢复态）时，不发起任何特权采集或权限委托，也不修改恢复态状态机，仅安全采集非特权本地信息（含恢复原因与操作日志摘要），确保用户遇到恢复态故障时仍能导出诊断包反馈。
    - 存在在途特权操作占用协调器锁（如卡住的写入）时，短等待后立即降级跳过特权采集，不阻塞导出流程。
  - **默认自动脱敏**：所有写入 zip 的文本内容均经统一脱敏规则处理，遮蔽个人敏感标识（IMEI、IMSI、ICCID、手机号/MSISDN、SIM 序列号、经纬度、小区定位 ID 等），保留 MCC/MNC、错误码、配置键值与排查上下文。
- **非目标**：
  - 不再提供手机端实时滚动查看日志界面，也不提供后台常驻日志录制。
  - 不触发开发者选项完整系统 Bug Report，不采集屏幕截图、剪贴板、其他无关应用私有数据或账号信息。
  - 不向内置桥接或外置 `UserService` 引入通用命令执行（任意命令字符串/参数拼接）或任意 Binder 转发接口；所有特权诊断采集均严格绑定到写死的固定只读枚举项。
  - 不提供“关闭脱敏导出原始敏感信息”开关（首版统一自动脱敏，避免用户误传未脱敏隐私到公开 Issue）。

## 方案对比与决策

1. **方案 1（已选定）：双模式统一走 `shell` 域固定只读枚举 + AIDL 分块流式回传 + 自动脱敏 + 单项失败不阻断打包**
   - `logcat -b main,system,radio -d` 与 `dumpsys carrier_config / phone / isub / telephony.registry` 统一在真实 `shell` 域（`u:r:shell:s0`，或 root）中按固定只读枚举执行（内置模式走 `EmbeddedServer`，外置模式走极简窄作用域 Shizuku `UserService`），两者共用同一份固定白名单采集实现 `ShellDiagnosticCollector`，通过 `IDiagnosticStreamCallback.onChunk(byte[])`（64 KB 分块）流式回传给 App；
   - 当前活跃 SIM / IMS 能力与 APN 修改摘要复用既有只读 `SimReader` / `ImsCapabilityReader` 路径。
   - **为什么不用 `Instrumentation + IBinder.dump(appFileFd)`**：在非 root、SELinux Enforcing 的 release APK 上，把 `untrusted_app` 打开的文件描述符（带独立 MLS category 的 `app_data_file`）跨 Binder 传给 `u:r:shell:s0` 或 `u:r:radio:s0` 会被 `selinux_binder_transfer_file` 拒绝；同时新增 `Instrumentation` 还会引入新的权限委托清理与 `OperationJournal` 恢复态耦合。改由 `u:r:shell:s0` 进程直接跑固定 `dumpsys` / `logcat` 并经 AIDL 分块回传，**0 跨 domain FD 传递、0 Binder 1 MB 超限、0 pipe 死锁、0 新增权限委托残留风险**，且完全符合 AOSP `shell.te` 官方策略。
2. **方案 2：不引入 Shizuku UserService，外置模式跳过 `radio` 日志与 `dumpsys`**
   - 未选原因：大量反馈 IMS 注册失败的用户使用外置 Shizuku，缺少 `radio` 日志与电信 `dumpsys` 将无法定位 SIP/IMS 注册拒绝码与运营商配置覆盖状态。
3. **方案 3：调用系统原生 Bug Report（`requestInteractiveBugReport` / `bugreportz`）**
   - 未选原因：耗时 1–3 分钟、体积 30–150 MB、隐私风险极高，且 `requestInteractiveBugReport` 无法由 App 自动获取产物、`BugreportManager` 对第三方包名有系统白名单限制。

## 关键架构与设计

### 1. 固定只读诊断项与 AIDL 契约

在 `app.mystery0.ims.tensor.bridge` 中定义固定只读采集目标与分块流式回调，内置服务与外置 Shizuku `UserService` 共用：

- **固定目标 ID（整型常量枚举 `DiagnosticStreamTarget`，不接受任何命令字符串或外部参数）**：
  1. `SYSTEM_RADIO_LOGCAT = 1` → `logcat -b main,system,radio -d -v threadtime -t 5000`（单次超时 8 秒，输出上限 4 MB）
  2. `DUMPSYS_CARRIER_CONFIG = 2` → `dumpsys carrier_config`（单次超时 5 秒，输出上限 4 MB）
  3. `DUMPSYS_PHONE = 3` → `dumpsys phone`（单次超时 5 秒，输出上限 4 MB）
  4. `DUMPSYS_ISUB = 4` → `dumpsys isub`（单次超时 5 秒，输出上限 2 MB）
  5. `DUMPSYS_TELEPHONY_REGISTRY = 5` → `dumpsys telephony.registry`（单次超时 5 秒，输出上限 2 MB）
- **共享只读执行器 `ShellDiagnosticCollector`**：
  - 按目标 ID 查表映射为写死的 `List<String>` 命令（无 shell 解释器、无用户输入拼接），在子进程中执行，读取标准输出（及有限错误输出）按 64 KB 分块调用 `IDiagnosticStreamCallback.onChunk(data)`；
  - 达到字节上限或超时后立即 `destroyForcibly()` 销毁子进程，并调用 `onComplete(truncated, exitCode, errorMessage)`；
  - 无持久状态，不修改任何系统设置，不发起 `startDelegateShellPermissionIdentity`。
- **AIDL 接口**：
  - `IDiagnosticStreamCallback.aidl`：`void onChunk(in byte[] data);`、`void onComplete(boolean truncated, int exitCode, String error);`
  - `IEmbeddedServer.aidl`：新增 `void collectDiagnostic(int targetId, IDiagnosticStreamCallback callback);`，同步升级 `BridgeProtocol.VERSION`（`1 -> 2`），确保旧版内置服务在连接校验阶段明确提示重启升级，避免 AIDL 事务码错位。服务端内部校验 `authenticate()` 与 `clientToken.isBinderAlive`，在独立单线程诊断执行器上运行，不修改 `BridgePolicy.isActive`。
  - `IDiagnosticLogService.aidl`（外置 Shizuku `UserService`）：仅暴露 `void collectDiagnostic(int targetId, IDiagnosticStreamCallback callback);` 与 `void destroy();`。对应实现 `DiagnosticLogUserService`（调用 `destroy()` 时执行 `exitProcess(0)`），每次导出按需 `Shizuku.bindUserService(..., daemon = false)`，采集完成或失败均在 `finally` 中立即 `Shizuku.unbindUserService(..., remove = true)` 释放进程。

### 2. 导出编排与并发/降级策略

新建 `DiagnosticsExporter`（`app.mystery0.ims.tensor.diagnostics` 包）统一在 `Dispatchers.IO` 编排导出流程：

1. **准备目录与清理旧缓存**：
   - 统一使用 `val cacheRoot = context.externalCacheDir ?: context.cacheDir`；
   - 工作目录为 `cacheRoot/diagnostics_work/<timestamp>_<uuid>/`，最终 zip 输出到 `cacheRoot/tensorims_diag_<flavor>_<yyyyMMdd_HHmmss>.zip`（已由既有 `logcat_filepaths.xml` 覆盖，无需更改 `FileProvider` authority）；
   - 打包结束后无论成功失败均删除本次工作目录，并顺带清理 `cacheRoot` 中超过 24 小时的历史 `tensorims_diag_*.zip`。
2. **采集本地非特权信息（始终执行）**：
   - `app_state.txt`：App 版本、`applicationId`、`flavor`、设备型号/Android 版本/安全补丁、关键只读系统属性（`gsm.version.baseband`、`ro.build.fingerprint`、`ro.carrier`、`gsm.sim.operator.numeric`、`gsm.operator.numeric`、`persist.dbg.*` 等）、当前后端模式/连接状态/错误码、自动恢复开关与暂停状态、恢复态原因及脱敏后的操作日志与配置元数据（不输出原始 ICCID/IMSI）。
   - `app_logcat.txt`：由 App 进程执行 `logcat -d -v threadtime -t 3000` 一次性抓取本应用缓冲区日志（超时 5 秒、上限 2 MB）。
3. **非阻塞/短等待协调特权只读采集**：
   - 检查 `PrivilegeRuntime.status.value`：
     - 若处于 `RECOVERY_REQUIRED`：不触碰特权通道，全部特权项记为 `SKIPPED_RECOVERY_REQUIRED`；
     - 若不是 `READY`：全部特权项记为 `SKIPPED_BACKEND_NOT_READY`；
     - 若为 `READY`：使用短超时（最多等待 1.5 秒尝试获取 `OperationCoordinator` 独占权；新增 `OperationCoordinator.tryExclusiveWithTimeout(timeoutMs)`，避免短暂状态刷新刚巧占锁导致误跳过，同时又绝不被卡住的写入无限阻塞）。
       - 若 1.5 秒内未获得锁：不等待，全部特权项记为 `SKIPPED_OPERATION_IN_FLIGHT` 并直接继续本地打包；
       - 获得锁后再次确认后端仍为 `READY` 且未进入 `RECOVERY_REQUIRED`，在锁内依次执行：
         1. 通过当前选定后端（内置走 `EmbeddedConnection` / 外置走临时绑定的 `DiagnosticLogUserService`）逐项拉取 5 个固定诊断流并落盘到临时工作目录；
         2. 复用既有只读 `ShizukuProvider.getSimList()` 与逐卡 `readImsCapabilities(subId)` 采集 SIM/IMS 能力与 APN 修改检测摘要，写入 `ims_apn_summary.txt`（仅只读，单项异常同样记录错误不中断打包）。
       - 因为整个过程处于 `OperationCoordinator` 锁内，`OperationCoordinator.busy` 为 `true`，自动防止 `EmbeddedIdleStopController` 在导出期间误停内置服务；同时不新建 `OperationJournal`，不破坏现有恢复态不变量。
4. **自动脱敏与 ZIP 打包**：
   - `DiagnosticRedactor`（纯 Kotlin）逐行流式读取工作目录中的每个文本文件并直接写入 `ZipOutputStream`，避免把大文件整份读入内存，同时对单条文件执行大小上限保护（最大 4 MB，超出截断并追加 `[TRUNCATED]` 标记）：
     - 键值型敏感字段（不区分大小写，覆盖 `dumpsys` 与 `radio` 日志常见格式）：`imei`、`meid`、`esn`、`imsi`、`iccid`、`iccId`、`subscriberId`、`deviceId`、`phoneNumber`、`line1Number`、`msisdn`、`mdn`、`simSerialNumber`、`cardId`、`eid`、`gid1`、`nai`、`impu`、`impi`、`mNumber`、`mIccId`、`mCardString`；其中 IMSI/ICCID 类保留前 5–6 位（MCC+MNC/发卡行前缀）后掩码，其余替换为 `<REDACTED>`；
     - SIP URI 用户段：`sip:<user>@ims.mncXXX.mccYYY.3gppnetwork.org` 保留 `@` 后的运营商域名，仅将 `@` 前脱敏为 `<REDACTED_USER>`；
     - 独立敏感数字串：19–20 位纯数字（ICCID）、带 `+86` 前缀或明确手机号上下文的 11 位号码；
     - 位置与小区精确标识：`latitude`、`longitude`、`mCid`、`mPci`、`mTac`、`mNci` 脱敏占位，保留网络制式（NR/LTE/IWLAN）、PLMN（MCC/MNC）、频段与注册/错误码。
   - 生成 `summary.txt` 置于 zip 根目录：列出每项采集状态（`OK` / `OK_TRUNCATED` / `SKIPPED_BACKEND_NOT_READY` / `SKIPPED_RECOVERY_REQUIRED` / `SKIPPED_OPERATION_IN_FLIGHT` / `TIMEOUT` / `FAILED: <reason>`）、总耗时、脱敏替换计数与各文件大小。
   - 打包完成后，通过现有 `${applicationId}.logcat_fileprovider` 以 `application/zip` MIME 类型拉起 `Intent.ACTION_SEND` 系统分享。

### 3. UI 与交互变更

- **应用设置页（`AppSettingsScreen`）**：
  - 「日志」分组改为「诊断与日志」，仅保留 **1 项**：「导出诊断报告」（`GroupedSettingsItem(first = true, last = true)`）：
    - 副标题简明说明：采集设备状态、IMS/运营商快照与系统日志（已自动脱敏）并导出为 zip 供问题反馈。
    - 采集进行中显示进度状态并禁用重复点击。
  - 点击「导出诊断报告」后按当前后端状态弹出对应确认弹窗：
    - **后端就绪（`READY`）**：列出将采集的内容范围（设备与后端状态、IMS/运营商快照、APN 修改状态及系统/基带日志）以及默认自动脱敏说明（手机号、IMEI/IMSI/ICCID、小区定位等），操作按钮为「取消」/「开始导出」；
    - **后端未就绪（含未选择、未连接、未授权、连接中或 `RECOVERY_REQUIRED`）**：弹出独立警示确认框，明确告知用户当前后端未就绪，导出将缺失系统/基带日志与 IMS/运营商快照等重要数据、可能影响问题排查，同时不阻止导出，提供「取消」与「仍然导出」按钮（点击「仍然导出」即采集并导出已脱敏的基础状态与应用日志包）；
    - 确认后执行导出，完成后直接弹出系统分享面板，失败时 Toast 提示原因。
- **移除旧日志界面与常驻采集**：
  - 删除 `LogcatActivity`、`LogcatViewModel`、`LogcatRepository`、`LogReadCursor`、`model/Logcat.kt`、`ui/components/Logcat.kt` 及 `AndroidManifest.xml` 中 `LogcatActivity` 声明；
  - 移除 `AppSettingsRepository` / `AppSettingsViewModel` / `Application` 中 `autoCapture` 偏好与开机自动启动逻辑；
  - 同步清理不再使用的旧日志字符串资源，确保 `lint` `UnusedResources` 为 0。

### 4. 安全与混淆约束

- `proguard-rules.pro` 补充保留：
  - `DiagnosticLogUserService` 及其构造函数（供外置 Shizuku 反射加载）；
  - `app.mystery0.ims.tensor.bridge.**` 已有 `-keep` 规则，自动覆盖新建的 `IDiagnosticStreamCallback` 与 `IDiagnosticLogService` AIDL。
- `ShellDiagnosticCollector` 仅接受白名单整型 `targetId`，严禁任何命令字符串拼接或开放任意 shell 执行。

## 留待实现时落地的细节

- 新增纯 Kotlin 单元测试覆盖：`DiagnosticRedactor`（验证 IMEI/IMSI/ICCID/手机号/SIP URI/小区坐标脱敏，且保留 MCC/MNC、CarrierConfig 键、IMS 错误码）、`DiagnosticStreamTarget` 白名单映射与 `summary.txt` 汇总/降级状态逻辑。
- 双语字符串资源同步更新（`values/` 与 `values-zh-rCN/`），验证双 flavor（`tensorDebug` / `legacyDebug`）编译、单元测试、Lint（`UnusedResources = 0`）和 release 混淆编译。
- 同步更新 `AGENTS.md` 中关于设置页与诊断日志导出的约定说明。
