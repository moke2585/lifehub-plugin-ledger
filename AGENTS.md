# AGENTS.md — 记账插件

本文件约束 AI 助手在本仓库的工作方式。开始前先读 `CLAUDE.md`、`README.md` 与宿主 `docs/api.md`。

## 工作流程

1. 确认改动属于插件层（页面、handler、数据、APK provider），而不是宿主层。
2. 修改涉及 manifest、页面、handler 时，同步 `manifest.json`、`pages/*.json`、`LedgerPlugin.kt` 与 README。
3. 先改/加 `LedgerPluginTest`，再改实现。
4. 运行验证。
5. 涉及数据/迁移/APK 时在真机验证。
6. 按 `[type]: 内容` 提交。

## 验证

```powershell
cd ..\lifehub
.\gradlew.bat :plugins:ledger:testDebugUnitTest
.\gradlew.bat :dev-harness:validatePlugins
.\gradlew.bat :plugins:ledger-apk:assembleDebug
```

真机：

- 安装 debug APK，确认页面加载、action、data。
- 旧内置库迁移：`ledger_apk_migration_done records=...`。
- 卸载/重装：宿主不保留入口；重装后再次迁移。

## 禁止

- 不要改变 `entries` / `entries_trash` / `budget` / `categories` 集合名或 payload 字段，除非同时提升 `dataSchemaVersion` 并提供迁移。
- 不要把 Compose、市场、宿主备份管理器引入插件模块。
- 不要使用浮点保存金额；使用最小货币单位 `Long`。
- 不要提交 keystore、口令或 GitHub Secrets。
- 不要跨仓库混提交（本仓库与宿主、其他插件分开）。

## 提交格式

```text
[feat]: 新增借还台账关联还款
[fix]: 修复预算结转跨月计算
[docs]: 更新数据迁移说明
```
