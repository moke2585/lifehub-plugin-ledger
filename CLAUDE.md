# CLAUDE.md — 记账插件

本文件供 AI 助手快速理解本仓库。开始前同时阅读 `README.md` 与宿主 [CLAUDE.md](https://github.com/moke2585/lifehub/blob/main/CLAUDE.md)。

## 项目定位

LifeHub 第一方记账插件，以独立 headless APK 分发。宿主渲染页面，插件通过 `ContentProvider` 提供 manifest、页面、action、data 与备份。

- 插件 ID / APK 包名：`com.lifehub.plugin.ledger`
- Provider authority：`com.lifehub.plugin.ledger.provider`
- 版本 1.12.1（versionCode 13），数据 schema 2（`minHostVersion=17`）
- 页面 20（纯 v2 单轨 `pages/*.json`），AI 工具 3
- 能力：`ui.action`、`storage.private`、`notification.send`、`notification.schedule`
- APK 协议 v1（内联，不使用分片）

## 模块与关键文件

| 路径 | 作用 |
|---|---|
| `build.gradle.kts` | `:plugins:ledger` 共享库 |
| `src/main/java/com/lifehub/app/plugins/LedgerPlugin.kt` | 模块入口、action/data handler、页面数据构建 |
| `src/main/assets/plugins/com.lifehub.plugin.ledger/manifest.json` | manifest、页面列表、快捷创建、小组件、搜索 |
| `src/main/assets/plugins/com.lifehub.plugin.ledger/pages/*.json` | 20 个声明式页面（纯 v2 单轨） |
| `src/test/java/com/lifehub/app/plugins/LedgerPluginTest.kt` | 35 项单元测试 |
| `apk/build.gradle.kts` | `:plugins:ledger-apk` application |
| `apk/src/main/java/com/lifehub/plugin/ledger/apk/LedgerApkProvider.kt` | provider 方法分发 |
| `apk/src/main/java/com/lifehub/plugin/ledger/apk/LedgerApkStorage.kt` | 插件自有 SQLite + 快照导入导出 |

`LedgerPlugin.kt` 关键区段：

- L81–L207：`PluginModule`、数据源常量、action/data 注册
- L209–L329：`save` 校验与写入
- L1543–L1699：`loadEntries` 页面数据、指标、图表
- L1794–L1834：`toDataItem`
- L1858–L1874：`editParams`（备注会进入 clickAction 与 actions 参数）

## 数据

| 集合 | 内容 |
|---|---|
| `entries` | 收支记录 |
| `entries_trash` | 30 天回收站 |
| `budget` | 月度/分类预算、结转 |
| `categories` | 自定义分类与 Emoji |
| `savings_pots` | 存钱罐目标与进度 |
| `savings_transfers` | 存钱罐转入/取出流水 |
| `savings_months` | 存钱罐月度结转记录 |
| `subscriptions` | 旧自动续费订单与下次扣款时间（特殊账单页与模板合并展示） |
| `recurring_templates` | 定期账单/周期模板（支持周/月/季/年与收支方向） |

APK 使用自有 SQLite；宿主备份通过 `exportBackup` / `importBackup` 交换 `PluginDataSnapshot`。关联账单使用 `entries.loanKind`（lend/borrow/advance）与 `linkId` 关联核销，支持一键收款/还款/报销生成当日同额账单；定期账单到期会在数据读取或宿主定时回调（`querySchedule` / `runScheduledTask`）时生成记录并推进下次日期。旧内置库由宿主 `LedgerApkMigration` 读取并导入，插件本身不读宿主数据库。

## 构建与测试

本仓库独立构建（ADR-0016）：通过 Maven 构件依赖宿主发布的插件 SDK（版本见 gradle.properties 的 lifehubSdkVersion），无需检出宿主或其他插件仓库：

```powershell
.\gradlew.bat testDebugUnitTest      # 单元测试 + 包自检（dev-harness 校验 manifest 与页面 schema）
.\gradlew.bat :plugins:ledger-apk:assembleDebug
```

产物：`apk/build/outputs/apk/debug/ledger-apk-debug.apk`。

## APK 运行

- 协议 v1：`version`/`manifest`/`page`/`action`/`data`/`exportBackup`/`importBackup`。
- 单次 Binder 上限 512 KiB；`LedgerApkProvider.jsonBundle` 超限会返回错误。
- 页面数据最多 200 条；`editParams` 会把备注复制到 clickAction 与 actions，极端长备注可能放大响应体积，改动时注意限额。
- 卸载 APK 会删除插件数据库；宿主不再保留入口，重新安装后由宿主再次迁移旧库。

## 发布

- `manifest.version` 与 `apk/build.gradle.kts` 的 `versionName` 必须一致。
- 发布前提升 `versionCode`。
- 推送 `v*` 标签运行 `.github/workflows/release.yml`；工作流自 ADR-0016 起独立构建，不再检出宿主；需要 `LIFEHUB_KEYSTORE_BASE64`、`LIFEHUB_RELEASE_STORE_PASSWORD`、`LIFEHUB_RELEASE_KEY_ALIAS`、`LIFEHUB_RELEASE_KEY_PASSWORD`。
- 索引仓库扫描 Release 后开 PR，合并后签名 `registry.json`。

## 约定与陷阱

- 修改页面/数据源时同步 `manifest.json`、`pages/*.json` 与 `LedgerPlugin.kt`。
- 不要把宿主专有逻辑（Compose、Market、备份管理器）引入本模块。
- 不要改变集合名或 payload 字段，除非提供数据迁移并提升 `dataSchemaVersion`。
- 新增 action/data 必须同时更新 `manifest.json` 的能力声明与 README。
- 金额用最小货币单位 `Long`，不要用浮点。

## 提交格式

```text
[feat]: 新增借还台账关联还款
[fix]: 修复预算结转跨月计算
[docs]: 更新数据迁移说明
```
