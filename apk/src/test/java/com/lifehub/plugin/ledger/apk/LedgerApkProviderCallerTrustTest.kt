package com.lifehub.plugin.ledger.apk

import com.lifehub.pluginapi.PluginApkProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** provider 调用方鉴权：包名对但签名不对的调用方，所有方法都必须拒绝。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LedgerApkProviderCallerTrustTest {

    private val deniedMethods = listOf(
        PluginApkProtocol.METHOD_EXPORT_BACKUP,
        PluginApkProtocol.METHOD_IMPORT_BACKUP,
        PluginApkProtocol.METHOD_DATA,
        PluginApkProtocol.METHOD_AI_TOOL,
        PluginApkProtocol.METHOD_ACTION,
        PluginApkProtocol.METHOD_MANIFEST,
    )

    @Test
    fun rejectsDebugHostPackageWithForeignSignature() {
        val provider = provider(
            FakeCallerEnvironment(
                callingPackage = CallerTrust.HOST_DEBUG_PACKAGE,
                signatures = mapOf(
                    CallerTrust.HOST_DEBUG_PACKAGE to "other-cert",
                    SELF_PACKAGE to "self-cert",
                ),
            ),
        )

        deniedMethods.forEach { method ->
            val bundle = provider.call(method, "{}", null)
            assertFalse("$method 不应被放行", bundle.getBoolean(PluginApkProtocol.KEY_OK, false))
            assertEquals("未授权的调用方", bundle.getString(PluginApkProtocol.KEY_ERROR))
        }
    }

    @Test
    fun rejectsDebugHostPackageInReleaseBuild() {
        val provider = provider(
            FakeCallerEnvironment(
                callingPackage = CallerTrust.HOST_DEBUG_PACKAGE,
                isDebugBuild = false,
                signatures = mapOf(
                    CallerTrust.HOST_DEBUG_PACKAGE to "shared-cert",
                    SELF_PACKAGE to "shared-cert",
                ),
            ),
        )

        val bundle = provider.call(PluginApkProtocol.METHOD_EXPORT_BACKUP, null, null)

        assertFalse(bundle.getBoolean(PluginApkProtocol.KEY_OK, false))
    }

    @Test
    fun rejectsUnknownPackage() {
        val provider = provider(
            FakeCallerEnvironment(
                callingPackage = "com.example.spoof",
                signatures = mapOf(
                    "com.example.spoof" to "shared-cert",
                    SELF_PACKAGE to "shared-cert",
                ),
            ),
        )

        val bundle = provider.call(PluginApkProtocol.METHOD_EXPORT_BACKUP, null, null)

        assertFalse(bundle.getBoolean(PluginApkProtocol.KEY_OK, false))
    }

    @Test
    fun allowsHostWithMatchingSignature() {
        val provider = provider(
            FakeCallerEnvironment(
                callingPackage = CallerTrust.HOST_PACKAGE,
                signatures = mapOf(
                    CallerTrust.HOST_PACKAGE to "shared-cert",
                    SELF_PACKAGE to "shared-cert",
                ),
            ),
        )

        val bundle = provider.call(PluginApkProtocol.METHOD_VERSION, null, null)

        // 版本方法只返回协议版本，不带 ok 标记；能拿到版本号即说明鉴权通过。
        assertNull(bundle.getString(PluginApkProtocol.KEY_ERROR))
        assertTrue(bundle.getInt(PluginApkProtocol.KEY_VERSION) > 0)
    }

    private fun provider(environment: CallerEnvironment): LedgerApkProvider =
        Robolectric.buildContentProvider(LedgerApkProvider::class.java).create().get().apply {
            callerEnvironment = environment
        }

    private class FakeCallerEnvironment(
        override val callingPackage: String?,
        override val isDebugBuild: Boolean = true,
        private val signatures: Map<String, String>,
    ) : CallerEnvironment {
        override val callingUid: Int = 10_000
        override val myUid: Int = 10_001
        override val selfPackage: String = SELF_PACKAGE
        override fun signatureSha256(packageName: String): String? = signatures[packageName]
    }

    private companion object {
        const val SELF_PACKAGE = "com.lifehub.plugin.ledger"
    }
}
