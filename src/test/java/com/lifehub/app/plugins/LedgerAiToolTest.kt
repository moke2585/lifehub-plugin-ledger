package com.lifehub.app.plugins

import com.lifehub.app.plugins.testing.FakePluginStorage
import com.lifehub.pluginapi.PluginAiToolCallRequest
import com.lifehub.pluginapi.PluginAiToolErrorCodes
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerAiToolTest {

    private val storage = FakePluginStorage()
    private val json = Json { encodeDefaults = true }

    @Test
    fun queriesMonthSummary() {
        insert(entry(id = "e1", amountMinor = 1250, direction = "expense", date = "2026-11-03"))
        insert(entry(id = "e2", amountMinor = 800, direction = "expense", date = "2026-11-20"))
        insert(entry(id = "e3", amountMinor = 500000, direction = "income", date = "2026-11-01"))
        insert(entry(id = "e4", amountMinor = 999, direction = "expense", date = "2026-10-31"))

        val response = call(
            "query_month_summary",
            buildJsonObject { put("month", "2026-11") },
        )

        assertTrue(response.ok)
        val result = requireNotNull(response.result)
        val data = result.data!!.jsonObject
        assertEquals("2026-11", data["month"]!!.jsonPrimitive.content)
        assertEquals(2050L, data["expenseMinor"]!!.jsonPrimitive.long)
        assertEquals(500000L, data["incomeMinor"]!!.jsonPrimitive.long)
        assertEquals(497950L, data["balanceMinor"]!!.jsonPrimitive.long)
        assertEquals(3, data["entryCount"]!!.jsonPrimitive.int)
        assertTrue(result.summary.contains("2026-11"))
        assertTrue(result.summary.contains("支出"))
        assertTrue(result.summary.contains("收入"))
    }

    @Test
    fun defaultsToCurrentMonthWhenOmitted() {
        val response = call("query_month_summary", buildJsonObject { })

        assertTrue(response.ok)
        assertTrue(requireNotNull(response.result).data!!.jsonObject.containsKey("month"))
    }

    @Test
    fun rejectsInvalidMonth() {
        val response = call(
            "query_month_summary",
            buildJsonObject { put("month", "2026/11") },
        )

        assertFalse(response.ok)
        assertEquals(PluginAiToolErrorCodes.INVALID_ARGUMENTS, response.error?.code)
    }

    @Test
    fun searchesCategoryNoteAndCounterparty() {
        insert(
            entry(
                id = "e1",
                amountMinor = 800,
                direction = "expense",
                date = "2026-11-03",
                category = "早餐",
                note = "豆浆油条",
            ),
        )
        insert(
            entry(
                id = "e2",
                amountMinor = 20000,
                direction = "expense",
                date = "2026-11-05",
                category = "借钱",
                note = "",
                counterparty = "小王",
                loanKind = "lend",
            ),
        )
        insert(
            entry(
                id = "e3",
                amountMinor = 3000,
                direction = "expense",
                date = "2026-11-06",
                category = "午餐",
                note = "公司食堂",
            ),
        )

        val byNote = call("search_entries", buildJsonObject { put("query", "豆浆") })
        assertEquals(
            listOf("e1"),
            ids(byNote),
        )

        val byCounterparty = call("search_entries", buildJsonObject { put("query", "小王") })
        assertEquals(listOf("e2"), ids(byCounterparty))
    }

    @Test
    fun ordersByOccurredOnDescending() {
        insert(entry(id = "old", amountMinor = 100, direction = "expense", date = "2026-11-01"))
        insert(entry(id = "new", amountMinor = 100, direction = "expense", date = "2026-11-20"))

        val response = call("search_entries", buildJsonObject { put("query", "早餐") })

        assertEquals(listOf("new", "old"), ids(response))
    }

    @Test
    fun truncatesWhenMatchesExceedLimit() {
        repeat(4) { index ->
            insert(
                entry(
                    id = "e$index",
                    amountMinor = 100,
                    direction = "expense",
                    date = "2026-11-0${index + 1}",
                ),
            )
        }

        val response = call(
            "search_entries",
            buildJsonObject {
                put("query", "早餐")
                put("limit", 2)
            },
        )

        val result = requireNotNull(response.result)
        assertTrue(result.truncated)
        assertEquals(2, result.data!!.jsonObject["items"]!!.jsonArray.size)
        assertEquals(4, result.data!!.jsonObject["total"]!!.jsonPrimitive.int)
        assertTrue(result.summary.contains("展示前 2 条"))
    }

    @Test
    fun rejectsBlankQueryAndUnknownTool() {
        val blank = call("search_entries", buildJsonObject { put("query", "") })
        assertFalse(blank.ok)
        assertEquals(PluginAiToolErrorCodes.INVALID_ARGUMENTS, blank.error?.code)

        val unknown = call("delete_all", buildJsonObject { })
        assertFalse(unknown.ok)
        assertEquals(PluginAiToolErrorCodes.TOOL_NOT_FOUND, unknown.error?.code)
    }

    @Test
    fun deniesWithoutStorage() {
        val response = LedgerPlugin.executeAiTool(
            request("query_month_summary", buildJsonObject { }),
            storage = null,
        )

        assertFalse(response.ok)
        assertEquals(PluginAiToolErrorCodes.DENIED, response.error?.code)
    }

    @Test
    fun addEntryRequiresConfirmation() {
        val response = call(
            "add_entry",
            buildJsonObject {
                put("amount", 12.5)
                put("direction", "expense")
                put("category", "餐饮")
            },
            confirmed = false,
        )

        assertFalse(response.ok)
        assertEquals(PluginAiToolErrorCodes.CONFIRMATION_REQUIRED, response.error?.code)
        assertEquals(0, storage.count("entries"))
    }

    @Test
    fun addEntryInsertsAndReturnsRefreshSources() {
        val response = call(
            "add_entry",
            buildJsonObject {
                put("amount", 12.5)
                put("direction", "expense")
                put("category", "餐饮")
                put("date", "2026-12-08")
                put("note", "午饭")
            },
            confirmed = true,
        )

        assertTrue(response.ok)
        assertEquals(1, storage.count("entries"))
        assertTrue(response.refreshSourceIds.contains(LedgerPlugin.SOURCE_ENTRIES))
        assertTrue(response.refreshSourceIds.contains(LedgerPlugin.SOURCE_SUMMARY))
        val data = requireNotNull(response.result).data!!.jsonObject
        assertEquals(1250L, data["amountMinor"]!!.jsonPrimitive.long)
        assertEquals("expense", data["direction"]!!.jsonPrimitive.content)
        assertEquals("餐饮", data["category"]!!.jsonPrimitive.content)
    }

    @Test
    fun addEntryIsIdempotentByRequestId() {
        val arguments = buildJsonObject {
            put("amount", 8)
            put("direction", "expense")
            put("category", "早餐")
        }
        val first = call("add_entry", arguments, confirmed = true, requestId = "req_same")
        val second = call("add_entry", arguments, confirmed = true, requestId = "req_same")

        assertTrue(first.ok)
        assertTrue(second.ok)
        assertEquals(1, storage.count("entries"))
        assertEquals(
            first.result!!.data!!.jsonObject["id"]!!.jsonPrimitive.content,
            second.result!!.data!!.jsonObject["id"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun addEntryRejectsInvalidAmountAndDirection() {
        val tooPrecise = call(
            "add_entry",
            buildJsonObject {
                put("amount", 1.234)
                put("direction", "expense")
                put("category", "餐饮")
            },
            confirmed = true,
        )
        assertEquals(PluginAiToolErrorCodes.INVALID_ARGUMENTS, tooPrecise.error?.code)

        val zero = call(
            "add_entry",
            buildJsonObject {
                put("amount", 0)
                put("direction", "expense")
                put("category", "餐饮")
            },
            confirmed = true,
        )
        assertEquals(PluginAiToolErrorCodes.INVALID_ARGUMENTS, zero.error?.code)

        val badDirection = call(
            "add_entry",
            buildJsonObject {
                put("amount", 1)
                put("direction", "transfer")
                put("category", "餐饮")
            },
            confirmed = true,
        )
        assertEquals(PluginAiToolErrorCodes.INVALID_ARGUMENTS, badDirection.error?.code)
    }

    private fun ids(response: com.lifehub.pluginapi.PluginAiToolCallResponse): List<String> =
        requireNotNull(response.result).data!!.jsonObject["items"]!!.jsonArray.map {
            it.jsonObject["id"]!!.jsonPrimitive.content
        }

    private fun call(
        tool: String,
        arguments: JsonObject,
        confirmed: Boolean = false,
        requestId: String = "req_ledger",
    ) = LedgerPlugin.executeAiTool(
        request(tool, arguments, confirmed = confirmed, requestId = requestId),
        storage,
    )

    private fun request(
        tool: String,
        arguments: JsonObject,
        confirmed: Boolean = false,
        requestId: String = "req_ledger",
    ) = PluginAiToolCallRequest(
        pluginId = LedgerPlugin.PLUGIN_ID,
        tool = tool,
        arguments = arguments,
        requestId = requestId,
        confirmed = confirmed,
    )

    private fun insert(entry: LedgerEntry) {
        storage.insert("entries", json.encodeToString(entry), entry.id)
    }

    private fun entry(
        id: String,
        amountMinor: Long,
        direction: String,
        date: String,
        category: String = "早餐",
        note: String = "早餐",
        counterparty: String = "",
        loanKind: String = "",
    ): LedgerEntry = LedgerEntry(
        id = id,
        amountMinor = amountMinor,
        direction = direction,
        category = category,
        occurredOn = date,
        note = note,
        createdAt = 0L,
        updatedAt = 0L,
        loanKind = loanKind,
        counterparty = counterparty,
    )
}
