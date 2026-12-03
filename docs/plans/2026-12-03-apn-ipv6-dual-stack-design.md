# 移动数据 IPv6（APN 双栈协议）功能设计

## 意图与目标

Google Pixel 设备在中国大陆使用中国联通、中国移动等运营商时，系统内置 `apns-conf.xml` 中部分默认上网 APN（例如联通 `3gnet`）的协议仍为仅 IPv4（`IP / IP`），导致蜂窝数据无法获取 IPv6 地址。很多用户为此手动编辑 APN，既繁琐又容易误操作或破坏 IMS APN。

本功能在「系统网络」页面紧挨着「联网检测地址（Captive Portal）」新增 **「移动数据 IPv6」** 入口：为每张活跃 SIM 卡提供只读查看默认上网 APN 协议、一键开启 `IPv4/IPv6` 双栈（同时修改 `protocol` 与 `roaming_protocol` 为 `IPV4V6`）以及基于本地原值备份的一键恢复原协议能力。

## 范围边界

- **目标**：
  - 在 `SystemNetworkScreen`（系统网络页）新增第 2 项入口「移动数据 IPv6」，与「联网检测地址」并列在同一分组卡片中，点击进入 `ApnIpv6Screen`（路由 `apn_ipv6`）。
  - 逐卡读取当前活跃 SIM 的默认上网 APN 名称、`apn`、当前 `protocol` 与 `roaming_protocol`，以及本地是否存在本应用保存的原值备份。
  - 提供一键 **「启用 IPv4/IPv6 双栈」**（带确认弹窗，明确展示目标 SIM 与将被修改的默认上网 APN 名称）与 **「恢复原协议」**（带确认弹窗，将 `protocol` / `roaming_protocol` 写回本地备份的原值并在回读确认后清除备份）。
  - **严格目标安全边界**：仅操作单张 SIM 当前生效的默认普通上网 APN（`type` 包含 `default` 且不涉及 `ims`），绝不修改 `ims`、`mms`、`dun` 等专用 APN，绝不修改账号、密码、代理、MCC/MNC 或其他列，也不调用会清空用户全部 APN 改动的系统全量重置接口。
  - 与现有 `ApnModificationState` 检测完全兼容：修改普通上网 APN 仅归为 `OTHER_MODIFIED`，绝不触发 IMS 状态面板的红色 IMS APN 警告。
- **非目标**：
  - 不提供自定义任意协议（例如纯 `IPV6`）或完整 APN 编辑器，避免用户误选纯 IPv6 导致不支持纯 v6 的网络断网。
  - 不参与开机/后端就绪自动恢复（`TelephonyProvider` 写入本身持久生效，重启不丢失）。
  - 不与「重置运营商配置（CarrierConfig）」联动，也不承诺所有运营商/基站必然下发 IPv6 地址。

## 方案对比与决策

1. **方案 1（已选定）：系统网络页独立入口 + 逐卡一键启用 `IPV4V6` 双栈 + 本地原值备份与一键恢复**
   - 复用现有固定 `Instrumentation` + `PrivilegeRuntime` + `OperationCoordinator` 安全边界，新增 `ApnIpv6Modifier`（`READ_APN_IPV6`、`ENABLE_APN_IPV6`、`RESTORE_APN_IPV6`），委托最小权限集合（`READ_PHONE_STATE`、`READ_PRIVILEGED_PHONE_STATE`、`WRITE_APN_SETTINGS`）。
   - **优点**：操作简单不易误配断网；完全复用现有双模式（外置 Shizuku / 内置服务）、SIM 身份校验、`OperationJournal` 和写后回读事务保护；按单卡隔离，适配双卡场景。
2. **方案 2：提供 `IP` / `IPV6` / `IPV4V6` 自由协议选择**
   - 未选原因：用户确认更希望简洁的一键双栈开关与恢复，且开放纯 `IPV6` 容易让普通用户误配断网。
3. **方案 3：通过 `CarrierConfig` 覆盖启用 IPv6**
   - 未选原因：Android `CarrierConfig` 没有通用键可以覆盖 `TelephonyProvider` 中已有普通上网 APN 的 PDP 协议，实际决定数据连接协议的是 `Telephony.Carriers` 表中的 `protocol` / `roaming_protocol`。

## 关键架构与设计

### 1. 目标默认上网 APN 选定策略（纯 Kotlin 规则 `ApnIpv6Selection`）

对指定活跃 SIM（`subId >= 0`）：
1. 读取 `content://telephony/carriers/preferapn/subId/<subId>`（当前首选上网 APN）；
2. 读取 `content://telephony/carriers/subId/<subId>`（当前卡可见的全部启用 APN，仅投影 `_id, name, apn, type, protocol, roaming_protocol, carrier_enabled, edited`）；
3. 选定规则（纯函数，便于单元测试）：
   - 候选必须满足 `carrierEnabled == true`、`type` 按逗号拆分后包含 `default`（忽略大小写），且 `!ApnModificationState.isImsRelatedApn(apn, type, name)`；
   - 若 `preferapn` 存在且满足上述安全条件，优先选定它；
   - 否则从该卡可见的候选列表中选择第一条满足条件的记录（优先 `edited == 0` 的默认记录，否则取第一条）；
   - 若没有任何符合条件的普通上网 APN，返回“未找到可安全修改的默认上网 APN”，禁止盲目写入。

### 2. 持久化写入、原值备份与恢复安全边界

- **本地原值备份（`ApnIpv6Backup`）**：
  - 存放于 `context.noBackupFilesDir/apn_ipv6_<subId>.json`（与 `PersistentVolteBackup` 同风格）；
  - 记录：`identity`（SIM 身份 SHA-256 摘要，复用 `PersistentVolteBackup.identityDigest`）、`rowId`、`apn`、`name`、`originalProtocol`、`originalRoamingProtocol`。
  - 首次启用 `IPV4V6` 前保存原值；若已有同卡同 APN 的备份则保留首次原值，避免重复覆盖导致丢失最初默认值。
- **事务写入与回读（`ApnIpv6Modifier`）**：
  - `query`：读取当前 SIM 的目标默认上网 APN、当前 `protocol`/`roaming_protocol` 与 `canRestore`（仅当本地存在同卡 `identity` 且对应行仍存在的备份时为 `true`）。
  - `enable`：
    1. 校验 SIM 身份与已选目标 APN；若当前已是 `IPV4V6 / IPV4V6`，直接返回成功快照（不重复写入）；
    2. 保存原值备份（若尚未备份）；
    3. 仅更新 `ContentUris.withAppendedId(Telephony.Carriers.CONTENT_URI, rowId)` 的 `protocol = "IPV4V6"` 与 `roaming_protocol = "IPV4V6"`（`updated == 1`）；
    4. 重新查询该行验证 `protocol == "IPV4V6"` 且 `roaming_protocol == "IPV4V6"`，且 SIM 身份未变化；
    5. 若写入或回读失败，尽力用原值写回并回读；若回滚失败标记 `OPERATION_INDETERMINATE`。
  - `restore`：
    1. 读取并校验本地备份的 `identity` 与当前 SIM 身份一致，且目标 `rowId` 对应记录仍存在、仍为非 IMS 普通上网 APN；
    2. 将 `protocol` 和 `roaming_protocol` 写回备份的 `originalProtocol` / `originalRoamingProtocol` 并回读验证一致；
    3. 回读确认一致后删除本地备份文件；若失败尽力恢复写入前状态。
- **桥接与协议版本**：
  - 新增 `OperationType.READ_APN_IPV6`（只读）、`ENABLE_APN_IPV6`（写）、`RESTORE_APN_IPV6`（写）；
  - 同步更新 `BridgePolicy.OPERATIONS`、`OperationActionPolicy`、`OperationArguments`、`ExplicitPrivilegeSession.permissions`、`AndroidManifest.xml`（注册 `ApnIpv6Modifier`）以及 `PrivilegeRuntime.readBack()`（为 `ENABLE_APN_IPV6` / `RESTORE_APN_IPV6` 提供只读回读核对分支）；
  - 同步升级 `BridgePolicy.PROTOCOL_VERSION`（`2 -> 3`），防止升级后连接旧版运行中的内置服务产生操作不识别错误。

### 3. UI 与交互设计

- **系统网络页（`SystemNetworkScreen`）**：
  - 原单一卡片拆为同组两项：
    1. `联网检测地址`（`first = true`）
    2. `移动数据 IPv6`（`last = true`，图标 `Icons.Rounded.FiveG` 或 `Icons.Rounded.CellTower`，副标题说明管理各 SIM 默认上网 APN 的 IPv4/IPv6 双栈协议）
- **移动数据 IPv6 页（`ApnIpv6Screen`）**：
  - 顶部栏标题「移动数据 IPv6」+ 刷新按钮；
  - 后端未就绪或无 SIM 时展示清晰状态提示；
  - 逐卡展示卡片：
    - SIM 标题（`SIM 1: ...`）
    - 默认上网 APN：`名称 (apn)`
    - 当前协议：`protocol` / 漫游协议：`roaming_protocol`（双栈已开启时显示绿色状态徽标）
    - 操作区：
      - 未全部为 `IPV4V6` 时显示「启用 IPv4/IPv6 双栈」按钮（点击弹窗确认目标卡和目标 APN 名称）；
      - `canRestore == true` 时显示「恢复原协议」按钮（弹窗确认将恢复的原协议值，如 `IP / IP`）；
  - 页面底部说明：写入持久生效，不改动 IMS APN；若暂未获得 IPv6 地址，开关一次飞行模式或移动数据即可触发重连，实际是否下发 IPv6 取决于运营商网络。

## 留待实现时落地的细节

- 补充纯 Kotlin 单元测试覆盖 `ApnIpv6Selection`（优先选 `preferapn`、过滤 `ims` / 禁用 / 非 `default` APN、无合法候选安全拒绝）与 `ApnIpv6Backup` 序列化/身份校验。
- 双语字符串同步维护（`values/` 与 `values-zh-rCN/`），验证双 flavor 编译、单元测试与 Lint（`UnusedResources = 0`）。
- 同步更新 `AGENTS.md` 中的特权入口与系统网络页面约定。
