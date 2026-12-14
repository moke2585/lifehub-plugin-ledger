package com.lifehub.plugin.ledger.apk

/**
 * 调用方鉴权：包名白名单 + 签名证书指纹。
 *
 * 只放行与本插件使用同一签名证书的宿主：正式包只认 `com.lifehub.app`，
 * `com.lifehub.app.debug` 仅在 debug 构建放行（release 与 debug 签名不同，混放会误拒）。
 * 包名可以伪造，签名不能，因此两者都要核对。
 */
internal object CallerTrust {

    const val HOST_PACKAGE = "com.lifehub.app"
    const val HOST_DEBUG_PACKAGE = "com.lifehub.app.debug"

    fun isTrusted(
        callerPackage: String?,
        callingUid: Int,
        myUid: Int,
        selfPackage: String,
        isDebugBuild: Boolean,
        signatureOf: (String) -> String?,
    ): Boolean {
        // 插件进程内自调用（例如自己的定时任务）直接放行。
        if (callingUid == myUid) return true
        val caller = callerPackage ?: return false
        val allowed = caller == HOST_PACKAGE ||
            (isDebugBuild && caller == HOST_DEBUG_PACKAGE)
        if (!allowed) return false
        val callerSignature = signatureOf(caller) ?: return false
        val selfSignature = signatureOf(selfPackage) ?: return false
        return callerSignature == selfSignature
    }
}

/** 调用方环境；测试可替换成假实现，生产环境由 provider 从 Binder 与包管理器读取。 */
internal interface CallerEnvironment {
    val callingPackage: String?
    val callingUid: Int
    val myUid: Int
    val selfPackage: String
    val isDebugBuild: Boolean
    fun signatureSha256(packageName: String): String?
}
