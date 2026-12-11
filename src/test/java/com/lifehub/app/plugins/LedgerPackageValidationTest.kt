package com.lifehub.app.plugins

import com.lifehub.devharness.PluginPackageValidator
import com.lifehub.pluginapi.HostInfo
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 独立构建后的包自检（ADR-0016）：用与宿主同款的 dev-harness 校验器校验本插件的
 * manifest 与页面 schema（含 v1/v2 双轨语义一致性），替代宿主侧
 * `:dev-harness:validatePlugins` 的全量校验。
 */
class LedgerPackageValidationTest {

    @Test
    fun manifestAndPagesPassHostValidator() {
        val validator = PluginPackageValidator(
            hostInfo = HostInfo(
                versionCode = SELF_CHECK_HOST_VERSION_CODE,
                versionName = "ledger-self-check",
            ),
        )
        val report = validator.validate(File("src/main/assets/plugins"))

        assertTrue(report.errors.toString(), report.errors.isEmpty())
    }

    private companion object {
        // 自检假定宿主版本高于全部第一方插件的 minHostVersion；
        // 若未来 manifest 声明 maxHostVersion，需要改为精确的配套宿主版本。
        const val SELF_CHECK_HOST_VERSION_CODE = 99
    }
}
