package com.lifehub.plugin.ledger.apk

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.lifehub.pluginapi.PluginHostProtocol

/**
 * 通知宿主重新排程自动续费任务。
 *
 * 同时安装 release / debug 宿主时，按发起调用的宿主包名选择对应 provider。
 */
internal object HostScheduleClient {

    private val HOST_PACKAGES = listOf("com.lifehub.app", "com.lifehub.app.debug")

    fun requestSync(context: Context, hostPackage: String? = null) {
        val authority = resolveAuthority(context, hostPackage) ?: return
        runCatching {
            context.contentResolver.call(
                Uri.parse("content://$authority"),
                PluginHostProtocol.METHOD_SCHEDULE_SYNC,
                null,
                null,
            )
        }
    }

    private fun resolveAuthority(context: Context, hostPackage: String?): String? {
        val intent = Intent(PluginHostProtocol.ACTION_PROVIDER)
        @Suppress("DEPRECATION")
        val providers = context.packageManager
            .queryIntentContentProviders(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val authority = info.providerInfo?.authority ?: return@mapNotNull null
                info.providerInfo.packageName to authority
            }
        return selectHostAuthority(providers, hostPackage)
    }

    /** 优先调用方宿主；缺少匹配时回退到已知宿主包名，不调用未知 provider。 */
    internal fun selectHostAuthority(
        providers: List<Pair<String, String>>,
        hostPackage: String?,
    ): String? {
        if (hostPackage != null) {
            providers.firstOrNull { it.first == hostPackage }?.let { return it.second }
        }
        HOST_PACKAGES.forEach { known ->
            providers.firstOrNull { it.first == known }?.let { return it.second }
        }
        return null
    }
}
