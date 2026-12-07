package com.lifehub.plugin.ledger.apk

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifehub.pluginapi.PluginApkProtocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机验证：v1 备份导入、v2 往返与超过 512 KiB 导出错误。
 * 测试会清空插件测试数据库，仅在测试设备上运行。
 */
@RunWith(AndroidJUnit4::class)
class LedgerApkStorageInstrumentedTest {

    private lateinit var context: Context
    private lateinit var storage: LedgerApkStorage

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE_NAME)
        storage = LedgerApkStorage(context)
        storage.clear()
    }

    @After
    fun tearDown() {
        storage.clear()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun importsV1BackupOnDevice() {
        val backup = """
            {
              "pluginId": "com.lifehub.plugin.ledger",
              "dataSchemaVersion": 1,
              "collections": [
                {
                  "collection": "entries",
                  "records": [{"id": "e1", "payload": "{\"id\":\"e1\"}"}]
                }
              ]
            }
        """.trimIndent()

        assertEquals(1, storage.importSnapshot(backup))
        assertEquals(1, storage.count("entries"))
        assertEquals(0, storage.count("savings_pots"))
        assertEquals(0, storage.count("savings_transfers"))
        assertEquals(0, storage.count("savings_months"))
    }

    @Test
    fun v2BackupRoundTripsOnDevice() {
        storage.insert("savings_pots", """{"id":"p1"}""", "p1")
        storage.insert("savings_months", """{"id":"2026-11"}""", "2026-11")

        val exported = storage.exportSnapshot()
        assertTrue(exported.contains("\"dataSchemaVersion\":2"))

        storage.clear()
        assertEquals(2, storage.importSnapshot(exported))
        assertEquals("""{"id":"p1"}""", storage.get("savings_pots", "p1")?.payload)
    }

    @Test
    fun oversizedExportFailsWithClearMessage() {
        repeat(9) { index ->
            storage.insert(
                "savings_transfers",
                "x".repeat(60_000),
                "st_$index",
            )
        }

        val error = assertThrows(IllegalArgumentException::class.java) {
            storage.exportSnapshot()
        }
        assertTrue(error.message.orEmpty().contains("超过单次导出上限"))
    }

    @Test
    fun providerExportReturnsErrorWhenBackupTooLarge() {
        repeat(9) { index ->
            storage.insert(
                "savings_transfers",
                "x".repeat(60_000),
                "st_$index",
            )
        }

        val result = context.contentResolver.call(
            Uri.parse("content://com.lifehub.plugin.ledger.provider"),
            PluginApkProtocol.METHOD_EXPORT_BACKUP,
            null,
            null,
        )

        assertNotNull(result)
        assertEquals(false, result!!.getBoolean(PluginApkProtocol.KEY_OK))
        assertTrue(
            result.getString(PluginApkProtocol.KEY_ERROR).orEmpty()
                .contains("超过单次导出上限"),
        )
    }

    private companion object {
        const val DATABASE_NAME = "lifehub_ledger_plugin.db"
    }
}
