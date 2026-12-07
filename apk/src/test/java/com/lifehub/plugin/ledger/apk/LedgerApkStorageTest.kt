package com.lifehub.plugin.ledger.apk

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LedgerApkStorageTest {

    private lateinit var context: Context
    private lateinit var storage: LedgerApkStorage

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DATABASE_NAME)
        storage = LedgerApkStorage(context)
    }

    @After
    fun tearDown() {
        storage.clear()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun transactionCommitsAllWrites() {
        storage.transaction {
            storage.insert("savings_pots", """{"id":"p1"}""", "p1")
            storage.insert("savings_transfers", """{"id":"t1"}""", "t1")
        }

        assertEquals(1, storage.count("savings_pots"))
        assertEquals(1, storage.count("savings_transfers"))
    }

    @Test
    fun transactionRollsBackOnException() {
        assertThrows(IllegalStateException::class.java) {
            storage.transaction {
                storage.insert("savings_pots", """{"id":"p1"}""", "p1")
                throw IllegalStateException("boom")
            }
        }

        assertEquals(0, storage.count("savings_pots"))
    }

    @Test
    fun v1BackupImportsWithEmptyNewCollections() {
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
    fun v2BackupRoundTrips() {
        storage.insert("savings_pots", """{"id":"p1"}""", "p1")
        storage.insert("savings_months", """{"id":"2026-11"}""", "2026-11")

        val exported = storage.exportSnapshot()
        assertTrue(exported.contains("\"dataSchemaVersion\":2"))

        storage.clear()
        assertEquals(2, storage.importSnapshot(exported))
        assertEquals("""{"id":"p1"}""", storage.get("savings_pots", "p1")?.payload)
        assertEquals("""{"id":"2026-11"}""", storage.get("savings_months", "2026-11")?.payload)
    }

    @Test
    fun rejectsFutureSchemaVersion() {
        val backup = """
            {
              "pluginId": "com.lifehub.plugin.ledger",
              "dataSchemaVersion": 3,
              "collections": []
            }
        """.trimIndent()

        val error = assertThrows(IllegalArgumentException::class.java) {
            storage.importSnapshot(backup)
        }
        assertTrue(error.message.orEmpty().contains("支持 1..2"))
    }

    @Test
    fun rejectsOversizedExport() {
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

    private companion object {
        const val DATABASE_NAME = "lifehub_ledger_plugin.db"
    }
}
