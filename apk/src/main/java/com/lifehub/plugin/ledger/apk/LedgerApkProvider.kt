package com.lifehub.plugin.ledger.apk

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Process
import java.security.MessageDigest
import com.lifehub.app.plugins.LedgerPlugin
import com.lifehub.pluginapi.HostNotificationRequest
import com.lifehub.pluginapi.PluginHostProtocol
import com.lifehub.pluginapi.PluginActionContext
import com.lifehub.pluginapi.PluginActionRequest
import com.lifehub.pluginapi.PluginAiToolCallRequest
import com.lifehub.pluginapi.PluginAiToolCallResponse
import com.lifehub.pluginapi.PluginAiToolErrorCodes
import com.lifehub.pluginapi.PluginAiToolErrorPayload
import com.lifehub.pluginapi.PluginAiToolsFileParser
import com.lifehub.pluginapi.PluginApkProtocol
import com.lifehub.pluginapi.PluginPageDataContext
import com.lifehub.pluginapi.PluginPageDataRequest
import com.lifehub.pluginapi.PluginPathRules
import com.lifehub.pluginapi.PluginScheduledTaskRequest
import com.lifehub.pluginapi.PluginToolSchemaValidator
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * 记账 APK 插件的 Binder 入口。
 *
 * 宿主只通过 JSON 调用 provider；页面仍由宿主渲染，插件不包含 Compose。
 */
class LedgerApkProvider : ContentProvider() {

    private lateinit var storage: LedgerApkStorage
    private val json = PluginApkProtocol.json

    /** 最近一次已通过校验的调用方包名，用于选择宿主 provider 代发分享。 */
    @Volatile
    private var lastCallerPackage: String? = null

    override fun onCreate(): Boolean {
        storage = LedgerApkStorage(requireNotNull(context))
        LedgerPlugin.csvExportHandler = { fileName, csv, entryCount ->
            CsvShareExporter.shareCsv(
                context = requireNotNull(context),
                hostPackage = lastCallerPackage,
                fileName = fileName,
                csv = csv,
                entryCount = entryCount,
            )
        }
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val callerPackage = callingPackage
        if (!isTrustedCaller(callerPackage)) {
            return errorBundle("未授权的调用方")
        }
        lastCallerPackage = callerPackage
        return try {
            when (method) {
                PluginApkProtocol.METHOD_VERSION -> Bundle().apply {
                    // 记账仍使用协议 v1；不支持分片，保持与旧宿主兼容。
                    putInt(PluginApkProtocol.KEY_VERSION, 1)
                }

                PluginApkProtocol.METHOD_MANIFEST -> jsonBundle(readAsset(MANIFEST_FILE))

                PluginApkProtocol.METHOD_PAGE -> {
                    val path = arg ?: return errorBundle("缺少页面路径")
                    if (!PluginPathRules.isSafeRelativePath(path)) {
                        return errorBundle("页面路径不安全：$path")
                    }
                    jsonBundle(readAsset(path))
                }

                PluginApkProtocol.METHOD_ACTION -> {
                    val request = json.decodeFromString<PluginActionRequest>(
                        arg ?: return errorBundle("缺少 action 请求"),
                    )
                    if (request.pluginId != LedgerPlugin.PLUGIN_ID) {
                        return errorBundle("插件 ID 不匹配：${request.pluginId}")
                    }
                    val handler = LedgerPlugin.actionHandlers[request.actionId]
                        ?: return errorBundle("未注册的插件动作：${request.actionId}")
                    val result = handler.handle(
                        PluginActionContext(
                            request = request,
                            storage = storage,
                            assetReader = { path ->
                                runCatching { readAsset(path) }.getOrNull()
                            },
                        ),
                    )
                    if (request.actionId in LedgerPlugin.SCHEDULE_SYNC_ACTION_IDS) {
                        HostScheduleClient.requestSync(requireNotNull(context), callerPackage)
                    }
                    if (request.actionId in LedgerPlugin.BUDGET_ALERT_ACTION_IDS) {
                        runCatching { maybeNotifyBudgetAlerts(callerPackage) }
                    }
                    jsonBundle(json.encodeToString(result))
                }

                PluginApkProtocol.METHOD_DATA -> {
                    val request = json.decodeFromString<PluginPageDataRequest>(
                        arg ?: return errorBundle("缺少数据请求"),
                    )
                    if (request.pluginId != LedgerPlugin.PLUGIN_ID) {
                        return errorBundle("插件 ID 不匹配：${request.pluginId}")
                    }
                    val handler = LedgerPlugin.dataHandlers["${request.pluginId}/${request.sourceId}"]
                        ?: return errorBundle("未注册的数据源：${request.sourceId}")
                    val result = handler.load(
                        PluginPageDataContext(
                            request = request,
                            storage = storage,
                            assetReader = { path ->
                                runCatching { readAsset(path) }.getOrNull()
                            },
                        ),
                    )
                    if (request.sourceId == LedgerPlugin.SOURCE_SAVINGS ||
                        request.sourceId == LedgerPlugin.SOURCE_SAVINGS_DETAIL
                    ) {
                        runCatching { maybeNotifyTargetReached(callerPackage) }
                    }
                    if (request.sourceId in LedgerPlugin.BUDGET_ALERT_SOURCE_IDS) {
                        runCatching { maybeNotifyBudgetAlerts(callerPackage) }
                    }
                    jsonBundle(json.encodeToString(result))
                }

                PluginApkProtocol.METHOD_AI_TOOL -> {
                    val request = json.decodeFromString<PluginAiToolCallRequest>(
                        arg ?: return errorBundle("缺少 AI 工具请求"),
                    )
                    if (request.pluginId != LedgerPlugin.PLUGIN_ID) {
                        return errorBundle("插件 ID 不匹配：${request.pluginId}")
                    }
                    if (request.protocol != AI_TOOL_PROTOCOL) {
                        return aiToolErrorBundle(
                            PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                            "不支持的 AI 工具协议版本：${request.protocol}",
                        )
                    }
                    if (!REQUEST_ID_PATTERN.matches(request.requestId)) {
                        return aiToolErrorBundle(
                            PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                            "requestId 不合法",
                        )
                    }
                    val schema = aiToolSchema(request.tool)
                        ?: return aiToolErrorBundle(
                            PluginAiToolErrorCodes.TOOL_NOT_FOUND,
                            "未声明的 AI 工具：${request.tool}",
                        )
                    val issues = PluginToolSchemaValidator.validateArguments(
                        schema,
                        request.arguments.toString(),
                    )
                    if (issues.isNotEmpty()) {
                        return aiToolErrorBundle(
                            PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                            issues.take(3).joinToString("；") { "${it.path}: ${it.message}" },
                        )
                    }
                    val toolResult = LedgerPlugin.executeAiTool(request, storage)
                    if (request.tool == LedgerPlugin.AI_TOOL_ADD_ENTRY) {
                        runCatching { maybeNotifyBudgetAlerts(callerPackage) }
                    }
                    jsonBundle(json.encodeToString(toolResult))
                }

                PluginApkProtocol.METHOD_EXPORT_BACKUP -> jsonBundle(storage.exportSnapshot())

                PluginApkProtocol.METHOD_IMPORT_BACKUP -> {
                    val count = storage.importSnapshot(
                        arg ?: return errorBundle("缺少备份数据"),
                    )
                    Bundle().apply {
                        putBoolean(PluginApkProtocol.KEY_OK, true)
                        putInt(KEY_RECORD_COUNT, count)
                    }
                }

                PluginApkProtocol.METHOD_SCHEDULE -> jsonBundle(
                    json.encodeToString(LedgerPlugin.querySchedule(storage)),
                )

                PluginApkProtocol.METHOD_SCHEDULED_TASK -> {
                    val request = json.decodeFromString<PluginScheduledTaskRequest>(
                        arg ?: return errorBundle("缺少定时任务请求"),
                    )
                    jsonBundle(
                        json.encodeToString(
                            LedgerPlugin.runScheduledTask(storage, request.firedAt),
                        ),
                    )
                }

                else -> errorBundle("未知 provider 方法：$method")
            }
        } catch (error: Exception) {
            errorBundle(error.message ?: "插件执行失败")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    /** 账目或预算变化后检查当月预算阈值，同月同阈值只提醒一次。 */
    private fun maybeNotifyBudgetAlerts(hostPackage: String?) {
        LedgerPlugin.processBudgetAlerts(storage) { title, body ->
            sendHostNotification(title, body, hostPackage)
        }
    }

    /** 存钱罐页面加载后检查目标达成；每个罐只通知一次。 */
    private fun maybeNotifyTargetReached(hostPackage: String?) {
        val balances = storage.readAll("savings_transfers")
            .mapNotNull { record ->
                runCatching { json.decodeFromString<TransferNotice>(record.payload) }.getOrNull()
            }
            .groupBy { it.potId }
            .mapValues { (_, list) ->
                list.sumOf { if (it.direction == "in") it.amountMinor else -it.amountMinor }
            }
        storage.readAll("savings_pots").forEach { record ->
            val pot = runCatching {
                json.decodeFromString<PotNotice>(record.payload)
            }.getOrNull() ?: return@forEach
            if (pot.id.isBlank() || pot.archived || pot.targetNotified ||
                pot.targetMinor <= 0L
            ) {
                return@forEach
            }
            if ((balances[pot.id] ?: 0L) < pot.targetMinor) return@forEach
            val sent = sendHostNotification(
                title = "存钱罐目标达成：${pot.name}",
                body = "已经存够 ¥${formatMinor(pot.targetMinor)}",
                hostPackage = hostPackage,
            )
            if (!sent) return@forEach
            val payload = json.parseToJsonElement(record.payload).jsonObject
            val updated = JsonObject(payload + ("targetNotified" to JsonPrimitive(true)))
            storage.update("savings_pots", pot.id, updated.toString())
        }
    }

    private fun sendHostNotification(
        title: String,
        body: String,
        hostPackage: String?,
    ): Boolean {
        val appContext = context ?: return false
        val intent = Intent(PluginHostProtocol.ACTION_PROVIDER)
        val providers = appContext.packageManager.queryIntentContentProviders(intent, 0)
        // 同一设备可能同时安装 release 与 debug 宿主，必须发回实际调用插件的那个，
        // 否则会被另一个宿主的能力校验拒绝。
        val info = providers.firstOrNull {
            it.providerInfo.packageName == hostPackage
        }?.providerInfo ?: providers.firstOrNull { provider ->
            provider.providerInfo.packageName == HOST_PACKAGE ||
                provider.providerInfo.packageName == HOST_DEBUG_PACKAGE
        }?.providerInfo ?: return false
        val authority = info.authority ?: return false
        val payload = PluginHostProtocol.json.encodeToString(
            HostNotificationRequest(title = title, body = body),
        )
        val bundle = appContext.contentResolver.call(
            Uri.parse("content://$authority"),
            PluginHostProtocol.METHOD_NOTIFY,
            payload,
            null,
        )
        return bundle?.getBoolean(PluginHostProtocol.KEY_OK) == true
    }

    private fun formatMinor(minor: Long): String =
        java.math.BigDecimal.valueOf(minor, 2).setScale(2).toPlainString()

    private fun readAsset(path: String): String {
        require(PluginPathRules.isSafeRelativePath(path)) { "插件资产路径不安全：$path" }
        return requireNotNull(context).assets
            .open("plugins/${LedgerPlugin.PLUGIN_ID}/$path")
            .bufferedReader()
            .use { it.readText() }
    }

    /** 从 ai_tools.json 读取已发布 schema，保证插件侧校验与宿主一致。 */
    private fun aiToolSchema(tool: String): String? {
        val raw = runCatching { readAsset(AI_TOOLS_FILE) }.getOrNull() ?: return null
        val document = PluginAiToolsFileParser.parse(raw).getOrNull() ?: return null
        return document.tools
            .firstOrNull { it.name == tool }
            ?.inputSchema
            ?.takeIf { it is JsonObject }
            ?.toString()
    }

    private fun aiToolErrorBundle(code: String, message: String): Bundle = jsonBundle(
        json.encodeToString(
            PluginAiToolCallResponse(
                ok = false,
                error = PluginAiToolErrorPayload(code = code, message = message),
            ),
        ),
    )

    private fun jsonBundle(value: String): Bundle {
        val bytes = value.toByteArray(Charsets.UTF_8).size
        if (bytes > PluginApkProtocol.MAX_PAYLOAD_BYTES) {
            return errorBundle("响应 $bytes 字节超过 Binder 负载上限")
        }
        return Bundle().apply {
            putBoolean(PluginApkProtocol.KEY_OK, true)
            putString(PluginApkProtocol.KEY_JSON, value)
        }
    }

    private fun errorBundle(message: String): Bundle = Bundle().apply {
        putBoolean(PluginApkProtocol.KEY_OK, false)
        putString(PluginApkProtocol.KEY_ERROR, message)
    }

    /** 测试用：覆盖调用方环境；为 null 时读取真实 Binder 与包管理器信息。 */
    internal var callerEnvironment: CallerEnvironment? = null

    private fun isTrustedCaller(callerPackage: String?): Boolean {
        val override = callerEnvironment
        if (override != null) {
            return CallerTrust.isTrusted(
                callerPackage = override.callingPackage,
                callingUid = override.callingUid,
                myUid = override.myUid,
                selfPackage = override.selfPackage,
                isDebugBuild = override.isDebugBuild,
                signatureOf = override::signatureSha256,
            )
        }
        return CallerTrust.isTrusted(
            callerPackage = callerPackage,
            callingUid = Binder.getCallingUid(),
            myUid = Process.myUid(),
            selfPackage = requireNotNull(context).packageName,
            isDebugBuild = BuildConfig.DEBUG,
            signatureOf = ::signatureSha256,
        )
    }

    /** 调用方 APK 签名证书的 SHA-256 指纹；读不到时返回 null（按不可信处理）。 */
    private fun signatureSha256(packageName: String): String? {
        val packageManager = context?.packageManager ?: return null
        val certificate = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = packageManager.getPackageInfo(
                    packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES,
                )
                info.signingInfo?.apkContentsSigners?.firstOrNull()
                    ?: info.signingInfo?.signingCertificateHistory?.firstOrNull()
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                    .signatures
                    ?.firstOrNull()
            }
        }.getOrNull() ?: return null
        return runCatching {
            MessageDigest.getInstance("SHA-256")
                .digest(certificate.toByteArray())
                .joinToString(separator = "") { byte -> "%02x".format(byte) }
        }.getOrNull()
    }

    @kotlinx.serialization.Serializable
    private data class PotNotice(
        val id: String = "",
        val name: String = "",
        val targetMinor: Long = 0L,
        val archived: Boolean = false,
        val targetNotified: Boolean = false,
    )

    @kotlinx.serialization.Serializable
    private data class TransferNotice(
        val potId: String = "",
        val direction: String = "in",
        val amountMinor: Long = 0L,
    )

    private companion object {
        const val MANIFEST_FILE = "manifest.json"
        const val AI_TOOLS_FILE = "ai_tools.json"
        const val AI_TOOL_PROTOCOL = 1
        const val KEY_RECORD_COUNT = "recordCount"
        const val HOST_PACKAGE = "com.lifehub.app"
        const val HOST_DEBUG_PACKAGE = "com.lifehub.app.debug"
        val REQUEST_ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
}
