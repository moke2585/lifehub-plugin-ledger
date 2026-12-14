#!/usr/bin/env python3
"""校验发布标签、Gradle versionName、插件 manifest.version 与 SDK 版本一致。

默认要求环境变量 TAG（发布工作流）；PR 与 main 推送没有标签时传 --no-tag，
跳过标签匹配，只校验仓库内三处版本声明。
"""

from __future__ import annotations

import json
import os
import re
import sys
from pathlib import Path

PLUGIN_ID = "com.lifehub.plugin.ledger"


def main() -> int:
    # 独立构建（ADR-0016）后工作区只有本仓库，路径按脚本位置解析，不再依赖 BUILD_ROOT。
    repo_root = Path(__file__).resolve().parents[2]
    skip_tag = "--no-tag" in sys.argv[1:]
    tag = os.environ.get("TAG", "")
    if not skip_tag and not tag.startswith("v"):
        raise SystemExit(f"标签必须以 v 开头：{tag}")

    gradle = (repo_root / "apk/build.gradle.kts").read_text(encoding="utf-8")
    manifest = json.loads(
        (repo_root / f"src/main/assets/plugins/{PLUGIN_ID}/manifest.json").read_text(
            encoding="utf-8",
        ),
    )
    properties = (repo_root / "gradle.properties").read_text(encoding="utf-8")

    version_name = re.search(r'versionName\s*=\s*"([^"]+)"', gradle)
    if version_name is None:
        raise SystemExit("apk/build.gradle.kts 缺少 versionName")
    manifest_version = manifest.get("version")
    if version_name.group(1) != manifest_version:
        raise SystemExit(
            f"Gradle versionName {version_name.group(1)} 与 manifest.version {manifest_version} 不一致",
        )
    if not skip_tag and manifest_version != tag[1:]:
        raise SystemExit(f"标签 {tag} 与 manifest.version {manifest_version} 不一致")

    sdk_version = re.search(r"^lifehubSdkVersion\s*=\s*(\S+)", properties, re.MULTILINE)
    if sdk_version is None:
        raise SystemExit("gradle.properties 缺少 lifehubSdkVersion")
    sdk_major = sdk_version.group(1).split(".")[0]
    if not sdk_major.isdigit() or manifest.get("pluginSdkVersion") != int(sdk_major):
        raise SystemExit(
            f"manifest.pluginSdkVersion {manifest.get('pluginSdkVersion')} "
            f"与 lifehubSdkVersion {sdk_version.group(1)} 的主版本不一致",
        )

    print(f"版本校验通过：{manifest_version}（SDK {sdk_version.group(1)}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
