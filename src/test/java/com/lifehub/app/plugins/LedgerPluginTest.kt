package com.lifehub.app.plugins

import com.lifehub.app.plugin.runtime.dataSourceKey

import com.lifehub.app.plugins.testing.FakePluginStorage
import com.lifehub.pluginapi.PluginAction
import com.lifehub.pluginapi.PluginActionContext
import com.lifehub.pluginapi.PluginActionRequest
import com.lifehub.pluginapi.PluginActionResult
import com.lifehub.pluginapi.PluginDataResult
import com.lifehub.pluginapi.PluginDataTone
import com.lifehub.pluginapi.PluginPageDataContext
import com.lifehub.pluginapi.PluginPageDataRequest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.TimeZone

class LedgerPluginTest {

    private val storage = FakePluginStorage()

    @Test
    fun savesValidExpenseAndListsIt() {
        val result = handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "12.34",
                "direction" to "支出",
                "category" to "餐饮",
                "date" to "2026-11-11",
                "note" to "午餐",
            ),
        )

        assertTrue(result is PluginActionResult.Navigate)
        assertEquals(1, storage.count("entries"))

        val items = loadItems()
        assertEquals(1, items.items.size)
        val item = items.items.single()
        assertEquals("餐饮", item.title)
        assertEquals("-¥12.34", item.trailing)
        assertEquals("-¥12.34", items.metrics.first().value)
        assertEquals("结余", items.metrics.first().label)
        assertEquals(1f, items.metrics.first { it.label == "支出" }.ratio ?: 0f)
        assertEquals(
            PluginDataTone.NEGATIVE,
            items.metrics.first { it.label == "支出" }.tone,
        )
        assertEquals(
            PluginDataTone.POSITIVE,
            items.metrics.first { it.label == "收入" }.tone,
        )
        assertEquals(PluginDataTone.NEGATIVE, item.tone)
        assertTrue(item.leadingText.isNotBlank())
        assertTrue(item.groupTitle.isNotBlank())
        assertEquals(2, item.actions.size)
        assertEquals("复制", item.actions[0].label)
        assertEquals("删除", item.actions[1].label)
        assertTrue(item.actionsInMenu)
        assertEquals(null, item.swipeLeftAction)

        assertEquals("¥12.34", items.chartTotal)
        val segment = items.segments.single()
        assertEquals("餐饮", segment.label)
        assertEquals("¥12.34", segment.value)
        assertEquals(1f, segment.ratio)
    }

    @Test
    fun rejectsAmountWithMoreThanTwoDecimals() {
        val result = handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "1.234",
                "direction" to "支出",
                "category" to "餐饮",
                "date" to "2026-11-11",
            ),
        )

        assertTrue(result is PluginActionResult.Failure)
        assertTrue((result as PluginActionResult.Failure).message.contains("两位小数"))
        assertEquals(0, storage.count("entries"))
    }

    @Test
    fun rejectsMissingCategory() {
        val result = handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "10",
                "direction" to "收入",
                "date" to "2026-11-11",
            ),
        )

        assertTrue(result is PluginActionResult.Failure)
        assertTrue((result as PluginActionResult.Failure).message.contains("分类"))
    }

    @Test
    fun updatesExistingEntry() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "10",
                "direction" to "支出",
                "category" to "交通",
                "date" to "2026-11-10",
            ),
        )
        val entryId = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        ).id

        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "id" to entryId,
                "amount" to "20.50",
                "direction" to "收入",
                "category" to "报销",
                "date" to "2026-11-11",
            ),
        )

        assertEquals(1, storage.count("entries"))
        val updated = Json.decodeFromString<LedgerEntry>(storage.get("entries", entryId)!!.payload)
        assertEquals(2050L, updated.amountMinor)
        assertEquals("income", updated.direction)
    }

    @Test
    fun filtersByDayMonthAndYear() {
        handle(LedgerPlugin.ACTION_SAVE, entryParams("2026-11-10"))
        handle(LedgerPlugin.ACTION_SAVE, entryParams("2026-11-11"))

        val month = loadItems()
        assertEquals(2, month.items.size)
        assertEquals("2026年11月", month.periodLabel)
        assertEquals(30, month.bars.size)
        assertEquals(
            "¥16.00",
            month.metrics.first { it.label == "支出" }.value,
        )

        val day = loadItems(mapOf("period" to "day", "anchor" to "2026-11-11"))
        assertEquals(1, day.items.size)
        assertTrue(day.periodLabel.startsWith("2026年11月11日"))
        assertEquals(1, day.bars.size)
        assertEquals(
            "¥8.00",
            day.metrics.first { it.label == "支出" }.value,
        )
        assertEquals(
            "该日期没有记录",
            loadItems(mapOf("period" to "day", "anchor" to "2026-01-01")).emptyTitle,
        )

        val year = loadItems(mapOf("period" to "year", "anchor" to "2026-11-11"))
        assertEquals("2026年", year.periodLabel)
        assertEquals(12, year.bars.size)
        assertEquals(2, year.items.size)
    }

    @Test
    fun mergesOverflowCategoriesIntoOtherSegment() {
        repeat(9) { index ->
            handle(
                LedgerPlugin.ACTION_SAVE,
                mapOf(
                    "amount" to "1",
                    "direction" to "支出",
                    "category" to "分类$index",
                    "date" to "2026-11-11",
                ),
            )
        }

        val result = loadItems(mapOf("period" to "day", "anchor" to "2026-11-11"))

        assertEquals("¥9.00", result.chartTotal)
        assertEquals(8, result.segments.size)
        assertEquals("其他", result.segments.last().label)
        assertEquals("¥2.00", result.segments.last().value)
        assertEquals(1f, result.segments.sumOf { it.ratio.toDouble() }.toFloat(), 0.001f)
    }

    @Test
    fun periodAndShiftActionsNavigateWithAnchor() {
        val periodResult = handle(
            LedgerPlugin.ACTION_PERIOD,
            mapOf("period" to "day", "anchor" to "2026-11-11"),
        )
        assertTrue(periodResult is PluginActionResult.Navigate)
        assertEquals(
            mapOf("period" to "day", "anchor" to "2026-11-11"),
            (periodResult as PluginActionResult.Navigate).params,
        )

        val shiftResult = handle(
            LedgerPlugin.ACTION_SHIFT,
            mapOf("period" to "month", "anchor" to "2026-11-11", "delta" to "1"),
        )
        assertTrue(shiftResult is PluginActionResult.Navigate)
        assertEquals(
            mapOf("period" to "month", "anchor" to "2026-12-11"),
            (shiftResult as PluginActionResult.Navigate).params,
        )

        val statsPeriod = handle(
            LedgerPlugin.ACTION_PERIOD,
            mapOf("period" to "year"),
            pageId = "stats",
        )
        assertTrue(statsPeriod is PluginActionResult.Navigate)
        assertEquals(
            "stats",
            (statsPeriod as PluginActionResult.Navigate).pageId,
        )
    }

    @Test
    fun saveAndContinueReturnsToEditWithPresetFields() {
        val today = LocalDate.now().toString()

        val result = handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(today) + mapOf("mode" to "continue"),
        )

        assertTrue(result is PluginActionResult.Navigate)
        result as PluginActionResult.Navigate
        assertEquals("edit", result.pageId)
        assertEquals("支出", result.params["direction"])
        assertEquals("早餐", result.params["category"])
        assertEquals(today, result.params["date"])
        assertEquals(1, storage.count("entries"))
    }

    @Test
    fun searchAndDirectionFilterNarrowEntries() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("note" to "咖啡"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf(
                "amount" to "100",
                "direction" to "收入",
                "category" to "工资",
            ),
        )

        val expense = loadItems(mapOf("direction" to "expense"))
        assertEquals(1, expense.items.size)
        assertEquals("早餐", expense.items.single().title)
        assertEquals("¥8.00", expense.metrics.first { it.label == "支出" }.value)
        assertEquals(
            "1 笔 · 支出 ¥8.00",
            expense.metrics.first { it.label == "筛选结果" }.value,
        )
        val edit = expense.items.single().clickAction as PluginAction.Navigate
        assertEquals("month", edit.params["returnPeriod"])
        assertEquals("2026-11-11", edit.params["returnAnchor"])
        assertEquals("expense", edit.params["returnDirection"])

        val income = loadItems(mapOf("direction" to "income"))
        assertEquals("工资", income.items.single().title)
        // 摘要始终反映整个周期，不随方向筛选变化。
        assertEquals("¥8.00", income.metrics.first { it.label == "支出" }.value)
        assertEquals("¥100.00", income.metrics.first { it.label == "收入" }.value)
        assertEquals(
            "1 笔 · 收入 ¥100.00",
            income.metrics.first { it.label == "筛选结果" }.value,
        )

        val search = loadItems(mapOf("query" to "咖啡"))
        assertEquals(1, search.items.size)
        assertEquals("早餐", search.items.single().title)
        assertEquals(
            "1 笔 · 净额 -¥8.00",
            search.metrics.first { it.label == "筛选结果" }.value,
        )

        val none = loadItems(mapOf("query" to "不存在"))
        assertEquals(0, none.items.size)
        assertTrue(none.emptyTitle.contains("没有匹配"))
    }

    @Test
    fun saveReturnsToListWithOriginViewParams() {
        val result = handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf(
                "returnPeriod" to "year",
                "returnAnchor" to "2026-11-11",
                "returnQuery" to "咖啡",
                "returnDirection" to "expense",
            ),
        )

        assertTrue(result is PluginActionResult.Navigate)
        result as PluginActionResult.Navigate
        assertEquals("list", result.pageId)
        assertEquals("year", result.params["period"])
        assertEquals("expense", result.params["direction"])
        assertEquals("咖啡", result.params["query"])
    }

    @Test
    fun periodChangePreservesSearchAndDirection() {
        val result = handle(
            LedgerPlugin.ACTION_PERIOD,
            mapOf(
                "period" to "year",
                "anchor" to "2026-11-11",
                "query" to "咖啡",
                "direction" to "expense",
            ),
        )

        assertTrue(result is PluginActionResult.Navigate)
        result as PluginActionResult.Navigate
        assertEquals("year", result.params["period"])
        assertEquals("expense", result.params["direction"])
        assertEquals("咖啡", result.params["query"])
    }

    @Test
    fun insightsComputeComparisonAverageLargestAndTopCategory() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("amount" to "100", "category" to "餐饮"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-12") + mapOf("amount" to "50", "category" to "交通"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-10-11") + mapOf("amount" to "100", "category" to "餐饮"),
        )

        val insights = loadInsights()

        assertEquals("较上月", insights.metrics[0].label)
        assertEquals("+50.0%", insights.metrics[0].value)
        assertEquals(PluginDataTone.NEGATIVE, insights.metrics[0].tone)
        assertEquals("日均支出", insights.metrics[1].label)
        assertEquals("¥5.00", insights.metrics[1].value)
        assertEquals("最大单笔", insights.metrics[2].label)
        assertEquals("餐饮 ¥100.00", insights.metrics[2].value)
        assertEquals("Top 分类", insights.metrics[3].label)
        assertEquals("餐饮 ¥100.00", insights.metrics[3].value)
    }

    @Test
    fun budgetAppearsOnListAndBudgetSource() {
        val saved = handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "300"),
        )
        assertTrue(saved is PluginActionResult.Refresh)
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(java.time.LocalDate.now().toString()) + mapOf("amount" to "100"),
        )

        val list = loadItems(currentMonthParams())
        val budgetMetric = list.metrics.first { it.label == "预算剩余" }
        assertEquals("+¥200.00", budgetMetric.value)
        assertEquals(0.333f, budgetMetric.ratio ?: 0f, 0.001f)
        assertEquals(null, budgetMetric.consumedRatio)
        assertEquals(PluginDataTone.POSITIVE, budgetMetric.tone)

        val budget = loadBudget(currentMonthParams())
        assertEquals("预算剩余", budget.metrics[0].label)
        assertEquals("+¥200.00", budget.metrics[0].value)
        assertEquals("今日还可花", budget.metrics[1].label)
        assertTrue(budget.metrics[1].value.startsWith("¥"))
        assertEquals("当月已用", budget.metrics[2].label)
        assertEquals("¥100.00", budget.metrics[2].value)
        assertEquals("当月预算", budget.metrics[3].label)
        assertEquals("¥300.00", budget.metrics[3].value)

        assertTrue(
            handle(LedgerPlugin.ACTION_CLEAR_BUDGET, emptyMap()) is
                PluginActionResult.Refresh,
        )
        assertEquals("未设置", loadBudget(currentMonthParams()).metrics[0].value)
    }

    @Test
    fun budgetOverSpendUsesNegativeTone() {
        handle(LedgerPlugin.ACTION_SET_BUDGET, mapOf("amount" to "50"))
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(LocalDate.now().toString()) + mapOf("amount" to "100"),
        )

        val metric = loadBudget(currentMonthParams()).metrics[0]

        assertEquals("-¥50.00", metric.value)
        assertEquals(PluginDataTone.NEGATIVE, metric.tone)
        assertEquals(1f, metric.ratio ?: 0f, 0.001f)
        assertEquals(null, metric.consumedRatio)
    }

    @Test
    fun barDrilldownNavigatesToDayMonthAndCategory() {
        val month = handle(
            LedgerPlugin.ACTION_DRILLDOWN,
            mapOf(
                "period" to "month",
                "anchor" to "2026-11-11",
                "barLabel" to "14",
            ),
            pageId = "stats",
        )
        assertTrue(month is PluginActionResult.Navigate)
        month as PluginActionResult.Navigate
        assertEquals("list", month.pageId)
        assertEquals("day", month.params["period"])
        assertEquals("2026-11-14", month.params["anchor"])

        val year = handle(
            LedgerPlugin.ACTION_DRILLDOWN,
            mapOf(
                "period" to "year",
                "anchor" to "2026-11-11",
                "barLabel" to "3月",
            ),
            pageId = "stats",
        )
        assertTrue(year is PluginActionResult.Navigate)
        year as PluginActionResult.Navigate
        assertEquals("month", year.params["period"])
        assertEquals("2026-03-01", year.params["anchor"])

        val day = handle(
            LedgerPlugin.ACTION_DRILLDOWN,
            mapOf(
                "period" to "day",
                "anchor" to "2026-11-11",
                "barLabel" to "餐饮",
            ),
            pageId = "stats",
        )
        assertTrue(day is PluginActionResult.Navigate)
        day as PluginActionResult.Navigate
        assertEquals("day", day.params["period"])
        assertEquals("2026-11-11", day.params["anchor"])
        assertEquals("餐饮", day.params["query"])

        assertTrue(
            handle(
                LedgerPlugin.ACTION_DRILLDOWN,
                mapOf(
                    "period" to "month",
                    "anchor" to "2026-11-11",
                    "barLabel" to "abc",
                ),
                pageId = "stats",
            ) is PluginActionResult.Success,
        )
    }

    @Test
    fun budgetCarryOverAddsPreviousMonthRemaining() {
        val previous = LocalDate.now().minusMonths(1).withDayOfMonth(10).toString()
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "300", "anchor" to previous),
        )
        handle(LedgerPlugin.ACTION_SET_BUDGET, mapOf("amount" to "300"))
        val toggled = handle(
            LedgerPlugin.ACTION_SET_BUDGET_CARRY,
            mapOf("carry" to "on"),
        )
        assertTrue(toggled is PluginActionResult.Refresh)
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(LocalDate.now().toString()) + mapOf("amount" to "100"),
        )

        val budget = loadBudget(currentMonthParams())
        // 上月预算 300 且无支出，全部结转；本月可用 600，已用 100。
        assertEquals("+¥500.00", budget.metrics[0].value)
        assertEquals("¥300.00", budget.metrics[3].value)
        val carryItem = budget.items.first { it.id == "budget-carry" }
        assertEquals("仅结余", carryItem.trailing)
        assertTrue(carryItem.subtitle.contains("+¥300.00"))
        assertEquals(
            "+¥500.00",
            loadItems(currentMonthParams()).metrics.first { it.label == "预算剩余" }.value,
        )

        handle(LedgerPlugin.ACTION_SET_BUDGET_CARRY, mapOf("carry" to "off"))
        assertEquals("+¥200.00", loadBudget(currentMonthParams()).metrics[0].value)
    }

    @Test
    fun monthlyBudgetsAreIndependentAndClearOnlySelectedMonth() {
        val current = LocalDate.now()
        val previous = current.minusMonths(1)
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "300", "anchor" to previous.toString()),
        )
        handle(LedgerPlugin.ACTION_SET_BUDGET, mapOf("amount" to "500"))

        assertEquals(
            "¥500.00",
            loadBudget(mapOf("anchor" to current.toString()))
                .metrics.first { it.label == "当月预算" }.value,
        )
        assertEquals(
            "¥300.00",
            loadBudget(mapOf("anchor" to previous.toString()))
                .metrics.first { it.label == "当月预算" }.value,
        )

        handle(
            LedgerPlugin.ACTION_CLEAR_BUDGET,
            mapOf("anchor" to current.toString()),
        )
        assertEquals(
            "未设置",
            loadBudget(mapOf("anchor" to current.toString())).metrics[0].value,
        )
        assertEquals(
            "¥300.00",
            loadBudget(mapOf("anchor" to previous.toString()))
                .metrics.first { it.label == "当月预算" }.value,
        )
    }

    @Test
    fun categoryBudgetsShowUsageAndCanBeRemoved() {
        handle(LedgerPlugin.ACTION_SET_BUDGET, mapOf("amount" to "300"))
        handle(
            LedgerPlugin.ACTION_SET_CATEGORY_BUDGET,
            mapOf("category" to "早餐", "amount" to "50"),
        )
        handle(
            LedgerPlugin.ACTION_SET_CATEGORY_BUDGET,
            mapOf("category" to "交通", "amount" to "100"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(LocalDate.now().toString()) + mapOf("amount" to "20"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(LocalDate.now().toString()) + mapOf(
                "amount" to "40",
                "category" to "交通",
            ),
        )

        val budget = loadBudget(currentMonthParams())
        val breakfast = budget.items.first { it.title == "早餐" }
        assertEquals("已用 ¥20.00 · 预算 ¥50.00", breakfast.subtitle)
        assertEquals("剩余 ¥30.00", breakfast.trailing)
        assertEquals(PluginDataTone.POSITIVE, breakfast.tone)
        val action = breakfast.clickAction as PluginAction.Navigate
        assertEquals("budget-category", action.pageId)
        assertEquals("早餐", action.params["category"])
        assertEquals("50.00", action.params["amount"])

        val traffic = budget.items.first { it.title == "交通" }
        assertEquals("已用 ¥40.00 · 预算 ¥100.00", traffic.subtitle)
        assertEquals("剩余 ¥60.00", traffic.trailing)

        val cleared = handle(
            LedgerPlugin.ACTION_CLEAR_CATEGORY_BUDGET,
            mapOf("category" to "早餐"),
        )
        assertTrue(cleared is PluginActionResult.Navigate)
        assertEquals("budget", (cleared as PluginActionResult.Navigate).pageId)
        assertTrue(loadBudget(currentMonthParams()).items.none { it.title == "早餐" })
    }

    @Test
    fun savingMonthlyBudgetKeepsCategoryBudgetsAndCarryFlag() {
        handle(
            LedgerPlugin.ACTION_SET_CATEGORY_BUDGET,
            mapOf("category" to "餐饮", "amount" to "80"),
        )
        handle(LedgerPlugin.ACTION_SET_BUDGET_CARRY, mapOf("carry" to "on"))
        handle(LedgerPlugin.ACTION_SET_BUDGET, mapOf("amount" to "300"))

        val saved = Json.decodeFromString<LedgerBudget>(
            storage.get("budget", "monthly")!!.payload,
        )
        assertEquals(0L, saved.amountMinor)
        assertEquals(
            30_000L,
            saved.monthlyBudgets[YearMonth.from(LocalDate.now()).toString()],
        )
        assertEquals(8_000L, saved.categoryBudgets["餐饮"])
        assertTrue(saved.carryOver)
    }

    @Test
    fun globalSearchFindsEntriesByCategoryOrNote() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("note" to "咖啡"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf(
                "amount" to "100",
                "direction" to "收入",
                "category" to "工资",
            ),
        )

        val result = loadSearch("咖啡")

        assertEquals(1, result.items.size)
        val item = result.items.single()
        assertEquals("早餐", item.title)
        assertEquals("-¥8.00", item.trailing)
        val action = item.clickAction as PluginAction.Navigate
        assertEquals("edit", action.pageId)
    }

    @Test
    fun searchActionOpensSearchPage() {
        val result = handle(
            LedgerPlugin.ACTION_SEARCH,
            mapOf("query" to "  咖啡  ", "period" to "year", "direction" to "expense"),
        )

        assertTrue(result is PluginActionResult.Navigate)
        result as PluginActionResult.Navigate
        assertEquals("search", result.pageId)
        assertEquals(mapOf("query" to "咖啡"), result.params)
    }

    @Test
    fun blankSearchShowsMessage() {
        val result = handle(LedgerPlugin.ACTION_SEARCH, mapOf("query" to " "))

        assertTrue(result is PluginActionResult.ShowMessage)
        assertTrue((result as PluginActionResult.ShowMessage).message.contains("关键词"))
    }

    @Test
    fun customCategoryRemembersEmojiAndAppearsInPicker() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf(
                "category" to "宠物",
                "categoryEmoji" to "🐶",
            ),
        )

        val item = loadItems().items.single()
        assertEquals("宠物", item.title)
        assertEquals("🐶", item.leadingText)

        val categories = loadCategories()
        val pet = categories.items.first { it.title == "宠物" }
        assertTrue(pet.subtitle.startsWith("已记"))
        assertEquals("🐶", pet.leadingText)
        val action = pet.clickAction as PluginAction.Navigate
        assertEquals("edit", action.pageId)
        assertEquals("宠物", action.params["category"])
        assertEquals("🐶", action.params["categoryEmoji"])
        assertEquals("新建类型", categories.items.last().title)
        assertEquals(
            "category-new",
            (categories.items.last().clickAction as PluginAction.Navigate).pageId,
        )

        val edit = loadItems().items.single().clickAction as PluginAction.Navigate
        assertEquals("🐶", edit.params["categoryEmoji"])
    }

    @Test
    fun categoryGridEndsWithCreateEntry() {
        val grid = loadCategoryGrid()

        assertTrue(grid.items.isNotEmpty())
        assertTrue(grid.items.any { it.title == "零食" })
        assertTrue(grid.items.any { it.title == "饮料" })
        // 普通分类只负责选中，不携带导航动作。
        assertTrue(grid.items.dropLast(1).all { it.clickAction == null })
        val create = grid.items.last()
        assertEquals("自定义", create.title)
        assertEquals(
            "category-new",
            (create.clickAction as PluginAction.Navigate).pageId,
        )
    }

    @Test
    fun deletingCategoryHidesItButKeepsEntries() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("category" to "宠物", "categoryEmoji" to "🐶"),
        )
        assertTrue(loadCategories().items.any { it.title == "宠物" })

        val result = handle(LedgerPlugin.ACTION_DELETE_CATEGORY, mapOf("name" to "宠物"))

        assertTrue(result is PluginActionResult.Refresh)
        assertTrue(loadCategories().items.none { it.title == "宠物" })
        assertEquals(1, storage.count("entries"))
        assertEquals("宠物", loadItems().items.single().title)
    }

    @Test
    fun deletedCategoryCanBeRestored() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("category" to "宠物", "categoryEmoji" to "🐶"),
        )
        val deleted = handle(LedgerPlugin.ACTION_DELETE_CATEGORY, mapOf("name" to "宠物"))
        assertTrue(deleted is PluginActionResult.Refresh)
        val undo = (deleted as PluginActionResult.Refresh).undoAction
        assertTrue(undo is PluginAction.Host)

        val restored = handle(
            (undo as PluginAction.Host).actionId,
            undo.params,
        )

        assertTrue(restored is PluginActionResult.Refresh)
        val category = loadCategories().items.first { it.title == "宠物" }
        assertEquals("🐶", category.leadingText)
    }

    @Test
    fun deletingLoanCategoryIsRejected() {
        val result = handle(LedgerPlugin.ACTION_DELETE_CATEGORY, mapOf("name" to "借钱"))

        assertTrue(result is PluginActionResult.Failure)
        assertTrue(loadCategories().items.any { it.title == "借钱" })
    }

    @Test
    fun editingCategoryRenamesEntriesAndBudget() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("category" to "宠物", "categoryEmoji" to "🐶"),
        )
        handle(
            LedgerPlugin.ACTION_SET_CATEGORY_BUDGET,
            mapOf("category" to "宠物", "amount" to "50"),
        )

        val result = handle(
            LedgerPlugin.ACTION_EDIT_CATEGORY,
            mapOf("oldName" to "宠物", "name" to "萌宠", "icon" to "🐱"),
        )

        assertTrue(result is PluginActionResult.Navigate)
        assertEquals(
            "category-manage",
            (result as PluginActionResult.Navigate).pageId,
        )
        val categories = loadCategories()
        assertTrue(categories.items.none { it.title == "宠物" })
        assertEquals("🐱", categories.items.first { it.title == "萌宠" }.leadingText)
        assertEquals("萌宠", loadItems().items.single().title)
        val budget = loadBudget()
        assertTrue(budget.items.any { it.title == "萌宠" })
        assertTrue(budget.items.none { it.title == "宠物" })
    }

    @Test
    fun renamingDefaultCategoryHidesOriginalName() {
        val result = handle(
            LedgerPlugin.ACTION_EDIT_CATEGORY,
            mapOf("oldName" to "餐饮", "name" to "吃饭", "icon" to "🍚"),
        )

        assertTrue(result is PluginActionResult.Navigate)
        val names = loadCategories().items.map { it.title }
        assertTrue(names.contains("吃饭"))
        assertFalse(names.contains("餐饮"))
    }

    @Test
    fun editingLoanCategoryNameIsRejected() {
        val result = handle(
            LedgerPlugin.ACTION_EDIT_CATEGORY,
            mapOf("oldName" to "借钱", "name" to "借款", "icon" to "🤝"),
        )

        assertTrue(result is PluginActionResult.Failure)
        assertTrue(loadCategories().items.any { it.title == "借钱" })
    }

    @Test
    fun creatingCategoryReturnsToEditWithDraft() {
        val result = handle(
            LedgerPlugin.ACTION_CREATE_CATEGORY,
            mapOf(
                "name" to "健身",
                "icon" to "🏃",
                "amount" to "12.5",
                "direction" to "支出",
                "category" to "",
                "date" to "2026-11-22",
            ),
        )

        assertTrue(result is PluginActionResult.Navigate)
        result as PluginActionResult.Navigate
        assertEquals("edit", result.pageId)
        assertEquals("健身", result.params["category"])
        assertEquals("🏃", result.params["categoryEmoji"])
        assertEquals("12.5", result.params["amount"])
        assertEquals("2026-11-22", result.params["date"])
        assertFalse(result.params.containsKey("name"))
        assertFalse(result.params.containsKey("icon"))

        val category = loadCategories().items.first { it.title == "健身" }
        assertEquals("🏃", category.leadingText)
    }

    @Test
    fun creatingExistingCategoryUpdatesIcon() {
        handle(
            LedgerPlugin.ACTION_CREATE_CATEGORY,
            mapOf("name" to "健身", "icon" to "🏃"),
        )
        val updated = handle(
            LedgerPlugin.ACTION_CREATE_CATEGORY,
            mapOf("name" to "健身", "icon" to "⚽"),
        )

        assertTrue(updated is PluginActionResult.Navigate)
        assertEquals(
            "⚽",
            (updated as PluginActionResult.Navigate).params["categoryEmoji"],
        )
        assertEquals(
            "⚽",
            loadCategories().items.first { it.title == "健身" }.leadingText,
        )
    }

    @Test
    fun categoryListSortsByUsage() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-10") + mapOf("category" to "餐饮"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("category" to "餐饮"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-12") + mapOf("category" to "交通"),
        )

        val items = loadCategories().items
        assertEquals("餐饮", items[0].title)
        assertEquals("交通", items[1].title)
        assertEquals("已记 2 笔", items[0].subtitle)
    }

    @Test
    fun lendingOutForcesExpenseAndTracksRemaining() {
        val saved = handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "100",
                "direction" to "收入",
                "category" to "借钱",
                "loanKind" to "lend",
                "counterparty" to "张三",
                "date" to "2026-11-11",
                "returnTo" to "loans",
            ),
        )
        assertTrue(saved is PluginActionResult.Navigate)
        assertEquals("loans", (saved as PluginActionResult.Navigate).pageId)

        val loan = Json.decodeFromString<LedgerEntry>(storage.list("entries").single().payload)
        // 我借出属于支出，即使页面传入收入也会被纠正。
        assertEquals("expense", loan.direction)
        assertEquals("lend", loan.loanKind)
        assertEquals("张三", loan.counterparty)

        val loans = loadLoans()
        val item = loans.items.single()
        assertEquals("借给 张三", item.title)
        assertEquals("待收 ¥100.00", item.trailing)
        assertEquals("待收回", item.groupTitle)
        assertEquals("¥100.00", loans.metrics.first { it.label == "待收回" }.value)

        assertEquals(listOf("一键收款", "记收款"), item.actions.map { it.label })
        val collect = item.actions.first { it.label == "记收款" }
        assertEquals("记收款", collect.label)
        val prefill = (collect.action as PluginAction.Navigate).params
        assertEquals("loans", prefill["returnTo"])
        assertEquals("100.00", prefill["amount"])
        assertEquals("收入", prefill["direction"])
        assertEquals("还钱", prefill["category"])
        assertEquals(loan.id, prefill["linkId"])

        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "40",
                "direction" to "支出",
                "category" to "还钱",
                "date" to "2026-11-20",
                "loanKind" to "lend",
                "counterparty" to "张三",
                "linkId" to loan.id,
                "returnTo" to "loans",
            ),
        )
        val repayment = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").first { it.id != loan.id }.payload,
        )
        // 对方还款属于收入，方向按原借款自动纠正。
        assertEquals("income", repayment.direction)
        assertEquals(loan.id, repayment.linkId)

        val after = loadLoans()
        assertEquals("待收 ¥60.00", after.items.single().trailing)
        assertEquals("¥60.00", after.metrics.first { it.label == "待收回" }.value)
    }

    @Test
    fun borrowingInForcesIncomeAndRepaymentUsesExpense() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "80",
                "direction" to "支出",
                "category" to "借钱",
                "loanKind" to "borrow",
                "counterparty" to "李四",
                "date" to "2026-11-11",
            ),
        )
        val loan = Json.decodeFromString<LedgerEntry>(storage.list("entries").single().payload)
        assertEquals("income", loan.direction)

        val loans = loadLoans()
        val item = loans.items.single()
        assertEquals("向 李四 借", item.title)
        assertEquals("待还 ¥80.00", item.trailing)
        assertEquals("待归还", item.groupTitle)
        assertEquals(listOf("一键还款", "记还款"), item.actions.map { it.label })
        val repay = item.actions.first { it.label == "记还款" }
        assertEquals("记还款", repay.label)
        assertEquals("支出", (repay.action as PluginAction.Navigate).params["direction"])
    }

    @Test
    fun rejectsLoanWithoutDirectionOrCounterparty() {
        val missingKind = handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "10",
                "direction" to "支出",
                "category" to "借钱",
                "counterparty" to "王五",
                "date" to "2026-11-11",
            ),
        )
        assertTrue(missingKind is PluginActionResult.Failure)
        assertTrue((missingKind as PluginActionResult.Failure).message.contains("借贷方向"))

        val missingName = handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "10",
                "direction" to "支出",
                "category" to "借钱",
                "loanKind" to "lend",
                "date" to "2026-11-11",
            ),
        )
        assertTrue(missingName is PluginActionResult.Failure)
        assertTrue((missingName as PluginActionResult.Failure).message.contains("对方"))
        assertEquals(0, storage.count("entries"))
    }

    @Test
    fun unlinkedRepaymentCanBeMatchedToLoan() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "50",
                "direction" to "支出",
                "category" to "借钱",
                "loanKind" to "lend",
                "counterparty" to "赵六",
                "date" to "2026-11-10",
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "20",
                "direction" to "收入",
                "category" to "还钱",
                "date" to "2026-11-12",
            ),
        )
        val loan = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").first { it.payload.contains("\"lend\"") }.payload,
        )
        val repayment = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").first { it.payload.contains("\"还钱\"") }.payload,
        )

        val unlinked = loadLoans().items.first { it.id == repayment.id }
        assertEquals("未关联的还款", unlinked.groupTitle)
        val match = unlinked.actions.first()
        assertEquals("关联账单", match.label)
        assertEquals(
            repayment.id,
            (match.action as PluginAction.Navigate).params["repaymentId"],
        )

        val result = handle(
            LedgerPlugin.ACTION_LINK_REPAYMENT,
            mapOf("repaymentId" to repayment.id, "loanId" to loan.id),
        )
        assertTrue(result is PluginActionResult.Navigate)
        assertEquals("loans", (result as PluginActionResult.Navigate).pageId)

        val linked = Json.decodeFromString<LedgerEntry>(
            storage.get("entries", repayment.id)!!.payload,
        )
        assertEquals(loan.id, linked.linkId)
        assertEquals("lend", linked.loanKind)
        assertEquals("income", linked.direction)
        assertEquals("待收 ¥30.00", loadLoans().items.single().trailing)

        // 关联页只列出还有余额的借款。
        val options = loadLoanOptions(repayment.id)
        assertEquals(1, options.items.size)
        assertEquals("剩余 ¥30.00", options.items.single().trailing)
        assertEquals(
            loan.id,
            (options.items.single().clickAction as PluginAction.Host).params["loanId"],
        )
    }

    @Test
    fun deletesEntryAndReturnsRefresh() {
        handle(LedgerPlugin.ACTION_SAVE, entryParams("2026-11-11"))
        val id = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        ).id

        val result = handle(LedgerPlugin.ACTION_DELETE, mapOf("id" to id))

        assertTrue(result is PluginActionResult.Refresh)
        result as PluginActionResult.Refresh
        assertEquals("撤销", result.undoLabel)
        assertEquals(
            PluginAction.Host(
                LedgerPlugin.ACTION_RESTORE,
                mapOf("id" to id),
            ),
            result.undoAction,
        )
        assertEquals(0, storage.count("entries"))
        assertEquals(1, storage.count("entries_trash"))
    }

    @Test
    fun copiesEntryWithTodayDate() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams("2026-11-11") + mapOf("note" to "午餐"),
        )
        val source = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        )

        val result = handle(LedgerPlugin.ACTION_COPY, mapOf("id" to source.id))

        assertTrue(result is PluginActionResult.Refresh)
        assertEquals("已复制到今天", (result as PluginActionResult.Refresh).message)
        val entries = storage.list("entries")
            .map { Json.decodeFromString<LedgerEntry>(it.payload) }
        assertEquals(2, entries.size)
        val duplicate = entries.single { it.id != source.id }
        assertNotEquals(source.id, duplicate.id)
        assertEquals(LocalDate.now().toString(), duplicate.occurredOn)
        assertEquals(source.amountMinor, duplicate.amountMinor)
        assertEquals(source.direction, duplicate.direction)
        assertEquals(source.category, duplicate.category)
        assertEquals(source.note, duplicate.note)
    }

    @Test
    fun restoresDeletedEntryFromTrash() {
        handle(LedgerPlugin.ACTION_SAVE, entryParams("2026-11-11"))
        val id = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        ).id
        handle(LedgerPlugin.ACTION_DELETE, mapOf("id" to id))

        val restored = handle(LedgerPlugin.ACTION_RESTORE, mapOf("id" to id))

        assertTrue(restored is PluginActionResult.Refresh)
        assertEquals(1, storage.count("entries"))
        assertEquals(0, storage.count("entries_trash"))
        assertEquals(1, loadItems().items.size)
    }

    @Test
    fun summaryAggregatesCurrentMonth() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(LocalDate.now().toString()) + mapOf("amount" to "12.34"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(LocalDate.now().toString()) + mapOf(
                "amount" to "100",
                "direction" to "收入",
                "category" to "工资",
            ),
        )

        val summary = loadSummary()

        assertEquals("本月支出", summary.metrics[0].label)
        assertEquals("¥12.34", summary.metrics[0].value)
        assertEquals("本月收入", summary.metrics[1].label)
        assertEquals("¥100.00", summary.metrics[1].value)
        assertEquals("+¥87.66", summary.metrics[2].value)
    }

    @Test
    fun bothCarryModeOffsetsPreviousOverspend() {
        val previous = LocalDate.now().minusMonths(1).withDayOfMonth(10).toString()
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "300", "anchor" to previous),
        )
        handle(LedgerPlugin.ACTION_SET_BUDGET, mapOf("amount" to "300"))
        handle(
            LedgerPlugin.ACTION_SET_BUDGET_CARRY,
            mapOf("mode" to "both"),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(previous) + mapOf("amount" to "400"),
        )

        val budget = loadBudget(currentMonthParams())
        // 上月预算 300、支出 400，双向结转 -100；本月可用 200。
        assertEquals("+¥200.00", budget.metrics[0].value)
        val carry = budget.items.first { it.id == "budget-carry" }
        assertEquals("双向", carry.trailing)
        assertTrue(carry.subtitle.contains("-¥100.00"))
        assertEquals(PluginDataTone.NEGATIVE, carry.tone)

        handle(
            LedgerPlugin.ACTION_SET_BUDGET_CARRY,
            mapOf("mode" to "positive"),
        )
        assertEquals("+¥300.00", loadBudget(currentMonthParams()).metrics[0].value)
    }

    @Test
    fun bothCarryModeChainsAcrossMultipleMonthsAndUpdatesAfterClosedMonthEdits() {
        val original = LedgerPlugin.todayProvider
        LedgerPlugin.todayProvider = { LocalDate.of(2027, 1, 1) }
        try {
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "1", "anchor" to "2026-11-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "1500", "anchor" to "2026-12-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "1500", "anchor" to "2027-01-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "1500", "anchor" to "2027-02-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET_CARRY,
                mapOf("mode" to "both"),
            )
            // 11 月支出 312.67，结余 -311.67
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams("2026-11-30") + mapOf("amount" to "312.67"),
            )
            // 12 月先记一笔 1376.73，含 11 月结转 -311.67 后结余为 1500 - 311.67 - 1376.73 = -188.40
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams("2026-12-20") + mapOf("amount" to "1376.73"),
            )

            // 历史月份（12 月）也要体现 11 月结转后的剩余预算，而不是归零。
            assertEquals(
                "-¥311.67",
                loadItems(mapOf("anchor" to "2026-11-15")).metrics.first { it.label == "预算剩余" }.value,
            )
            assertEquals(
                "-¥188.40",
                loadItems(mapOf("anchor" to "2026-12-15")).metrics.first { it.label == "预算剩余" }.value,
            )
            val decBudgetBefore = loadBudget(mapOf("anchor" to "2026-12-15"))
            assertEquals("-¥188.40", decBudgetBefore.metrics[0].value)
            assertTrue(
                decBudgetBefore.items.first { it.id == "budget-carry" }.subtitle.contains("-¥311.67"),
            )

            // 未手动月结时，1 月也要连续承接 11 -> 12 的累计差额：1500 - 188.40 = 1311.60
            assertEquals(
                "+¥1311.60",
                loadItems(mapOf("anchor" to "2027-01-01")).metrics.first { it.label == "预算剩余" }.value,
            )
            val janBeforeClose = loadBudget(mapOf("anchor" to "2027-01-01"))
            assertEquals("+¥1311.60", janBeforeClose.metrics[0].value)
            assertTrue(
                janBeforeClose.items.first { it.id == "budget-close" }.subtitle.contains("含结转 -¥311.67"),
            )
            // 未来月份（2 月）不提前结转尚未结束的 1 月预算。
            assertEquals(
                "+¥1500.00",
                loadItems(mapOf("anchor" to "2027-02-01")).metrics.first { it.label == "预算剩余" }.value,
            )

            // 对 12 月点击“完成结算”（写入 savings_months: carry_next）。
            val closed = handle(
                LedgerPlugin.ACTION_CLOSE_MONTH,
                mapOf("month" to "2026-12", "mode" to "auto"),
            )
            assertTrue(closed is PluginActionResult.Refresh)
            assertEquals(
                "+¥1311.60",
                loadItems(mapOf("anchor" to "2027-01-01")).metrics.first { it.label == "预算剩余" }.value,
            )

            // 结算后继续往 12 月补记 152.17（12 月总支出变为 1528.90）：
            // 12 月剩余变为 1500 - 311.67 - 1528.90 = -340.57，1 月剩余同步变为 1500 - 340.57 = +1159.43。
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams("2026-12-31") + mapOf("amount" to "152.17"),
            )
            assertEquals(
                "-¥340.57",
                loadItems(mapOf("anchor" to "2026-12-15")).metrics.first { it.label == "预算剩余" }.value,
            )
            assertEquals(
                "+¥1159.43",
                loadItems(mapOf("anchor" to "2027-01-01")).metrics.first { it.label == "预算剩余" }.value,
            )
            assertEquals(
                "+¥1159.43",
                loadBudget(mapOf("anchor" to "2027-01-01")).metrics[0].value,
            )

            // 再往 11 月补记 10.00，12 月与 1 月都会同步向下联动 10.00。
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams("2026-11-29") + mapOf("amount" to "10"),
            )
            assertEquals(
                "-¥350.57",
                loadItems(mapOf("anchor" to "2026-12-15")).metrics.first { it.label == "预算剩余" }.value,
            )
            assertEquals(
                "+¥1149.43",
                loadItems(mapOf("anchor" to "2027-01-01")).metrics.first { it.label == "预算剩余" }.value,
            )
        } finally {
            LedgerPlugin.todayProvider = original
        }
    }

    @Test
    fun carryNextRecalculatesLiveWithoutNegativeOverflowWhenCarryModeOff() {
        val previous = YearMonth.now().minusMonths(1)
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "500", "anchor" to previous.atDay(1).toString()),
        )
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "400", "anchor" to LocalDate.now().toString()),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(previous.atDay(5).toString()) + mapOf("amount" to "200"),
        )
        handle(
            LedgerPlugin.ACTION_CLOSE_MONTH,
            mapOf("month" to previous.toString(), "mode" to "carry_next"),
        )
        assertEquals("+¥700.00", loadBudget(currentMonthParams()).metrics[0].value)

        // 结转后给上月补记 100，本月剩余实时减少 100。
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(previous.atDay(10).toString()) + mapOf("amount" to "100"),
        )
        assertEquals("+¥600.00", loadBudget(currentMonthParams()).metrics[0].value)

        // 再补记 300 导致上月超支，但未开启双向结转，不会倒扣本月基础预算。
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(previous.atDay(15).toString()) + mapOf("amount" to "300"),
        )
        assertEquals("+¥400.00", loadBudget(currentMonthParams()).metrics[0].value)
    }

    @Test
    fun resetSettlementBreaksMultiMonthCarryChain() {
        val original = LedgerPlugin.todayProvider
        LedgerPlugin.todayProvider = { LocalDate.of(2027, 1, 1) }
        try {
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "100", "anchor" to "2026-11-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "1000", "anchor" to "2026-12-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "1000", "anchor" to "2027-01-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET_CARRY,
                mapOf("mode" to "both"),
            )
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams("2026-11-10") + mapOf("amount" to "400"),
            )
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams("2026-12-10") + mapOf("amount" to "900"),
            )
            // 清零 11 月后，11 月超支不再传给 12 月与 1 月。
            assertTrue(
                handle(
                    LedgerPlugin.ACTION_CLOSE_MONTH,
                    mapOf("month" to "2026-11", "mode" to "reset"),
                ) is PluginActionResult.Refresh,
            )
            assertEquals(
                "+¥100.00",
                loadItems(mapOf("anchor" to "2026-12-10")).metrics.first { it.label == "预算剩余" }.value,
            )
            assertEquals(
                "+¥1100.00",
                loadItems(mapOf("anchor" to "2027-01-01")).metrics.first { it.label == "预算剩余" }.value,
            )
        } finally {
            LedgerPlugin.todayProvider = original
        }
    }

    @Test
    fun saveBudgetWithoutMonthsAppliesOnlyToCurrentMonth() {
        val start = LocalDate.now().withDayOfMonth(1)
        val result = handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "500", "anchor" to start.toString()),
        )

        assertTrue(result is PluginActionResult.Refresh)
        result as PluginActionResult.Refresh
        assertEquals("预算已保存", result.message)
        assertEquals(listOf("amount", "months"), result.clearInputIds)

        val saved = Json.decodeFromString<LedgerBudget>(
            storage.get("budget", "monthly")!!.payload,
        )
        val month = YearMonth.from(start)
        assertEquals(50_000L, saved.monthlyBudgets[month.toString()])
        assertTrue(saved.monthlyBudgets[month.plusMonths(1).toString()] == null)
    }

    @Test
    fun saveBudgetWithMonthsAppliesConsecutiveMonths() {
        val start = LocalDate.now()
        val result = handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf(
                "amount" to "500",
                "months" to "3",
                "anchor" to start.toString(),
            ),
        )

        assertTrue(result is PluginActionResult.Refresh)
        result as PluginActionResult.Refresh
        assertEquals("预算已保存，并应用到 3 个月", result.message)
        assertEquals(listOf("amount", "months"), result.clearInputIds)

        val saved = Json.decodeFromString<LedgerBudget>(
            storage.get("budget", "monthly")!!.payload,
        )
        val month = YearMonth.from(start)
        repeat(3) { offset ->
            assertEquals(
                50_000L,
                saved.monthlyBudgets[month.plusMonths(offset.toLong()).toString()],
            )
        }
        assertTrue(saved.monthlyBudgets[month.plusMonths(3).toString()] == null)

        // 填写 1 与留空等价：只应用到当月。
        val singleMonth = YearMonth.from(start).plusMonths(6)
        val single = handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf(
                "amount" to "600",
                "months" to "1",
                "anchor" to singleMonth.atDay(1).toString(),
            ),
        )
        assertTrue(single is PluginActionResult.Refresh)
        assertEquals("预算已保存", (single as PluginActionResult.Refresh).message)
        val updated = Json.decodeFromString<LedgerBudget>(
            storage.get("budget", "monthly")!!.payload,
        )
        assertEquals(60_000L, updated.monthlyBudgets[singleMonth.toString()])
        assertTrue(updated.monthlyBudgets[singleMonth.plusMonths(1).toString()] == null)
    }

    @Test
    fun saveBudgetRejectsNonPositiveAmountAndInvalidMonths() {
        val anchor = YearMonth.now().atDay(1).toString()
        fun assertFailure(params: Map<String, String>, expected: String) {
            val result = handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                params + ("anchor" to anchor),
            )
            assertTrue(result is PluginActionResult.Failure)
            assertEquals(expected, (result as PluginActionResult.Failure).message)
        }

        assertFailure(mapOf("amount" to ""), "请输入每月预算")
        assertFailure(mapOf("amount" to "0"), "预算金额必须大于 0")
        assertFailure(mapOf("amount" to "0.00"), "预算金额必须大于 0")
        assertFailure(mapOf("amount" to "-100"), "预算金额必须大于 0")
        assertFailure(mapOf("amount" to "abc"), "预算金额格式不正确")
        assertFailure(
            mapOf("amount" to "500", "months" to "0"),
            "连续月数需为 1 到 36 的整数",
        )
        assertFailure(
            mapOf("amount" to "500", "months" to "-1"),
            "连续月数需为 1 到 36 的整数",
        )
        assertFailure(
            mapOf("amount" to "500", "months" to "37"),
            "连续月数需为 1 到 36 的整数",
        )
        assertFailure(
            mapOf("amount" to "500", "months" to "2.5"),
            "连续月数需为 1 到 36 的整数",
        )
        assertFailure(
            mapOf("amount" to "500", "months" to "abc"),
            "连续月数需为 1 到 36 的整数",
        )
        assertEquals(0, storage.count("budget"))
    }

    @Test
    fun savingsTransfersAreInternalAndDoNotAffectStats() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "1000",
                "direction" to "收入",
                "category" to "工资",
                "date" to LocalDate.now().toString(),
            ),
        )
        val saved = handle(
            LedgerPlugin.ACTION_SAVE_POT,
            mapOf(
                "name" to "换电脑",
                "emoji" to "💻",
                "target" to "1200",
                "deadline" to LocalDate.now().plusMonths(6).toString(),
                "monthlyPlan" to "100",
            ),
        )
        assertTrue(saved is PluginActionResult.Navigate)
        val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")

        val transfer = handle(
            LedgerPlugin.ACTION_TRANSFER_SAVINGS,
            mapOf("potId" to potId, "direction" to "in", "amount" to "200"),
            pageId = "savings-detail",
        )
        assertTrue(transfer is PluginActionResult.Refresh)
        assertEquals(1, storage.count("savings_transfers"))

        val savings = loadSavings()
        assertEquals("¥200.00", savings.metrics.first { it.label == "已存总额" }.value)
        assertEquals("1 个", savings.metrics.first { it.label == "进行中" }.value)
        val item = savings.items.first()
        assertEquals("换电脑", item.title)
        assertEquals("💻", item.leadingText)
        assertEquals("+¥200.00", item.trailing)
        assertEquals(0.1667f, item.progress ?: 0f, 0.001f)

        // 存取是内部划转，不改变收支统计。
        val summary = loadSummary()
        assertEquals("+¥1000.00", summary.metrics.first { it.label == "结余" }.value)

        val detail = loadSavingsDetail(potId)
        assertEquals("+¥200.00", detail.metrics.first { it.label == "当前余额" }.value)
        assertEquals(1, detail.items.size)

        handle(
            LedgerPlugin.ACTION_TRANSFER_SAVINGS,
            mapOf("potId" to potId, "direction" to "out", "amount" to "50"),
            pageId = "savings-detail",
        )
        assertEquals("¥150.00", loadSavings().metrics.first { it.label == "已存总额" }.value)
        assertTrue(
            handle(
                LedgerPlugin.ACTION_TRANSFER_SAVINGS,
                mapOf("potId" to potId, "direction" to "out", "amount" to "1000"),
                pageId = "savings-detail",
            ) is PluginActionResult.Failure,
        )
    }

    @Test
    fun archivesSavingsPotAndKeepsBalance() {
        handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "旅行"))
        val pot = Json.decodeFromString<SavingsPot>(
            storage.list("savings_pots").single().payload,
        )
        handle(
            LedgerPlugin.ACTION_TRANSFER_SAVINGS,
            mapOf("potId" to pot.id, "direction" to "in", "amount" to "100"),
            pageId = "savings-detail",
        )

        handle(
            LedgerPlugin.ACTION_ARCHIVE_POT,
            mapOf("id" to pot.id, "archived" to "true"),
        )
        val archived = loadSavings().items.first()
        assertEquals("已归档", archived.badge)
        assertEquals("+¥100.00", archived.trailing)
        assertTrue(
            handle(
                LedgerPlugin.ACTION_TRANSFER_SAVINGS,
                mapOf("potId" to pot.id, "direction" to "in", "amount" to "10"),
                pageId = "savings-detail",
            ) is PluginActionResult.Failure,
        )

        handle(
            LedgerPlugin.ACTION_ARCHIVE_POT,
            mapOf("id" to pot.id, "archived" to "false"),
        )
        assertNotEquals("已归档", loadSavings().items.first().badge)
    }

    @Test
    fun rejectsInvalidSavingsPot() {
        assertTrue(
            handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "")) is PluginActionResult.Failure,
        )
        assertTrue(
            handle(
                LedgerPlugin.ACTION_SAVE_POT,
                mapOf("name" to "测试", "target" to "-1"),
            ) is PluginActionResult.Failure,
        )
        assertTrue(
            handle(
                LedgerPlugin.ACTION_SAVE_POT,
                mapOf("name" to "测试", "autoSaveDay" to "31"),
            ) is PluginActionResult.Failure,
        )
    }

    @Test
    fun closesPreviousMonthToPotAndDoesNotCarryAgain() {
        val previous = YearMonth.now().minusMonths(1)
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "500", "anchor" to previous.atDay(1).toString()),
        )
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "400", "anchor" to LocalDate.now().toString()),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "200",
                "direction" to "支出",
                "category" to "餐饮",
                "date" to previous.atDay(10).toString(),
            ),
        )
        val saved = handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "备用金"))
        val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")

        val before = loadBudget(currentMonthParams())
        val closeItem = before.items.firstOrNull { it.id == "budget-close" }
        assertNotNull(closeItem)
        assertTrue(closeItem!!.subtitle.contains("结余 +¥300.00"))

        val closed = handle(
            LedgerPlugin.ACTION_CLOSE_MONTH,
            mapOf(
                "month" to previous.toString(),
                "mode" to "to_pot",
                "potId" to potId,
            ),
        )
        assertTrue(closed is PluginActionResult.Refresh)
        assertEquals(1, storage.count("savings_months"))
        assertEquals(1, storage.count("savings_transfers"))
        assertEquals("+¥300.00", loadSavings().items.first().trailing)

        // to_pot 后不再结转到本月预算。
        val after = loadBudget(currentMonthParams())
        assertEquals("+¥400.00", after.metrics.first().value)
        assertTrue(after.items.none { it.id == "budget-close" })

        // 同一月份不能重复结算。
        assertTrue(
            handle(
                LedgerPlugin.ACTION_CLOSE_MONTH,
                mapOf("month" to previous.toString(), "mode" to "to_pot", "potId" to potId),
            ) is PluginActionResult.Failure,
        )
    }

    @Test
    fun carryNextWritesSavingsMonthAndAddsToCurrentBudget() {
        val previous = YearMonth.now().minusMonths(1)
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "500", "anchor" to previous.atDay(1).toString()),
        )
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "400", "anchor" to LocalDate.now().toString()),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "200",
                "direction" to "支出",
                "category" to "交通",
                "date" to previous.atDay(5).toString(),
            ),
        )

        val closed = handle(
            LedgerPlugin.ACTION_CLOSE_MONTH,
            mapOf("month" to previous.toString(), "mode" to "carry_next"),
        )
        assertTrue(closed is PluginActionResult.Refresh)

        val row = Json.decodeFromString<SavingsMonth>(
            storage.get("savings_months", previous.toString())!!.payload,
        )
        assertEquals("carry_next", row.mode)
        assertEquals(30_000L, row.amountMinor)
        assertEquals(50_000L, row.snapshotBudgetMinor)
        assertEquals(20_000L, row.snapshotExpenseMinor)

        val budget = loadBudget(currentMonthParams())
        assertEquals("+¥700.00", budget.metrics.first().value)
    }

    @Test
    fun setsDefaultCarryPot() {
        val saved = handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "默认罐"))
        val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")

        val result = handle(
            LedgerPlugin.ACTION_SET_CARRY_DESTINATION,
            mapOf("destination" to "pot", "potId" to potId),
        )
        assertTrue(result is PluginActionResult.Refresh)

        val budget = Json.decodeFromString<LedgerBudget>(
            storage.get("budget", "monthly")!!.payload,
        )
        assertEquals("pot", budget.carryDestination)
        assertEquals(potId, budget.carryPotId)
        assertEquals("默认", loadSavings().items.first().badge)
    }

    @Test
    fun closedMonthShowsAdjustmentAfterExpenseDeleted() {
        val previous = YearMonth.now().minusMonths(1)
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "500", "anchor" to previous.atDay(1).toString()),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "200",
                "direction" to "支出",
                "category" to "购物",
                "date" to previous.atDay(12).toString(),
            ),
        )
        val saved = handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "调整罐"))
        val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")
        handle(
            LedgerPlugin.ACTION_CLOSE_MONTH,
            mapOf("month" to previous.toString(), "mode" to "to_pot", "potId" to potId),
        )

        val expenseId = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        ).id
        handle(LedgerPlugin.ACTION_DELETE, mapOf("id" to expenseId))

        val budget = loadBudget(currentMonthParams())
        val adjust = budget.items.firstOrNull { it.id == "budget-close-adjust" }
        assertNotNull(adjust)
        assertTrue(adjust!!.subtitle.contains("¥200.00"))

        val result = handle(
            LedgerPlugin.ACTION_CLOSE_MONTH,
            mapOf("month" to previous.toString(), "mode" to "adjust"),
        )
        assertTrue(result is PluginActionResult.Refresh)
        assertEquals(2, storage.count("savings_transfers"))
        assertEquals("+¥500.00", loadSavings().items.first().trailing)

        // 差额只能补存一次。
        assertTrue(
            handle(
                LedgerPlugin.ACTION_CLOSE_MONTH,
                mapOf("month" to previous.toString(), "mode" to "adjust"),
            ) is PluginActionResult.Failure,
        )
    }

    @Test
    fun spendRedeemCreatesExpenseAndAdjustsSavings() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "1000",
                "direction" to "收入",
                "category" to "工资",
                "date" to LocalDate.now().toString(),
            ),
        )
        val saved = handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "消费罐"))
        val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")
        handle(
            LedgerPlugin.ACTION_TRANSFER_SAVINGS,
            mapOf("potId" to potId, "direction" to "in", "amount" to "300"),
            pageId = "savings-detail",
        )

        val redeem = handle(
            LedgerPlugin.ACTION_SPEND_REDEEM,
            mapOf(
                "potId" to potId,
                "amount" to "120",
                "category" to "餐饮",
                "date" to LocalDate.now().toString(),
                "requestId" to "req-1",
            ),
            pageId = "savings-detail",
        )
        assertTrue(redeem is PluginActionResult.Refresh)
        assertEquals(2, storage.count("entries"))
        assertEquals(2, storage.count("savings_transfers"))
        assertEquals(1, storage.count("savings_pots"))
        val savings = loadSavings()
        assertEquals(1, savings.items.size)
        assertEquals("+¥180.00", savings.items.first().trailing)
        assertEquals("¥120.00", loadSummary().metrics.first { it.label == "本月支出" }.value)

        // 同一个 requestId 不重复记账。
        handle(
            LedgerPlugin.ACTION_SPEND_REDEEM,
            mapOf(
                "potId" to potId,
                "amount" to "120",
                "category" to "餐饮",
                "requestId" to "req-1",
            ),
            pageId = "savings-detail",
        )
        assertEquals(2, storage.count("entries"))
        assertEquals(2, storage.count("savings_transfers"))

        // 关联支出不允许直接删除。
        val entries = storage.list("entries")
            .map { Json.decodeFromString<LedgerEntry>(it.payload) }
        assertEquals(setOf("expense", "income"), entries.map { it.direction }.toSet())
        val expense = entries.first { it.direction == "expense" }
        assertEquals("餐饮", expense.category)
        assertTrue(
            handle(LedgerPlugin.ACTION_DELETE, mapOf("id" to expense.id)) is
                PluginActionResult.Failure,
        )
    }

    @Test
    fun autoSaveRunsOncePerMonth() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "1000",
                "direction" to "收入",
                "category" to "工资",
                "date" to LocalDate.now().toString(),
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE_POT,
            mapOf(
                "name" to "自动罐",
                "monthlyPlan" to "100",
                "autoSaveDay" to "1",
            ),
        )

        loadSavings()
        loadSavings()
        assertEquals(1, storage.count("savings_transfers"))
        val transfer = Json.decodeFromString<SavingsTransfer>(
            storage.list("savings_transfers").single().payload,
        )
        assertEquals("auto", transfer.source)
        assertEquals(10_000L, transfer.amountMinor)
        assertEquals("+¥100.00", loadSavings().items.first().trailing)
    }

    @Test
    fun roundUpGeneratesMonthlyTransferOnce() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "1000",
                "direction" to "收入",
                "category" to "工资",
                "date" to LocalDate.now().toString(),
            ),
        )
        val saved = handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "零钱罐"))
        val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")
        handle(
            LedgerPlugin.ACTION_SET_CARRY_DESTINATION,
            mapOf("destination" to "pot", "potId" to potId),
        )
        handle(
            LedgerPlugin.ACTION_SET_ROUND_UP,
            mapOf("enabled" to "true", "potId" to potId),
        )
        val previous = YearMonth.now().minusMonths(1)
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "12.34",
                "direction" to "支出",
                "category" to "餐饮",
                "date" to previous.atDay(10).toString(),
            ),
        )

        loadSavings()
        loadSavings()
        val roundUp = storage.list("savings_transfers")
            .map { Json.decodeFromString<SavingsTransfer>(it.payload) }
            .single { it.source == "round_up" }
        assertEquals(66L, roundUp.amountMinor)
        assertEquals("零钱攒入 $previous", roundUp.note)
        assertEquals("¥0.66", loadSavings().metrics.first().value)
    }

    @Test
    fun salaryIncomeAutoTransfersToPot() {
        val saved = handle(
            LedgerPlugin.ACTION_SAVE_POT,
            mapOf("name" to "工资罐", "monthlyPlan" to "100"),
        )
        val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")
        handle(
            LedgerPlugin.ACTION_SET_SALARY_AUTO,
            mapOf("enabled" to "true", "potId" to potId),
        )

        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "1000",
                "direction" to "收入",
                "category" to "工资",
                "date" to LocalDate.now().toString(),
            ),
        )

        assertEquals(1, storage.count("savings_transfers"))
        assertEquals("+¥100.00", loadSavings().items.first().trailing)
    }

    @Test
    fun closesDecemberAcrossYearBoundary() {
        val original = LedgerPlugin.todayProvider
        LedgerPlugin.todayProvider = { LocalDate.of(2027, 1, 5) }
        try {
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "500", "anchor" to "2026-12-01"),
            )
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "400", "anchor" to "2027-01-01"),
            )
            handle(
                LedgerPlugin.ACTION_SAVE,
                mapOf(
                    "amount" to "200",
                    "direction" to "支出",
                    "category" to "餐饮",
                    "date" to "2026-12-10",
                ),
            )
            val saved = handle(LedgerPlugin.ACTION_SAVE_POT, mapOf("name" to "跨年罐"))
            val potId = (saved as PluginActionResult.Navigate).params.getValue("potId")

            val before = loadBudget(mapOf("anchor" to "2027-01-05"))
            assertNotNull(before.items.firstOrNull { it.id == "budget-close" })

            val closed = handle(
                LedgerPlugin.ACTION_CLOSE_MONTH,
                mapOf("month" to "2026-12", "mode" to "to_pot", "potId" to potId),
            )
            assertTrue(closed is PluginActionResult.Refresh)
            assertEquals(
                "+¥400.00",
                loadBudget(mapOf("anchor" to "2027-01-05")).metrics.first().value,
            )
            assertNotNull(storage.get("savings_months", "2026-12"))
        } finally {
            LedgerPlugin.todayProvider = original
        }
    }

    @Test
    fun autoSaveUsesInjectedDateAtNewYearUnderShiftedTimeZone() {
        val originalProvider = LedgerPlugin.todayProvider
        val originalZone = TimeZone.getDefault()
        try {
            // UTC+14 最早跨年，验证自动存入日期跟随可注入时钟而不是时区偏移。
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            LedgerPlugin.todayProvider = { LocalDate.of(2027, 1, 1) }
            handle(
                LedgerPlugin.ACTION_SAVE,
                mapOf(
                    "amount" to "1000",
                    "direction" to "收入",
                    "category" to "工资",
                    "date" to "2026-12-31",
                ),
            )
            handle(
                LedgerPlugin.ACTION_SAVE_POT,
                mapOf(
                    "name" to "跨年自动罐",
                    "monthlyPlan" to "100",
                    "autoSaveDay" to "1",
                ),
            )

            loadSavings()

            val transfer = Json.decodeFromString<SavingsTransfer>(
                storage.list("savings_transfers").single().payload,
            )
            assertEquals("auto", transfer.source)
            assertEquals("2027-01-01", transfer.occurredOn)
            assertEquals("自动存入 2027-01", transfer.note)
            loadSavings()
            assertEquals(1, storage.count("savings_transfers"))
        } finally {
            LedgerPlugin.todayProvider = originalProvider
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun advanceBillSupportsReimbursementAndLinksToAdvance() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "300",
                "direction" to "支出",
                "category" to "垫付",
                "counterparty" to "公司",
                "date" to "2026-11-10",
                "returnTo" to "loans",
            ),
        )
        val advance = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        )
        assertEquals("advance", advance.loanKind)
        assertEquals("expense", advance.direction)
        assertEquals("公司", advance.counterparty)

        val before = loadLoans()
        val item = before.items.single()
        assertEquals("为 公司 垫付", item.title)
        assertEquals("待报销 ¥300.00", item.trailing)
        assertEquals("待报销", item.groupTitle)
        assertEquals("¥300.00", before.metrics.first { it.label == "待报销" }.value)
        assertEquals(listOf("一键报销", "记报销"), item.actions.map { it.label })
        val collect = item.actions.first { it.label == "记报销" }
        assertEquals("记报销", collect.label)
        val prefill = (collect.action as PluginAction.Navigate).params
        assertEquals("报销", prefill["category"])
        assertEquals("收入", prefill["direction"])
        assertEquals(advance.id, prefill["linkId"])

        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "120",
                "direction" to "支出",
                "category" to "报销",
                "date" to "2026-11-12",
                "linkId" to advance.id,
                "returnTo" to "loans",
            ),
        )
        val reimbursement = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").first { it.id != advance.id }.payload,
        )
        assertEquals("income", reimbursement.direction)
        assertEquals("报销", reimbursement.category)
        assertEquals("advance", reimbursement.loanKind)
        assertEquals("公司", reimbursement.counterparty)
        assertEquals(advance.id, reimbursement.linkId)

        val after = loadLoans()
        assertEquals("待报销 ¥180.00", after.items.single().trailing)
        assertEquals("¥180.00", after.metrics.first { it.label == "待报销" }.value)
    }

    @Test
    fun unlinkedReimbursementCanBeMatchedToAdvance() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "90",
                "direction" to "支出",
                "category" to "垫付",
                "counterparty" to "项目组",
                "date" to "2026-11-08",
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "40",
                "direction" to "收入",
                "category" to "报销",
                "date" to "2026-11-09",
            ),
        )
        val advance = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").first { it.payload.contains("\"advance\"") }.payload,
        )
        val reimbursement = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").first { it.payload.contains("\"报销\"") }.payload,
        )

        val unlinked = loadLoans().items.first { it.id == reimbursement.id }
        assertEquals("未关联的报销", unlinked.groupTitle)
        assertEquals("关联账单", unlinked.actions.first().label)

        val options = loadLoanOptions(reimbursement.id)
        assertEquals("为 项目组 垫付", options.items.single().title)

        val result = handle(
            LedgerPlugin.ACTION_LINK_REPAYMENT,
            mapOf("repaymentId" to reimbursement.id, "loanId" to advance.id),
        )
        assertTrue(result is PluginActionResult.Navigate)
        val linked = Json.decodeFromString<LedgerEntry>(
            storage.get("entries", reimbursement.id)!!.payload,
        )
        assertEquals(advance.id, linked.linkId)
        assertEquals("报销", linked.category)
        assertEquals("income", linked.direction)
        assertEquals("待报销 ¥50.00", loadLoans().items.single().trailing)
    }

    @Test
    fun subscriptionAutoChargesAndReschedules() {
        val saved = handle(
            LedgerPlugin.ACTION_SAVE_SUBSCRIPTION,
            mapOf(
                "name" to "视频会员",
                "category" to "娱乐",
                "categoryEmoji" to "🎮",
                "amount" to "25",
                "cycle" to "monthly",
                "nextBillingOn" to "2027-02-20",
                "notifyTime" to "09:00",
                "note" to "月度套餐",
            ),
        )
        assertTrue(saved is PluginActionResult.Navigate)
        assertEquals("subscriptions", (saved as PluginActionResult.Navigate).pageId)

        val order = Json.decodeFromString<SubscriptionOrder>(
            storage.list("subscriptions").single().payload,
        )
        assertEquals("monthly", order.cycle)
        assertEquals(2500L, order.amountMinor)
        assertEquals("2027-02-20", order.nextBillingOn)
        assertTrue(order.enabled)

        val list = loadSubscriptions()
        assertEquals("1 个", list.metrics.first { it.label == "生效订单" }.value)
        assertEquals("¥25.00", list.metrics.first { it.label == "每月约" }.value)
        val item = list.items.single()
        assertEquals("视频会员", item.title)
        assertTrue(item.subtitle.contains("娱乐"))
        assertTrue(item.subtitle.contains("每月"))
        assertTrue(item.subtitle.contains("2月20日"))
        assertEquals("¥25.00", item.trailing)
        assertEquals(listOf("暂停", "删除"), item.actions.map { it.label })

        val zone = ZoneId.of("Asia/Shanghai")
        val dueAt = LocalDateTime.of(2027, 2, 20, 9, 0).atZone(zone).toInstant().toEpochMilli()
        val schedule = LedgerPlugin.querySchedule(storage, zone, dueAt - 1000L)
        assertTrue(schedule.enabled)
        assertEquals(dueAt, schedule.nextRunAt)

        val firedAt = dueAt + 5000L
        val result = LedgerPlugin.runScheduledTask(storage, firedAt, zone)
        assertNotNull(result.notification)
        assertTrue(result.notification!!.title.contains("定期账单"))
        assertTrue(result.notification!!.body.contains("视频会员"))
        assertTrue(result.notification!!.body.contains("¥25.00"))
        val charged = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        )
        assertEquals("expense", charged.direction)
        assertEquals("娱乐", charged.category)
        assertEquals(2500L, charged.amountMinor)
        assertEquals("2027-02-20", charged.occurredOn)
        assertTrue(charged.note.contains("定期账单·视频会员"))
        val updated = Json.decodeFromString<SubscriptionOrder>(
            storage.get("subscriptions", order.id)!!.payload,
        )
        assertEquals("2027-03-20", updated.nextBillingOn)
        assertEquals("2027-02-20", updated.lastChargedOn)
        val nextDue = LocalDateTime.of(2027, 3, 20, 9, 0)
            .atZone(zone).toInstant().toEpochMilli()
        assertEquals(nextDue, result.nextRunAt)

        // 同一周期重复回调不会重复记账。
        val duplicate = LedgerPlugin.runScheduledTask(storage, firedAt + 1000L, zone)
        assertEquals(null, duplicate.notification)
        assertEquals(1, storage.count("entries"))
    }

    @Test
    fun subscriptionCatchesUpMissedCyclesOnDataLoad() {
        val now = System.currentTimeMillis()
        val yesterday = LocalDate.now().minusDays(1).toString()
        val order = SubscriptionOrder(
            id = "sub_missed",
            name = "云盘会员",
            category = "娱乐",
            amountMinor = 1500L,
            cycle = LedgerPlugin.CYCLE_MONTHLY,
            nextBillingOn = yesterday,
            notifyTime = "00:00",
            createdAt = now,
            updatedAt = now,
        )
        storage.insert("subscriptions", Json.encodeToString(order), order.id)

        val result = loadSubscriptions()

        assertEquals("云盘会员", result.items.single().title)
        assertEquals(1, storage.count("entries"))
        val charged = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        )
        assertEquals(yesterday, charged.occurredOn)
        val updated = Json.decodeFromString<SubscriptionOrder>(
            storage.get("subscriptions", order.id)!!.payload,
        )
        assertNotEquals(yesterday, updated.nextBillingOn)
    }

    @Test
    fun rejectsSubscriptionWithoutTypeOrBillingDate() {
        val missingType = handle(
            LedgerPlugin.ACTION_SAVE_SUBSCRIPTION,
            mapOf(
                "name" to "会员",
                "amount" to "10",
                "cycle" to "monthly",
                "nextBillingOn" to "2027-01-01",
            ),
        )
        assertTrue(missingType is PluginActionResult.Failure)
        assertTrue((missingType as PluginActionResult.Failure).message.contains("类型"))

        val missingDate = handle(
            LedgerPlugin.ACTION_SAVE_SUBSCRIPTION,
            mapOf(
                "name" to "会员",
                "category" to "娱乐",
                "amount" to "10",
                "cycle" to "monthly",
            ),
        )
        assertTrue(missingDate is PluginActionResult.Failure)
        assertTrue((missingDate as PluginActionResult.Failure).message.contains("扣款日期"))

        val badTime = handle(
            LedgerPlugin.ACTION_SAVE_SUBSCRIPTION,
            mapOf(
                "name" to "会员",
                "category" to "娱乐",
                "amount" to "10",
                "cycle" to "monthly",
                "nextBillingOn" to "2027-01-01",
                "notifyTime" to "25:99",
            ),
        )
        assertTrue(badTime is PluginActionResult.Failure)
        assertEquals(0, storage.count("subscriptions"))
    }

    @Test
    fun subscriptionCanBePausedAndDeleted() {
        handle(
            LedgerPlugin.ACTION_SAVE_SUBSCRIPTION,
            mapOf(
                "name" to "停车费",
                "category" to "交通",
                "amount" to "80",
                "cycle" to "monthly",
                "nextBillingOn" to "2027-01-01",
            ),
        )
        val id = Json.decodeFromString<SubscriptionOrder>(
            storage.list("subscriptions").single().payload,
        ).id

        val paused = handle(
            LedgerPlugin.ACTION_TOGGLE_SUBSCRIPTION,
            mapOf("id" to id, "enabled" to "false"),
        )
        assertTrue(paused is PluginActionResult.Refresh)
        assertFalse(
            Json.decodeFromString<SubscriptionOrder>(
                storage.get("subscriptions", id)!!.payload,
            ).enabled,
        )
        assertFalse(LedgerPlugin.querySchedule(storage).enabled)

        val deleted = handle(LedgerPlugin.ACTION_DELETE_SUBSCRIPTION, mapOf("id" to id))
        assertTrue(deleted is PluginActionResult.Refresh)
        assertEquals(0, storage.count("subscriptions"))
    }

    // ---- 多币种 ----

    @Test
    fun currencyConversionFeatureIsRemoved() {
        val today = LocalDate.now()
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "1000", "anchor" to today.toString()),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "10",
                "currency" to "USD",
                "direction" to "支出",
                "category" to "购物",
                "date" to today.toString(),
                "note" to "海淘",
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            entryParams(today.toString()) + mapOf("amount" to "8"),
        )

        val stored = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").first { it.payload.contains("购物") }.payload,
        )
        // 币种换算已删除：忽略旧 currency 参数，统一按人民币金额直接入账。
        assertEquals("CNY", stored.currency)
        assertEquals(1000L, stored.amountMinor)

        val list = loadItems(mapOf("period" to "month", "anchor" to today.toString()))
        assertEquals("¥18.00", list.metrics.first { it.label == "支出" }.value)
        assertEquals("¥18.00", list.chartTotal)
        val shopping = list.items.first { it.title == "购物" }
        assertEquals("-¥10.00", shopping.trailing)
        assertFalse((shopping.clickAction as PluginAction.Navigate).params.containsKey("currency"))

        val budget = loadBudget(mapOf("anchor" to today.toString()))
        assertEquals("¥18.00", budget.metrics.first { it.label == "当月已用" }.value)
        assertEquals("+¥982.00", budget.metrics.first { it.label == "预算剩余" }.value)

        val summary = loadSummary()
        assertEquals("¥18.00", summary.metrics.first { it.label == "本月支出" }.value)

        val insights = loadInsights(mapOf("period" to "month", "anchor" to today.toString()))
        assertEquals("购物 ¥10.00", insights.metrics.first { it.label == "Top 分类" }.value)

        // 汇率设置动作与数据源一并移除。
        assertFalse(LedgerPlugin.actionHandlers.containsKey("com.lifehub.plugin.ledger.save_fx_rates"))
        assertFalse(
            LedgerPlugin.dataHandlers.containsKey(
                dataSourceKey(LedgerPlugin.PLUGIN_ID, "ledger_settings"),
            ),
        )
    }

    @Test
    fun legacyCnyEntryWithoutCurrencyFieldRemainsUnchanged() {
        val today = LocalDate.now()
        val legacy = """
            {"id":"legacy","amountMinor":1234,"direction":"expense","category":"餐饮",
             "occurredOn":"$today","note":"","createdAt":1,"updatedAt":1}
        """.trimIndent()
        storage.insert("entries", legacy, "legacy")

        val summary = loadSummary()
        assertEquals("¥12.34", summary.metrics.first { it.label == "本月支出" }.value)
        val list = loadItems(mapOf("period" to "month", "anchor" to today.toString()))
        assertEquals("-¥12.34", list.items.single().trailing)
        assertEquals("¥12.34", list.chartTotal)
        assertFalse(
            (list.items.single().clickAction as PluginAction.Navigate)
                .params.containsKey("currency"),
        )
    }

    // ---- CSV 导出 ----

    @Test
    fun csvExportContainsBomEscapingAndLoanFields() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "12.34",
                "direction" to "支出",
                "category" to "餐饮",
                "date" to "2026-11-11",
                "note" to "午餐, \"加辣\"",
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "10",
                "currency" to "USD",
                "direction" to "支出",
                "category" to "购物",
                "date" to "2026-11-12",
                "note" to "=1+1",
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "50",
                "direction" to "支出",
                "category" to "借钱",
                "loanKind" to "lend",
                "counterparty" to "张三",
                "date" to "2026-11-10",
            ),
        )

        var capturedName = ""
        var capturedCsv = ""
        val previous = LedgerPlugin.csvExportHandler
        LedgerPlugin.csvExportHandler = { fileName, csv, count ->
            capturedName = fileName
            capturedCsv = csv
            "已分享 $count 笔"
        }
        try {
            val result = handle(
                LedgerPlugin.ACTION_EXPORT_CSV,
                emptyMap(),
                pageId = "settings",
            )
            assertTrue(result is PluginActionResult.ShowMessage)
            assertEquals("已分享 3 笔", (result as PluginActionResult.ShowMessage).message)
        } finally {
            LedgerPlugin.csvExportHandler = previous
        }

        assertTrue(capturedName.startsWith("lifehub_ledger_"))
        assertTrue(capturedName.endsWith(".csv"))
        assertTrue(capturedCsv.startsWith("\uFEFF"))
        val lines = capturedCsv.removePrefix("\uFEFF").split("\r\n")
        assertEquals(
            "日期,类型,金额,分类,备注,借贷标记,借贷对方,关联账单ID",
            lines[0],
        )
        assertEquals("2026-11-12,支出,10.00,购物,'=1+1,,,", lines[1])
        assertEquals("2026-11-11,支出,12.34,餐饮,\"午餐, \"\"加辣\"\"\",,,", lines[2])
        assertEquals("2026-11-10,支出,50.00,借钱,,借出,张三,", lines[3])
        assertEquals("", lines[4])
    }

    @Test
    fun csvExportHandlesEmptyLedger() {
        val previous = LedgerPlugin.csvExportHandler
        LedgerPlugin.csvExportHandler = { _, _, _ -> "unexpected" }
        try {
            val result = handle(LedgerPlugin.ACTION_EXPORT_CSV, emptyMap(), pageId = "settings")
            assertTrue(result is PluginActionResult.ShowMessage)
            assertEquals("还没有可导出的账单", (result as PluginActionResult.ShowMessage).message)
        } finally {
            LedgerPlugin.csvExportHandler = previous
        }
    }

    // ---- 预算超支 / 80% 提醒 ----

    @Test
    fun budgetAlertFiresAt80And100OncePerMonth() {
        val date = LocalDate.now()
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "100", "anchor" to date.toString()),
        )
        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "70"))
        assertTrue(
            LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> false }.isEmpty(),
        )

        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "15"))
        val warn = LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }
        assertEquals(1, warn.size)
        assertTrue(warn.single().title.contains("本月预算"))
        assertTrue(warn.single().title.contains("已用 85%"))
        assertTrue(warn.single().body.contains("¥85.00"))
        // 同一阈值不重复。
        assertTrue(LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }.isEmpty())

        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "30"))
        val over = LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }
        assertEquals(1, over.size)
        assertTrue(over.single().title.contains("已超支"))
        assertTrue(over.single().body.contains("¥115.00"))
        assertTrue(over.single().body.contains("¥15.00"))
        assertTrue(LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }.isEmpty())
    }

    @Test
    fun budgetAlertJumpToOver100MarksBothThresholdsAndDoesNotRepeat() {
        val date = LocalDate.now()
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "100", "anchor" to date.toString()),
        )
        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "120"))
        val first = LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }
        assertEquals(1, first.size)
        assertTrue(first.single().title.contains("已超支"))
        assertTrue(LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }.isEmpty())

        val id = storage.list("entries").single().id
        handle(LedgerPlugin.ACTION_DELETE, mapOf("id" to id))
        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "85"))
        // 当月 80% 与 100% 均已提醒过，回落后再越线不重复。
        assertTrue(LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }.isEmpty())
    }

    @Test
    fun budgetAlertDoesNotRepeatAfterFallingBelowThresholdInSameMonth() {
        val date = LocalDate.now()
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "100", "anchor" to date.toString()),
        )
        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "85"))
        assertEquals(1, LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }.size)

        val id = storage.list("entries").single().id
        handle(LedgerPlugin.ACTION_DELETE, mapOf("id" to id))
        assertTrue(LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }.isEmpty())

        handle(LedgerPlugin.ACTION_RESTORE, mapOf("id" to id))
        assertTrue(LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }.isEmpty())
    }

    @Test
    fun budgetAlertResetsInNewMonth() {
        val original = LedgerPlugin.todayProvider
        try {
            val january = LocalDate.of(2027, 1, 15)
            LedgerPlugin.todayProvider = { january }
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "100", "anchor" to january.toString()),
            )
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams(january.toString()) + mapOf("amount" to "85"),
            )
            assertEquals(1, LedgerPlugin.processBudgetAlerts(storage, january) { _, _ -> true }.size)

            val february = LocalDate.of(2027, 2, 10)
            LedgerPlugin.todayProvider = { february }
            handle(
                LedgerPlugin.ACTION_SET_BUDGET,
                mapOf("amount" to "100", "anchor" to february.toString()),
            )
            handle(
                LedgerPlugin.ACTION_SAVE,
                entryParams(february.toString()) + mapOf("amount" to "85"),
            )
            val febAlert = LedgerPlugin.processBudgetAlerts(storage, february) { _, _ -> true }
            assertEquals(1, febAlert.size)
            assertTrue(febAlert.single().title.contains("85%"))
        } finally {
            LedgerPlugin.todayProvider = original
        }
    }

    @Test
    fun categoryBudgetAlertFiresSeparately() {
        val date = LocalDate.now()
        handle(
            LedgerPlugin.ACTION_SET_BUDGET,
            mapOf("amount" to "1000", "anchor" to date.toString()),
        )
        handle(
            LedgerPlugin.ACTION_SET_CATEGORY_BUDGET,
            mapOf("category" to "早餐", "amount" to "50"),
        )
        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "40"))
        val warn = LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }
        assertEquals(1, warn.size)
        assertTrue(warn.single().title.contains("早餐预算已用 80%"))

        handle(LedgerPlugin.ACTION_SAVE, entryParams(date.toString()) + mapOf("amount" to "15"))
        val over = LedgerPlugin.processBudgetAlerts(storage, date) { _, _ -> true }
        assertEquals(1, over.size)
        assertTrue(over.single().title.contains("早餐预算已超支"))
        assertTrue(over.single().body.contains("¥55.00"))
    }

    // ---- 周期收支自动记账模板 ----

    @Test
    fun recurringTemplateCanBeCreatedToggledAndDeleted() {
        val saved = handle(
            LedgerPlugin.ACTION_SAVE_TEMPLATE,
            mapOf(
                "name" to "房租",
                "direction" to "支出",
                "amount" to "2500",
                "category" to "居住",
                "categoryEmoji" to "🏠",
                "cycle" to "monthly",
                "nextRunOn" to "2027-03-05",
                "note" to "每月房租",
            ),
        )
        assertTrue(saved is PluginActionResult.Navigate)
        assertEquals("templates", (saved as PluginActionResult.Navigate).pageId)

        val template = Json.decodeFromString<RecurringTemplate>(
            storage.list("recurring_templates").single().payload,
        )
        assertEquals("expense", template.direction)
        assertEquals(250_000L, template.amountMinor)
        assertEquals("2027-03-05", template.nextRunOn)
        assertEquals(5, template.dayOfMonth)
        assertTrue(template.enabled)

        val list = loadTemplates()
        assertEquals("1 个", list.metrics.first { it.label == "启用模板" }.value)
        val item = list.items.single()
        assertEquals("房租", item.title)
        assertTrue(item.subtitle.contains("每月"))
        assertTrue(item.subtitle.contains("3月5日"))
        assertEquals("¥2500.00", item.trailing)
        assertEquals(listOf("停用", "删除"), item.actions.map { it.label })

        val paused = handle(
            LedgerPlugin.ACTION_TOGGLE_TEMPLATE,
            mapOf("id" to template.id, "enabled" to "false"),
        )
        assertTrue(paused is PluginActionResult.Refresh)
        assertFalse(
            Json.decodeFromString<RecurringTemplate>(
                storage.get("recurring_templates", template.id)!!.payload,
            ).enabled,
        )
        assertFalse(
            LedgerPlugin.querySchedule(storage, ZoneId.of("Asia/Shanghai"), 0L).enabled,
        )
        val deleted = handle(
            LedgerPlugin.ACTION_DELETE_TEMPLATE,
            mapOf("id" to template.id),
        )
        assertTrue(deleted is PluginActionResult.Refresh)
        assertEquals(0, storage.count("recurring_templates"))
    }

    @Test
    fun rejectsInvalidRecurringTemplate() {
        assertTrue(
            handle(
                LedgerPlugin.ACTION_SAVE_TEMPLATE,
                mapOf(
                    "amount" to "10",
                    "category" to "居住",
                    "cycle" to "monthly",
                    "nextRunOn" to "2027-01-01",
                ),
            ) is PluginActionResult.Failure,
        )
        assertTrue(
            handle(
                LedgerPlugin.ACTION_SAVE_TEMPLATE,
                mapOf(
                    "name" to "房租",
                    "amount" to "10",
                    "category" to "居住",
                    "cycle" to "monthly",
                ),
            ) is PluginActionResult.Failure,
        )
        assertTrue(
            handle(
                LedgerPlugin.ACTION_SAVE_TEMPLATE,
                mapOf(
                    "name" to "房租",
                    "amount" to "10",
                    "category" to "居住",
                    "cycle" to "daily",
                    "nextRunOn" to "2027-01-01",
                ),
            ) is PluginActionResult.Failure,
        )
        assertEquals(0, storage.count("recurring_templates"))
    }

    @Test
    fun recurringTemplateAutoGeneratesAndReschedules() {
        handle(
            LedgerPlugin.ACTION_SAVE_TEMPLATE,
            mapOf(
                "name" to "工资",
                "direction" to "收入",
                "amount" to "10000",
                "category" to "工资",
                "cycle" to "monthly",
                "nextRunOn" to "2027-02-20",
            ),
        )
        val template = Json.decodeFromString<RecurringTemplate>(
            storage.list("recurring_templates").single().payload,
        )
        val zone = ZoneId.of("Asia/Shanghai")
        val dueAt = LocalDateTime.of(2027, 2, 20, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val schedule = LedgerPlugin.querySchedule(storage, zone, dueAt - 1000L)
        assertTrue(schedule.enabled)
        assertEquals(dueAt, schedule.nextRunAt)

        val result = LedgerPlugin.runScheduledTask(storage, dueAt + 1000L, zone)
        assertNotNull(result.notification)
        assertTrue(result.notification!!.title.contains("定期账单"))
        assertTrue(result.notification!!.body.contains("工资"))
        assertTrue(result.notification!!.body.contains("¥10000.00"))
        val generated = Json.decodeFromString<LedgerEntry>(
            storage.list("entries").single().payload,
        )
        assertEquals("income", generated.direction)
        assertEquals(1_000_000L, generated.amountMinor)
        assertEquals("2027-02-20", generated.occurredOn)
        assertTrue(generated.note.contains("定期账单·工资"))

        val updated = Json.decodeFromString<RecurringTemplate>(
            storage.get("recurring_templates", template.id)!!.payload,
        )
        assertEquals("2027-03-20", updated.nextRunOn)
        assertEquals("2027-02-20", updated.lastGeneratedOn)
        val nextDue = LocalDateTime.of(2027, 3, 20, 0, 0)
            .atZone(zone).toInstant().toEpochMilli()
        assertEquals(nextDue, result.nextRunAt)

        val duplicate = LedgerPlugin.runScheduledTask(storage, dueAt + 5000L, zone)
        assertEquals(null, duplicate.notification)
        assertEquals(1, storage.count("entries"))
    }

    @Test
    fun recurringTemplateCatchesUpAndPreservesMonthEndDay() {
        val now = System.currentTimeMillis()
        val template = RecurringTemplate(
            id = "tpl_month_end",
            name = "月末扣款",
            direction = "expense",
            amountMinor = 1000L,
            category = "居住",
            cycle = LedgerPlugin.CYCLE_MONTHLY,
            nextRunOn = "2027-01-31",
            dayOfMonth = 31,
            createdAt = now,
            updatedAt = now,
        )
        storage.insert("recurring_templates", Json.encodeToString(template), template.id)
        val zone = ZoneId.of("Asia/Shanghai")
        val firedAt = LocalDateTime.of(2027, 3, 1, 8, 0).atZone(zone).toInstant().toEpochMilli()

        val generated = LedgerPlugin.processDueRecurringTemplates(storage, firedAt, zone)

        assertEquals(listOf("2027-01-31", "2027-02-28"), generated.map { it.occurredOn })
        val updated = Json.decodeFromString<RecurringTemplate>(
            storage.get("recurring_templates", template.id)!!.payload,
        )
        assertEquals("2027-03-31", updated.nextRunOn)
        assertEquals("2027-02-28", updated.lastGeneratedOn)
        assertEquals(2, storage.count("entries"))
    }

    @Test
    fun recurringTemplateGeneratesOnDataLoadAndSkipsWhenDisabled() {
        val yesterday = LocalDate.now().minusDays(1)
        val now = System.currentTimeMillis()
        val enabled = RecurringTemplate(
            id = "tpl_enabled",
            name = "早餐",
            direction = "expense",
            amountMinor = 800L,
            category = "早餐",
            cycle = LedgerPlugin.CYCLE_MONTHLY,
            nextRunOn = yesterday.toString(),
            dayOfMonth = yesterday.dayOfMonth,
            createdAt = now,
            updatedAt = now,
        )
        val disabled = enabled.copy(
            id = "tpl_disabled",
            name = "已停用模板",
            enabled = false,
        )
        storage.insert("recurring_templates", Json.encodeToString(enabled), enabled.id)
        storage.insert("recurring_templates", Json.encodeToString(disabled), disabled.id)

        val result = loadTemplates()

        assertEquals(2, result.items.size)
        assertEquals(1, storage.count("entries"))
        val entry = Json.decodeFromString<LedgerEntry>(storage.list("entries").single().payload)
        assertEquals(yesterday.toString(), entry.occurredOn)
        assertEquals(800L, entry.amountMinor)
        assertTrue(entry.note.contains("定期账单·早餐"))
        val updated = Json.decodeFromString<RecurringTemplate>(
            storage.get("recurring_templates", enabled.id)!!.payload,
        )
        assertNotEquals(yesterday.toString(), updated.nextRunOn)
        assertEquals(
            yesterday.toString(),
            Json.decodeFromString<RecurringTemplate>(
                storage.get("recurring_templates", disabled.id)!!.payload,
            ).nextRunOn,
        )
    }
    @Test
    fun quickSettleGeneratesTodayEntryWithSameAmountForAllLoanKinds() {
        val original = LedgerPlugin.todayProvider
        val fixedToday = LocalDate.of(2027, 3, 8)
        try {
            LedgerPlugin.todayProvider = { fixedToday }
            handle(
                LedgerPlugin.ACTION_SAVE,
                mapOf(
                    "amount" to "100",
                    "direction" to "支出",
                    "category" to "借钱",
                    "loanKind" to "lend",
                    "counterparty" to "张三",
                    "date" to "2026-11-11",
                ),
            )
            handle(
                LedgerPlugin.ACTION_SAVE,
                mapOf(
                    "amount" to "80",
                    "direction" to "收入",
                    "category" to "借钱",
                    "loanKind" to "borrow",
                    "counterparty" to "李四",
                    "date" to "2026-11-12",
                ),
            )
            handle(
                LedgerPlugin.ACTION_SAVE,
                mapOf(
                    "amount" to "300",
                    "direction" to "支出",
                    "category" to "垫付",
                    "counterparty" to "公司",
                    "date" to "2026-11-13",
                ),
            )

            val loans = loadLoans()
            val lend = loans.items.first { it.title == "借给 张三" }
            val borrow = loans.items.first { it.title == "向 李四 借" }
            val advance = loans.items.first { it.title == "为 公司 垫付" }
            assertEquals(listOf("一键收款", "记收款"), lend.actions.map { it.label })
            assertEquals(listOf("一键还款", "记还款"), borrow.actions.map { it.label })
            assertEquals(listOf("一键报销", "记报销"), advance.actions.map { it.label })

            listOf(lend, borrow, advance).forEach { item ->
                val action = item.actions.first { it.label.startsWith("一键") }
                val host = action.action as PluginAction.Host
                assertEquals(LedgerPlugin.ACTION_QUICK_SETTLE, host.actionId)
                val result = handle(host.actionId, host.params)
                assertTrue(result is PluginActionResult.Refresh)
            }

            val settlements = storage.list("entries")
                .map { Json.decodeFromString<LedgerEntry>(it.payload) }
                .filter { it.linkId.isNotBlank() }
            assertEquals(3, settlements.size)
            val lendSettlement = settlements.single { it.loanKind == "lend" }
            assertEquals("income", lendSettlement.direction)
            assertEquals("还钱", lendSettlement.category)
            assertEquals(10_000L, lendSettlement.amountMinor)
            assertEquals("张三", lendSettlement.counterparty)
            val borrowSettlement = settlements.single { it.loanKind == "borrow" }
            assertEquals("expense", borrowSettlement.direction)
            assertEquals("还钱", borrowSettlement.category)
            assertEquals(8_000L, borrowSettlement.amountMinor)
            val advanceSettlement = settlements.single { it.loanKind == "advance" }
            assertEquals("income", advanceSettlement.direction)
            assertEquals("报销", advanceSettlement.category)
            assertEquals(30_000L, advanceSettlement.amountMinor)
            assertEquals("公司", advanceSettlement.counterparty)
            settlements.forEach { assertEquals(fixedToday.toString(), it.occurredOn) }

            assertTrue(loadLoans().items.all { it.trailing == "已结清" })
            val again = handle(LedgerPlugin.ACTION_QUICK_SETTLE, mapOf("loanId" to lend.id))
            assertTrue(again is PluginActionResult.Failure)
        } finally {
            LedgerPlugin.todayProvider = original
        }
    }

    @Test
    fun editPageRecurringSwitchSavesUnifiedRecurringBill() {
        val saved = handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "25",
                "direction" to "支出",
                "category" to "娱乐",
                "categoryEmoji" to "🎮",
                "date" to "2027-02-20",
                "cycle" to "quarterly",
                "note" to "视频会员",
                "recurring" to "true",
                "returnTo" to "loans",
            ),
        )
        assertTrue(saved is PluginActionResult.Navigate)
        assertEquals("loans", (saved as PluginActionResult.Navigate).pageId)
        assertEquals(0, storage.count("entries"))
        val template = Json.decodeFromString<RecurringTemplate>(
            storage.list("recurring_templates").single().payload,
        )
        assertEquals("娱乐", template.name)
        assertEquals("expense", template.direction)
        assertEquals(2500L, template.amountMinor)
        assertEquals("quarterly", template.cycle)
        assertEquals("2027-02-20", template.nextRunOn)
        assertEquals(20, template.dayOfMonth)
        assertTrue(template.enabled)

        val recurring = loadRecurring()
        val item = recurring.items.single()
        assertEquals("娱乐", item.title)
        assertEquals("¥25.00", item.trailing)
        assertEquals("定期账单", item.badge)
        assertTrue(item.subtitle.contains("每季度"))
        assertEquals("1 个", recurring.metrics.first { it.label == "生效账单" }.value)
        // 每季度 ¥25.00 折合每月约 ¥8.33。
        assertEquals("¥8.33", recurring.metrics.first { it.label == "每月支出" }.value)
        val navigate = item.clickAction as PluginAction.Navigate
        assertEquals("edit", navigate.pageId)
        assertEquals("true", navigate.params["recurring"])
        assertEquals("template", navigate.params["recurringKind"])
        assertEquals(template.id, navigate.params["id"])
        assertEquals("quarterly", navigate.params["cycle"])

        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "id" to template.id,
                "recurringKind" to "template",
                "recurring" to "true",
                "amount" to "30",
                "direction" to "收入",
                "category" to "工资",
                "date" to "2027-03-20",
                "cycle" to "monthly",
            ),
        )
        val updated = Json.decodeFromString<RecurringTemplate>(
            storage.get("recurring_templates", template.id)!!.payload,
        )
        assertEquals("income", updated.direction)
        assertEquals(3000L, updated.amountMinor)
        assertEquals("工资", updated.name)
        assertEquals("monthly", updated.cycle)
        assertEquals("2027-03-20", updated.nextRunOn)
        assertEquals(1, storage.count("recurring_templates"))
        assertEquals(0, storage.count("entries"))
    }

    @Test
    fun recurringSourceMergesSubscriptionsAndTemplates() {
        handle(
            LedgerPlugin.ACTION_SAVE_SUBSCRIPTION,
            mapOf(
                "name" to "视频会员",
                "category" to "娱乐",
                "amount" to "25",
                "cycle" to "monthly",
                "nextBillingOn" to "2027-02-20",
                "notifyTime" to "09:00",
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE_TEMPLATE,
            mapOf(
                "name" to "房租",
                "direction" to "支出",
                "amount" to "2500",
                "category" to "居住",
                "cycle" to "monthly",
                "nextRunOn" to "2027-02-25",
            ),
        )
        handle(
            LedgerPlugin.ACTION_SAVE_TEMPLATE,
            mapOf(
                "name" to "工资",
                "direction" to "收入",
                "amount" to "10000",
                "category" to "工资",
                "cycle" to "monthly",
                "nextRunOn" to "2027-02-10",
            ),
        )

        val result = loadRecurring()
        assertEquals(3, result.items.size)
        assertEquals(listOf("工资", "视频会员", "房租"), result.items.map { it.title })
        assertTrue(result.items.all { it.badge == "定期账单" })
        assertEquals("3 个", result.metrics.first { it.label == "生效账单" }.value)
        assertEquals("¥2525.00", result.metrics.first { it.label == "每月支出" }.value)
        assertEquals("¥10000.00", result.metrics.first { it.label == "每月收入" }.value)
        assertEquals("2月10日", result.metrics.first { it.label == "下次记账" }.value)
        val subscriptionItem = result.items.first { it.title == "视频会员" }
        val subParams = (subscriptionItem.clickAction as PluginAction.Navigate).params
        assertEquals("subscription", subParams["recurringKind"])
        assertEquals("true", subParams["recurring"])
        assertEquals("2027-02-20", subParams["date"])
        val salaryItem = result.items.first { it.title == "工资" }
        val salaryParams = (salaryItem.clickAction as PluginAction.Navigate).params
        assertEquals("template", salaryParams["recurringKind"])
        assertEquals("收入", salaryParams["direction"])

        // 旧的自动续费订单从记一笔页编辑后仍保存在原集合，不会混入新模板。
        val edited = handle(
            LedgerPlugin.ACTION_SAVE,
            subParams + mapOf("amount" to "30", "category" to "娱乐"),
        )
        assertTrue(edited is PluginActionResult.Navigate)
        assertEquals(1, storage.count("subscriptions"))
        assertEquals(2, storage.count("recurring_templates"))
        val updatedOrder = Json.decodeFromString<SubscriptionOrder>(
            storage.get("subscriptions", subParams["id"]!!)!!.payload,
        )
        assertEquals(3000L, updatedOrder.amountMinor)
        assertEquals("视频会员", updatedOrder.name)
    }

    @Test
    fun recurringBillSupportsQuarterlyCycle() {
        handle(
            LedgerPlugin.ACTION_SAVE,
            mapOf(
                "amount" to "120",
                "direction" to "支出",
                "category" to "居住",
                "date" to "2027-01-31",
                "cycle" to "quarterly",
                "recurring" to "true",
            ),
        )
        val template = Json.decodeFromString<RecurringTemplate>(
            storage.list("recurring_templates").single().payload,
        )
        assertEquals("quarterly", template.cycle)
        assertEquals(31, template.dayOfMonth)
        val zone = ZoneId.of("Asia/Shanghai")
        val firedAt = LocalDateTime.of(2027, 2, 1, 9, 0).atZone(zone).toInstant().toEpochMilli()
        val generated = LedgerPlugin.processDueRecurringTemplates(storage, firedAt, zone)
        assertEquals(listOf("2027-01-31"), generated.map { it.occurredOn })
        val updated = Json.decodeFromString<RecurringTemplate>(
            storage.get("recurring_templates", template.id)!!.payload,
        )
        assertEquals("2027-04-30", updated.nextRunOn)
    }

    private fun loadSubscriptions(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_SUBSCRIPTIONS))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "subscriptions",
                        sourceId = LedgerPlugin.SOURCE_SUBSCRIPTIONS,
                    ),
                    storage = storage,
                ),
            )

    /** 预算相关断言按真实当前月计算，避免跨月后与固定锚点不一致。 */
    private fun currentMonthParams(): Map<String, String> =
        mapOf("anchor" to LocalDate.now().toString())

    private fun entryParams(date: String): Map<String, String> = mapOf(
        "amount" to "8",
        "direction" to "支出",
        "category" to "早餐",
        "date" to date,
    )

    private fun handle(
        actionId: String,
        params: Map<String, String>,
        pageId: String = "edit",
    ): PluginActionResult =
        LedgerPlugin.actionHandlers.getValue(actionId).handle(
            PluginActionContext(
                request = PluginActionRequest(
                    pluginId = LedgerPlugin.PLUGIN_ID,
                    pageId = pageId,
                    actionId = actionId,
                    params = params,
                ),
                storage = storage,
            ),
        )

    private fun loadItems(params: Map<String, String> = emptyMap()) =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_ENTRIES))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "list",
                        sourceId = LedgerPlugin.SOURCE_ENTRIES,
                        params = mapOf("period" to "month", "anchor" to "2026-11-11") + params,
                    ),
                    storage = storage,
                ),
            )

    private fun loadInsights(
        params: Map<String, String> = mapOf("period" to "month", "anchor" to "2026-11-11"),
    ): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_INSIGHTS))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "stats",
                        sourceId = LedgerPlugin.SOURCE_INSIGHTS,
                        params = params,
                    ),
                    storage = storage,
                ),
            )

    private fun loadTemplates(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_TEMPLATES))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "templates",
                        sourceId = LedgerPlugin.SOURCE_TEMPLATES,
                    ),
                    storage = storage,
                ),
            )

    private fun loadRecurring(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_RECURRING))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "loans",
                        sourceId = LedgerPlugin.SOURCE_RECURRING,
                    ),
                    storage = storage,
                ),
            )

    private fun loadBudget(params: Map<String, String> = emptyMap()): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_BUDGET))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "budget",
                        sourceId = LedgerPlugin.SOURCE_BUDGET,
                        params = mapOf("period" to "month", "anchor" to "2026-11-11") +
                            params,
                    ),
                    storage = storage,
                ),
            )

    private fun loadSearch(query: String): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_SEARCH))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "search",
                        sourceId = LedgerPlugin.SOURCE_SEARCH,
                        params = mapOf("query" to query, "limit" to "10"),
                    ),
                    storage = storage,
                ),
            )

    private fun loadCategories(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_CATEGORIES))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "category-pick",
                        sourceId = LedgerPlugin.SOURCE_CATEGORIES,
                    ),
                    storage = storage,
                ),
            )

    private fun loadCategoryGrid(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_CATEGORY_GRID))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "edit",
                        sourceId = LedgerPlugin.SOURCE_CATEGORY_GRID,
                    ),
                    storage = storage,
                ),
            )

    private fun loadLoans(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_LOANS))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "loans",
                        sourceId = LedgerPlugin.SOURCE_LOANS,
                    ),
                    storage = storage,
                ),
            )

    private fun loadLoanOptions(repaymentId: String): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_LOAN_OPTIONS))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "loan-match",
                        sourceId = LedgerPlugin.SOURCE_LOAN_OPTIONS,
                        params = mapOf("repaymentId" to repaymentId),
                    ),
                    storage = storage,
                ),
            )

    private fun loadSavings(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_SAVINGS))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "savings",
                        sourceId = LedgerPlugin.SOURCE_SAVINGS,
                    ),
                    storage = storage,
                ),
            )

    private fun loadSavingsDetail(potId: String): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_SAVINGS_DETAIL))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "savings-detail",
                        sourceId = LedgerPlugin.SOURCE_SAVINGS_DETAIL,
                        params = mapOf("potId" to potId),
                    ),
                    storage = storage,
                ),
            )

    private fun loadSummary(): PluginDataResult =
        LedgerPlugin.dataHandlers
            .getValue(dataSourceKey(LedgerPlugin.PLUGIN_ID, LedgerPlugin.SOURCE_SUMMARY))
            .load(
                PluginPageDataContext(
                    request = PluginPageDataRequest(
                        pluginId = LedgerPlugin.PLUGIN_ID,
                        pageId = "home",
                        sourceId = LedgerPlugin.SOURCE_SUMMARY,
                        params = mapOf(
                            "period" to "month",
                            "anchor" to LocalDate.now().toString(),
                        ),
                    ),
                    storage = storage,
                ),
            )
}
