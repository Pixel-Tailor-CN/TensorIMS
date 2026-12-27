# 架构师单元测试审批决议单

> **门禁生效声明**：本决议单由「架构师」在审查第一阶段核心生产代码与全部待审测试规格后正式签发。**仅本决议单第三节表格列出的 19 个测试类与 159 个测试方法（含既有 2 个测试类扩展 + 新增测试类）获准写入 `app/src/test/`**。被驳回的 `A03` 与 `D66` 及任何未列入本决议单的测试用例、或违反下述架构可测性约束的写法一律禁止写入仓库；全量终审阶段将逐方法核对。

---

## 一、核心架构裁决与生产可测性硬约束（先决条件）

1. **`ShellDiagnosticCollector.kt:45` 硬上限收敛（必须整改并补测）**：
   - 将 `RADIO_LOGCAT` 的 `Int.MAX_VALUE` 收敛为具名硬上限常量 **`24 * 1024 * 1024`（24 MiB）**（为 `4 MiB` 尾部环形缓冲的 6 倍，足以无损吞吐正常 `-t 5000` 全量输出，同时防止异常 ROM 无界 IPC 流量）；
   - 将有界读取循环抽离为纯内部流复制 helper，新增 **`ShellDiagnosticCollectorTest`**（`A28`、`A29`）在 JVM 上确定性测试，禁止在 JVM 单测中直接执行外部 `logcat` 进程。
2. **抽离纯 Kotlin `DraftImportCoordinator`（禁止直接测 `AndroidViewModel`）**：
   - 禁止针对 `ImsConfigViewModel` 编写依赖静态 Mock、Robolectric 或测试后门的测试；
   - 将 `ImsConfigViewModel` 中的草稿导入队列、代际递增、取消、异常清理与一次性消费逻辑抽离为干净的纯 Kotlin **`internal class DraftImportCoordinator`**，`ImsConfigViewModel` 薄委托调用；
   - 将 `D60–D65` 在 **`DraftImportCoordinatorTest`** 中实现；**永久驳回 `D66 neverAppliesOrPersistsDuringImport`**。
3. **杜绝测试后门的纯构造依赖注入规范（适用于 `DiagnosticCaptureEngine`、`AiProviderRepository`、`DiagnosticSnapshotStore`、`AiSessionManager`）**：
   - 仅允许补充干净的 `internal` 构造函数依赖注入（时钟、目录、密钥提供者、纯采集适配器），**严禁在生产代码中出现 `if (isTest)`、`@VisibleForTesting` 后门分支，严禁 Mock `javax.crypto.Cipher`**；
   - `AiProviderRepositoryTest` 必须使用真实 JCA 256-bit `AES/GCM/NoPadding` `SecretKey` 验证真实密文、GCM Tag 与跨包名 AAD 校验。
4. **剔除冗余用例 `A03`**：
   - 既有 `DiagnosticRedactorTest.kt` 已覆盖默认模式保留 `898600***`，`A03` 重复冗余，**驳回**（同时保留既有全部测试断言不削弱）。
5. **强化协议真实序列化断言（`C19/C20/C21/C24/D40/D41/D43/D47`）**：
   - 凡涉及回传 `reasoning_content`、配对 `role=tool`、预算触顶移除 `tools`、不携带残缺历史、不跟 302 跳转的用例，**必须对真实出站 JSON 请求体（及真实 loopback `com.sun.net.httpserver.HttpServer` 请求）做精确断言**，禁止仅断言内存对象字段。

---

## 二、逐项修订要求（带 `*` 或 `+` 项必须全部满足）

### 1. 驳回项（REJECTED —— 禁止写入仓库，共 2 项）
- **`A03 legacyReportPreservesIssuerPrefix`**：与现有 `DiagnosticRedactorTest.kt` 完全重复冗余，禁止添加。
- **`D66 neverAppliesOrPersistsDuringImport`**：纯 `DraftImportCoordinator` 类型签名天然不持有写入/持久化依赖，mock 断言未调用属同义反复，禁止添加。

### 2. 强制修订后批准项（APPROVED WITH AMENDMENTS，共 36 项）
- **`A05`**：同时覆盖 `Authorization:` 与 `Proxy-Authorization:`；断言 `strictAiMode = false` 保留 `@ims...` 域名而 `strictAiMode = true` 彻底清除全部鉴权参数（不残留 `username`/`nonce`/`response`/`uri`）。
- **`A09`**：在 `strictAiMode = false` 与 `strictAiMode = true` 双模式下均验证时间戳、SIP `403`/`503`、MCC/MNC、CarrierConfig 键名与 NR 数组完整保留。
- **`A10`**：除 3 字节中文汉字在第 1、2 字节处跨 65536 边界外，补充 4 字节 UTF-8 字符跨块验证，确保无 `U+FFFD` 且行数精确。
- **`A13`**：敏感凭据故意横跨 `16384` 字节边界放置（如偏移 `16380..16420`），断言整行仅输出单个 `<REDACTED_LONG_LINE>`、不漏敏感子串、`truncated == true` 且下一正常行不受影响。
- **`A14`**：除不输出残缺 Bearer 外，显式断言 `sink.truncated == true`。
- **`A17`**：除 `<= 4194304` 字节、最新行存在、首行完整外，显式断言 `sink.truncated == true` 且最早序号行已被淘汰。
- **`A20–A25`**：通过抽离的纯内部采集协调器/适配器注入假后端执行，无 Robolectric、无测试分支；`A24`/`A25` 实际走 `DiagnosticCaptureEngine.exclusive` 并发门禁验证。
- **`B01`**：补充同时验证 `http://192.168.1.10:80/v1/chat/completions/` 去除默认 80 端口，以及 `http://192.168.1.10:11434/v1/chat/completions/` 保留非默认端口 `11434`。
- **`B05`**：补充验证 CGNAT `100.64.0.1`、`0.0.0.0`、`[::]` 及精确边界 `172.32.0.0` 在 `http://` 下均被拒绝。
- **`B09`**：补充验证非 `http/https` 协议（`file://`、`ftp://`）被拒绝。
- **`B12–B21`**：通过干净内部 `KeyProvider`（真实 JCA 256-bit AES Key）+ 临时目录文件存储注入，禁止 mock `Cipher`；`B16` 断言 `prepare()` 抛出 `IllegalArgumentException`；`B21` 补充验证跨包名 AAD 不匹配（`tensor` 密文在 `legacy` 包名下读取）解密失败。
- **`B23`**：补充断言 `isRegistering`、`unregisteredReasonCode`、`unregisteredExtraCode` 正确进入 `SimOverview.capability`，且绝不含自由文本 `extraMessage`、`identityDigest`、APN 名称和 `Build.FINGERPRINT`。
- **`B26`**：补充验证 `"CustomName (my.secret.apn)"` 格式的 APN 标签在用户/工具文本中拆开单独出现 `"CustomName"` 或 `"my.secret.apn"` 时均被脱敏。
- **`B27–B32`**：通过干净内部目录/时钟/采集回调构造注入运行；`B31` 断言 `T + 24h` 时内存引用与磁盘目录同时清除。
- **`C02`**：补充验证 `data:` 仅剥离一个前导空格（`data:  x` 保留一个空格）及裸 `data` 行按 WHATWG 规范追加空行。
- **`C06`**：补充验证 SSE 流内出现非法 UTF-8 字节序列时拒绝解析并抛出异常。
- **`C12`**：补充验证空白 `id`、空白 `name` 及非 `"function"` 类型（如 `type = "code_interpreter"`）被拒绝。
- **`C19`**：`ChatCompletionClientTest` 断言残缺工具流无 `[DONE]` 时抛出 `EOFException` 不返回 `ChatMessage`；并在 `AiSessionManager` 联动中确保触发 0 次本地工具执行。
- **`C20`、`C21`**：通过 `AiSessionManager` + 假 `LlmTransport` 捕获第二轮**真实出站 JSON 请求体**，精确断言 `messages` 中原样存在 `"reasoning_content"` 且每个 `tool_call_id` 均有对应 `role = "tool"` 回包。
- **`C24`**：除验证 `ChatCompletionClient` 对 301/302/307/308 不发二次请求外，补充使用 JDK 内置 `com.sun.net.httpserver.HttpServer` 在 `127.0.0.1:0` 上测试真实 `UrlTransport`，验证真实 `HttpURLConnection` 关闭重定向不访问跳转目标，且无 Key 时不发送 `Authorization` 请求头。
- **`D01`、`D02`**：`D01` 断言 `AiDraftPolicy.allowed.size == 11`；`D02` 禁止硬编码 8 项名称列表，遍历 `Feature.entries - AiDraftPolicy.allowed` 并断言其大小为 `8` 且逐一拒绝。
- **`D17`**：补充验证 `source = "carrier_config"` 带非空 `lineNumber` 被拒，以及日志源带非空 `feature` 被拒。
- **`D27`**：同时覆盖 `from_tail = true` 与 `from_tail = false` 双向分页，均无重复或遗漏边界行。
- **`D28`**：补充测试单条超长匹配行（`> 10 KiB` 且 `context_lines = 3`）触发截断与上下文降级后仍 `<= 8192` 字节、带 `clipped = true` 且 JSON 可解析。
- **`D36–D47`**：`AiSessionManager` 使用干净内部依赖构造注入；`D40`/`D41`/`D43` 断言最后一次总结请求出站 JSON **不含 `tools`**；`D47` 断言下一轮 `send()` 的出站 JSON `messages` 不包含前一次断流残缺文本或未闭合调用。
- **`D60–D65`**：在纯 Kotlin `DraftImportCoordinatorTest` 中实现。

### 3. 新增必补项（REQUIRED ADDITIONS，共 2 项）
- **`ShellDiagnosticCollectorTest`**：
  - `A28 rejectsInvalidTargetId`：传入未知整型 ID，回调 `onComplete(false, -1, "INVALID_TARGET")` 且不启动外部进程。
  - `A29 capsRadioStreamAtTwentyFourMiB`：断言 `RADIO_LOGCAT` 硬上限常量精确为 `24 * 1024 * 1024`；对有界流 helper 灌入超限字节流时精确在上限处停止回调、标记 `truncated = true` 并停止读取后续流。

---

### 4. 真机验证后的增量审批

- `A08/A09` 覆盖赋值、XML、getprop 脱敏与裸键名保留。`B27` 核对 SIM 列表读取成功和失败时的清单，排除 APN 摘要源。`D20` 核对证据数量、来源枚举与行号下限。
- `M01–M05` 依次覆盖 GFM 对齐与行内文本、缺列和越界行及标题与空引用边界、围栏隔离、含标题与引用的逐字符流式追加以及 8 列和 50 行的安全边界。

### 5. 单轮检索上限增量审批

- `B13/B20/D38` 覆盖三种模式加密往返、独立生成的旧版 v1 密文回落、指纹与确认保留、快照与协议历史延续。
- `C12/D42` 核对单回复 16 个调用全部组装与配对、索引 16 或 17 个调用被拒且无部分执行。
- `D40/D41/D43` 分别核对推荐值 50 次请求、80 步工具、512 KiB 输出及自定义 4 次、5 步、32 KiB。核对末次总结移除工具和触顶标记，同批越界调用仍按 ID 返回 LIMIT。
- `D45` 首次执行，连续六次命中缓存，第八次请求总结。
- `L01/L02` 覆盖预设、边界、非法数字、溢出与预设篡改。使用纯 Kotlin 校验，与设置弹窗共用。
- `L03` 无限制模式在 55 次请求内完成 100 步调用，含连续八次同参概览和超过 512 KiB 的日志结果，保留工具且无触顶。
- `L04` 锁定 16 MiB 请求保护，用 1024 字节阈值核对超大请求在计数回调和传输之前被拒绝。

## 三、获准写入仓库的完整测试类与方法表（总计 19 个测试类、159 项）

| 序号 | 测试类路径（`app/src/test/java/app/mystery0/ims/tensor/...`） | 获批方法清单 | 数量 |
| :--- | :--- | :--- | :--- |
| 1 | `diagnostics/DiagnosticRedactorTest.kt`（扩展） | `strictModeFullyMasksIccid` (`A01`), `strictModeMasksStandaloneCardNumbers` (`A02`), `masksSubscriberAndDomesticNumbers` (`A04`), `removesSipDigestCredentials` (`A05`*), `masksApiCredentials` (`A06`), `masksWifiIdentifiers` (`A07`), `strictModeMasksPrivateMetadata` (`A08`), `preservesDiagnosticFacts` (`A09`*) | 8（增量） |
| 2 | `diagnostics/RedactedLineSinkTest.kt`（新增） | `decodesChineseAcrossChunkBoundary` (`A10`*), `redactsSecretsSplitAcrossChunks` (`A11`), `acceptsExactLineLimit` (`A12`), `discardsOversizedSensitiveLine` (`A13`*), `dropsIncompleteTailOnTimeout` (`A14`*), `flushesCompleteFinalLineWithoutNewline` (`A15`), `keepsNewestCompleteLinesWithinTailBudget` (`A16`), `limitsRadioToFourMiB` (`A17`*), `forwardLimitDoesNotSplitUtf8` (`A18`), `malformedUtf8DoesNotAbortFollowingLines` (`A19`) | 10 |
| 3 | `diagnostics/ShellDiagnosticCollectorTest.kt`（新增） | `rejectsInvalidTargetId` (`A28`+), `capsRadioStreamAtTwentyFourMiB` (`A29`+) | 2 |
| 4 | `diagnostics/DiagnosticCaptureEngineTest.kt`（新增） | `capturesRadioBeforeOtherSources` (`A20`*), `readsDualSimInStrictOrder` (`A21`*), `stopsPrivilegeReadsOnRecovery` (`A22`*), `skipsPrivilegeWhenBackendUnavailable` (`A23`*), `rejectsConcurrentExportAndCapture` (`A24`*), `releasesGateOnFailureAndCancellation` (`A25`*) | 6 |
| 5 | `model/TargetConfigTest.kt`（扩展） | `hidesCustomStringsInMismatchDescriptions` (`A26`), `preservesNumericMismatchDiagnostics` (`A27`) | 2（增量） |
| 6 | `ai/AiEndpointValidatorTest.kt`（新增） | `normalizesCompletionEndpoint` (`B01`*), `keepsReverseProxyPrefix` (`B02`), `allowsExplicitLoopbackHttp` (`B03`), `allowsCanonicalPrivateIpv4` (`B04`), `rejectsAdjacentPublicNetworks` (`B05`*), `rejectsDnsRebindingCandidates` (`B06`), `rejectsAmbiguousIpv4Spelling` (`B07`), `rejectsCredentialAndQueryComponents` (`B08`), `rejectsMalformedAuthorityAndPath` (`B09`*), `checksLocalPermissionBySdk` (`B10`), `warnsOnlyForCleartextLanWithKey` (`B11`) | 11 |
| 7 | `ai/AiProviderRepositoryTest.kt`（新增） | `emptyRepositoryHasNoDefaultProvider` (`B12`*), `roundTripsEncryptedCredentials` (`B13`*), `retainsKeyForEquivalentNormalizedEndpoint` (`B14`*), `invalidatesKeyWhenEndpointChanges` (`B15`*), `rejectsStaleKeyCopiedToNewHost` (`B16`*), `emptyKeyRemovesAuthorization` (`B17`*), `requiresExplicitCleartextConfirmation` (`B18`*), `bindsConsentToFingerprint` (`B19`*), `streamToggleKeepsFingerprint` (`B20`*), `rejectsTamperedCiphertext` (`B21`*) | 10 |
| 8 | `ai/AiDataPolicyTest.kt`（新增） | `assignsAliasesBySlot` (`B22`), `excludesPrivateIdentityFromOverview` (`B23`*), `projectsStringsAsOverrideFlags` (`B24`), `doesNotInventMissingFeatureValues` (`B25`), `redactsUserAndToolTextAgain` (`B26`*) | 5 |
| 9 | `ai/DiagnosticSnapshotStoreTest.kt`（新增） | `publishesOnlyCompleteManifest` (`B27`*), `retainsExactlyTwoGenerations` (`B28`*), `failedCaptureKeepsCurrentGeneration` (`B29`*), `cleansOrphansOnColdStart` (`B30`*), `expiresAtTwentyFourHours` (`B31`*), `manualClearInvalidatesBothSnapshots` (`B32`*) | 6 |
| 10 | `ai/SseEventParserTest.kt`（新增） | `parsesLfCrLfAndCrEvents` (`C01`), `joinsMultilineDataAndIgnoresComments` (`C02`*), `stopsAtDone` (`C03`), `rejectsEofWithoutDone` (`C04`), `rejectsUndispatchedFinalEvent` (`C05`), `enforcesLineEventAndTotalLimits` (`C06`*) | 6 |
| 11 | `ai/ToolCallAssemblerTest.kt`（新增） | `assemblesInterleavedCallsByIndex` (`C07`), `acceptsMissingIndexForSingleTool` (`C08`), `rejectsAmbiguousMissingIndex` (`C09`), `normalizesEmptyArguments` (`C10`), `rejectsBrokenOrNonObjectArguments` (`C11`), `rejectsDuplicateIdsAndSparseIndexes` (`C12`*), `rejectsOversizedFragments` (`C13`) | 7 |
| 12 | `ai/ChatCompletionClientTest.kt`（新增） | `streamsContentAndIgnoresUsageFrames` (`C14`), `acceptsJsonWhenStreamIgnored` (`C15`), `fallsBackOnceForExplicitUnsupportedStream` (`C16`), `doesNotRetryUnknownFailures` (`C17`), `doesNotRetryAfterPartialContent` (`C18`), `neverExecutesTruncatedToolCall` (`C19`*), `fetchesDistinctModelIds` (`C22`), `cancellationStopsPendingExchange` (`C23`), `rejectsRedirectWithoutSecondRequest` (`C24`*), `doesNotFallbackAgainAfterToolExecution` (`C25`), `rejectsOversizedRequestPayload` (`L04`*) | 11 |
| 13 | `ai/AiDraftPolicyTest.kt`（新增） | `acceptsExactlyElevenAllowedFeatures` (`D01`*), `rejectsAllEightForbiddenFeatures` (`D02`*), `rejectsMixedAllowedAndForbiddenGroup` (`D03`), `rejectsEmptyOrOversizedChanges` (`D04`), `rejectsUnsupportedFeature` (`D05`), `rejectsFalseForResetRequired` (`D06`), `validatesIntegerDomains` (`D07`), `rejectsCoercedJsonTypes` (`D08`), `preservesSaOnlyWhenEnablingNr` (`D09`), `preservesNsaOnlyWhenEnablingNr` (`D10`), `doesNotInventUnknownNrMode` (`D11`), `rejectsDisablingNrWithMode` (`D12`), `rejectsModeOnlyWhenNrDisabled` (`D13`), `countsAutomaticallyAddedModeAgainstLimit` (`D14`), `rejectsAllSimOrMissingIdentity` (`D15`), `enforcesLockedTargetSim` (`D16`), `requiresCurrentEvidence` (`D17`*), `acceptsRealConfigAndLogEvidence` (`D18`), `rejectsUnknownNavigationHint` (`D19`) | 19 |
| 14 | `ai/DiagnosticToolRegistryTest.kt`（新增） | `exposesExactlyFiveLocalTools` (`D20`), `rejectsUnknownToolAndExtraFields` (`D21`), `rejectsPathTraversalSources` (`D22`), `matchesKeywordsWithAllAndAny` (`D23`), `usesLiteralKeywordsWithoutRegex` (`D24`), `limitsKeywordAndContextCounts` (`D25`), `defaultsToTailAndCaseInsensitiveSearch` (`D26`), `paginatesWithoutRepeatingBoundaryLine` (`D27`*), `limitsSerializedSearchResultToEightKiB` (`D28`*), `clipsContextAtFileBoundaries` (`D29`), `inspectNeverLeaksStringOverrides` (`D30`), `comparesUsingIdentityInsteadOfSlot` (`D31`), `rejectsComparisonAfterSimReplacement` (`D32`), `comparesNrAsUnorderedSet` (`D33`), `marksUnavailableValuesWithoutFalseDefaults` (`D34`), `allowsOnlyOneSuggestionPerTurn` (`D35`) | 16 |
| 15 | `ai/AiSessionManagerTest.kt` | `preservesReasoningContentAcrossToolRound` (`C20`*), `pairsEveryToolReplyWithCallId` (`C21`*), `doesNotConnectBeforeConfigurationAndConsent` (`D36`*), `resetsHistoryWhenProviderChanges` (`D37`*), `keepsSessionOnStreamToggle` (`D38`*), `pinsSnapshotDuringToolLoop` (`D39`*), `enforcesConfiguredRequestLimit` (`D40`*), `enforcesConfiguredToolLimit` (`D41`*), `rejectsSeventeenCallsInSingleReply` (`D42`*), `enforcesConfiguredOutputByteLimit` (`D43`*), `deduplicatesEquivalentArguments` (`D44`*), `stopsRepeatedToolLoop` (`D45`*), `clearsSessionAndCancelsInFlightRequest` (`D46`*), `keepsIncompleteAnswerOutOfProtocolHistory` (`D47`*), `unlimitedModeAllowsExtendedToolRounds` (`L03`*) | 15 |
| 16 | `model/PendingDraftImportTest.kt`（新增） | `loadsOnlyAfterMatchingFreshRead` (`D48`), `rejectsAllSimSelection` (`D49`), `rejectsDifferentSubscription` (`D50`), `rejectsReusedSubIdWithDifferentIdentity` (`D51`), `rejectsBackendEpochChange` (`D52`), `rejectsReadFailure` (`D53`), `reportsAlreadyMatchedWithoutEdits` (`D54`), `rejectsPartialBaselineDrift` (`D55`), `ignoresUnrelatedFeatureChanges` (`D56`), `checksLinkedNrBaseline` (`D57`), `rejectsLostSupportOrRecoveryChange` (`D58`), `rejectsExistingUnsavedEdits` (`D59`) | 12 |
| 17 | `model/DraftImportCoordinatorTest.kt`（新增） | `requiresConfirmationBeforeDiscardingEdits` (`D60`*), `queuesConfirmedImportDuringLoading` (`D61`*), `consumesImportExactlyOnce` (`D62`*), `cancelsPendingImportOnSelectionChange` (`D63`*), `clearsPendingImportAfterReadException` (`D64`*), `invalidatesPendingImportAfterSessionClear` (`D65`*) | 6 |
| 18 | `ui/components/AiMarkdownParserTest.kt`（新增） | `parsesGfmTableAlignmentAndInlineCells` (`M01`), `padsShortRowsAndPreservesNonTableLines` (`M02`), `keepsPipeLinesInsideCodeFencesLiteral` (`M03`), `handlesStreamingPartialTableWithoutDataLoss` (`M04`), `fallsBackToPlainTextWhenTableExceedsSafetyBounds` (`M05`) | 5 |
| 19 | `ai/AiLookupLimitsTest.kt`（新增） | `recommendedDefaultsMatchHighWatermark` (`L01`), `validatesCustomBoundsAndRejectsOverflow` (`L02`) | 2 |
