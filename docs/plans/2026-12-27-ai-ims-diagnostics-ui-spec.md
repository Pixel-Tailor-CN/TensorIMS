# TensorIMS AI 诊断助手 UI 界面与元素最终定稿规范

> **状态**：已由「架构师」结合「Codex UI 辅助」提案最终拍板定稿，作为实施计划 Task 5 唯一权威 UI 实现规范（以独立二级页面 `ui/screens/AiProviderSettingsScreen.kt` 替代原计划初拟的 `AiProviderSettingsDialog.kt`）。

## 1. 路由与页面拓扑

### 1.1 导航路由扩展（`TensorImsRoutes.kt`）
新增两个路由常量（统一挂载在 `MainActivity.kt` 的 `NavHost`，沿用既有 `activityLike*Transition`）：
- `const val AI_DIAGNOSTICS = "ai_diagnostics"`
- `const val AI_PROVIDER_SETTINGS = "ai_provider_settings"`

> 注：从 `ImsStatusSheet` 传入的单卡上下文（`focusSubId: Int?`）通过 `AiDiagnosisViewModel.openWithFocusSim(subId)`（或 `focusSim(subId)`）写入进程内存会话目标，**不写入导航字符串参数**，避免路由复用或返回栈重建时重复覆盖用户后续手动切换的关注卡。

### 1.2 入口接入规范
1. **应用设置页入口（`AppSettingsScreen.kt`）**
   - 在现有 `SettingsSection(stringResource(R.string.settings_diagnostics))` 内置于首位（`first = true, last = false`），原「导出诊断报告」调整为 `first = false, last = true`：
     - `icon = Icons.Rounded.AutoAwesome`
     - `title = R.string.ai_diag_title`（「AI IMS 诊断助手」）
     - `summary`：已配置供应商时显示已配置的 `modelId`（如 `deepseek-chat · 点击进入`）；未配置时显示 `R.string.ai_diag_entry_summary_unconfigured`
     - `onClick`：调用 `onOpenAiDiagnostics()`（不锁定单卡，进入后可查看全卡或任选单卡；即使后端未就绪或正在导出 ZIP 也允许进入查看既有会话/引导，仅采集按钮与导出互斥）
2. **首页与 IMS 状态底部面板快捷入口（`HomeScreen.kt` + `ImsStatusSheet.kt`）**
   - `HomeScreen` 新增回调 `onOpenAiDiagnosticsForSim: (Int) -> Unit` 并透传至 `ImsStatusSheet`。
   - `ImsStatusSheet` 同步支持 `ImsCapabilityStatus.isRegistering`：IMS 行在 `value.isRegistered` 为真显示「已注册（`POSITIVE`）」；否则若 `value.isRegistering` 为真显示「正在注册（`INFO`）」；其余显示「未注册（`NEUTRAL`）」。若未注册且 `unregisteredReasonCode != null`，在 IMS 行下方以 `bodySmall` + `onSurfaceVariant` 补充展示原因码数字（如 `原因码: 504`）。
   - **「AI 诊断此卡」按状态分级权重**（仅在 `target != null && target.subId >= 0 && status != null` 时显示）：
     - 当 `!value.isRegistered && !value.isRegistering`（明确未注册异常态）：在 `Refresh / Restart IMS` 按钮组上方独立一行显示全宽 `FilledTonalButton`（`Icons.Rounded.AutoAwesome` + `R.string.ai_diag_diagnose_this_sim`）。
     - 当 `value.isRegistered || value.isRegistering`（已注册或注册中）：在 `Refresh / Restart IMS` 的 `FlowRow` 内以低调 `TextButton` 显示（`Icons.Rounded.AutoAwesome` + `R.string.ai_diag_diagnose_this_sim`）。
     - **交互行为**：点击后先关闭 `ImsStatusSheet`，调用 `aiDiagnosisViewModel.focusSim(target.subId)`，再导航至 `AI_DIAGNOSTICS`。**严禁修改首页 `MainActivity` 的 `selectedSubId`**。

### 1.3 跨页草稿交接与返回拓扑（`MainActivity.kt`）
- `AiDiagnosisScreen` 跳往 `IMS_CONFIG`（载入草稿或导航提示重置）、`APN_IPV6`、`ADVANCED_TOOLS`、`BACKEND_SETTINGS`、`AI_PROVIDER_SETTINGS` 时，均保留 `AI_DIAGNOSTICS` 在回退栈中且 `AiSessionManager` 驻留 Application 级，用户应用配置后按返回键即无缝回到原对话与原快照。
- 仅在用户点击 `AiDraftProposalCard` 的「载入到 IMS 配置草稿」并通过冲突确认后，`MainActivity` 才将 `selectedSubId` 设为 `import.subId`（强制脱离 `-1` 全卡模式）、调用 `imsConfigViewModel.enqueueDraftImport(import)` 并导航至 `IMS_CONFIG`。

---

## 2. `AiDiagnosisScreen` 四段式布局、WindowInsets/IME 规范与自动滚底规则

### 2.1 Manifest 与 WindowInsets/IME 硬规范
1. **`AndroidManifest.xml`**：`MainActivity` 节点补充 `android:windowSoftInputMode="adjustResize"`，保证 Android 13–17 全版本下 `WindowInsets.ime` 实时分发且不顶飞 `TopAppBar`。
2. **`AiDiagnosisScreen` `Scaffold` 结构**：
   - `Scaffold`：`contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)`。
   - **禁止**在对话页使用 `PageInsets.kt` 的 `pageContentPadding` 或 `ScrollEndSpacer`（两者专为无底栏滚动页设计，混用会导致键盘遮挡或双重底部留白）。
   - **`topBar`**：`CenterAlignedTopAppBar`：
     - `navigationIcon`：返回按钮（`Icons.AutoMirrored.Rounded.ArrowBack`）。
     - `title`：主标题 `R.string.ai_diag_title`（`titleLarge`）；当锁定单卡或指定关注单卡时，下方附单行截断副标题（`labelSmall`, `onSurfaceVariant`, `maxLines = 1, overflow = TextOverflow.Ellipsis`），显示目标卡名（如「SIM 2 · 中国移动」）。
     - `actions`：
       1. 「清空会话」`IconButton`（`Icons.Rounded.DeleteOutline`）：仅当存在消息或快照且非采集中时启用；点击弹二次确认 `AlertDialog`（明确说明将取消当前生成、删除本地诊断快照并失效所有未载入建议）。
       2. 「供应商设置」`IconButton`（`Icons.Rounded.Tune` 或 `Icons.Rounded.Settings`）：随时可用，导航至 `AI_PROVIDER_SETTINGS`；若尚未配置供应商，图标右上角附 `Badge(containerColor = MaterialTheme.colorScheme.tertiary)` 提示。
   - **`bottomBar`（底部 Composer 区域）**：
     - 外层 `Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp)` 延伸至屏幕底部透明导航栏下方。
     - 内部容器施加：
       ```kotlin
       Modifier
           .fillMaxWidth()
           .windowInsetsPadding(
               WindowInsets.navigationBars
                   .union(WindowInsets.ime)
                   .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
           )
           .padding(horizontal = 12.dp, vertical = 8.dp)
       ```
     - **两种状态**：
       - **未配置供应商**：显示单行提示条（`Icons.Rounded.KeyOff` + `R.string.ai_diag_configure_provider_hint`）+ `FilledTonalButton`「去配置」（导航至 `AI_PROVIDER_SETTINGS`）。**此状态下仍允许顶部采集快照**。
       - **已配置供应商**：左侧圆角输入容器（`RoundedCornerShape(24.dp)`, `surfaceContainerHigh`, 1–4 行自动增高，无快照时占位符显示“请先采集当前诊断快照”并禁用发送按钮；有快照时占位符为 `R.string.ai_diag_input_placeholder`；采集快照中或生成中允许打字但禁用发送）；右侧单一 `48.dp` 圆形动作按钮：
         - 空闲态：`FilledIconButton`（`Icons.AutoMirrored.Rounded.Send`），仅在输入非空白且已有快照且未采集中时启用；
         - 流式生成 / 工具检索中：切换为 `FilledTonalIconButton(containerColor = errorContainer, contentColor = onErrorContainer)` 显示 `Icons.Rounded.Stop`（「停止生成」）。
   - **主内容区（`Box` 包裹 `Column`）**：
     - 容器修饰符：`Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding)`（`innerPadding.calculateBottomPadding()` 由 `Scaffold` 自动跟踪 `bottomBar + IME` 实时高度，**绝不额外叠 `imePadding()`**）。
     - 内部纵向分为：
       1. 固定吸顶的**紧凑快照状态条**（位于 `TopAppBar` 正下方，不随聊天滚走）；
       2. `Box(Modifier.weight(1f).fillMaxWidth())` 承载对话 `LazyColumn`（`contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)`, `verticalArrangement = Arrangement.spacedBy(12.dp)`）以及右下角浮动「返回最新」按钮。

### 2.2 自动滚底与防打断规则（硬规范）
- 维护 `isNearBottom: Boolean`（通过 `derivedStateOf` 计算：列表为空，或最后一项可见且其底部距视口底部 `<= 64.dp`）。
- 仅在以下两种情况自动滚到底部：
  1. 用户主动点击「发送」或快捷提问 Chip 后，立即 `animateScrollToItem(lastIndex)`；
  2. 流式文本增量更新或新工具步骤追加时，**仅当 `isNearBottom == true`** 才执行节流/合并滚动（避免每帧抖动，按每 ~120ms 或行追加触发滚动）。
- 用户手动上翻离开底部 `> 64.dp` 后，**立即暂停自动滚底**，并在对话区右下角（距右 `16.dp`、距底 `12.dp`）以 `AnimatedVisibility(fadeIn() + scaleIn())` 显示 `SmallFloatingActionButton`（`Icons.Rounded.ArrowDownward`，语义描述「返回最新消息」），点击后平滑滚回底部并恢复自动跟随。

### 2.3 前后台与停止生成

- 诊断页在采集或生成期间通过 `DisposableEffect` 设置当前 `LocalView.keepScreenOn`，任务结束或离开页面时撤销。仅用于前台常亮，不持有 WakeLock。
- 切到后台、配置重建或离开组合时不自动停止会话。返回前台继续显示当前进度或结果。进程被系统回收后无法续传。
- 用户点击「停止生成」才标记手动停止的位置。Activity 持有的 `AiDiagnosisViewModel` 在 `onCleared()` 中取消会话任务，不改写 `stoppedAt`。

---

## 3. 顶部目标 SIM 选择与快照状态条

### 3.1 静态/动态色板多重辨识原则
由于 `Color.kt` 浅色静态主题下 `primaryContainer` 与 `secondaryContainer` 均为 `#FFD9DF`，**全页面禁止仅靠颜色区分语义状态**，必须统一采用「**容器色 + 专属图标 + 短文案标签**」三要素组合：

| 语义状态 | 容器色 / 前景色 | 专属图标 |
| :--- | :--- | :--- |
| 完整快照 / 正常就绪 | `surfaceContainerHigh` + `primary` 图标 | `Icons.Rounded.CheckCircleOutline` |
| 部分快照（采集时后端未就绪或中途 `RECOVERY_REQUIRED`，证据有限） | `tertiaryContainer` / `onTertiaryContainer` | `Icons.Rounded.WarningAmber` |
| 阻断错误 / 采集失败 / 后端恢复态警示 | `errorContainer` / `onErrorContainer` | `Icons.Rounded.ErrorOutline` |
| 采集中 / 工具执行中 | `surfaceContainerHigh` + `CircularProgressIndicator(16.dp)` | 动态进度环 |
| 无快照 | `surfaceContainer` + `onSurfaceVariant` | `Icons.Rounded.Troubleshoot` |

### 3.2 顶部紧凑快照状态条（默认紧凑高度）
- 水平布局（`Surface`, `fillMaxWidth()`, 左右内边距 `16.dp`，垂直 `8.dp`，底部分隔线 `HorizontalDivider(color = outlineVariant)`）：
  - **左侧可点击区（`weight(1f)`，最小高度 `48.dp`，点击打开「快照详情 `ModalBottomSheet`」）**：
    - 状态图标 + 主文案（如「完整快照 · 14:20」「部分快照 · 缺系统日志 · 14:20」「尚未采集诊断快照」）；
    - 若当前快照为部分快照，主文案下方附 `labelSmall` 警示：“采集时后端未就绪，缺少基带与系统日志，证据有限”；
    - 若快照采集时完整但**当前后端已因闲置自动停止或未就绪**，快照状态仍保持「完整快照 · 14:20」**绝不降级标黄**，仅在用户主动点「更新快照」或「载入草稿」时提示当前后端未就绪。
  - **右侧动作区**：
    - `FilledTonalButton`（或已有快照后用紧凑 `OutlinedButton`）：无快照时文案「采集快照」，有快照时文案「更新快照」；
    - 禁用条件：正在采集中、AI 正在生成/执行工具循环、或应用级诊断导出正在占用采集锁；
    - **后端未就绪点击「采集/更新快照」**：弹轻量 `AlertDialog`（提示当前后端未就绪，采集将缺失基带与系统日志，提供「前往后端设置」与「仍然采集本地快照」两选项），确保离线或未配置供应商时也能先冻结现场。

### 3.3 快照详情与目标卡切换 `ModalBottomSheet`
点击顶部状态条展开，包含 3 块清晰分区：
1. **诊断关注对象**：
   - 若通过 `ImsStatusSheet` 单卡锁定进入，显示锁定提示条（如「当前锁定 SIM 2」+ 提供「切换为全部 SIM」次要按钮允许用户显式解锁）；
   - 多卡且未锁定时，展示 `FlowRow` `FilterChip`（`全部活跃 SIM`、`SIM 1 · ...`、`SIM 2 · ...`）。附一行说明：系统诊断日志可能同时包含其他 SIM 的脱敏信息。
2. **当前快照采集清单**（`currentSnapshot`）：
   - 采集时间窗、总耗时、采集时后端模式与代际信息、以及是否存在可对比的 `previousSnapshot`（显示时间）；
   - 单列“SIM 列表读取”状态。只要 `simListStatus` 非 `OK` 就提示部分快照，不能把读取异常解释成无卡。AI 快照的 `sources` 不列出 `ims_apn_summary`，本地 ZIP 继续保留摘要文件。
   - 逐项列表展示 5 路 Shell 流（`radio_logcat`、`carrier_config`、`phone`、`isub`、`telephony.registry`）、逐卡只读状态（`IMS 能力` / `CarrierConfig`）及本地 `app_logcat` 的状态徽章（`完整` / `尾部截断 4 MiB` / `跳过` / `超时` / `失败`）。
3. **快捷动作**：若实时后端处于 `RECOVERY_REQUIRED` 或未就绪，底部提供「前往特权模式设置」`OutlinedButton`。

### 3.4 空状态引导与快捷提问 Chip
- **空状态（`currentSnapshot == null && messages.isEmpty()`）**：
  - 居中垂直卡片（`RoundedCornerShape(24.dp)`, `surfaceContainerLow`, `padding(20.dp)`，最大宽 `520.dp`）：
    - 标题：「开始受控只读 IMS 诊断」
    - 简明 3 步列表（带数字圆标 `1 / 2 / 3`）：
      1. 确认特权后端就绪（未就绪亦可先采集本地基础状态）；
      2. 复现故障现场（如开关飞行模式后等待 VoLTE / VoWiFi / VoNR 注册失败）；
      3. 点击下方采集快照，随后向自配置的 AI 助手提问排查根因。
    - 全宽主按钮 `Button`：「立即采集当前快照」（允许未配置供应商时点击）。
    - 若尚未配置供应商，主按钮下方附一行 `TextButton`：「配置 AI 供应商接口」。
- **已有快照、尚无对话（`currentSnapshot != null && messages.isEmpty()`）**：
  - 展示已冻结快照摘要卡（设备、系统/基带版本、各卡 IMS 注册态一览）+ `FlowRow` 快捷提问 `AssistChip`（已配置供应商时可点击直接走标准发送流程）：
    - 「分析当前 IMS 未注册原因」
    - 「核查 VoLTE / VoWiFi / VoNR 配置与能力」
    - 若存在 `previousSnapshot`：「对比更新快照前后的变化」

---

## 4. 消息流、可折叠工具轨迹分组、证据查看 `ModalBottomSheet` 与 `AiMessageBlocks`

### 4.1 消息项视觉规范
1. **用户消息**：右对齐，`BoxWithConstraints` 限制最大宽度 `82%`，`Surface(shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp), color = primaryContainer, contentColor = onPrimaryContainer)`，内边距 `horizontal = 14.dp, vertical = 10.dp`，字体 `bodyLarge`。
2. **快照更新分隔提示条（对话流内插）**：
   - 每次在已有对话中成功「更新快照」后，向 UI 消息流插入轻量居中系统分隔条（不计入用户提问、不污染协议历史）：
     - 居中胶囊（`surfaceContainerLow`, `RoundedCornerShape(16.dp)`）：`Icons.Rounded.Update` + `已更新快照 · 14:35` + 内联 `TextButton`「对比更新前后变化」（点击直接发起对比提问，生成中禁用）。
3. **可折叠工具检索轨迹分组（`ToolTraceGroup`）**：
   - 同一轮 AI 回复中连续产生的工具调用（1～12 步）**强制合并为单一折叠卡片**，防止刷屏淹没结论：
     - 外观：`Surface(shape = RoundedCornerShape(16.dp), color = surfaceContainerLow, border = BorderStroke(1.dp, outlineVariant))`，宽度 `fillMaxWidth()`。
     - **折叠态（默认）**：头部（最小高 `48.dp`），左侧图标（运行中 `CircularProgressIndicator(16.dp)`，完成 `Icons.Rounded.ManageSearch`），中间摘要文案（运行中：`正在检索基带日志…（第 3 步）`；完成后：`已完成 4 步本地快照检索 · 点击查看脱敏证据`），右侧展开箭头 `ExpandMore / ExpandLess`。仅在本轮完全不限制且正在检索时，在摘要下方用 `labelSmall` 和 `onSurfaceVariant` 提示「本轮检索不设上限，可随时停止」，结束即隐藏。
     - **展开态**：逐条展示每个工具调用：
       - 工具本地化名称 + 参数摘要（如 `检索基带日志 · 关键词: ImsPhone, 403 · 返回 6 条匹配`）+ 截断标记；
       - 命中的证据行以可点击 `AssistChip` 标签呈现（如 `[radio_logcat L1843]`），并附「查看脱敏摘要」折叠项（以等宽字体展示实际送往模型的脱敏片段，确保数据出站完全可审计）。
4. **AI 回答正文（`AiMessageBlocks`）**：
   - 全宽排版（无窄气泡框），文字色 `onBackground`，包裹在 `SelectionContainer` 内支持长按自由复制日志/诊断结论。
   - 纯 Compose + `AnnotatedString` 轻量块级解析，**严格支持以下子集**（零第三方 Markdown 库）：
     - 一至六级标题。一级使用 `titleMedium`，二至六级使用 `titleSmall`，均为 `FontWeight.SemiBold`。超过六个 `#` 或其后缺空格时保留为普通段落；
     - 引用行允许在 `>` 前缩进 0–3 个空格。忽略空引用，避免流式生成时出现空竖条。正文使用 `bodyMedium` 和 `onSurfaceVariant`，沿用行内样式。在 `Text` 上用 `drawBehind` 绘制 3 dp 宽的 `outlineVariant` 圆角竖条，随阅读方向靠左或靠右，起始侧内边距 12 dp，上下各 2 dp。围栏代码内的标题与引用标记均按原文显示；
     - 无序/有序列表（正确挂起缩进）；
     - 行内样式：`**加粗**`、`` `行内代码` ``（等宽 `FontFamily.Monospace` + `surfaceContainerHigh` 浅底色，允许长配置键名自然换行不截断）。优先识别行内代码，代码中的星号按原文显示。粗体内允许嵌入多个单层代码片段，保留粗体字重、等宽字体和代码背景色；
     - 代码块（```` ``` ```` → 独立 `Surface(shape = RoundedCornerShape(12.dp), color = surfaceContainerHighest)` + `horizontalScroll` 等宽文本 + 右上角一键复制按钮）；
     - 原生 GFM 表格由纯 Kotlin `parseAiMarkdown` 解析，优先识别围栏代码。表头须有 2–8 列，分隔行须等列，每格至少三个短横线，两端冒号指定对齐。允许省略边框竖线，转义竖线和行内代码中的竖线不切列。流式分隔行尚未合法时展示原文，短行补空，超列数据行或无分隔符行另起块。超过 8 列或 50 个数据行时整表回退为原文。
     - `MarkdownTable` 使用 12 dp 圆角、1 dp `outlineVariant` 边框与行分隔线，无竖线或斑马纹。表头用 `surfaceContainerHigh` 和半粗 `labelLarge`，数据用 `surfaceContainerLow` 和 `bodyMedium`，代码背景各提高一级。行高至少 40 dp，顶对齐，单元格水平和垂直内边距分别为 12、10 dp。
     - 每列只测量表头及前 12 行中最长的至多两个单元格，单行测量结果按表格内容、密度及字号缓存。计入 24 dp 内边距后，以表头宽度限制在 72–120 dp 作为下限，以上下文宽度的 72% 与 180 dp 中较大者为上限。窄表按列宽比例铺满，宽表共用一个横滚容器，表头和所有数据行同步。复用正文选择容器。
     - **严禁将模型正文中的任意 Markdown 链接 `[text](url)` 渲染为可点击外部跳转或应用内动作按钮**（纯文本展示即可，杜绝钓鱼与误导）。
   - **流式/异常尾标**：
     - 正在输出正文且尚未结束：末尾显示轻量加载状态行（`CircularProgressIndicator(12.dp)` + 「正在生成…」）。
     - 中途断流/用户停止/预算耗尽：正文下方显示独立 `Surface(shape = RoundedCornerShape(12.dp), color = tertiaryContainer)` 提示条（如「本次回答因连接中断而不完整」「已停止生成」「已达本轮检索上限，以上为基于已有证据的总结」）。
     - 请求错误（鉴权失败、超时、网络错误、模型不支持工具调用）：独立 `errorContainer` 卡片显示结构化错误原因，提供「检查供应商设置」按钮；仅在**未执行过本地工具且明确可安全重试**时提供手动「重试」按钮。

### 4.2 证据查看 `ModalBottomSheet`（`EvidenceViewerSheet`）
点击工具轨迹或配置建议卡片中的证据标签（如 `[radio_logcat L1843]` / `[carrier_config VOLTE]`）弹出：
- 标题：数据源本地化名称 + 快照时间戳 + 行号范围或键名；
- **严格绑定原 `snapshotId`**：仅当对应 `snapshotId` 仍存在于 `DiagnosticSnapshotStore`（`current` 或 `previous`）时展示真实脱敏匹配行（高亮底色 `tertiaryContainer` + 粗体行号）及前后上下文（最多 ±3 行，等宽可横滚，支持复制）；
- **快照已清理/失效保护**：若该 `snapshotId` 已被更新替换清理，**绝不映射到当前新快照的同名行号**，而是明确提示「该证据所属的旧快照已被清理，无法定位原始行」。

---

## 5. 原生可信卡片（防误导视觉与禁用/失效规则）

模型生成的配置建议与页面导航引导**与模型正文彻底分块渲染**，所有高风险元信息由客户端本地可信对象驱动。

### 5.1 配置建议卡片（`AiDraftProposalCard`）
- **视觉隔离容器**：
  - `Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)))`（失效态边框降级为 `1.dp` `outlineVariant`，内容整体 `alpha = 0.6f`）。
- **卡片内部自上而下 5 层结构**：
  1. **不可变原生可信顶栏**：`Icons.Rounded.VerifiedUser`（`primary`）+ 固定客户端文案「已校验单卡配置建议 · 仅载入草稿，不会自动写入」。
  2. **目标单卡锁定行**（客户端本地映射）：`Icons.Rounded.SimCard` + 真实卡名与槽位（如「目标 SIM：SIM 2 · 中国联通（仅作用于此卡）」）。
  3. **结构化变更对照表（核心防误导区）**：
     - 独立 `ProposalComparisonTable` 内按项合并语义，行上下各留 10 dp，行间用 `outlineVariant` 分隔。关联键和模式保留提示在主行下方留 4 dp，全宽显示。
     - 字号缩放低于 1.35 时，表头使用 `labelMedium`，下留 8 dp。左列标题与右列值的宽度权重为 1 和 1.15。右列用 `FlowRow` 靠末端排布旧值、箭头与半粗主色建议值，箭头始终跟随建议值整体换行。表头列名为**「配置项」 | 「快照值 → 建议值」**（严格使用“快照值”，不写容易误解的“当前实时值”）；
     - 字号缩放达到 1.35 时整卡省略表头，每项在标题下分行标注“快照值”和“建议值”。建议卡内 `FIVE_G_NR_MODE=-1` 显示“无”，配置选择弹窗保留完整说明。
     - 逐项渲染 `Feature` 本地化名称、`snapshotValueLabel → targetValueLabel`（单卡值缺失时明确显示“未读取”，不得回退为“各卡不同”）；
     - **方向性多键联动提示**（由客户端按 `TargetConfigMapper` 真实目标方向生成，非模型编造）：
       - 例：开启 `VOWIFI` 时标注“应用时将写入 5 个关联运营商键”，关闭 `VOWIFI` 时仅写主开关键不误标 5 键；
       - 当 `AiDraftPolicy` 为开启 `FIVE_G_NR` 自动保留了目标卡原 `FIVE_G_NR_MODE`（仅 SA / 仅 NSA）时，显式附加提示标签「已自动保留当前仅 SA 模式」。
  4. **AI 理由与可点击证据引用**：
     - 明确前置标签「AI 说明：」+ 模型提供的 `summary` 纯文本（`bodySmall`, `onSurfaceVariant`）；
     - 下方 `FlowRow` 渲染校验通过的真实证据标签（如 `[radio_logcat L1843]`、`[carrier_config VOWIFI]`），点击打开 `EvidenceViewerSheet`。
  5. **操作按钮区**：
     - 有效态：全宽主按钮 `Button`（固定客户端文案「载入到 IMS 配置草稿」）。
     - **失效/禁用态判定（任一满足即禁用按钮并显示具体原因标签）**：
       - 快照已更新（`proposal.snapshotId != currentSnapshot.id`）→「快照已更新，该建议已失效」
       - 后端处于 `RECOVERY_REQUIRED` 或未就绪 →「需先恢复/就绪特权后端」
       - 目标单卡已不在活跃 SIM 列表或身份变化 →「目标 SIM 卡不可用或已更换」
       - 当前正在生成回复或正在采集快照 → 禁用态等待结束。

### 5.2 非 Feature 页面引导卡片（`AiNavigationHintCard`）
当工具返回合法 `NavigationHint`（`OPEN_APN_IPV6` / `OPEN_PERSISTENT_VOLTE` / `OPEN_IMS_CONFIG_FOR_RESET`）时独立渲染轻量次级卡片（`surfaceContainerHigh` + `1.dp` `outlineVariant` 边框）：
- 16 dp 圆角，外部不额外增加顶部间距。左右内边距 16 dp，上下分别为 14、12 dp。首行 20 dp 图标与说明顶部对齐，间隔 10 dp。下留 12 dp 后独立一行靠末端放置最小高度 48 dp 的按钮，文字居中。
- 仅包含客户端固定图标、固定说明文案（明确“仅跳转页面，不会自动修改系统设置”）与单个 `OutlinedButton`（按钮文字仅限“前往/查看/打开”，严禁“立即修复/一键重置”）：
  - `OPEN_APN_IPV6` →「前往移动数据 IPv6 设置」（跳转 `APN_IPV6`）
  - `OPEN_PERSISTENT_VOLTE` →「前往高级工具（持久化 VoLTE）」（若关联明确活跃单卡且无未保存草稿冲突，同步选卡并跳转 `ADVANCED_TOOLS`）
  - `OPEN_IMS_CONFIG_FOR_RESET` →「前往 IMS 配置页查看重置选项」（处理未保存草稿冲突后切至对应单卡并跳转 `IMS_CONFIG`，不自动弹重置框）

---

## 6. `AiProviderSettingsScreen` 表单、密钥状态机与 4 类安全确认弹窗

### 6.1 独立子页布局（`AiProviderSettingsScreen`）
对齐 `CaptivePortalScreen.kt` 视觉骨架：
- **`Scaffold`**：`contentWindowInsets = pageContentInsets`，含 `SnackbarHost`。
- **`topBar`**：`CenterAlignedTopAppBar`（返回键 + 标题 `R.string.ai_provider_settings_title`；右上角图标按钮「清除配置」，仅在已有保存配置时显示，点击二次确认清空 URL、Key 与 Model）。
- **`bottomBar`**：同 `CaptivePortalScreen` 风格底栏（`Surface(color = surfaceContainer, tonalElevation = 3.dp, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))`，内含 `navigationBarsPadding()`），放置全宽主按钮「保存配置」（当配置无效或测试中禁用）。
- **正文滚动区**：
  - `Box(Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding(), contentAlignment = Alignment.TopCenter)`
  - 内部 `Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp))`：
  1. **F-Droid 隐私与自托管说明提示条**（`surfaceContainerHigh`, `RoundedCornerShape(20.dp)`）：如实说明本功能完全可选、无内置云服务、支持本地/局域网自托管服务或用户自备 OpenAI 兼容接口。
  2. **接口地址（`Base URL`）**：
     - `OutlinedTextField(shape = RoundedCornerShape(16.dp), singleLine = true)`，带清除/粘贴尾部图标。
     - 占位符：`http://192.168.1.10:11434/v1`（严禁出现任何商业云域名）。
     - 实时输入校验错误展示（公网 `http://` 禁止、含 userinfo/query/fragment 禁止等）；若检测到粘贴了 `/chat/completions`，在 `supportingText` 温和提示将自动规范化为根地址。
     - **端点变更即时警示条**：当已保存过 API Key 且用户修改 `Base URL` 导致规范化端点变化时，立即出现 `tertiaryContainer` 提示条（`Icons.Rounded.Info`）：「接口地址已变更，为防止凭据外发已自动清除旧 API Key 及旧测试结果，如需鉴权请重新填写」，同时自动置空旧测试状态与拉取模型列表。
  3. **API Key（受控三态密钥状态机，绝不回显假圆点串，明文不存入 `rememberSaveable`）**：
     - `SAVED_UNCHANGED`（当前规范化 URL 与已存凭据一致且存在已加密 Key）：不显示 `••••••••` 假密码框，改为清晰只读状态卡片/条目（`Icons.Rounded.Lock` + 「已加密保存（与当前接口地址绑定）」+ 两个动作按钮：`替换密钥`、`移除密钥`）。
     - `EMPTY`（未配置或用户选择移除/URL 已变更）：显示带 `PasswordVisualTransformation` + 48dp 显隐切换图标（关闭自动纠错、离开页面恢复隐藏）的 `OutlinedTextField`，占位符提示「可选，本地无鉴权服务可留空」。
     - `EDITING_NEW`（用户输入新 Key）：同输入框状态，若处于已保存旧 Key 的替换模式，提供「取消替换」恢复 `SAVED_UNCHANGED`。
  4. **模型 ID（`Model ID`）与测试拉取**：
     - `OutlinedTextField(shape = RoundedCornerShape(16.dp), singleLine = true)`，占位符示例 `llama3.2` / `qwen2.5:14b`。
     - 下方操作行：`OutlinedButton`「测试连接并拉取模型」（请求 `GET {baseUrl}/models`；运行中显示进度环与「取消测试」）。
     - 测试成功：展示轻量结果条（`CheckCircleOutline` + 「连接成功，共获取 N 个模型」+ 「选择模型」按钮，点击弹出 `ModalBottomSheet` 带顶部关键词过滤输入框的 `LazyColumn` 模型列表，点选即填入 `Model ID` 并关闭 Sheet）；若服务端未实现 `/models` 返回 404/405，友好提示“服务端不支持模型列表接口，仍可手动填写 Model ID 后保存”。
     - 测试失败：展示脱敏后的具体错误原因（鉴权 401/403、重定向拦截、TLS 错误、超时等）。
  5. **传输与检索分组（`SettingsSection` + `GroupedSettingsItem`）**：
     - 「启用流式输出（SSE）」`Switch`（默认开启）。
     - 第二项「单轮检索上限」无前置图标，保留默认右箭头。第一行显示「推荐 · 50 轮请求 · 80 步工具」或实际自定义值，第二行显示「累计工具输出 512 KiB」或实际值。完全不限制时首行以 `tertiary` 显示模式，次行说明范围。
     - 若存在活跃诊断会话且用户更改了供应商/模型/Key：底部提示条说明「保存新的接口或模型配置将自动开启新诊断会话，历史对话不会发往新服务端」（仅切换流式开关或检索上限保留会话和隐私确认）。

#### 单轮检索上限弹窗

- 使用 Material 3 `AlertDialog`，可滚动正文按 12 dp 间距排列。简短说明后放置纵向单选组，整行可选且至少高 48 dp，含单选按钮、标题和副标题。
- 「推荐」允许每轮最多 50 次请求、80 步工具和累计 512 KiB 工具输出。「自定义」展开三个单行数字框，圆角 16 dp，预填当前有效值。请求范围 3–500 轮，工具范围 1–2000 步，累计输出范围 32–16384 KiB。显示单位及范围，非法输入标错并禁用「确定」。「恢复推荐值」同时还原三个数字并选中「推荐」。
- 推荐和自定义均限制整轮 10 分钟，预留最后一次请求总结。「完全不限制」展开带警示图标的提示，说明移除请求、工具、累计输出及整轮时长限制，提醒反复调用可能增加 API Token 消耗，可在对话页随时停止。所有模式均保留 60 秒 HTTP 读空闲超时、16 MiB 请求体保护及单回复最多 16 个工具调用。
- 「取消」丢弃弹窗修改，「确定」仅更新页面草稿。点击「保存配置」才随供应商凭据加密保存，下一轮生效。
- 页面操作或会话任务在途时禁用保存和清除，发起动作与确认清除时再次核对。会话忙时在底栏按钮上方用 `labelMedium` 和 `onSurfaceVariant` 提示等待当前任务结束。

### 6.2 四类安全确认弹窗（统一 `AlertDialog` 精确门禁）

| 弹窗类型 | 精确触发时机 | 核心展示内容与按钮 |
| :--- | :--- | :--- |
| **1. 局域网明文 HTTP 传 Key 风险确认** | 在 `AiProviderSettingsScreen` 点击 **「测试连接并拉取模型」或「保存配置」**，只要目标为非回环局域网 `http://`（`isCleartextLan == true`）且本次携带非空 API Key，且该规范化 URL 尚未获得用户确认时，**两者均必须先弹出拦截** | 图标 `WarningAmber`；标题「局域网明文传输风险提示」；正文说明当前地址为局域网 `http://` 明文连接，API Key 将以明文在局域网内传输，建议使用仅限局域网的无鉴权服务或配置 HTTPS；按钮「取消」/「了解风险并继续」。确认后仅对当前规范化 URL 生效，换 URL 须重新确认。 |
| **2. 首次出站隐私知情确认** | 在 `AiDiagnosisScreen` 首次向当前 `providerSessionFingerprint` 发送提问（含快捷提问 Chip）前触发一次 | 图标 `PrivacyTip`；标题「诊断数据外发知情提示」；正文如实说明：① 按需发送本次提问与已脱敏的本地诊断快照摘要/检索片段至用户自配置的接口地址（展示规范化地址与 Model ID，不展示 Key）；② 应用会尽力自动脱敏 IMSI、ICCID、手机号、IP 与凭据，但**无法承诺系统日志 100% 不含敏感痕迹**；③ AI 仅可只读诊断，不能自动修改设备配置；按钮「取消」/「同意并发送」。取消保留输入不发请求；切换供应商/模型/Key 指纹后重新确认。 |
| **3. Android 17+ 局域网权限引导** | `Build.VERSION.SDK_INT >= 37` 且 `requiresLocalNetworkPermission(sdkInt) == true`，用户主动点击「测试连接并拉取模型」或「发送」前检查未获 `ACCESS_LOCAL_NETWORK` 时 | 首次先弹简短说明框（说明仅用于访问局域网自托管 AI 服务，不触发无线调试）→ 调用系统权限申请；若用户拒绝，显示非循环引导框提供「打开应用权限设置」与「取消」，绝不循环拉起系统授权框。 |
| **4. 未应用 IMS 草稿冲突确认** | 在 `AiDiagnosisScreen` 点击 `AiDraftProposalCard` 的「载入到 IMS 配置草稿」（或切卡跳往 `IMS_CONFIG`）前，检查 `ImsConfigViewModel.state.value.edits.isNotEmpty()` | 图标 `WarningAmber`；标题「覆盖未应用的 IMS 草稿？」；正文明确列出当前存在未应用草稿的目标卡与项数、以及即将载入的目标单卡与项数，说明继续后将丢弃现有未应用草稿且仍需在 IMS 配置页手动点击「应用更改」；按钮「取消」/「丢弃并载入」。 |

---

## 7. 核心中英文双语文案对照与无障碍（Accessibility）硬性验收项

### 7.1 核心双语文案参考（`values/strings.xml` 与 `values-zh-rCN/strings.xml` 完整同步且 `UnusedResources = 0`）

| Key 建议名 | 中文（`values-zh-rCN`） | 英文（`values`） |
| :--- | :--- | :--- |
| `ai_diag_title` | AI IMS 诊断助手 | AI IMS Diagnostics |
| `ai_diag_entry_summary_unconfigured` | 冻结脱敏快照，使用自配置 AI 模型辅助排查 IMS 异常 | Freeze redacted snapshots and inspect IMS issues with your own AI endpoint |
| `ai_diag_diagnose_this_sim` | AI 诊断此卡 | Diagnose this SIM with AI |
| `ai_diag_capture_snapshot` | 采集快照 | Capture snapshot |
| `ai_diag_update_snapshot` | 更新快照 | Update snapshot |
| `ai_diag_snapshot_empty` | 尚未采集诊断快照 | No diagnostic snapshot yet |
| `ai_diag_snapshot_full` | 完整快照 · %1$s | Complete snapshot · %1$s |
| `ai_diag_snapshot_partial` | 部分快照 · 缺系统日志 · %1$s | Partial snapshot · missing system logs · %1$s |
| `ai_diag_snapshot_partial_warn` | 采集时后端未就绪，缺少基带与系统日志，证据有限 | Backend was not ready during capture; radio and system logs are missing |
| `ai_diag_snapshot_updated_divider` | 已更新快照 · %1$s | Snapshot updated · %1$s |
| `ai_diag_compare_changes` | 对比更新前后变化 | Compare before & after |
| `ai_diag_trace_summary` | 已完成 %1$d 步本地快照检索 · 点击查看脱敏证据 | %1$d local snapshot lookups · Tap to inspect redacted evidence |
| `ai_diag_proposal_header` | 已校验单卡配置建议 · 仅载入草稿，不会自动写入 | Verified single-SIM suggestion · Loads draft only, never auto-applies |
| `ai_diag_proposal_col_snapshot` | 快照值 → 建议值 | Snapshot → Suggested |
| `ai_diag_proposal_load_draft` | 载入到 IMS 配置草稿 | Load into IMS Config draft |
| `ai_diag_proposal_stale` | 快照已更新，该建议已失效 | Snapshot updated; this suggestion is no longer valid |
| `ai_diag_nr_mode_none` | 无 | None |
| `ai_diag_snapshot_value` | 快照值 | Snapshot |
| `ai_diag_suggested_value` | 建议值 | Suggested |
| `ai_diag_nr_mode_preserved` | 已自动保留当前 %1$s 模式 | Preserves current %1$s mode |
| `ai_provider_settings_title` | AI 供应商设置 | AI Provider Settings |
| `ai_provider_key_saved` | 已加密保存（与当前接口地址绑定） | Saved encrypted (bound to current Base URL) |
| `ai_provider_url_changed_notice` | 接口地址已变更，已自动清除旧密钥与测试结果 | Base URL changed; previous API key and test result were cleared |
| `ai_provider_test_fetch_models` | 测试连接并拉取模型 | Test connection & fetch models |
| `ai_provider_cleartext_key_title` | 局域网明文传输风险提示 | Cleartext LAN Credential Warning |
| `ai_diag_privacy_title` | 诊断数据外发知情提示 | Outbound Diagnostic Data Notice |
| `ai_diag_draft_conflict_title` | 覆盖未应用的 IMS 草稿？ | Replace unapplied IMS draft? |

### 7.2 无障碍（Accessibility）与视觉验收硬性标准
1. **触控目标**：所有 `IconButton`、折叠展开行、证据标签和快捷 Chip 最小点击热区不小于 `48.dp × 48.dp`。
2. **语义标签（TalkBack）**：
   - 所有无文字图标按钮（返回、清空会话、供应商设置、发送/停止、复制代码块、返回最新消息、密码显隐、清除/粘贴）必须提供准确本地化 `contentDescription`；装饰性图标传 `null`。
   - 折叠工具轨迹条与快照状态条须附加 `semantics { stateDescription = ... }`，明确播报“已展开/已折叠”及当前快照完整度。
   - 原生配置建议卡片中的变更对照项按行合并语义（`Modifier.semantics(mergeDescendants = true) {}`），避免屏幕阅读器拆碎播报。
3. **动态字体与横屏/小屏适配**：
   - 在 `1.5x–2.0x` 系统字体缩放下，顶部快照状态条文案允许换行，右侧按钮禁止文字截断溢出；`FlowRow` 自动折行承载多卡 `FilterChip`、快捷提问 Chip 和证据标签。
   - 所有代码块和原始脱敏证据行均支持横向滚动（`horizontalScroll`），绝不撑破页面宽度。
4. **明暗主题与动态取色**：
   - 严禁硬编码十六进制色值，全部引用 `MaterialTheme.colorScheme.*`；在浅色静态主题、深色主题、以及开启 Material You 动态取色三种环境下均需满足清晰文字对比度与卡片边界辨识度。
