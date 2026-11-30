# 贡献指南

本仓库是 LifeHub 的第一方插件仓库。提交规范、分支策略与发布流程与宿主仓库一致，详见 [LifeHub CONTRIBUTING](https://github.com/moke2585/lifehub/blob/main/CONTRIBUTING.md)。

## 提交格式

```text
[type]: 内容
```

常用类型：`feat`、`fix`、`chore`、`docs`、`refactor`、`test`、`build`、`ci`。

示例：

```text
[feat]: 新增借还台账关联还款
[fix]: 修复预算结转跨月计算
[docs]: 更新插件数据迁移说明
```

## 提交前检查

在本仓库与 `lifehub` 同级的前提下：

```powershell
cd ..\lifehub
.\gradlew.bat :plugins:ledger:testDebugUnitTest
.\gradlew.bat :dev-harness:validatePlugins
```

涉及数据 schema、页面、APK provider 或备份的改动，需要同步 README，并在真机验证迁移与页面路径。

## 版本与发布

- `manifest.json` 的 `version` 与 `apk/build.gradle.kts` 的 `versionName` 必须一致。
- 发布前提升 `versionCode`，保持单调递增。
- 推送 `v*` 标签触发 Release；不要在本地提交签名材料。
