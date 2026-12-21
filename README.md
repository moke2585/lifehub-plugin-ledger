# 记账插件（LifeHub）

[LifeHub](https://github.com/moke2585/lifehub) 的第一方记账插件，以独立 headless APK 分发。宿主负责页面渲染与能力授权，插件通过 `ContentProvider` 提供 manifest、页面、action、动态数据与备份。

| 项 | 值 |
|---|---|
| 插件 ID | `com.lifehub.plugin.ledger` |
| APK 包名 | `com.lifehub.plugin.ledger` |
| Provider authority | `com.lifehub.plugin.ledger.provider` |
| 版本 | 1.11.1（versionCode 11） |
| 插件 SDK | 1（`minHostVersion=1`） |
| 数据 schema | 2（兼容导入 v1） |
| 页面 | 17 |
| 能力 | `ui.action`、`storage.private`、`notification.send`、`notification.schedule` |
| APK 协议 | v1（内联响应，不使用分片） |

## 功能

- 收支记录：新增、编辑、删除、30 天回收站与恢复；金额以最小货币单位保存。
- 周期视图：日/月/年切换、左右翻页、回到今天、按日期分组与结余摘要。
- 统计：支出柱状图、分类环图、较上月、日均、最大单笔、Top 分类，可下钻到当日/当月/分类明细。
- 预算：按月独立预算、结转三档（关闭/仅结余/双向）、分类预算，可批量应用到连续月份。
- 存钱罐：目标金额、截止日期、月度计划与进度；手动存取、预算结余转入、使用存款核销支出；固定日自动存入与零钱攒入；存取不计入收支统计。
- 关联账单：支持借出（待收回）、借入（待归还）、垫付（待报销）；收款、还款或报销可关联原账单并冲减剩余金额，兼容旧借还数据。
- 自动续费：按类型、金额、扣款周期（周/月/季/年）与扣款时间管理续费订单；到期自动记一笔支出并提醒，错过周期在下次打开时自动补齐，支持暂停、恢复与删除。
- 周期记账：工资、房租等固定收支模板，支持方向、金额、分类、备注与周/月/年周期；到期自动记账并推进下次日期，错过周期自动补齐，支持启用、停用与删除。
- 预算提醒：新增、编辑、删除账目或修改预算后检查当月总预算与分类预算使用率；跨过 80% 或 100% 阈值时通过宿主通知提醒，同月同范围同阈值只提醒一次。
- 多币种：支持 CNY、USD、EUR、JPY、HKD、GBP 录入，汇总、统计与预算按设置页维护的汇率折算为人民币计算，明细保留原币金额；旧记录默认 CNY。
- CSV 导出：设置页可将全部账单明细导出为 UTF-8 带 BOM 的 CSV（Excel 可直接打开）；写入缓存后通过 APK 的 FileProvider 生成只读 URI，再请求宿主 `shareFile` 设备服务代发系统分享面板（插件进程不能直接拉起系统面板）。
- 分类：编辑页 5 列分类网格，按使用频率排序；支持新建、改名、换图标与删除，删除后历史记录保留。
- 搜索与筛选：顶栏搜索页、方向筛选、最近关键词。
- 宿主集成：主页小组件“本月支出”“本月预算”“存钱罐”，全局搜索数据源 `ledger_search`。

## 页面

| 页面 ID | 标题 |
|---|---|
| `list` | 记账 |
| `edit` | 记账记录 |
| `stats` | 统计分析 |
| `budget` | 月度预算 |
| `budget-category` | 分类预算 |
| `search` | 搜索账目 |
| `category-pick` | 选择分类 |
| `category-new` | 新建类型 |
| `category-manage` | 分类管理 |
| `category-edit` | 编辑分类 |
| `loans` | 关联账单 |
| `loan-match` | 选择关联账单 |
| `subscriptions` | 自动续费 |
| `subscription-edit` | 续费订单 |
| `savings` | 存钱罐 |
| `savings-detail` | 存钱罐详情 |
| `savings-edit` | 新建/编辑存钱罐 |
| `templates` | 周期记账 |
| `template-edit` | 周期记账模板 |
| `settings` | 设置与导出 |

页面结构遵循宿主的 [页面 schema v1](https://github.com/moke2585/lifehub/blob/main/docs/plugin-schema-v1.md)；宿主负责样式、主题与动效，插件只返回节点与数据。

## 数据与备份

旧版内置形态的数据保存在宿主 `PluginStorage`，首次安装 APK 时迁移以下集合：

| 集合 | 内容 |
|---|---|
| `entries` | 收支记录 |
| `entries_trash` | 回收站（30 天） |
| `budget` | 月度预算、结转模式与分类预算 |
| `categories` | 分类图标注册表与已删除分类 |
| `savings_pots` | 存钱罐 |
| `savings_transfers` | 存钱罐流水 |
| `savings_months` | 已关闭月份的预算结算事实 |

当前 APK 形态使用插件自己的 SQLite，数据库不暴露给宿主；新增 `subscriptions` 集合保存自动续费订单（含 `nextBillingOn`、`notifyTime`、周期与最近扣款信息），`recurring_templates` 保存周期记账模板（含 `nextRunOn`、`lastGeneratedOn` 与日期锚点），`fx_rates` 保存多币种汇率设置，`budget_alerts` 保存预算提醒去重状态。宿主备份通过 provider 的 `exportBackup` / `importBackup` 读写 `PluginDataSnapshot`。迁移成功后旧数据库保留作为回滚保险；卸载 APK 会删除插件数据库，重新安装后可从宿主旧库再次迁移。

## 仓库结构

```text
lifehub-plugin-ledger/
├── build.gradle.kts                 # :plugins:ledger，插件共享库
├── src/main/java/com/lifehub/app/plugins/LedgerPlugin.kt
├── src/main/assets/plugins/com.lifehub.plugin.ledger/
│   ├── manifest.json
│   ├── ai_tools.json
│   ├── pages/*.json                 # schema v1 回退页面
│   └── pages-v2/*.json              # schema v2 页面
├── src/test/java/com/lifehub/app/plugins/LedgerPluginTest.kt
└── apk/                             # :plugins:ledger-apk，headless APK
    ├── build.gradle.kts
    └── src/main/
        ├── AndroidManifest.xml
        └── java/com/lifehub/plugin/ledger/apk/
            ├── LedgerApkProvider.kt
            ├── LedgerApkStorage.kt
            └── CsvShareExporter.kt
```

宿主不再内置记账；`:plugins:ledger` 作为共享库被 APK 引用，manifest、页面与资产随 APK 打包，由 provider 读取并返回给宿主。

## 构建与测试

本仓库独立构建（ADR-0016）：通过 Maven 构件依赖宿主发布的插件 SDK（版本见 gradle.properties 的 lifehubSdkVersion），无需检出宿主或其他插件仓库。

```powershell
# 单元测试 + 包自检（dev-harness 校验 manifest 与页面 schema）
.\gradlew.bat testDebugUnitTest

# 调试 APK
.\gradlew.bat :plugins:ledger-apk:assembleDebug

# 签名的发布 APK（需要 lifehub.release.* 或 LIFEHUB_RELEASE_* 签名配置）
.\gradlew.bat :plugins:ledger-apk:assembleRelease
```

产物：

- Debug：`apk/build/outputs/apk/debug/ledger-apk-debug.apk`
- Release：`apk/build/outputs/apk/release/ledger-apk-release.apk`

## 安装与迁移

```powershell
adb install -r lifehub-plugin-ledger\apk\build\outputs\apk\debug\ledger-apk-debug.apk
```

- 首次发现 APK 后，宿主把旧内置的四个集合导出为 `PluginDataSnapshot`，通过 provider 导入插件数据库；导入成功后才切换到 APK 入口。
- 迁移失败（例如数据超过 512 KiB）时旧库保留，不写入空数据。
- 卸载 APK 后宿主不再保留入口；重新安装后再次迁移或通过备份恢复。
- Debug 与 Release 使用不同签名，切换时需先卸载旧包。

## 发布

推送 `v*` 标签（或手动触发）运行 [.github/workflows/release.yml](.github/workflows/release.yml)。工作流自 ADR-0016 起独立构建，不再检出宿主；所需 Secrets 不变（四个签名 Secrets）：

1. 校验标签、`apk/build.gradle.kts` 的 `versionName` 与 manifest 的 `version` 一致；
2. 使用与宿主相同的签名配置构建 `:plugins:ledger-apk:assembleRelease`；
3. 用 `apksigner` 验签，生成 `plugin-release.json`；
4. 上传 APK、`.sha256` 与 `plugin-release.json` 到 GitHub Release。

需要配置 Secrets：`LIFEHUB_KEYSTORE_BASE64`、`LIFEHUB_RELEASE_STORE_PASSWORD`、`LIFEHUB_RELEASE_KEY_ALIAS`、`LIFEHUB_RELEASE_KEY_PASSWORD`。索引仓库扫描 Release 后开 PR，合并后签名 `registry.json`。

## 参考与授权

- 记账交互参考 [Ivy Wallet](https://github.com/Ivy-Apps/ivy-wallet)、[Cashew](https://github.com/jameskokoska/Cashew)、[My Expenses](https://github.com/mtotschnig/MyExpenses)，仅参考交互，未复制代码或资源。
- 插件不声明网络能力，数据只保存在插件私有数据库。

## 文档

- [插件开发指南](https://github.com/moke2585/lifehub/blob/main/docs/plugin-development.md)
- [插件 API](https://github.com/moke2585/lifehub/blob/main/docs/api.md)
- [APK 插件契约](https://github.com/moke2585/lifehub/blob/main/docs/apk-plugin-v1.md)
- [页面 schema v1](https://github.com/moke2585/lifehub/blob/main/docs/plugin-schema-v1.md)
