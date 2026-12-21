package com.lifehub.plugin.ledger.apk

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CsvShareExporterTest {

    @Test
    fun writesCsvWithBomToCacheDirectory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val csv = "\uFEFF日期,类型\r\n2026-11-11,支出\r\n"
        val file = CsvShareExporter.writeCsv(context, "lifehub_ledger_test.csv", csv)

        assertTrue(file.exists())
        assertEquals(CsvShareExporter.exportDir(context).canonicalPath, file.parentFile?.canonicalPath)
        val bytes = file.readBytes()
        assertTrue(bytes.size >= 3)
        assertEquals(0xEF.toByte(), bytes[0])
        assertEquals(0xBB.toByte(), bytes[1])
        assertEquals(0xBF.toByte(), bytes[2])
        assertEquals(csv, file.readText(Charsets.UTF_8))
    }

    @Test
    fun sanitizesUnsafeFileNames() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = CsvShareExporter.writeCsv(context, "../evil name.csv", "\uFEFFa,b\r\n")

        assertEquals("exports", file.parentFile?.name)
        assertFalse(file.name.contains(".."))
        assertFalse(file.name.contains(" "))
        assertTrue(file.exists())
    }

    @Test
    fun buildsHostShareRequestWithCsvMetadata() {
        val request = CsvShareExporter.shareRequest(
            uri = "content://com.lifehub.plugin.ledger.fileprovider/exports/a.csv",
            fileName = "a.csv",
            entryCount = 3,
        )

        assertEquals(
            "content://com.lifehub.plugin.ledger.fileprovider/exports/a.csv",
            request.uri,
        )
        assertEquals("text/csv", request.mimeType)
        assertEquals("a.csv", request.fileName)
        assertEquals("分享账单 CSV", request.title)
        assertTrue(request.text.contains("3 笔"))
    }
}
