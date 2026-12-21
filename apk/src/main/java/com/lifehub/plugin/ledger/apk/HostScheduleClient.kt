package com.lifehub.plugin.ledger.apk

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.lifehub.pluginapi.PluginHostProtocol

/** 解析到的宿主进程：调用方包名与对应 provider authority。 */
internal data class HostProvider(
    val packageName: String,
    val authority: String,
)

/**
 * 宿主设备服务调用辅助。
 *
 * 同时安装 release / debug 宿主时，按发起调用的宿主包名选择对应 provider。
 */
internal object HostScheduleClient {

    private val HOST_PACKAGES = listOf("com.lifehub.app", "com.lifehub.app.debug")

    fun resolveHost(context: Context, hostPackage: String? = null): HostProvider? {
        val intent = Intent(PluginHostProtocol.ACTION_PROVIDER)
        @Suppress("DEPRECATION")
        val providers = context.packageManager
            .queryIntentContentProviders(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val packageName = info.providerInfo?.packageName ?: return@mapNotNull null
                val authority = info.providerInfo?.authority ?: return@mapNotNull null
                packageName to authority
            }
        return selectHost(providers, hostPackage)
    }

    /** 优先调用方宿主；缺少匹配时回退到已知宿主包名，不调用未知 provider。 */
    internal fun selectHost(
        providers: List<Pair<String, String>>,
        hostPackage: String?,
    ): HostProvider? {
        if (hostPackage != null) {
            providers.firstOrNull { it.first == hostPackage }?.let { (packageName, authority) ->
                return HostProvider(packageName, authority)
            }
        }
        HOST_PACKAGES.forEach { known ->
            providers.firstOrNull { it.first == known }?.let { (packageName, authority) ->
                return HostProvider(packageName, authority)
            }
        }
        return null
    }

    internal fun selectHostAuthority(
        providers: List<Pair<String, String>>,
        hostPackage: String?,
    ): String? = selectHost(providers, hostPackage)?.authority

    fun requestSync(context: Context, hostPackage: String? = null) {
        val host = resolveHost(context, hostPackage) ?: return
        runCatching {
            context.contentResolver.call(
                Uri.parse("content://${host.authority}"),
                PluginHostProtocol.METHOD_SCHEDULE_SYNC,
                null,
                null,
            )
        }
    }
}
