package com.lifehub.plugin.ledger.apk

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.lifehub.pluginapi.HostShareFileRequest
import com.lifehub.pluginapi.PluginHostProtocol
import java.io.File
import kotlinx.serialization.encodeToString

/**
 * 把 CSV 写入缓存目录，再请求宿主代发系统分享面板。
 *
 * 插件进程没有可见 Activity，直接 `startActivity` 会被 Android 10+ 的后台启动限制拦截；
 * 这里通过宿主设备服务 `shareFile` 把只读 URI 交给前台宿主，由宿主启动分享面板。
 */
internal object CsvShareExporter {

    private const val EXPORT_DIR = "exports"
    private const val MAX_KEPT_FILES = 10
    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")

    fun exportDir(context: Context): File = File(context.cacheDir, EXPORT_DIR)

    fun writeCsv(context: Context, fileName: String, csv: String): File {
        val dir = exportDir(context).apply { mkdirs() }
        dir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_KEPT_FILES - 1)
            ?.forEach { it.delete() }
        val safeName = fileName.replace(UNSAFE_CHARS, "_")
            .trimStart('.')
            .ifBlank { "ledger_export.csv" }
        val file = File(dir, safeName)
        file.writeText(csv, Charsets.UTF_8)
        return file
    }

    internal fun shareRequest(
        uri: String,
        fileName: String,
        entryCount: Int,
    ): HostShareFileRequest = HostShareFileRequest(
        uri = uri,
        mimeType = "text/csv",
        fileName = fileName,
        title = "分享账单 CSV",
        text = "记账账单 CSV，共 $entryCount 笔，可用 Excel 打开。",
    )

    fun shareCsv(
        context: Context,
        hostPackage: String?,
        fileName: String,
        csv: String,
        entryCount: Int,
    ): String {
        val file = writeCsv(context, fileName, csv)
        val fallback = "CSV 已保存：${file.absolutePath}"
        val host = HostScheduleClient.resolveHost(context, hostPackage) ?: return fallback
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return runCatching {
            context.grantUriPermission(host.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val bundle = context.contentResolver.call(
                Uri.parse("content://${host.authority}"),
                PluginHostProtocol.METHOD_SHARE_FILE,
                PluginHostProtocol.json.encodeToString(shareRequest(uri.toString(), file.name, entryCount)),
                null,
            )
            if (bundle?.getBoolean(PluginHostProtocol.KEY_OK) == true) {
                "已导出 CSV（$entryCount 笔），请在分享面板选择应用"
            } else {
                fallback
            }
        }.getOrElse { fallback }
    }
}
