package com.lifehub.app.plugins

import com.lifehub.app.plugin.runtime.PluginModule
import com.lifehub.app.plugin.runtime.dataSourceKey
import com.lifehub.app.plugin.runtime.readAllRecords

import com.lifehub.pluginapi.PluginAction
import com.lifehub.pluginapi.PluginActionContext
import com.lifehub.pluginapi.PluginActionHandler
import com.lifehub.pluginapi.PluginActionResult
import com.lifehub.pluginapi.PluginAiToolCallRequest
import com.lifehub.pluginapi.PluginAiToolCallResponse
import com.lifehub.pluginapi.PluginAiToolErrorCodes
import com.lifehub.pluginapi.PluginAiToolErrorPayload
import com.lifehub.pluginapi.PluginAiToolResultPayload
import com.lifehub.pluginapi.PluginDataAction
import com.lifehub.pluginapi.PluginDataItem
import com.lifehub.pluginapi.PluginDataLimits
import com.lifehub.pluginapi.PluginDataResult
import com.lifehub.pluginapi.PluginDataTone
import com.lifehub.pluginapi.PluginMetric
import com.lifehub.pluginapi.PluginBar
import com.lifehub.pluginapi.PluginConfirmDialog
import com.lifehub.pluginapi.PluginPageDataContext
import com.lifehub.pluginapi.PluginPageDataHandler
import com.lifehub.pluginapi.PluginSchedule
import com.lifehub.pluginapi.PluginScheduledNotification
import com.lifehub.pluginapi.PluginScheduledTaskResult
import com.lifehub.pluginapi.PluginSegment
import com.lifehub.pluginapi.PluginStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.UUID

@Serializable
internal data class LedgerEntry(
    val id: String,
    val amountMinor: Long,
    val currency: String = "CNY",
    val direction: String,
    val category: String,
    val occurredOn: String,
    val note: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    /** 借贷标记：lend 我借出（应收），borrow 我借入（应付）；空表示普通记录。 */
    val loanKind: String = "",
    /** 借贷对方。 */
    val counterparty: String = "",
    /** 还款记录关联的借款记录 id。 */
    val linkId: String = "",
)

@Serializable
internal data class LedgerCategoryRegistry(
    /** 分类名到 Emoji 的映射，覆盖默认分类或保存自定义分类。 */
    val emojiByCategory: Map<String, String> = emptyMap(),
    /** 用户删除的分类；历史记录保留，重新记账时会自动恢复。 */
    val hiddenCategories: Set<String> = emptySet(),
    val updatedAt: Long = 0,
)

@Serializable
internal data class LedgerTrashEntry(
    val entry: LedgerEntry,
    val deletedAt: Long,
)

@Serializable
internal data class LedgerBudget(
    val amountMinor: Long,
    val updatedAt: Long,
    /** 开启后，上月未用完的预算计入本月可用额度。保留用于旧数据兼容。 */
    val carryOver: Boolean = false,
    /** 结转模式：off / positive（仅结余）/ both（结余与超支）。 */
    val carryMode: String = "",
    /** 分类名到月度预算金额的映射。 */
    val categoryBudgets: Map<String, Long> = emptyMap(),
    /** 按 "YYYY-MM" 保存的每月预算；0 表示该月已清除。旧数据的 amountMinor 作为默认值。 */
    val monthlyBudgets: Map<String, Long> = emptyMap(),
    /** 预算结余去向：budget（结转下月预算）或 pot（存入存钱罐）。 */
    val carryDestination: String = "budget",
    /** carryDestination=pot 时使用的默认接收罐。 */
    val carryPotId: String = "",
    /** 是否开启零钱攒入。 */
    val roundUpEnabled: Boolean = false,
    /** 零钱攒入的接收罐；为空时使用 carryPotId。 */
    val roundUpPotId: String = "",
    /** 工资收入入账时自动转入存钱罐。 */
    val salaryAutoEnabled: Boolean = false,
    val salaryPotId: String = "",
)

/** 存钱罐；金额以最小货币单位保存。targetMinor = 0 表示自由罐。 */
@Serializable
internal data class SavingsPot(
    val id: String,
    val name: String,
    val emoji: String = "🐷",
    val targetMinor: Long = 0L,
    /** 目标日期 YYYY-MM-DD；空表示未设置。 */
    val deadline: String = "",
    val monthlyPlanMinor: Long = 0L,
    /** 每月自动存入日 1..28；0 表示关闭。 */
    val autoSaveDay: Int = 0,
    val archived: Boolean = false,
    /** 目标达成通知只发送一次。 */
    val targetNotified: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 存钱罐资金流水；内部划转，不计入收支统计。 */
@Serializable
internal data class SavingsTransfer(
    val id: String,
    val potId: String,
    /** in 存入 / out 取出。 */
    val direction: String,
    val amountMinor: Long,
    val occurredOn: String,
    /** manual / budget_close / spend_redeem / auto / round_up。 */
    val source: String = "manual",
    /** spend_redeem 关联的 expense 记录 id。 */
    val linkedEntryId: String = "",
    val note: String = "",
    val createdAt: Long,
    /** 自动化/核销请求的幂等键。 */
    val requestId: String = "",
)

/** 自动续费订单；到期后自动生成一笔支出并提醒。 */
@Serializable
internal data class SubscriptionOrder(
    val id: String,
    val name: String,
    val category: String,
    val categoryEmoji: String = "",
    val amountMinor: Long,
    /** weekly / monthly / quarterly / yearly。 */
    val cycle: String = "monthly",
    /** 下次扣款日期 YYYY-MM-DD。 */
    val nextBillingOn: String,
    /** 扣款/提醒时间 HH:mm。 */
    val notifyTime: String = "09:00",
    val note: String = "",
    val enabled: Boolean = true,
    /** 最近一次自动记账对应的扣款日期。 */
    val lastChargedOn: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

/** 已关闭月份的预算结算事实；id 为 YYYY-MM。 */
@Serializable
internal data class SavingsMonth(
    val id: String,
    val month: String,
    /** to_pot / carry_next / reset。 */
    val mode: String,
    val potId: String = "",
    /** 预算结余；carry_next 时允许为负。 */
    val amountMinor: Long,
    val snapshotBudgetMinor: Long,
    val snapshotCarryMinor: Long,
    val snapshotIncomeMinor: Long,
    val snapshotExpenseMinor: Long,
    val closedAt: Long,
)

object LedgerPlugin : PluginModule {
    const val PLUGIN_ID: String = "com.lifehub.plugin.ledger"

    override val pluginId: String = PLUGIN_ID
    const val SOURCE_ENTRIES: String = "ledger_entries"
    const val SOURCE_SUMMARY: String = "ledger_summary"
    const val SOURCE_INSIGHTS: String = "ledger_insights"
    const val SOURCE_BUDGET: String = "ledger_budget"
    const val SOURCE_SEARCH: String = "ledger_search"
    const val SOURCE_CATEGORIES: String = "ledger_categories"
    const val SOURCE_CATEGORY_GRID: String = "ledger_categories_grid"
    const val SOURCE_CATEGORY_MANAGE: String = "ledger_category_manage"
    const val SOURCE_LOANS: String = "ledger_loans"
    const val SOURCE_LOAN_OPTIONS: String = "ledger_loan_options"
    const val SOURCE_SUBSCRIPTIONS: String = "ledger_subscriptions"
    const val SOURCE_SAVINGS: String = "ledger_savings"
    const val SOURCE_SAVINGS_DETAIL: String = "ledger_savings_detail"

    const val AI_TOOL_QUERY_MONTH_SUMMARY: String = "query_month_summary"
    const val AI_TOOL_SEARCH_ENTRIES: String = "search_entries"
    const val AI_TOOL_ADD_ENTRY: String = "add_entry"

    const val LOAN_CATEGORY: String = "借钱"
    const val REPAY_CATEGORY: String = "还钱"
    const val ADVANCE_CATEGORY: String = "垫付"
    const val REIMBURSE_CATEGORY: String = "报销"
    const val LOAN_LEND: String = "lend"
    const val LOAN_BORROW: String = "borrow"
    const val LOAN_ADVANCE: String = "advance"

    internal const val CYCLE_WEEKLY: String = "weekly"
    internal const val CYCLE_MONTHLY: String = "monthly"
    internal const val CYCLE_QUARTERLY: String = "quarterly"
    internal const val CYCLE_YEARLY: String = "yearly"

    private const val COLLECTION = "entries"
    private const val TRASH_COLLECTION = "entries_trash"
    private const val BUDGET_COLLECTION = "budget"
    private const val BUDGET_ID = "monthly"
    private const val CATEGORY_COLLECTION = "categories"
    private const val CATEGORY_ID = "registry"
    private const val SAVINGS_POT_COLLECTION = "savings_pots"
    private const val SAVINGS_TRANSFER_COLLECTION = "savings_transfers"
    private const val SAVINGS_MONTH_COLLECTION = "savings_months"
    private const val SUBSCRIPTION_COLLECTION = "subscriptions"
    private const val PAGE_LIST = "list"
    private const val PAGE_EDIT = "edit"
    private const val PAGE_STATS = "stats"
    private const val PAGE_BUDGET = "budget"
    private const val PAGE_BUDGET_CATEGORY = "budget-category"
    private const val PAGE_SEARCH = "search"
    private const val PAGE_LOANS = "loans"
    private const val PAGE_SUBSCRIPTIONS = "subscriptions"
    private const val PAGE_SUBSCRIPTION_EDIT = "subscription-edit"
    private const val PAGE_CATEGORY_PICK = "category-pick"
    private const val PAGE_CATEGORY_NEW = "category-new"
    private const val PAGE_CATEGORY_MANAGE = "category-manage"
    private const val PAGE_CATEGORY_EDIT = "category-edit"
    private const val PAGE_LOAN_MATCH = "loan-match"
    private const val PAGE_SAVINGS = "savings"
    private const val PAGE_SAVINGS_DETAIL = "savings-detail"
    private const val PAGE_SAVINGS_EDIT = "savings-edit"
    private const val TRASH_RETENTION_DAYS = 30L
    private const val DAY_MILLIS = 24L * 60 * 60 * 1000
    private const val MAX_CATEGORY_BUDGETS = 30
    private const val MAX_CATEGORY_OPTIONS = 40
    private const val AI_QUERY_MAX_LENGTH = 100
    private const val AI_LIMIT_DEFAULT = 10
    private const val AI_LIMIT_MAX = 20
    private const val AI_NOTE_PREVIEW_LENGTH = 200
    private const val AI_RECEIPT_COLLECTION = "ai_receipts"
    private const val AI_RECEIPT_TTL_MILLIS = 24L * 60 * 60 * 1000
    private const val MAX_BUDGET_FORWARD_MONTHS = 36
    private const val MAX_SUBSCRIPTIONS = 50
    private const val MAX_SUBSCRIPTION_NAME_LENGTH = 40
    private const val MAX_SUBSCRIPTION_NOTE_LENGTH = 200
    private const val MAX_AUTO_CATCH_UP = 24
    private const val MAX_SAVINGS_POTS = 30
    private const val MAX_POT_NAME_LENGTH = 40
    private const val MAX_POT_EMOJI_LENGTH = 8
    private const val MAX_SAVINGS_NOTE_LENGTH = 200
    private const val SAVINGS_TRANSFER_PAGE_SIZE = 20
    private const val DEFAULT_SAVINGS_EMOJI = "🐷"
    private const val SAVINGS_SOURCE_MANUAL = "manual"
    private const val SAVINGS_SOURCE_BUDGET_CLOSE = "budget_close"
    private const val SAVINGS_SOURCE_SPEND_REDEEM = "spend_redeem"
    private const val SAVINGS_SOURCE_AUTO = "auto"
    private const val SAVINGS_SOURCE_ROUND_UP = "round_up"
    private const val SAVINGS_DIRECTION_IN = "in"
    private const val SAVINGS_DIRECTION_OUT = "out"
    private const val SAVINGS_MODE_TO_POT = "to_pot"
    private const val SAVINGS_MODE_CARRY_NEXT = "carry_next"
    private const val SAVINGS_MODE_RESET = "reset"
    private const val CARRY_DESTINATION_BUDGET = "budget"
    private const val CARRY_DESTINATION_POT = "pot"
    private const val CARRY_OFF = "off"
    private const val CARRY_POSITIVE = "positive"
    private const val CARRY_BOTH = "both"
    private val CARRY_MODES = setOf(CARRY_OFF, CARRY_POSITIVE, CARRY_BOTH)
    private val CARRY_DESTINATIONS = setOf(CARRY_DESTINATION_BUDGET, CARRY_DESTINATION_POT)
    private val NOTIFY_TIME_PATTERN = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

    const val ACTION_SAVE: String = "$PLUGIN_ID.save"
    const val ACTION_SEARCH: String = "$PLUGIN_ID.search"
    const val ACTION_FILTER: String = "$PLUGIN_ID.filter"
    const val ACTION_SET_BUDGET: String = "$PLUGIN_ID.set_budget"
    const val ACTION_CLEAR_BUDGET: String = "$PLUGIN_ID.clear_budget"
    const val ACTION_SET_BUDGET_CARRY: String = "$PLUGIN_ID.set_budget_carry"
    const val ACTION_APPLY_BUDGET_FORWARD: String = "$PLUGIN_ID.apply_budget_forward"
    const val ACTION_SET_CATEGORY_BUDGET: String = "$PLUGIN_ID.set_category_budget"
    const val ACTION_CLEAR_CATEGORY_BUDGET: String = "$PLUGIN_ID.clear_category_budget"
    const val ACTION_DELETE: String = "$PLUGIN_ID.delete"
    const val ACTION_COPY: String = "$PLUGIN_ID.copy"
    const val ACTION_RESTORE: String = "$PLUGIN_ID.restore"
    const val ACTION_PERIOD: String = "$PLUGIN_ID.period"
    const val ACTION_SHIFT: String = "$PLUGIN_ID.shift"
    const val ACTION_DRILLDOWN: String = "$PLUGIN_ID.drilldown"
    const val ACTION_LINK_REPAYMENT: String = "$PLUGIN_ID.link_repayment"
    const val ACTION_CREATE_CATEGORY: String = "$PLUGIN_ID.create_category"
    const val ACTION_EDIT_CATEGORY: String = "$PLUGIN_ID.edit_category"
    const val ACTION_DELETE_CATEGORY: String = "$PLUGIN_ID.delete_category"
    const val ACTION_RESTORE_CATEGORY: String = "$PLUGIN_ID.restore_category"
    const val ACTION_SAVE_POT: String = "$PLUGIN_ID.save_pot"
    const val ACTION_ARCHIVE_POT: String = "$PLUGIN_ID.archive_pot"
    const val ACTION_EDIT_CURRENT_POT: String = "$PLUGIN_ID.edit_pot"
    const val ACTION_TRANSFER_SAVINGS: String = "$PLUGIN_ID.transfer_savings"
    const val ACTION_DELETE_SAVINGS_TRANSFER: String = "$PLUGIN_ID.delete_savings_transfer"
    const val ACTION_CLOSE_MONTH: String = "$PLUGIN_ID.close_month"
    const val ACTION_SET_CARRY_DESTINATION: String = "$PLUGIN_ID.set_carry_destination"
    const val ACTION_SPEND_REDEEM: String = "$PLUGIN_ID.spend_redeem"
    const val ACTION_SET_ROUND_UP: String = "$PLUGIN_ID.set_round_up"
    const val ACTION_SET_SALARY_AUTO: String = "$PLUGIN_ID.set_salary_auto"
    const val ACTION_SAVE_SUBSCRIPTION: String = "$PLUGIN_ID.save_subscription"
    const val ACTION_TOGGLE_SUBSCRIPTION: String = "$PLUGIN_ID.toggle_subscription"
    const val ACTION_DELETE_SUBSCRIPTION: String = "$PLUGIN_ID.delete_subscription"

    val SCHEDULE_SYNC_ACTION_IDS: Set<String> = setOf(
        ACTION_SAVE_SUBSCRIPTION,
        ACTION_TOGGLE_SUBSCRIPTION,
        ACTION_DELETE_SUBSCRIPTION,
    )

    /** 常用分类的默认 Emoji；自定义分类可以覆盖。 */
    private val DEFAULT_CATEGORY_EMOJIS: Map<String, String> = linkedMapOf(
        "餐饮" to "🍜",
        "零食" to "🍪",
        "饮料" to "🥤",
        "交通" to "🚕",
        "购物" to "🛍️",
        "居住" to "🏠",
        "娱乐" to "🎮",
        "医疗" to "💊",
        "工资" to "💰",
        LOAN_CATEGORY to "🤝",
        REPAY_CATEGORY to "🔁",
        ADVANCE_CATEGORY to "🧾",
        REIMBURSE_CATEGORY to "📮",
        "其他" to "📦",
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // Test clock; production uses system local date.
    internal var todayProvider: () -> LocalDate = { LocalDate.now() }

    private fun today(): LocalDate = todayProvider()

    override val actionHandlers: Map<String, PluginActionHandler> = mapOf(
        ACTION_SAVE to PluginActionHandler { context -> save(context) },
        ACTION_SEARCH to PluginActionHandler { context -> search(context) },
        ACTION_FILTER to PluginActionHandler { context -> setDirection(context) },
        ACTION_SET_BUDGET to PluginActionHandler { context -> setBudget(context) },
        ACTION_CLEAR_BUDGET to PluginActionHandler { context -> clearBudget(context) },
        ACTION_SET_BUDGET_CARRY to PluginActionHandler { context -> setBudgetCarry(context) },
        ACTION_APPLY_BUDGET_FORWARD to PluginActionHandler { context ->
            applyBudgetForward(context)
        },
        ACTION_SET_CATEGORY_BUDGET to PluginActionHandler { context -> setCategoryBudget(context) },
        ACTION_CLEAR_CATEGORY_BUDGET to PluginActionHandler { context -> clearCategoryBudget(context) },
        ACTION_DELETE to PluginActionHandler { context -> delete(context) },
        ACTION_COPY to PluginActionHandler { context -> copy(context) },
        ACTION_RESTORE to PluginActionHandler { context -> restore(context) },
        ACTION_PERIOD to PluginActionHandler { context -> setPeriod(context) },
        ACTION_SHIFT to PluginActionHandler { context -> shiftPeriod(context) },
        ACTION_DRILLDOWN to PluginActionHandler { context -> drilldown(context) },
        ACTION_LINK_REPAYMENT to PluginActionHandler { context -> linkRepayment(context) },
        ACTION_CREATE_CATEGORY to PluginActionHandler { context -> createCategory(context) },
        ACTION_EDIT_CATEGORY to PluginActionHandler { context -> editCategory(context) },
        ACTION_DELETE_CATEGORY to PluginActionHandler { context -> deleteCategory(context) },
        ACTION_RESTORE_CATEGORY to PluginActionHandler { context -> restoreCategory(context) },
        ACTION_SAVE_POT to PluginActionHandler { context -> savePot(context) },
        ACTION_ARCHIVE_POT to PluginActionHandler { context -> archivePot(context) },
        ACTION_EDIT_CURRENT_POT to PluginActionHandler { context -> editCurrentPot(context) },
        ACTION_TRANSFER_SAVINGS to PluginActionHandler { context -> transferSavings(context) },
        ACTION_DELETE_SAVINGS_TRANSFER to PluginActionHandler { context ->
            deleteSavingsTransfer(context)
        },
        ACTION_CLOSE_MONTH to PluginActionHandler { context -> closeMonth(context) },
        ACTION_SET_CARRY_DESTINATION to PluginActionHandler { context ->
            setCarryDestination(context)
        },
        ACTION_SPEND_REDEEM to PluginActionHandler { context -> spendRedeem(context) },
        ACTION_SET_ROUND_UP to PluginActionHandler { context -> setRoundUp(context) },
        ACTION_SET_SALARY_AUTO to PluginActionHandler { context -> setSalaryAuto(context) },
        ACTION_SAVE_SUBSCRIPTION to PluginActionHandler { context -> saveSubscription(context) },
        ACTION_TOGGLE_SUBSCRIPTION to PluginActionHandler { context -> toggleSubscription(context) },
        ACTION_DELETE_SUBSCRIPTION to PluginActionHandler { context -> deleteSubscription(context) },
    )

    private fun dataHandler(
        block: (PluginPageDataContext) -> PluginDataResult,
    ): PluginPageDataHandler = PluginPageDataHandler { context ->
        // 任何页面读取账目时顺带补齐已到期的自动续费，避免错过扣款日。
        context.storage?.let { storage -> runCatching { processDueSubscriptions(storage) } }
        block(context)
    }

    override val dataHandlers: Map<String, PluginPageDataHandler> = mapOf(
        dataSourceKey(PLUGIN_ID, SOURCE_ENTRIES) to dataHandler { context ->
            loadEntries(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_SUMMARY) to dataHandler { context ->
            loadSummary(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_INSIGHTS) to dataHandler { context ->
            loadInsights(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_BUDGET) to dataHandler { context ->
            loadBudget(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_SEARCH) to dataHandler { context ->
            searchAll(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_CATEGORIES) to dataHandler { context ->
            loadCategories(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_CATEGORY_GRID) to dataHandler { context ->
            loadCategories(context, includeCreate = false)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_CATEGORY_MANAGE) to dataHandler { context ->
            loadCategoryManage(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_LOANS) to dataHandler { context ->
            loadLoans(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_LOAN_OPTIONS) to dataHandler { context ->
            loadLoanOptions(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_SUBSCRIPTIONS) to dataHandler { context ->
            loadSubscriptions(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_SAVINGS) to dataHandler { context ->
            loadSavings(context)
        },
        dataSourceKey(PLUGIN_ID, SOURCE_SAVINGS_DETAIL) to dataHandler { context ->
            loadSavingsDetail(context)
        },
    )

    /**
     * 执行 AI 只读工具。宿主已完成授权与 schema 校验，这里再做业务范围检查。
     *
     * 金额以最小货币单位返回，摘要使用与页面一致的 ¥ 格式；结果只保留问答所需字段。
     */
    fun executeAiTool(
        request: PluginAiToolCallRequest,
        storage: PluginStorage?,
    ): PluginAiToolCallResponse = when (request.tool) {
        AI_TOOL_QUERY_MONTH_SUMMARY -> queryMonthSummaryForAi(request, storage)
        AI_TOOL_SEARCH_ENTRIES -> searchEntriesForAi(request, storage)
        AI_TOOL_ADD_ENTRY -> addEntryForAi(request, storage)
        else -> aiToolError(
            PluginAiToolErrorCodes.TOOL_NOT_FOUND,
            "未知 AI 工具：${request.tool}",
        )
    }

    private fun queryMonthSummaryForAi(
        request: PluginAiToolCallRequest,
        storage: PluginStorage?,
    ): PluginAiToolCallResponse {
        if (storage == null) {
            return aiToolError(PluginAiToolErrorCodes.DENIED, "插件未获得私有存储授权")
        }
        val rawMonth = request.arguments["month"].stringValue()?.trim().orEmpty()
        val month = if (rawMonth.isBlank()) {
            YearMonth.now()
        } else {
            runCatching { YearMonth.parse(rawMonth) }.getOrElse {
                return aiToolError(
                    PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                    "month 必须为 YYYY-MM 格式",
                )
            }
        }
        val entries = readAllEntries(storage).filter { entry ->
            val date = runCatching { LocalDate.parse(entry.occurredOn) }.getOrNull()
                ?: return@filter false
            YearMonth.from(date) == month
        }
        val expenseMinor = entries.filter { it.direction == "expense" }.sumOf { it.amountMinor }
        val incomeMinor = entries.filter { it.direction == "income" }.sumOf { it.amountMinor }
        val balanceMinor = incomeMinor - expenseMinor
        val data = buildJsonObject {
            put("month", month.toString())
            put("currency", "CNY")
            put("expenseMinor", expenseMinor)
            put("incomeMinor", incomeMinor)
            put("balanceMinor", balanceMinor)
            put("entryCount", entries.size)
        }
        val summary = if (entries.isEmpty()) {
            "$month 没有记账记录"
        } else {
            "$month 支出 ${formatMinor(expenseMinor)}，收入 ${formatMinor(incomeMinor)}，" +
                "结余 ${formatSignedMinor(balanceMinor)}，共 ${entries.size} 笔"
        }
        return PluginAiToolCallResponse(
            ok = true,
            result = PluginAiToolResultPayload(summary = summary, data = data),
        )
    }

    private fun searchEntriesForAi(
        request: PluginAiToolCallRequest,
        storage: PluginStorage?,
    ): PluginAiToolCallResponse {
        if (storage == null) {
            return aiToolError(PluginAiToolErrorCodes.DENIED, "插件未获得私有存储授权")
        }
        val query = request.arguments["query"].stringValue()?.trim().orEmpty()
        if (query.isBlank()) {
            return aiToolError(PluginAiToolErrorCodes.INVALID_ARGUMENTS, "query 不能为空")
        }
        if (query.length > AI_QUERY_MAX_LENGTH) {
            return aiToolError(
                PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                "query 最多 $AI_QUERY_MAX_LENGTH 个字",
            )
        }
        val limit = request.arguments["limit"].intValue() ?: AI_LIMIT_DEFAULT
        if (limit !in 1..AI_LIMIT_MAX) {
            return aiToolError(
                PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                "limit 必须在 1..$AI_LIMIT_MAX 之间",
            )
        }

        val matches = readAllEntries(storage)
            .filter { entry ->
                entry.category.contains(query, ignoreCase = true) ||
                    entry.note.contains(query, ignoreCase = true) ||
                    entry.counterparty.contains(query, ignoreCase = true)
            }
            .sortedWith(
                compareByDescending<LedgerEntry> { it.occurredOn }
                    .thenByDescending { it.updatedAt },
            )
        val items = matches.take(limit)
        val data = buildJsonObject {
            put("total", matches.size)
            put("count", items.size)
            put(
                "items",
                buildJsonArray {
                    items.forEach { entry ->
                        add(
                            buildJsonObject {
                                put("id", entry.id)
                                put("occurredOn", entry.occurredOn)
                                put("direction", entry.direction)
                                put("amountMinor", entry.amountMinor)
                                put("currency", entry.currency)
                                put("category", entry.category)
                                if (entry.note.isNotBlank()) {
                                    put("note", entry.note.take(AI_NOTE_PREVIEW_LENGTH))
                                }
                                if (entry.counterparty.isNotBlank()) {
                                    put("counterparty", entry.counterparty)
                                }
                            },
                        )
                    }
                },
            )
        }
        val summary = if (matches.isEmpty()) {
            "没有找到与「$query」相关的记账记录"
        } else {
            buildString {
                append("找到 ${matches.size} 条与「$query」相关的记账记录")
                if (matches.size > items.size) append("，展示前 ${items.size} 条")
            }
        }
        return PluginAiToolCallResponse(
            ok = true,
            result = PluginAiToolResultPayload(
                summary = summary,
                data = data,
                truncated = matches.size > items.size,
            ),
        )
    }

    private fun addEntryForAi(
        request: PluginAiToolCallRequest,
        storage: PluginStorage?,
    ): PluginAiToolCallResponse {
        if (storage == null) {
            return aiToolError(PluginAiToolErrorCodes.DENIED, "插件未获得私有存储授权")
        }
        if (!request.confirmed) {
            return aiToolError(
                PluginAiToolErrorCodes.CONFIRMATION_REQUIRED,
                "写操作需要用户确认",
            )
        }
        readAiToolReceipt(storage, request.requestId)?.let { return it }

        val amountRaw = request.arguments["amount"]
        val amount = (amountRaw as? JsonPrimitive)?.takeIf { !it.isString }?.content
            ?.let { runCatching { BigDecimal(it) }.getOrNull() }
        if (amount == null || amount <= BigDecimal.ZERO) {
            return aiToolError(PluginAiToolErrorCodes.INVALID_ARGUMENTS, "amount 必须大于 0")
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            return aiToolError(
                PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                "amount 最多两位小数",
            )
        }
        val amountMinor = runCatching {
            amount.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact()
        }.getOrElse {
            return aiToolError(PluginAiToolErrorCodes.INVALID_ARGUMENTS, "amount 超出范围")
        }
        val direction = when (request.arguments["direction"].stringValue()?.trim()?.lowercase(Locale.ROOT)) {
            "expense", "支出" -> "expense"
            "income", "收入" -> "income"
            else -> return aiToolError(
                PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                "direction 必须为 expense 或 income",
            )
        }
        val category = request.arguments["category"].stringValue()?.trim().orEmpty()
        if (category.isBlank()) {
            return aiToolError(PluginAiToolErrorCodes.INVALID_ARGUMENTS, "category 不能为空")
        }
        if (category.length > 40) {
            return aiToolError(PluginAiToolErrorCodes.INVALID_ARGUMENTS, "category 最多 40 个字")
        }
        val rawDate = request.arguments["date"].stringValue()?.trim().orEmpty()
        val occurredOn = if (rawDate.isBlank()) {
            LocalDate.now().toString()
        } else {
            runCatching { LocalDate.parse(rawDate) }.getOrElse {
                return aiToolError(
                    PluginAiToolErrorCodes.INVALID_ARGUMENTS,
                    "date 必须为 YYYY-MM-DD 格式",
                )
            }.toString()
        }
        val note = request.arguments["note"].stringValue()?.trim().orEmpty()
        if (note.length > 500) {
            return aiToolError(PluginAiToolErrorCodes.INVALID_ARGUMENTS, "note 最多 500 个字")
        }

        val now = System.currentTimeMillis()
        val entry = LedgerEntry(
            id = UUID.randomUUID().toString(),
            amountMinor = amountMinor,
            direction = direction,
            category = category,
            occurredOn = occurredOn,
            note = note,
            createdAt = now,
            updatedAt = now,
        )
        return try {
            storage.insert(COLLECTION, json.encodeToString(entry), entry.id)
            val response = PluginAiToolCallResponse(
                ok = true,
                result = PluginAiToolResultPayload(
                    summary = "已记一笔${if (direction == "expense") "支出" else "收入"}：" +
                        "$category ${formatMinor(amountMinor)}（$occurredOn）",
                    data = buildJsonObject {
                        put("id", entry.id)
                        put("occurredOn", entry.occurredOn)
                        put("direction", entry.direction)
                        put("amountMinor", entry.amountMinor)
                        put("currency", entry.currency)
                        put("category", entry.category)
                    },
                ),
                refreshSourceIds = listOf(SOURCE_ENTRIES, SOURCE_SUMMARY, SOURCE_INSIGHTS),
            )
            writeAiToolReceipt(storage, request.requestId, response)
            response
        } catch (_: Exception) {
            aiToolError(PluginAiToolErrorCodes.INTERNAL_ERROR, "保存记账记录失败")
        }
    }

    /** 写工具按 requestId 返回 24 小时内的同一结果，避免模型重试造成重复记账。 */
    private fun readAiToolReceipt(
        storage: PluginStorage,
        requestId: String,
    ): PluginAiToolCallResponse? {
        val record = storage.get(AI_RECEIPT_COLLECTION, requestId) ?: return null
        val receipt = runCatching {
            json.decodeFromString<AiToolReceipt>(record.payload)
        }.getOrNull() ?: return null
        if (System.currentTimeMillis() - receipt.createdAt > AI_RECEIPT_TTL_MILLIS) {
            storage.delete(AI_RECEIPT_COLLECTION, requestId)
            return null
        }
        return runCatching {
            json.decodeFromString<PluginAiToolCallResponse>(receipt.responseJson)
        }.getOrNull()
    }

    private fun writeAiToolReceipt(
        storage: PluginStorage,
        requestId: String,
        response: PluginAiToolCallResponse,
    ) {
        val payload = json.encodeToString(
            AiToolReceipt(
                createdAt = System.currentTimeMillis(),
                responseJson = json.encodeToString(response),
            ),
        )
        runCatching {
            if (storage.get(AI_RECEIPT_COLLECTION, requestId) == null) {
                storage.insert(AI_RECEIPT_COLLECTION, payload, requestId)
            } else {
                storage.update(AI_RECEIPT_COLLECTION, requestId, payload)
            }
        }
    }

    @Serializable
    private data class AiToolReceipt(
        val createdAt: Long,
        val responseJson: String,
    )

    private fun aiToolError(code: String, message: String): PluginAiToolCallResponse =
        PluginAiToolCallResponse(
            ok = false,
            error = PluginAiToolErrorPayload(code = code, message = message),
        )

    private fun JsonElement?.stringValue(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.intValue(): Int? =
        (this as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

    private fun save(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params

        val amountMinor = runCatching { parseAmount(params["amount"]) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "金额不合法") }
        var direction = runCatching { parseDirection(params["direction"]) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "收支方向不合法") }
        var category = params["category"]?.trim().orEmpty()
        if (category.isBlank()) return PluginActionResult.Failure("分类不能为空")
        if (category.length > 40) return PluginActionResult.Failure("分类最多 40 个字")
        val categoryEmoji = params["categoryEmoji"]?.trim().orEmpty()
        if (categoryEmoji.length > 8) return PluginActionResult.Failure("分类图标不合法")
        val occurredOn = runCatching { parseDate(params["date"]) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "日期不合法") }
        val note = params["note"]?.trim().orEmpty()
        if (note.length > 500) return PluginActionResult.Failure("备注最多 500 个字")

        var loanKind = normalizeLoanKind(params["loanKind"])
        var counterparty = params["counterparty"]?.trim().orEmpty()
        if (counterparty.length > 40) return PluginActionResult.Failure("对方最多 40 个字")
        var linkId = params["linkId"]?.trim().orEmpty()
        if (category == LOAN_CATEGORY || category == ADVANCE_CATEGORY) {
            if (loanKind == LOAN_ADVANCE) {
                category = ADVANCE_CATEGORY
            } else if (loanKind != LOAN_LEND && loanKind != LOAN_BORROW) {
                if (category == ADVANCE_CATEGORY) {
                    loanKind = LOAN_ADVANCE
                } else {
                    return PluginActionResult.Failure(
                        "请选择类型（借贷方向）：我借出、我借入或我垫付",
                    )
                }
            }
            if (loanKind == LOAN_ADVANCE) {
                if (counterparty.isBlank()) return PluginActionResult.Failure("请填写垫付对象")
            } else if (counterparty.isBlank()) {
                return PluginActionResult.Failure("请填写借贷对方")
            }
            direction = if (loanKind == LOAN_BORROW) "income" else "expense"
            linkId = ""
        } else if (linkId.isNotBlank()) {
            val linked = storage.get(COLLECTION, linkId)?.let { record ->
                runCatching { json.decodeFromString<LedgerEntry>(record.payload) }.getOrNull()
            }
            if (linked == null || !isLinkedRoot(linked)) {
                return PluginActionResult.Failure("关联的账单不存在")
            }
            loanKind = linked.loanKind
            counterparty = linked.counterparty
            category = settlementCategory(loanKind)
            direction = if (loanKind == LOAN_BORROW) "expense" else "income"
        } else if (category == REIMBURSE_CATEGORY) {
            loanKind = LOAN_ADVANCE
            direction = "income"
        } else {
            loanKind = ""
            counterparty = ""
        }

        val now = System.currentTimeMillis()
        val id = params["id"]?.trim().orEmpty()
        return try {
            if (id.isBlank()) {
                val entry = LedgerEntry(
                    id = UUID.randomUUID().toString(),
                    amountMinor = amountMinor,
                    direction = direction,
                    category = category,
                    occurredOn = occurredOn,
                    note = note,
                    createdAt = now,
                    updatedAt = now,
                    loanKind = loanKind,
                    counterparty = counterparty,
                    linkId = linkId,
                )
                storage.transaction {
                    storage.insert(COLLECTION, json.encodeToString(entry), entry.id)
                    maybeSalaryAutoSave(storage, entry, now)
                }
            } else {
                val existing = storage.get(COLLECTION, id)
                    ?: return PluginActionResult.Failure("记录不存在")
                val previous = runCatching {
                    json.decodeFromString<LedgerEntry>(existing.payload)
                }.getOrNull()
                if (readSavingsTransfers(storage).any {
                        it.linkedEntryId == id &&
                            it.source == SAVINGS_SOURCE_SPEND_REDEEM
                    }
                ) {
                    return PluginActionResult.Failure(
                        "该支出与存钱罐核销关联，暂不支持编辑",
                    )
                }
                val entry = LedgerEntry(
                    id = id,
                    amountMinor = amountMinor,
                    currency = previous?.currency ?: "CNY",
                    direction = direction,
                    category = category,
                    occurredOn = occurredOn,
                    note = note,
                    createdAt = previous?.createdAt ?: now,
                    updatedAt = now,
                    loanKind = loanKind,
                    counterparty = counterparty,
                    linkId = linkId,
                )
                if (!storage.update(COLLECTION, id, json.encodeToString(entry))) {
                    return PluginActionResult.Failure("记录不存在")
                }
            }
            runCatching { rememberCategory(storage, category, categoryEmoji) }
            val viewParams = params.filterKeys { it.startsWith("return") }
            val listViewParams = buildMap {
                viewParams["returnPeriod"]?.let { put("period", it) }
                viewParams["returnAnchor"]?.let { put("anchor", it) }
                viewParams["returnQuery"]?.let { put("query", it) }
                viewParams["returnDirection"]?.let { put("direction", it) }
            }
            if (params["mode"] == "continue") {
                PluginActionResult.Navigate(
                    PAGE_EDIT,
                    mapOf(
                        "direction" to if (direction == "income") "收入" else "支出",
                        "category" to category,
                        "date" to today().toString(),
                    ) + viewParams,
                )
            } else {
                when (params["returnTo"]?.trim().orEmpty()) {
                    "loans" -> PluginActionResult.Navigate(PAGE_LOANS)
                    "search" -> PluginActionResult.Navigate(
                        PAGE_SEARCH,
                        params["returnQuery"]?.trim()?.takeIf { it.isNotBlank() }
                            ?.let { mapOf("query" to it) }
                            ?: emptyMap(),
                    )

                    else -> PluginActionResult.Navigate(PAGE_LIST, listParams(listViewParams))
                }
            }
        } catch (error: Exception) {
            PluginActionResult.Failure("保存失败：${error.message ?: "未知错误"}")
        }
    }

    private fun search(context: PluginActionContext): PluginActionResult {
        val query = context.request.params["query"]?.trim().orEmpty()
        if (query.isBlank()) return PluginActionResult.ShowMessage("请输入搜索关键词")
        return PluginActionResult.Navigate(PAGE_SEARCH, mapOf("query" to query))
    }

    private fun setDirection(context: PluginActionContext): PluginActionResult =
        PluginActionResult.Navigate(PAGE_LIST, listParams(context.request.params))

    private fun setBudget(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val raw = context.request.params["amount"]?.trim().orEmpty()
        val clear = runCatching { BigDecimal(raw).signum() == 0 }.getOrDefault(false)
        if (clear) {
            return clearBudgetForMonth(
                storage,
                YearMonth.from(parseAnchor(context.request.params["anchor"])),
            )
        }
        val amount = runCatching { parseAmount(raw) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "预算金额不合法") }
        // 保存月度预算时保留结转开关与分类预算，避免互相覆盖。
        val existing = readBudgetRecord(storage) ?: LedgerBudget(
            amountMinor = 0L,
            updatedAt = System.currentTimeMillis(),
        )
        val month = YearMonth.from(parseAnchor(context.request.params["anchor"]))
        val budget = existing.copy(
            monthlyBudgets = existing.monthlyBudgets + (month.toString() to amount),
            updatedAt = System.currentTimeMillis(),
        )
        return runCatching {
            writeBudget(storage, budget)
            PluginActionResult.Refresh(
                message = "预算已保存",
                clearInputIds = listOf("amount"),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("预算保存失败：${error.message ?: "未知错误"}")
        }
    }

    private fun clearBudget(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val month = YearMonth.from(parseAnchor(context.request.params["anchor"]))
        return clearBudgetForMonth(storage, month)
    }

    /** 只清除指定月份，保留结转开关、分类预算与其他月份。 */
    private fun clearBudgetForMonth(
        storage: PluginStorage,
        month: YearMonth,
    ): PluginActionResult {
        val existing = readBudgetRecord(storage)
            ?: return PluginActionResult.Refresh(
                message = "预算已清除",
                clearInputIds = listOf("amount"),
            )
        return runCatching {
            writeBudget(
                storage,
                existing.copy(
                    monthlyBudgets = existing.monthlyBudgets + (month.toString() to 0L),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            PluginActionResult.Refresh(
                message = "预算已清除",
                clearInputIds = listOf("amount"),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("预算清除失败：${error.message ?: "未知错误"}")
        }
    }

    private fun setBudgetCarry(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val rawMode = context.request.params["mode"]?.trim()?.lowercase(Locale.ROOT)
        val legacyEnabled = context.request.params["carry"]?.trim()?.lowercase(Locale.ROOT)
            ?.let { it in setOf("on", "true", "1") }
        val mode = when {
            rawMode != null && rawMode in CARRY_MODES -> rawMode
            legacyEnabled != null -> if (legacyEnabled) CARRY_POSITIVE else CARRY_OFF
            else -> CARRY_OFF
        }
        val now = System.currentTimeMillis()
        val existing = readBudgetRecord(storage) ?: LedgerBudget(amountMinor = 0L, updatedAt = now)
        return runCatching {
            writeBudget(
                storage,
                existing.copy(
                    carryOver = mode != CARRY_OFF,
                    carryMode = mode,
                    updatedAt = now,
                ),
            )
            PluginActionResult.Refresh(
                message = when (mode) {
                    CARRY_OFF -> "已关闭预算结转"
                    CARRY_POSITIVE -> "已开启结余结转"
                    else -> "已开启双向结转"
                },
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("预算结转设置失败：${error.message ?: "未知错误"}")
        }
    }

    /** 把金额写入从当前月开始的连续月份，作为轻量预算模板。 */
    private fun applyBudgetForward(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val amount = runCatching { parseAmount(params["amount"]) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "预算金额不合法") }
        val months = params["months"]?.trim()?.toIntOrNull()
            ?: return PluginActionResult.Failure("请输入连续月数")
        if (months !in 1..MAX_BUDGET_FORWARD_MONTHS) {
            return PluginActionResult.Failure(
                "连续月数需在 1 到 $MAX_BUDGET_FORWARD_MONTHS 之间",
            )
        }
        val start = YearMonth.from(parseAnchor(params["anchor"]))
        val now = System.currentTimeMillis()
        val existing = readBudgetRecord(storage) ?: LedgerBudget(amountMinor = 0L, updatedAt = now)
        val updated = existing.monthlyBudgets.toMutableMap()
        repeat(months) { offset ->
            updated[start.plusMonths(offset.toLong()).toString()] = amount
        }
        return runCatching {
            writeBudget(
                storage,
                existing.copy(monthlyBudgets = updated, updatedAt = now),
            )
            PluginActionResult.Refresh(
                message = "已应用到 $months 个月",
                clearInputIds = listOf("amount", "months"),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("预算应用失败：${error.message ?: "未知错误"}")
        }
    }

    private fun setCategoryBudget(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val category = context.request.params["category"]?.trim().orEmpty()
        if (category.isBlank()) return PluginActionResult.Failure("分类不能为空")
        if (category.length > 40) return PluginActionResult.Failure("分类最多 40 个字")
        val raw = context.request.params["amount"]?.trim().orEmpty()
        if (runCatching { BigDecimal(raw).signum() == 0 }.getOrDefault(false)) {
            return clearCategoryBudget(storage, category)
        }
        val amount = runCatching { parseAmount(raw) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "预算金额不合法") }
        val now = System.currentTimeMillis()
        val existing = readBudgetRecord(storage) ?: LedgerBudget(amountMinor = 0L, updatedAt = now)
        if (existing.categoryBudgets.size >= MAX_CATEGORY_BUDGETS &&
            category !in existing.categoryBudgets
        ) {
            return PluginActionResult.Failure("最多设置 $MAX_CATEGORY_BUDGETS 个分类预算")
        }
        return runCatching {
            writeBudget(
                storage,
                existing.copy(
                    categoryBudgets = existing.categoryBudgets + (category to amount),
                    updatedAt = now,
                ),
            )
            PluginActionResult.Navigate(PAGE_BUDGET)
        }.getOrElse { error ->
            PluginActionResult.Failure("分类预算保存失败：${error.message ?: "未知错误"}")
        }
    }

    private fun clearCategoryBudget(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val category = context.request.params["category"]?.trim().orEmpty()
        if (category.isBlank()) return PluginActionResult.Failure("分类不能为空")
        return clearCategoryBudget(storage, category)
    }

    private fun clearCategoryBudget(
        storage: PluginStorage,
        category: String,
    ): PluginActionResult {
        val existing = readBudgetRecord(storage)
        if (existing == null || category !in existing.categoryBudgets) {
            return PluginActionResult.Navigate(PAGE_BUDGET)
        }
        return runCatching {
            writeBudget(
                storage,
                existing.copy(
                    categoryBudgets = existing.categoryBudgets - category,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            PluginActionResult.Navigate(PAGE_BUDGET)
        }.getOrElse { error ->
            PluginActionResult.Failure("分类预算移除失败：${error.message ?: "未知错误"}")
        }
    }

    private fun delete(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["id"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少记录 ID")
        val record = storage.get(COLLECTION, id)
            ?: return PluginActionResult.Failure("记录不存在")
        val entry = runCatching { json.decodeFromString<LedgerEntry>(record.payload) }.getOrNull()
            ?: return PluginActionResult.Failure("记录数据损坏")
        if (readSavingsTransfers(storage).any {
                it.linkedEntryId == id && it.source == SAVINGS_SOURCE_SPEND_REDEEM
            }
        ) {
            return PluginActionResult.Failure("该支出由存钱罐核销，请先在存钱罐中处理")
        }
        val trash = LedgerTrashEntry(entry = entry, deletedAt = System.currentTimeMillis())
        val payload = json.encodeToString(trash)
        if (storage.get(TRASH_COLLECTION, id) == null) {
            storage.insert(TRASH_COLLECTION, payload, id)
        } else {
            storage.update(TRASH_COLLECTION, id, payload)
        }
        return if (storage.delete(COLLECTION, id)) {
            PluginActionResult.Refresh(
                message = "已删除记录",
                undoLabel = "撤销",
                undoAction = PluginAction.Host(ACTION_RESTORE, mapOf("id" to id)),
            )
        } else {
            PluginActionResult.Failure("记录不存在")
        }
    }

    /** 复制一条记录：内容保持一致，日期改为今天，并生成新的 id 与时间戳。 */
    private fun copy(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["id"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少记录 ID")
        val record = storage.get(COLLECTION, id)
            ?: return PluginActionResult.Failure("记录不存在")
        val source = runCatching { json.decodeFromString<LedgerEntry>(record.payload) }.getOrNull()
            ?: return PluginActionResult.Failure("记录数据损坏")
        val now = System.currentTimeMillis()
        val duplicate = source.copy(
            id = UUID.randomUUID().toString(),
            occurredOn = today().toString(),
            createdAt = now,
            updatedAt = now,
        )
        return runCatching {
            storage.insert(COLLECTION, json.encodeToString(duplicate), duplicate.id)
            PluginActionResult.Refresh("已复制到今天")
        }.getOrElse { error ->
            PluginActionResult.Failure("复制失败：${error.message ?: "未知错误"}")
        }
    }

    private fun restore(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["id"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少记录 ID")
        val record = storage.get(TRASH_COLLECTION, id)
            ?: return PluginActionResult.Failure("记录不在回收站")
        val trash = runCatching {
            json.decodeFromString<LedgerTrashEntry>(record.payload)
        }.getOrNull() ?: return PluginActionResult.Failure("记录数据损坏")
        val payload = json.encodeToString(trash.entry)
        if (storage.get(COLLECTION, id) == null) {
            storage.insert(COLLECTION, payload, id)
        } else {
            storage.update(COLLECTION, id, payload)
        }
        storage.delete(TRASH_COLLECTION, id)
        return PluginActionResult.Refresh("已恢复记录")
    }

    private fun purgeExpiredTrash(storage: PluginStorage, now: Long) {
        val cutoff = now - TRASH_RETENTION_DAYS * DAY_MILLIS
        storage.readAllRecords(TRASH_COLLECTION).forEach { record ->
            val entry = runCatching {
                json.decodeFromString<LedgerTrashEntry>(record.payload)
            }.getOrNull()
            if (entry == null || entry.deletedAt <= cutoff) {
                storage.delete(TRASH_COLLECTION, record.id)
            }
        }
    }

    private fun setPeriod(context: PluginActionContext): PluginActionResult {
        val mode = parsePeriodMode(context.request.params["period"])
        val anchor = parseAnchor(context.request.params["anchor"])
        return PluginActionResult.Navigate(
            periodPage(context),
            listParams(context.request.params) +
                mapOf("period" to mode, "anchor" to anchor.toString()),
        )
    }

    private fun shiftPeriod(context: PluginActionContext): PluginActionResult {
        val mode = parsePeriodMode(context.request.params["period"])
        val anchor = parseAnchor(context.request.params["anchor"])
        val delta = context.request.params["delta"]
            ?.toIntOrNull()
            ?.coerceIn(-1_000, 1_000)
            ?: 0
        val shifted = when (mode) {
            "day" -> anchor.plusDays(delta.toLong())
            "month" -> anchor.plusMonths(delta.toLong())
            else -> anchor.plusYears(delta.toLong())
        }
        return PluginActionResult.Navigate(
            periodPage(context),
            listParams(context.request.params) +
                mapOf("period" to mode, "anchor" to shifted.toString()),
        )
    }

    /** 统计页点选柱子后进入对应明细：月看当日、年看当月、日看该分类。 */
    private fun drilldown(context: PluginActionContext): PluginActionResult {
        val params = context.request.params
        val mode = parsePeriodMode(params["period"])
        val anchor = parseAnchor(params["anchor"])
        val label = params["barLabel"]?.trim().orEmpty()
        if (label.isBlank()) return PluginActionResult.Success
        return when (mode) {
            "month" -> {
                val day = label.removeSuffix("日").toIntOrNull()
                    ?: return PluginActionResult.Success
                val date = runCatching { YearMonth.from(anchor).atDay(day) }.getOrNull()
                    ?: return PluginActionResult.Success
                PluginActionResult.Navigate(
                    PAGE_LIST,
                    mapOf("period" to "day", "anchor" to date.toString()),
                )
            }

            "year" -> {
                val month = label.removeSuffix("月").toIntOrNull()
                    ?: return PluginActionResult.Success
                val date = runCatching { LocalDate.of(anchor.year, month, 1) }.getOrNull()
                    ?: return PluginActionResult.Success
                PluginActionResult.Navigate(
                    PAGE_LIST,
                    mapOf("period" to "month", "anchor" to date.toString()),
                )
            }

            else -> PluginActionResult.Navigate(
                PAGE_LIST,
                mapOf(
                    "period" to "day",
                    "anchor" to anchor.toString(),
                    "query" to label,
                ),
            )
        }
    }

    /** 统计页与预算页切换周期后停留在当前页，账本页保持在账本页。 */
    private fun periodPage(context: PluginActionContext): String =
        when (context.request.pageId) {
            PAGE_STATS -> PAGE_STATS
            PAGE_BUDGET -> PAGE_BUDGET
            else -> PAGE_LIST
        }

    private fun loadSummary(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val mode = parsePeriodMode(context.request.params["period"])
        val anchor = parseAnchor(context.request.params["anchor"])
        val entries = storage.readAllRecords(COLLECTION)
            .mapNotNull { record ->
                runCatching { json.decodeFromString<LedgerEntry>(record.payload) }.getOrNull()
            }
            .filter { entry ->
                val date = runCatching { LocalDate.parse(entry.occurredOn) }.getOrNull()
                    ?: return@filter false
                when (mode) {
                    "day" -> date == anchor
                    "month" -> YearMonth.from(date) == YearMonth.from(anchor)
                    else -> date.year == anchor.year
                }
            }
        val expenseMinor = entries.filter { it.direction == "expense" }.sumOf { it.amountMinor }
        val incomeMinor = entries.filter { it.direction == "income" }.sumOf { it.amountMinor }
        val expenseLabel = when (mode) {
            "day" -> "当日支出"
            "month" -> "本月支出"
            else -> "本年支出"
        }
        val incomeLabel = when (mode) {
            "day" -> "当日收入"
            "month" -> "本月收入"
            else -> "本年收入"
        }
        return PluginDataResult(
            metrics = listOf(
                PluginMetric(
                    label = expenseLabel,
                    value = formatMinor(expenseMinor),
                    tone = PluginDataTone.NEGATIVE,
                ),
                PluginMetric(
                    label = incomeLabel,
                    value = formatMinor(incomeMinor),
                    tone = PluginDataTone.POSITIVE,
                ),
                PluginMetric(
                    label = "结余",
                    value = formatSignedMinor(incomeMinor - expenseMinor),
                ),
            ),
            periodLabel = formatPeriodLabel(mode, anchor),
            emptyTitle = "当前周期还没有记录",
            emptyMessage = "记一笔支出或收入。",
        )
    }

    private fun loadInsights(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val mode = parsePeriodMode(context.request.params["period"])
        val anchor = parseAnchor(context.request.params["anchor"])
        val entries = readAllEntries(storage)
        val current = entriesInPeriod(entries, mode, anchor)
        val previous = entriesInPeriod(entries, mode, previousAnchor(mode, anchor))
        val expenseEntries = current.filter { it.direction == "expense" }
        val currentExpense = expenseEntries.sumOf { it.amountMinor }
        val previousExpense = previous.filter { it.direction == "expense" }.sumOf { it.amountMinor }

        val comparisonLabel = when (mode) {
            "day" -> "较昨日"
            "month" -> "较上月"
            else -> "较上年"
        }
        val comparison = if (previousExpense > 0L) {
            val pct = (currentExpense.toDouble() - previousExpense) * 100.0 / previousExpense
            PluginMetric(
                label = comparisonLabel,
                value = String.format(Locale.US, "%+.1f%%", pct),
                tone = when {
                    currentExpense > previousExpense -> PluginDataTone.NEGATIVE
                    currentExpense < previousExpense -> PluginDataTone.POSITIVE
                    else -> PluginDataTone.NEUTRAL
                },
            )
        } else {
            PluginMetric(label = comparisonLabel, value = "—")
        }

        val average = when (mode) {
            "day" -> {
                val value = if (expenseEntries.isEmpty()) {
                    "—"
                } else {
                    formatMinor(expenseEntries.sumOf { it.amountMinor } / expenseEntries.size)
                }
                PluginMetric(label = "单笔平均", value = value)
            }

            "month" -> {
                val value = if (expenseEntries.isEmpty()) {
                    "—"
                } else {
                    formatMinor(currentExpense / YearMonth.from(anchor).lengthOfMonth())
                }
                PluginMetric(label = "日均支出", value = value)
            }

            else -> {
                val value = if (expenseEntries.isEmpty()) {
                    "—"
                } else {
                    formatMinor(currentExpense / 12)
                }
                PluginMetric(label = "月均支出", value = value)
            }
        }

        val topCategory = expenseEntries
            .groupBy { it.category }
            .mapValues { (_, items) -> items.sumOf { it.amountMinor } }
            .maxByOrNull { it.value }
        val largest = expenseEntries.maxByOrNull { it.amountMinor }

        return PluginDataResult(
            metrics = listOf(
                comparison,
                average,
                PluginMetric(
                    label = "最大单笔",
                    value = largest?.let { "${it.category} ${formatMinor(it.amountMinor)}" } ?: "—",
                ),
                PluginMetric(
                    label = "Top 分类",
                    value = topCategory?.let { (category, amount) ->
                        "$category ${formatMinor(amount)}"
                    } ?: "—",
                ),
            ),
            emptyTitle = "暂无支出数据",
            emptyMessage = "记录支出后这里会显示月度洞察。",
        )
    }

    private fun loadBudget(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val mode = parsePeriodMode(context.request.params["period"])
        val anchor = parseAnchor(context.request.params["anchor"])
        val entries = readAllEntries(storage)
        val periodEntries = entriesInPeriod(entries, mode, anchor)
        val expenseMinor = periodEntries
            .filter { it.direction == "expense" }
            .sumOf { it.amountMinor }
        val record = readBudgetRecord(storage)
        val months = readSavingsMonths(storage)
        val month = YearMonth.from(anchor)
        val monthBudget = budgetForMonth(record, month)
        val carryMinor = if (record != null) {
            budgetCarryMinor(entries, record, anchor, months)
        } else {
            0L
        }
        val availableMinor = monthBudget + carryMinor
        val metrics = if (monthBudget <= 0L) {
            listOf(PluginMetric(label = "本月预算", value = "未设置"))
        } else {
            val remaining = availableMinor - expenseMinor
            val usedRatio = if (availableMinor > 0L) {
                (expenseMinor.toFloat() / availableMinor).coerceIn(0f, 1f)
            } else {
                1f
            }
            val today = today()
            val dailyAvailable = if (
                mode == "month" && YearMonth.from(anchor) == YearMonth.from(today)
            ) {
                val daysLeft = (today.lengthOfMonth() - today.dayOfMonth + 1).coerceAtLeast(1)
                remaining.coerceAtLeast(0L) / daysLeft
            } else {
                null
            }
            buildList {
                add(
                    PluginMetric(
                        label = "预算剩余",
                        value = formatSignedMinor(remaining),
                        // ratio 供主页小组件的单色进度条使用；consumedRatio 让页面显示红绿双色。
                        ratio = usedRatio,
                        consumedRatio = usedRatio,
                        tone = if (remaining < 0L) {
                            PluginDataTone.NEGATIVE
                        } else {
                            PluginDataTone.POSITIVE
                        },
                    ),
                )
                dailyAvailable?.let { daily ->
                    add(
                        PluginMetric(
                            label = "今日还可花",
                            value = formatMinor(daily),
                            tone = if (remaining <= 0L) {
                                PluginDataTone.NEGATIVE
                            } else {
                                PluginDataTone.NEUTRAL
                            },
                        ),
                    )
                }
                add(PluginMetric(label = "当月已用", value = formatMinor(expenseMinor)))
                add(PluginMetric(label = "当月预算", value = formatMinor(monthBudget)))
            }
        }

        val carryMode = effectiveCarryMode(record)
        val items = buildList {
            addAll(buildBudgetSavingsItems(storage, anchor, entries, record, months))
            add(
                PluginDataItem(
                    id = "budget-carry",
                    title = "预算结转",
                    subtitle = when (carryMode) {
                        CARRY_POSITIVE ->
                            "上月结余 ${formatSignedMinor(carryMinor)} · 仅结转结余 · 点击切换"

                        CARRY_BOTH ->
                            "上月差额 ${formatSignedMinor(carryMinor)} · 结余与超支都结转 · 点击切换"

                        else -> "各月预算独立 · 点击切换"
                    },
                    trailing = when (carryMode) {
                        CARRY_POSITIVE -> "仅结余"
                        CARRY_BOTH -> "双向"
                        else -> "已关闭"
                    },
                    leadingText = "🔄",
                    groupTitle = "预算设置",
                    badge = when (carryMode) {
                        CARRY_POSITIVE -> "仅结余"
                        CARRY_BOTH -> "双向"
                        else -> "已关闭"
                    },
                    tone = when {
                        carryMode == CARRY_OFF -> PluginDataTone.NEUTRAL
                        carryMinor < 0L -> PluginDataTone.NEGATIVE
                        else -> PluginDataTone.POSITIVE
                    },
                    clickAction = PluginAction.Host(
                        actionId = ACTION_SET_BUDGET_CARRY,
                        params = mapOf("mode" to nextCarryMode(carryMode)),
                    ),
                ),
            )
            record?.categoryBudgets.orEmpty()
                .entries
                .sortedBy { it.key }
                .take(MAX_CATEGORY_BUDGETS)
                .forEach { (category, limit) ->
                    val used = periodEntries
                        .filter { it.direction == "expense" && it.category == category }
                        .sumOf { it.amountMinor }
                    val categoryRemaining = limit - used
                    add(
                        PluginDataItem(
                            id = "budget-category-$category",
                            title = category,
                            subtitle = "已用 ${formatMinor(used)} · 预算 ${formatMinor(limit)}",
                            trailing = if (categoryRemaining >= 0L) {
                                "剩余 ${formatMinor(categoryRemaining)}"
                            } else {
                                "超支 ${formatMinor(-categoryRemaining)}"
                            },
                            leadingText = categoryEmoji(category),
                            groupTitle = "分类预算",
                            badge = if (categoryRemaining < 0L) "超支" else "正常",
                            progress = if (limit > 0L) {
                                (used.toFloat() / limit.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            },
                            progressLabel = "已用 ${formatMinor(used)} / ${formatMinor(limit)}",
                            tone = if (categoryRemaining < 0L) {
                                PluginDataTone.NEGATIVE
                            } else {
                                PluginDataTone.POSITIVE
                            },
                            clickAction = PluginAction.Navigate(
                                PAGE_BUDGET_CATEGORY,
                                mapOf(
                                    "category" to category,
                                    "amount" to plainAmount(limit),
                                ),
                            ),
                        ),
                    )
                }
        }
        return PluginDataResult(
            items = items,
            metrics = metrics,
            periodLabel = formatPeriodLabel(mode, anchor),
            emptyTitle = "未设置预算",
            emptyMessage = "设置每月预算后，这里会显示剩余进度。",
        )
    }

    private fun searchAll(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val query = context.request.params["query"]?.trim().orEmpty()
        if (query.isBlank()) {
            return PluginDataResult(
                emptyTitle = "输入关键词",
                emptyMessage = "搜索分类或备注。",
            )
        }
        val limit = (context.request.params["limit"]?.toIntOrNull() ?: 20).coerceIn(1, 20)
        val emojiByCategory = categoryEmojiMap(storage)
        val fromSearchPage = context.request.pageId == PAGE_SEARCH
        val items = readAllEntries(storage)
            .filter { entry ->
                entry.category.contains(query, ignoreCase = true) ||
                    entry.note.contains(query, ignoreCase = true) ||
                    entry.counterparty.contains(query, ignoreCase = true)
            }
            .sortedWith(
                compareByDescending<LedgerEntry> { it.occurredOn }
                    .thenByDescending { it.updatedAt },
            )
            .take(limit)
            .map { entry ->
                val returnParams = if (fromSearchPage) {
                    mapOf("returnTo" to "search", "returnQuery" to query)
                } else {
                    emptyMap()
                }
                val params = editParams(entry, returnParams, emojiByCategory)
                PluginDataItem(
                    id = entry.id,
                    title = entry.category,
                    subtitle = entry.occurredOn +
                        entry.note.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                    trailing = formatAmount(entry),
                    leadingText = emojiByCategory[entry.category] ?: categoryEmoji(entry.category),
                    tone = if (entry.direction == "income") {
                        PluginDataTone.POSITIVE
                    } else {
                        PluginDataTone.NEGATIVE
                    },
                    titleMaxLines = 1,
                    subtitleMaxLines = 1,
                    clickAction = PluginAction.Navigate(PAGE_EDIT, params),
                    actions = listOf(
                        PluginDataAction(
                            label = "编辑",
                            action = PluginAction.Navigate(PAGE_EDIT, params),
                        ),
                    ),
                )
            }
        return PluginDataResult(
            items = items,
            emptyTitle = "没有匹配的记录",
            emptyMessage = "尝试更换关键词。",
        )
    }

    private fun readAllEntries(storage: PluginStorage): List<LedgerEntry> =
        storage.readAllRecords(COLLECTION).mapNotNull { record ->
            runCatching { json.decodeFromString<LedgerEntry>(record.payload) }.getOrNull()
        }

    private fun readCategoryRegistry(storage: PluginStorage): LedgerCategoryRegistry {
        val record = storage.get(CATEGORY_COLLECTION, CATEGORY_ID) ?: return LedgerCategoryRegistry()
        return runCatching {
            json.decodeFromString<LedgerCategoryRegistry>(record.payload)
        }.getOrDefault(LedgerCategoryRegistry())
    }

    private fun writeCategoryRegistry(storage: PluginStorage, registry: LedgerCategoryRegistry) {
        val payload = json.encodeToString(registry)
        if (storage.get(CATEGORY_COLLECTION, CATEGORY_ID) == null) {
            storage.insert(CATEGORY_COLLECTION, payload, CATEGORY_ID)
        } else {
            storage.update(CATEGORY_COLLECTION, CATEGORY_ID, payload)
        }
    }

    /** 默认分类与用户自定义分类的 Emoji；自定义设置优先。 */
    private fun categoryEmojiMap(storage: PluginStorage): Map<String, String> =
        DEFAULT_CATEGORY_EMOJIS + readCategoryRegistry(storage).emojiByCategory

    /** 保存记录时顺带记住分类图标；未选图标时保留已有图标或使用默认值。 */
    private fun rememberCategory(storage: PluginStorage, category: String, emoji: String) {
        val registry = readCategoryRegistry(storage)
        val resolved = emoji.ifBlank {
            registry.emojiByCategory[category]
                ?: DEFAULT_CATEGORY_EMOJIS[category]
                ?: categoryEmoji(category)
        }
        if (emoji.isBlank() && category in DEFAULT_CATEGORY_EMOJIS &&
            category !in registry.hiddenCategories
        ) {
            return
        }
        if (registry.emojiByCategory[category] == resolved &&
            category !in registry.hiddenCategories
        ) {
            return
        }
        writeCategoryRegistry(
            storage,
            registry.copy(
                emojiByCategory = registry.emojiByCategory + (category to resolved),
                hiddenCategories = registry.hiddenCategories - category,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /**
     * 分类列表。分类选择页的条目带整行导航动作，末尾为“新建类型”；
     * 编辑页网格的分类条目不带动作，末尾为“自定义”新建入口。
     */
    private data class CategorySnapshot(
        val names: List<String>,
        val emojiByCategory: Map<String, String>,
        val usage: Map<String, Int>,
    )

    /** 汇总默认分类、自定义分类与历史记录中的分类，并过滤已删除项。 */
    private fun categorySnapshot(storage: PluginStorage): CategorySnapshot {
        val registry = readCategoryRegistry(storage)
        val entries = readAllEntries(storage)
        val usage = entries.groupingBy { it.category }.eachCount()
        val defaultOrder = DEFAULT_CATEGORY_EMOJIS.keys
            .withIndex()
            .associate { it.value to it.index }
        val names = (DEFAULT_CATEGORY_EMOJIS.keys +
            registry.emojiByCategory.keys +
            entries.map { it.category })
            .filter { it.isNotBlank() && it !in registry.hiddenCategories }
            .distinct()
            .sortedWith(
                compareByDescending<String> { usage[it] ?: 0 }
                    .thenBy { defaultOrder[it] ?: Int.MAX_VALUE }
                    .thenBy { it },
            )
            .take(MAX_CATEGORY_OPTIONS)
        return CategorySnapshot(
            names = names,
            emojiByCategory = DEFAULT_CATEGORY_EMOJIS + registry.emojiByCategory,
            usage = usage,
        )
    }

    private fun loadCategories(
        context: PluginPageDataContext,
        includeCreate: Boolean = true,
    ): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val snapshot = categorySnapshot(storage)
        val selectable = snapshot.names.map { name ->
            val emoji = snapshot.emojiByCategory[name] ?: categoryEmoji(name)
            PluginDataItem(
                id = "category-$name",
                title = name,
                subtitle = "已记 ${snapshot.usage[name] ?: 0} 笔",
                leadingText = emoji,
                // 分类选择页依赖整行点击回填；编辑页网格点击本身就是选中，不需要动作。
                clickAction = if (includeCreate) {
                    PluginAction.Navigate(
                        PAGE_EDIT,
                        mapOf("category" to name, "categoryEmoji" to emoji),
                    )
                } else {
                    null
                },
            )
        }
        val items = selectable + PluginDataItem(
            id = "category-new",
            title = if (includeCreate) "新建类型" else "自定义",
            subtitle = "填写类型名并选择图标",
            leadingText = "➕",
            clickAction = PluginAction.Navigate(PAGE_CATEGORY_NEW, emptyMap()),
        )
        return PluginDataResult(
            items = items,
            emptyTitle = "暂无分类",
            emptyMessage = "点击“管理分类”新建或整理分类。",
        )
    }

    /** 分类管理列表：点击编辑名称与图标，三点菜单或左滑删除。 */
    private fun loadCategoryManage(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val snapshot = categorySnapshot(storage)
        val items = snapshot.names.map { name ->
            val emoji = snapshot.emojiByCategory[name] ?: categoryEmoji(name)
            val deleteAction = PluginAction.Host(
                actionId = ACTION_DELETE_CATEGORY,
                params = mapOf("name" to name),
                confirm = PluginConfirmDialog(
                    title = "删除分类",
                    message = "删除「$name」后，历史记录仍保留，但新建记账时不再显示该分类。",
                    confirmLabel = "删除",
                ),
            )
            PluginDataItem(
                id = "manage-$name",
                title = name,
                subtitle = "已记 ${snapshot.usage[name] ?: 0} 笔",
                leadingText = emoji,
                clickAction = PluginAction.Navigate(
                    PAGE_CATEGORY_EDIT,
                    mapOf("oldName" to name, "name" to name, "icon" to emoji),
                ),
                actions = listOf(PluginDataAction(label = "删除", action = deleteAction)),
                actionsInMenu = true,
                swipeLeftAction = PluginDataAction(label = "删除", action = deleteAction),
            )
        }
        return PluginDataResult(
            items = items,
            emptyTitle = "暂无分类",
            emptyMessage = "点击下方“新建分类”添加一个分类。",
        )
    }

    private fun createCategory(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val name = context.request.params["name"]?.trim().orEmpty()
        if (name.isBlank()) return PluginActionResult.Failure("类型名称不能为空")
        if (name.length > 40) return PluginActionResult.Failure("类型名称最多 40 个字")
        val icon = context.request.params["icon"]?.trim().orEmpty()
        if (icon.length > 8) return PluginActionResult.Failure("类型图标不合法")
        val registry = readCategoryRegistry(storage)
        val resolved = icon.ifBlank {
            registry.emojiByCategory[name]
                ?: DEFAULT_CATEGORY_EMOJIS[name]
                ?: categoryEmoji(name)
        }
        writeCategoryRegistry(
            storage,
            registry.copy(
                emojiByCategory = registry.emojiByCategory + (name to resolved),
                hiddenCategories = registry.hiddenCategories - name,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        val draft = context.request.params.filterKeys { it != "name" && it != "icon" }
        return PluginActionResult.Navigate(
            PAGE_EDIT,
            draft + mapOf("category" to name, "categoryEmoji" to resolved),
        )
    }

    /** 编辑分类：可改名和换图标；改名时迁移历史记录、分类预算与注册表。 */
    private fun editCategory(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val oldName = context.request.params["oldName"]?.trim().orEmpty()
        if (oldName.isBlank()) return PluginActionResult.Failure("缺少原分类名称")
        val name = context.request.params["name"]?.trim().orEmpty()
        if (name.isBlank()) return PluginActionResult.Failure("类型名称不能为空")
        if (name.length > 40) return PluginActionResult.Failure("类型名称最多 40 个字")
        val icon = context.request.params["icon"]?.trim().orEmpty()
        if (icon.length > 8) return PluginActionResult.Failure("类型图标不合法")

        val registry = readCategoryRegistry(storage)
        val snapshot = categorySnapshot(storage)
        val oldEmoji = snapshot.emojiByCategory[oldName] ?: categoryEmoji(oldName)
        val resolved = icon.ifBlank { oldEmoji }

        if (name != oldName) {
            if (oldName == LOAN_CATEGORY || oldName == REPAY_CATEGORY ||
                oldName == ADVANCE_CATEGORY || oldName == REIMBURSE_CATEGORY
            ) {
                return PluginActionResult.Failure("关联账单分类不能改名")
            }
            if (snapshot.names.contains(name) || name in registry.emojiByCategory) {
                return PluginActionResult.Failure("分类「$name」已存在")
            }
            readAllEntries(storage)
                .filter { it.category == oldName }
                .forEach { entry ->
                    storage.update(
                        COLLECTION,
                        entry.id,
                        json.encodeToString(entry.copy(category = name)),
                    )
                }
            migrateCategoryBudget(storage, oldName, name)
        }

        val emojiMap = registry.emojiByCategory.toMutableMap().apply {
            remove(oldName)
            put(name, resolved)
        }
        val hidden = registry.hiddenCategories.toMutableSet().apply {
            remove(name)
            // 改名默认分类时隐藏旧名，避免默认分类再次出现。
            if (name != oldName && oldName in DEFAULT_CATEGORY_EMOJIS) add(oldName)
        }
        writeCategoryRegistry(
            storage,
            registry.copy(
                emojiByCategory = emojiMap,
                hiddenCategories = hidden,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        return PluginActionResult.Navigate(PAGE_CATEGORY_MANAGE, emptyMap())
    }

    /** 删除分类只隐藏入口，历史记录保留；重新记账时会自动恢复该分类。 */
    private fun deleteCategory(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val name = context.request.params["name"]?.trim().orEmpty()
        if (name.isBlank()) return PluginActionResult.Failure("缺少分类名称")
        if (name == LOAN_CATEGORY || name == REPAY_CATEGORY ||
            name == ADVANCE_CATEGORY || name == REIMBURSE_CATEGORY
        ) {
            return PluginActionResult.Failure("关联账单分类不能删除")
        }
        val registry = readCategoryRegistry(storage)
        val emoji = (DEFAULT_CATEGORY_EMOJIS + registry.emojiByCategory)[name]
            ?: categoryEmoji(name)
        writeCategoryRegistry(
            storage,
            registry.copy(
                emojiByCategory = registry.emojiByCategory - name,
                hiddenCategories = registry.hiddenCategories + name,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        removeCategoryBudget(storage, name)
        return PluginActionResult.Refresh(
            message = "已删除分类「$name」",
            undoLabel = "撤销",
            undoAction = PluginAction.Host(
                ACTION_RESTORE_CATEGORY,
                mapOf("name" to name, "emoji" to emoji),
            ),
        )
    }

    private fun restoreCategory(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val name = context.request.params["name"]?.trim().orEmpty()
        if (name.isBlank()) return PluginActionResult.Failure("缺少分类名称")
        val emoji = context.request.params["emoji"]?.trim().orEmpty()
        val registry = readCategoryRegistry(storage)
        writeCategoryRegistry(
            storage,
            registry.copy(
                emojiByCategory = if (emoji.isBlank()) {
                    registry.emojiByCategory
                } else {
                    registry.emojiByCategory + (name to emoji)
                },
                hiddenCategories = registry.hiddenCategories - name,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        return PluginActionResult.Refresh(message = "已恢复分类「$name」")
    }

    private fun migrateCategoryBudget(storage: PluginStorage, oldName: String, newName: String) {
        val budget = readBudgetRecord(storage) ?: return
        val limit = budget.categoryBudgets[oldName] ?: return
        writeBudget(
            storage,
            budget.copy(
                categoryBudgets = budget.categoryBudgets - oldName + (newName to limit),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private fun removeCategoryBudget(storage: PluginStorage, name: String) {
        val budget = readBudgetRecord(storage) ?: return
        if (name !in budget.categoryBudgets) return
        writeBudget(
            storage,
            budget.copy(
                categoryBudgets = budget.categoryBudgets - name,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private data class LoanSummary(
        val loan: LedgerEntry,
        val paidMinor: Long,
        val remainingMinor: Long,
    )

    private fun isLinkedRoot(entry: LedgerEntry): Boolean =
        entry.linkId.isBlank() && entry.loanKind.isNotBlank() &&
            (entry.category == LOAN_CATEGORY || entry.category == ADVANCE_CATEGORY)

    private fun settlementCategory(loanKind: String): String =
        if (loanKind == LOAN_ADVANCE) REIMBURSE_CATEGORY else REPAY_CATEGORY

    private fun settlementEmoji(loanKind: String): String =
        if (loanKind == LOAN_ADVANCE) "📮" else "🔁"

    private fun loanSummaries(entries: List<LedgerEntry>): List<LoanSummary> {
        val loanEntries = entries.filter { isLinkedRoot(it) }
        val loanIds = loanEntries.map { it.id }.toSet()
        val repaymentsByLoan = entries
            .filter { it.linkId.isNotBlank() && it.linkId in loanIds }
            .groupBy { it.linkId }
        return loanEntries.map { loan ->
            val paid = repaymentsByLoan[loan.id].orEmpty().sumOf { it.amountMinor }
            LoanSummary(
                loan = loan,
                paidMinor = paid,
                remainingMinor = (loan.amountMinor - paid).coerceAtLeast(0L),
            )
        }
    }

    private fun loadLoans(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val entries = readAllEntries(storage)
        val emojiByCategory = categoryEmojiMap(storage)
        val summaries = loanSummaries(entries)
        val loanIds = summaries.map { it.loan.id }.toSet()
        val outstandingLend = summaries
            .filter { it.loan.loanKind == LOAN_LEND && it.remainingMinor > 0L }
        val outstandingAdvance = summaries
            .filter { it.loan.loanKind == LOAN_ADVANCE && it.remainingMinor > 0L }
        val outstandingBorrow = summaries
            .filter { it.loan.loanKind == LOAN_BORROW && it.remainingMinor > 0L }
        val settled = summaries.filter { it.remainingMinor <= 0L }
        val unlinkedSettlements = entries.filter { entry ->
            (entry.category == REPAY_CATEGORY || entry.category == REIMBURSE_CATEGORY) &&
                (entry.linkId.isBlank() || entry.linkId !in loanIds)
        }

        val items = buildList {
            fun addLoans(group: String, list: List<LoanSummary>) {
                val total = list.sumOf { it.remainingMinor }
                list.sortedByDescending { it.loan.occurredOn }
                    .forEachIndexed { index, summary ->
                        add(
                            loanDataItem(
                                summary = summary,
                                groupTitle = group,
                                groupTotal = if (index == 0) formatMinor(total) else "",
                                emojiByCategory = emojiByCategory,
                            ),
                        )
                    }
            }
            addLoans("待收回", outstandingLend)
            addLoans("待报销", outstandingAdvance)
            addLoans("待归还", outstandingBorrow)
            unlinkedSettlements
                .sortedWith(
                    compareByDescending<LedgerEntry> { it.occurredOn }
                        .thenByDescending { it.updatedAt },
                )
                .forEach { entry ->
                    add(unlinkedRepaymentItem(entry, emojiByCategory))
                }
            settled.sortedByDescending { it.loan.occurredOn }.forEachIndexed { index, summary ->
                add(
                    loanDataItem(
                        summary = summary,
                        groupTitle = "已结清",
                        groupTotal = if (index == 0) "${settled.size} 笔" else "",
                        emojiByCategory = emojiByCategory,
                    ),
                )
            }
        }.take(PluginDataLimits.MAX_ITEMS)

        return PluginDataResult(
            items = items,
            metrics = listOf(
                PluginMetric(
                    label = "待收回",
                    value = formatMinor(outstandingLend.sumOf { it.remainingMinor }),
                    tone = PluginDataTone.POSITIVE,
                ),
                PluginMetric(
                    label = "待报销",
                    value = formatMinor(outstandingAdvance.sumOf { it.remainingMinor }),
                    tone = PluginDataTone.POSITIVE,
                ),
                PluginMetric(
                    label = "待归还",
                    value = formatMinor(outstandingBorrow.sumOf { it.remainingMinor }),
                    tone = PluginDataTone.NEGATIVE,
                ),
                PluginMetric(
                    label = "未结清",
                    value = "${outstandingLend.size + outstandingAdvance.size + outstandingBorrow.size} 笔",
                ),
            ),
            emptyTitle = "还没有关联账单",
            emptyMessage = "用上方按钮记录一笔借出、借入或垫付，收款、还款或报销会自动冲减余额。",
        )
    }

    private fun loanKindLabel(kind: String): String = when (kind) {
        LOAN_LEND -> "借出"
        LOAN_BORROW -> "借入"
        LOAN_ADVANCE -> "垫付"
        else -> "关联"
    }

    private fun settlementVerb(kind: String): String = when (kind) {
        LOAN_LEND -> "收款"
        LOAN_BORROW -> "还款"
        LOAN_ADVANCE -> "报销"
        else -> "核销"
    }

    private fun pendingLabel(kind: String): String = when (kind) {
        LOAN_LEND -> "待收"
        LOAN_BORROW -> "待还"
        LOAN_ADVANCE -> "待报销"
        else -> "待结清"
    }

    private fun loanDataItem(
        summary: LoanSummary,
        groupTitle: String,
        groupTotal: String,
        emojiByCategory: Map<String, String>,
    ): PluginDataItem {
        val loan = summary.loan
        val kind = loan.loanKind
        val name = loan.counterparty.ifBlank { "未填写对方" }
        val title = when (kind) {
            LOAN_LEND -> "借给 $name"
            LOAN_BORROW -> "向 $name 借"
            LOAN_ADVANCE -> "为 $name 垫付"
            else -> name
        }
        val subtitle = buildString {
            append(loan.occurredOn)
            append(" · ")
            append(loanKindLabel(kind))
            append(" ")
            append(formatMinor(loan.amountMinor))
            if (summary.paidMinor > 0L) {
                append(" · 已")
                append(settlementVerb(kind))
                append(" ")
                append(formatMinor(summary.paidMinor))
            }
            if (summary.remainingMinor > 0L) {
                append(" · 剩余 ")
                append(formatMinor(summary.remainingMinor))
            }
        }
        val outstanding = summary.remainingMinor > 0L
        return PluginDataItem(
            id = loan.id,
            title = title,
            subtitle = subtitle,
            trailing = if (outstanding) {
                pendingLabel(kind) + " " + formatMinor(summary.remainingMinor)
            } else {
                "已结清"
            },
            leadingText = when (kind) {
                LOAN_LEND -> "💸"
                LOAN_BORROW -> "📥"
                LOAN_ADVANCE -> "🧾"
                else -> "🔗"
            },
            groupTitle = groupTitle,
            groupTotal = groupTotal,
            tone = when {
                !outstanding -> PluginDataTone.NEUTRAL
                kind == LOAN_BORROW -> PluginDataTone.NEGATIVE
                else -> PluginDataTone.POSITIVE
            },
            clickAction = PluginAction.Navigate(
                PAGE_EDIT,
                editParams(loan, emptyMap(), emojiByCategory),
            ),
            actions = if (outstanding) {
                listOf(
                    PluginDataAction(
                        label = "记" + settlementVerb(kind),
                        action = PluginAction.Navigate(
                            PAGE_EDIT,
                            repaymentPrefill(loan, summary.remainingMinor, emojiByCategory),
                        ),
                    ),
                )
            } else {
                emptyList()
            },
        )
    }

    private fun unlinkedRepaymentItem(
        entry: LedgerEntry,
        emojiByCategory: Map<String, String>,
    ): PluginDataItem = PluginDataItem(
        id = entry.id,
        title = entry.category,
        subtitle = entry.occurredOn + " · " +
            (entry.note.ifBlank { "未关联账单" }),
        trailing = formatAmount(entry),
        leadingText = emojiByCategory[entry.category] ?: settlementEmoji(entry.loanKind),
        groupTitle = if (entry.category == REIMBURSE_CATEGORY) {
            "未关联的报销"
        } else {
            "未关联的还款"
        },
        tone = if (entry.direction == "income") {
            PluginDataTone.POSITIVE
        } else {
            PluginDataTone.NEGATIVE
        },
        clickAction = PluginAction.Navigate(
            PAGE_EDIT,
            editParams(entry, emptyMap(), emojiByCategory),
        ),
        actions = listOf(
            PluginDataAction(
                label = "关联账单",
                action = PluginAction.Navigate(
                    PAGE_LOAN_MATCH,
                    mapOf("repaymentId" to entry.id),
                ),
            ),
        ),
    )

    private fun repaymentPrefill(
        loan: LedgerEntry,
        remainingMinor: Long,
        emojiByCategory: Map<String, String> = emptyMap(),
    ): Map<String, String> = buildMap {
        val settlement = settlementCategory(loan.loanKind)
        put("amount", plainAmount(remainingMinor))
        put("direction", if (loan.loanKind == LOAN_BORROW) "支出" else "收入")
        put("category", settlement)
        put("categoryEmoji", emojiByCategory[settlement] ?: settlementEmoji(loan.loanKind))
        put("loanKind", loan.loanKind)
        put("counterparty", loan.counterparty)
        put("linkId", loan.id)
        put("date", today().toString())
        put("returnTo", "loans")
    }

    private fun loadLoanOptions(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        val repaymentId = context.request.params["repaymentId"]?.trim().orEmpty()
        if (repaymentId.isBlank()) {
            return PluginDataResult(
                emptyTitle = "请从关联账单进入",
                emptyMessage = "在未关联的还款或报销上点“关联账单”后再选择。",
            )
        }
        val items = loanSummaries(readAllEntries(storage))
            .filter { it.remainingMinor > 0L }
            .sortedByDescending { it.loan.occurredOn }
            .map { summary ->
                val loan = summary.loan
                val name = loan.counterparty.ifBlank { "未填写对方" }
                PluginDataItem(
                    id = loan.id,
                    title = when (loan.loanKind) {
                        LOAN_LEND -> "借给 $name"
                        LOAN_BORROW -> "向 $name 借"
                        LOAN_ADVANCE -> "为 $name 垫付"
                        else -> name
                    },
                    subtitle = "${loan.occurredOn} · " +
                        loanKindLabel(loan.loanKind) + " " +
                        formatMinor(loan.amountMinor),
                    trailing = "剩余 " + formatMinor(summary.remainingMinor),
                    leadingText = when (loan.loanKind) {
                        LOAN_LEND -> "💸"
                        LOAN_BORROW -> "📥"
                        LOAN_ADVANCE -> "🧾"
                        else -> "🔗"
                    },
                    tone = if (loan.loanKind == LOAN_BORROW) {
                        PluginDataTone.NEGATIVE
                    } else {
                        PluginDataTone.POSITIVE
                    },
                    clickAction = PluginAction.Host(
                        ACTION_LINK_REPAYMENT,
                        mapOf("repaymentId" to repaymentId, "loanId" to loan.id),
                    ),
                )
            }
        return PluginDataResult(
            items = items,
            emptyTitle = "没有可关联的账单",
            emptyMessage = "先在关联账单记录一笔借出、借入或垫付，再来关联这笔流水。",
        )
    }

    private fun linkRepayment(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val repaymentId = context.request.params["repaymentId"]?.trim().orEmpty()
        val loanId = context.request.params["loanId"]?.trim().orEmpty()
        if (repaymentId.isBlank() || loanId.isBlank()) {
            return PluginActionResult.Failure("缺少核销或关联账单记录")
        }
        val repaymentRecord = storage.get(COLLECTION, repaymentId)
            ?: return PluginActionResult.Failure("核销记录不存在")
        val repayment = runCatching {
            json.decodeFromString<LedgerEntry>(repaymentRecord.payload)
        }.getOrNull() ?: return PluginActionResult.Failure("核销记录数据损坏")
        val loanRecord = storage.get(COLLECTION, loanId)
            ?: return PluginActionResult.Failure("关联账单不存在")
        val loan = runCatching {
            json.decodeFromString<LedgerEntry>(loanRecord.payload)
        }.getOrNull() ?: return PluginActionResult.Failure("关联账单数据损坏")
        if (!isLinkedRoot(loan)) {
            return PluginActionResult.Failure("只能关联到借出、借入或垫付账单")
        }
        val updated = repayment.copy(
            category = settlementCategory(loan.loanKind),
            direction = if (loan.loanKind == LOAN_BORROW) "expense" else "income",
            loanKind = loan.loanKind,
            counterparty = loan.counterparty,
            linkId = loan.id,
            updatedAt = System.currentTimeMillis(),
        )
        return if (storage.update(COLLECTION, repaymentId, json.encodeToString(updated))) {
            PluginActionResult.Navigate(PAGE_LOANS)
        } else {
            PluginActionResult.Failure("关联失败，请稍后重试")
        }
    }

    private fun normalizeLoanKind(raw: String?): String =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            LOAN_LEND, "我借出", "借出" -> LOAN_LEND
            LOAN_BORROW, "我借入", "借入" -> LOAN_BORROW
            LOAN_ADVANCE, "我垫付", "垫付" -> LOAN_ADVANCE
            else -> ""
        }

    // ---- 自动续费订单 ----

    private fun readSubscriptions(storage: PluginStorage): List<SubscriptionOrder> =
        storage.readAllRecords(SUBSCRIPTION_COLLECTION).mapNotNull { record ->
            runCatching { json.decodeFromString<SubscriptionOrder>(record.payload) }.getOrNull()
        }

    private fun normalizeCycle(raw: String?): String =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            CYCLE_WEEKLY, "每周", "周" -> CYCLE_WEEKLY
            CYCLE_MONTHLY, "每月", "月" -> CYCLE_MONTHLY
            CYCLE_QUARTERLY, "每季度", "每季", "季度", "季" -> CYCLE_QUARTERLY
            CYCLE_YEARLY, "每年", "年" -> CYCLE_YEARLY
            else -> ""
        }

    private fun cycleLabel(cycle: String): String = when (cycle) {
        CYCLE_WEEKLY -> "每周"
        CYCLE_QUARTERLY -> "每季度"
        CYCLE_YEARLY -> "每年"
        else -> "每月"
    }

    private fun normalizeNotifyTime(raw: String?): String? {
        val input = raw?.trim().orEmpty().ifEmpty { "09:00" }
        if (!NOTIFY_TIME_PATTERN.matches(input)) return null
        val time = runCatching { LocalTime.parse(input) }.getOrNull() ?: return null
        return "%02d:%02d".format(time.hour, time.minute)
    }

    private fun advanceBillingDate(date: LocalDate, cycle: String): LocalDate = when (cycle) {
        CYCLE_WEEKLY -> date.plusWeeks(1)
        CYCLE_QUARTERLY -> date.plusMonths(3)
        CYCLE_YEARLY -> date.plusYears(1)
        else -> date.plusMonths(1)
    }

    private fun dueAtMillis(order: SubscriptionOrder, zone: ZoneId): Long? {
        val date = runCatching { LocalDate.parse(order.nextBillingOn) }.getOrNull() ?: return null
        val time = runCatching { LocalTime.parse(order.notifyTime) }.getOrNull()
            ?: LocalTime.of(9, 0)
        return LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
    }

    /**
     * 补齐所有已到期（扣款时间 <= now）的启用订单：按扣款日期生成支出并推进到下一周期。
     * 最多单次补齐 [MAX_AUTO_CATCH_UP] 期，超出时直接跳到下一个未来扣款日。
     */
    internal fun processDueSubscriptions(
        storage: PluginStorage,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<LedgerEntry> {
        val charged = mutableListOf<LedgerEntry>()
        val result = runCatching {
            storage.transaction {
                // 必须在事务内读取订单：多个数据源并发加载时，后进入事务的请求会看到
                // 已推进的 nextBillingOn，避免同一期重复自动记账。
                val orders = readSubscriptions(storage)
                orders.filter { it.enabled }.forEach { order ->
                    var current = order
                    var generated = 0
                    while (generated < MAX_AUTO_CATCH_UP) {
                        val dueAt = dueAtMillis(current, zone) ?: break
                        if (dueAt > nowMillis) break
                        val chargedOn = current.nextBillingOn
                        val now = System.currentTimeMillis()
                        val note = buildString {
                            append("自动续费·")
                            append(current.name)
                            if (current.note.isNotBlank()) {
                                append(" · ")
                                append(current.note)
                            }
                        }
                        val entry = LedgerEntry(
                            id = UUID.randomUUID().toString(),
                            amountMinor = current.amountMinor,
                            direction = "expense",
                            category = current.category,
                            occurredOn = chargedOn,
                            note = note,
                            createdAt = now,
                            updatedAt = now,
                        )
                        storage.insert(COLLECTION, json.encodeToString(entry), entry.id)
                        charged += entry
                        current = current.copy(
                            nextBillingOn = advanceBillingDate(
                                LocalDate.parse(chargedOn),
                                current.cycle,
                            ).toString(),
                            lastChargedOn = chargedOn,
                            updatedAt = now,
                        )
                        generated += 1
                    }
                    while (true) {
                        val dueAt = dueAtMillis(current, zone) ?: break
                        if (dueAt > nowMillis) break
                        val nextDate = runCatching { LocalDate.parse(current.nextBillingOn) }
                            .getOrNull() ?: break
                        current = current.copy(
                            nextBillingOn = advanceBillingDate(nextDate, current.cycle).toString(),
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                    if (current != order) {
                        storage.update(
                            SUBSCRIPTION_COLLECTION,
                            order.id,
                            json.encodeToString(current),
                        )
                    }
                }
            }
        }
        result.exceptionOrNull()?.let { return emptyList() }
        return charged
    }

    fun querySchedule(
        storage: PluginStorage,
        zone: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis(),
    ): PluginSchedule {
        val next = readSubscriptions(storage)
            .filter { it.enabled }
            .mapNotNull { dueAtMillis(it, zone) }
            .minOrNull() ?: return PluginSchedule(enabled = false)
        return PluginSchedule(enabled = true, nextRunAt = next)
    }

    fun runScheduledTask(
        storage: PluginStorage,
        firedAtMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): PluginScheduledTaskResult {
        val charged = processDueSubscriptions(storage, firedAtMillis, zone)
        val nextRunAt = readSubscriptions(storage)
            .filter { it.enabled }
            .mapNotNull { dueAtMillis(it, zone) }
            .minOrNull() ?: 0L
        if (charged.isEmpty()) {
            return PluginScheduledTaskResult(notification = null, nextRunAt = nextRunAt)
        }
        val totalMinor = charged.sumOf { it.amountMinor }
        val names = charged.map { it.note.removePrefix("自动续费·").substringBefore(" · ") }
            .distinct()
        val nameSummary = when {
            names.isEmpty() -> "自动续费"
            names.size == 1 -> names.first()
            else -> "${names.first()} 等 ${names.size} 个订单"
        }
        val title = "自动续费已自动记账"
        val body = if (charged.size == 1) {
            "$nameSummary ${formatMinor(totalMinor)}，已自动记入支出"
        } else {
            "$nameSummary 共 ${charged.size} 笔，合计 ${formatMinor(totalMinor)}，已自动记入支出"
        }
        return PluginScheduledTaskResult(
            notification = PluginScheduledNotification(title = title, body = body),
            nextRunAt = nextRunAt,
        )
    }

    private fun formatMonthDay(raw: String): String =
        runCatching { LocalDate.parse(raw) }.getOrNull()
            ?.let { "${it.monthValue}月${it.dayOfMonth}日" }
            ?: raw

    private fun monthlyEquivalentMinor(amountMinor: Long, cycle: String): Long {
        val periods = when (cycle) {
            CYCLE_WEEKLY -> 52
            CYCLE_QUARTERLY -> 4
            CYCLE_YEARLY -> 1
            else -> 12
        }
        return BigDecimal.valueOf(amountMinor)
            .multiply(BigDecimal.valueOf(periods.toLong()))
            .divide(BigDecimal.valueOf(12L), 0, RoundingMode.HALF_UP)
            .longValueExact()
    }

    private fun subscriptionParams(
        order: SubscriptionOrder,
        emojiByCategory: Map<String, String>,
    ): Map<String, String> = buildMap {
        put("id", order.id)
        put("name", order.name)
        put("category", order.category)
        put(
            "categoryEmoji",
            order.categoryEmoji.ifBlank {
                emojiByCategory[order.category] ?: categoryEmoji(order.category)
            },
        )
        put("amount", plainAmount(order.amountMinor))
        put("cycle", order.cycle)
        put("nextBillingOn", order.nextBillingOn)
        put("notifyTime", order.notifyTime)
        if (order.note.isNotBlank()) put("note", order.note)
    }

    private fun loadSubscriptions(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage ?: return PluginDataResult(
            emptyTitle = "无法加载",
            emptyMessage = "插件未获得私有存储授权",
            isError = true,
        )
        val emojiByCategory = categoryEmojiMap(storage)
        val orders = readSubscriptions(storage).sortedWith(
            compareBy<SubscriptionOrder> { !it.enabled }
                .thenBy { it.nextBillingOn }
                .thenBy { it.name },
        )
        val active = orders.filter { it.enabled }
        val monthlyMinor = active.sumOf { monthlyEquivalentMinor(it.amountMinor, it.cycle) }
        val next = active.minByOrNull { it.nextBillingOn }
        val items = orders.map { order ->
            val emoji = order.categoryEmoji.ifBlank {
                emojiByCategory[order.category] ?: categoryEmoji(order.category)
            }
            val subtitle = buildString {
                append(order.category)
                append(" · ")
                append(cycleLabel(order.cycle))
                append(" · 下次 ")
                append(formatMonthDay(order.nextBillingOn))
                append(" ")
                append(order.notifyTime)
            }
            val footer = buildString {
                if (!order.enabled) append("已暂停")
                if (order.lastChargedOn.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append("上次扣款 ${formatMonthDay(order.lastChargedOn)}")
                }
                if (order.note.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(order.note)
                }
            }
            PluginDataItem(
                id = order.id,
                title = order.name,
                subtitle = subtitle,
                trailing = formatMinor(order.amountMinor),
                leadingText = emoji,
                groupTitle = if (order.enabled) "生效中" else "已暂停",
                footer = footer,
                badge = if (order.enabled) "自动续费" else "已暂停",
                clickAction = PluginAction.Navigate(
                    PAGE_SUBSCRIPTION_EDIT,
                    subscriptionParams(order, emojiByCategory),
                ),
                actions = listOf(
                    PluginDataAction(
                        label = if (order.enabled) "暂停" else "恢复",
                        action = PluginAction.Host(
                            ACTION_TOGGLE_SUBSCRIPTION,
                            mapOf(
                                "id" to order.id,
                                "enabled" to (!order.enabled).toString(),
                            ),
                        ),
                    ),
                    PluginDataAction(
                        label = "删除",
                        action = PluginAction.Host(
                            ACTION_DELETE_SUBSCRIPTION,
                            mapOf("id" to order.id),
                            confirm = PluginConfirmDialog(
                                title = "删除续费订单",
                                message = "删除「${order.name}」后不再自动记账，已生成的记录会保留。",
                                confirmLabel = "删除",
                                cancelLabel = "取消",
                            ),
                        ),
                    ),
                ),
                actionsInMenu = true,
            )
        }
        return PluginDataResult(
            items = items,
            metrics = listOf(
                PluginMetric(label = "生效订单", value = "${active.size} 个"),
                PluginMetric(label = "每月约", value = formatMinor(monthlyMinor)),
                PluginMetric(
                    label = "下次扣款",
                    value = next?.let { formatMonthDay(it.nextBillingOn) } ?: "—",
                ),
            ),
            emptyTitle = "还没有自动续费订单",
            emptyMessage = "新建一个续费订单，在扣款日自动记账并提醒你。",
        )
    }

    private fun saveSubscription(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val id = params["id"]?.trim().orEmpty()
        val name = params["name"]?.trim().orEmpty()
        if (name.isBlank()) return PluginActionResult.Failure("订单名称不能为空")
        if (name.length > MAX_SUBSCRIPTION_NAME_LENGTH) {
            return PluginActionResult.Failure("订单名称最多 $MAX_SUBSCRIPTION_NAME_LENGTH 个字")
        }
        val category = params["category"]?.trim().orEmpty()
        if (category.isBlank()) return PluginActionResult.Failure("请选择续费类型")
        if (category.length > 40) return PluginActionResult.Failure("类型最多 40 个字")
        val categoryEmoji = params["categoryEmoji"]?.trim().orEmpty()
        if (categoryEmoji.length > 8) return PluginActionResult.Failure("类型图标不合法")
        val amountMinor = runCatching { parseAmount(params["amount"]) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "金额不合法") }
        val cycle = normalizeCycle(params["cycle"])
            .ifBlank { return PluginActionResult.Failure("请选择扣款周期") }
        val nextBillingOn = runCatching {
            parseDate(params["nextBillingOn"]?.trim().orEmpty())
        }.getOrElse { return PluginActionResult.Failure("请选择扣款日期") }.toString()
        val notifyTime = normalizeNotifyTime(params["notifyTime"])
            ?: return PluginActionResult.Failure("扣款时间格式应为 HH:mm")
        val note = params["note"]?.trim().orEmpty()
        if (note.length > MAX_SUBSCRIPTION_NOTE_LENGTH) {
            return PluginActionResult.Failure("备注最多 $MAX_SUBSCRIPTION_NOTE_LENGTH 个字")
        }
        val existingOrders = readSubscriptions(storage)
        val existing = id.takeIf { it.isNotBlank() }
            ?.let { orderId -> existingOrders.firstOrNull { it.id == orderId } }
        if (id.isNotBlank() && existing == null) {
            return PluginActionResult.Failure("续费订单不存在")
        }
        if (existing == null && existingOrders.size >= MAX_SUBSCRIPTIONS) {
            return PluginActionResult.Failure("最多只能创建 $MAX_SUBSCRIPTIONS 个续费订单")
        }
        val now = System.currentTimeMillis()
        val order = if (existing == null) {
            SubscriptionOrder(
                id = "sub_${UUID.randomUUID()}",
                name = name,
                category = category,
                categoryEmoji = categoryEmoji,
                amountMinor = amountMinor,
                cycle = cycle,
                nextBillingOn = nextBillingOn,
                notifyTime = notifyTime,
                note = note,
                enabled = true,
                createdAt = now,
                updatedAt = now,
            )
        } else {
            existing.copy(
                name = name,
                category = category,
                categoryEmoji = categoryEmoji,
                amountMinor = amountMinor,
                cycle = cycle,
                nextBillingOn = nextBillingOn,
                notifyTime = notifyTime,
                note = note,
                updatedAt = now,
            )
        }
        return runCatching {
            if (existing == null) {
                storage.insert(SUBSCRIPTION_COLLECTION, json.encodeToString(order), order.id)
            } else {
                storage.update(SUBSCRIPTION_COLLECTION, order.id, json.encodeToString(order))
            }
            rememberCategory(storage, category, categoryEmoji)
            PluginActionResult.Navigate(PAGE_SUBSCRIPTIONS)
        }.getOrElse { error ->
            PluginActionResult.Failure("续费订单保存失败：${error.message ?: "未知错误"}")
        }
    }

    private fun toggleSubscription(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["id"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少续费订单 ID")
        val order = readSubscriptions(storage).firstOrNull { it.id == id }
            ?: return PluginActionResult.Failure("续费订单不存在")
        val enabled = context.request.params["enabled"]?.trim()?.toBooleanStrictOrNull()
            ?: !order.enabled
        return runCatching {
            storage.update(
                SUBSCRIPTION_COLLECTION,
                id,
                json.encodeToString(order.copy(enabled = enabled, updatedAt = System.currentTimeMillis())),
            )
            PluginActionResult.Refresh(
                message = if (enabled) "已恢复自动续费" else "已暂停自动续费",
                sourceIds = listOf(SOURCE_SUBSCRIPTIONS),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("续费订单状态更新失败：${error.message ?: "未知错误"}")
        }
    }

    private fun deleteSubscription(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["id"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少续费订单 ID")
        val existing = readSubscriptions(storage).firstOrNull { it.id == id }
            ?: return PluginActionResult.Failure("续费订单不存在")
        return runCatching {
            storage.delete(SUBSCRIPTION_COLLECTION, id)
            if (context.request.pageId == PAGE_SUBSCRIPTION_EDIT) {
                PluginActionResult.Navigate(PAGE_SUBSCRIPTIONS)
            } else {
                PluginActionResult.Refresh(
                    message = "已删除续费订单「${existing.name}」",
                    sourceIds = listOf(SOURCE_SUBSCRIPTIONS),
                )
            }
        }.getOrElse { error ->
            PluginActionResult.Failure("续费订单删除失败：${error.message ?: "未知错误"}")
        }
    }

    private fun entriesInPeriod(
        entries: List<LedgerEntry>,
        mode: String,
        anchor: LocalDate,
    ): List<LedgerEntry> = entries.filter { entry ->
        val date = runCatching { LocalDate.parse(entry.occurredOn) }.getOrNull()
            ?: return@filter false
        when (mode) {
            "day" -> date == anchor
            "month" -> YearMonth.from(date) == YearMonth.from(anchor)
            else -> date.year == anchor.year
        }
    }

    private fun previousAnchor(mode: String, anchor: LocalDate): LocalDate = when (mode) {
        "day" -> anchor.minusDays(1)
        "month" -> anchor.minusMonths(1)
        else -> anchor.minusYears(1)
    }

    private fun readBudgetRecord(storage: PluginStorage): LedgerBudget? {
        val record = storage.get(BUDGET_COLLECTION, BUDGET_ID) ?: return null
        return runCatching { json.decodeFromString<LedgerBudget>(record.payload) }.getOrNull()
    }

    /** 指定月份的预算；未单独保存时回退到旧版默认预算。 */
    private fun budgetForMonth(budget: LedgerBudget?, month: YearMonth): Long {
        if (budget == null) return 0L
        val key = month.toString()
        if (budget.monthlyBudgets.containsKey(key)) {
            return budget.monthlyBudgets.getValue(key)
        }
        return budget.amountMinor.takeIf { it > 0L } ?: 0L
    }

    private fun writeBudget(storage: PluginStorage, budget: LedgerBudget) {
        val payload = json.encodeToString(budget)
        if (storage.get(BUDGET_COLLECTION, BUDGET_ID) == null) {
            storage.insert(BUDGET_COLLECTION, payload, BUDGET_ID)
        } else {
            storage.update(BUDGET_COLLECTION, BUDGET_ID, payload)
        }
    }

    /** 旧数据只有 carryOver 布尔值，这里统一转换为三档模式。 */
    private fun effectiveCarryMode(budget: LedgerBudget?): String {
        val raw = budget?.carryMode?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (raw in CARRY_MODES) return raw
        return if (budget?.carryOver == true) CARRY_POSITIVE else CARRY_OFF
    }

    private fun nextCarryMode(mode: String): String = when (mode) {
        CARRY_OFF -> CARRY_POSITIVE
        CARRY_POSITIVE -> CARRY_BOTH
        else -> CARRY_OFF
    }

    /**
     * 上月结转金额：仅结余模式不为负，双向模式允许超支倒扣；仅在查看当前月时生效。
     */
    private fun budgetCarryMinor(
        entries: List<LedgerEntry>,
        budget: LedgerBudget,
        anchor: LocalDate,
        months: List<SavingsMonth> = emptyList(),
    ): Long {
        if (YearMonth.from(anchor) != YearMonth.from(today())) return 0L
        val previousMonth = YearMonth.from(anchor).minusMonths(1)
        // 已关闭月份以月结记录为准，不再受当前 carryMode 影响。
        months.firstOrNull { it.month == previousMonth.toString() }?.let { close ->
            return if (close.mode == SAVINGS_MODE_CARRY_NEXT) close.amountMinor else 0L
        }
        val mode = effectiveCarryMode(budget)
        if (mode == CARRY_OFF) return 0L
        val previousBudget = budgetForMonth(budget, previousMonth)
        if (previousBudget <= 0L) return 0L
        val previousExpense = entriesInPeriod(entries, "month", previousMonth.atDay(1))
            .filter { it.direction == "expense" }
            .sumOf { it.amountMinor }
        val difference = previousBudget - previousExpense
        return if (mode == CARRY_BOTH) difference else difference.coerceAtLeast(0L)
    }

    /** 某月可用的 carryIn：已结算月份以 savings_months 为准，未结算月份按当前规则动态计算。 */
    private fun closingCarryInMinor(
        entries: List<LedgerEntry>,
        budget: LedgerBudget,
        month: YearMonth,
        months: List<SavingsMonth>,
    ): Long {
        val previousMonth = month.minusMonths(1)
        // 已关闭月份以月结记录为准，不再受当前 carryMode 影响。
        months.firstOrNull { it.month == previousMonth.toString() }?.let { close ->
            return if (close.mode == SAVINGS_MODE_CARRY_NEXT) close.amountMinor else 0L
        }
        val mode = effectiveCarryMode(budget)
        if (mode == CARRY_OFF) return 0L
        val previousBudget = budgetForMonth(budget, previousMonth)
        if (previousBudget <= 0L) return 0L
        val previousExpense = entriesInPeriod(entries, "month", previousMonth.atDay(1))
            .filter { it.direction == "expense" }
            .sumOf { it.amountMinor }
        val difference = previousBudget - previousExpense
        return if (mode == CARRY_BOTH) difference else difference.coerceAtLeast(0L)
    }

    private fun buildBudgetSavingsItems(
        storage: PluginStorage,
        anchor: LocalDate,
        entries: List<LedgerEntry>,
        record: LedgerBudget?,
        months: List<SavingsMonth>,
    ): List<PluginDataItem> {
        if (record == null) return emptyList()
        val currentMonth = YearMonth.from(today())
        val isCurrentMonth = YearMonth.from(anchor) == currentMonth
        val previousMonth = currentMonth.minusMonths(1)
        val previousBudget = budgetForMonth(record, previousMonth)
        val previousClose = months.firstOrNull { it.month == previousMonth.toString() }
        val previousSurplus = if (previousBudget > 0L) {
            previousBudget + closingCarryInMinor(entries, record, previousMonth, months) -
                entriesInPeriod(entries, "month", previousMonth.atDay(1))
                    .filter { it.direction == "expense" }
                    .sumOf { it.amountMinor }
        } else {
            0L
        }
        val transfers = readSavingsTransfers(storage)
        val pots = readSavingsPots(storage)
        val carryPot = record.carryPotId
            .takeIf { it.isNotBlank() }
            ?.let { id -> pots.firstOrNull { it.id == id && !it.archived } }
        val lastClose = months.maxByOrNull { it.month }
        val lastCloseAdjustment = lastClose
            ?.takeIf { it.mode == SAVINGS_MODE_TO_POT }
            ?.let { close ->
                val closeMonth = runCatching { YearMonth.parse(close.month) }.getOrNull()
                    ?: return@let null
                val recomputed = budgetForMonth(record, closeMonth) +
                    closingCarryInMinor(entries, record, closeMonth, months) -
                    entriesInPeriod(entries, "month", closeMonth.atDay(1))
                        .filter { it.direction == "expense" }
                        .sumOf { it.amountMinor }
                val difference = recomputed - close.amountMinor
                val adjusted = transfers.any { transfer ->
                    transfer.source == SAVINGS_SOURCE_BUDGET_CLOSE &&
                        transfer.note == "调整 ${close.month} 预算结余"
                }
                if (difference > 0L && !adjusted) difference else null
            }
        return buildList {
            if (isCurrentMonth && previousBudget > 0L && previousClose == null) {
                add(
                    PluginDataItem(
                        id = "budget-close",
                        title = "上月预算结余",
                        subtitle = buildString {
                            append(previousMonth)
                            append(" · 预算 ")
                            append(formatMinor(previousBudget))
                            append(" · 结余 ")
                            append(formatSignedMinor(previousSurplus))
                            if (previousSurplus > 0L && carryPot == null) {
                                append(" · 请先选择存钱罐")
                            }
                        },
                        trailing = formatSignedMinor(previousSurplus),
                        leadingText = "🐷",
                        groupTitle = "预算结转",
                        badge = "待处理",
                        tone = if (previousSurplus < 0L) {
                            PluginDataTone.NEGATIVE
                        } else {
                            PluginDataTone.POSITIVE
                        },
                        actionsInMenu = true,
                        actions = buildList {
                            if (previousSurplus > 0L) {
                                if (carryPot != null) {
                                    add(
                                        PluginDataAction(
                                            label = "存入 ${carryPot.name}",
                                            action = PluginAction.Host(
                                                actionId = ACTION_CLOSE_MONTH,
                                                params = mapOf(
                                                    "month" to previousMonth.toString(),
                                                    "mode" to SAVINGS_MODE_TO_POT,
                                                    "potId" to carryPot.id,
                                                ),
                                            ),
                                        ),
                                    )
                                } else {
                                    add(
                                        PluginDataAction(
                                            label = "选择存钱罐",
                                            action = PluginAction.Navigate(PAGE_SAVINGS),
                                        ),
                                    )
                                }
                                add(
                                    PluginDataAction(
                                        label = "结转下月",
                                        action = PluginAction.Host(
                                            actionId = ACTION_CLOSE_MONTH,
                                            params = mapOf(
                                                "month" to previousMonth.toString(),
                                                "mode" to SAVINGS_MODE_CARRY_NEXT,
                                            ),
                                        ),
                                    ),
                                )
                            } else {
                                add(
                                    PluginDataAction(
                                        label = "完成结算",
                                        action = PluginAction.Host(
                                            actionId = ACTION_CLOSE_MONTH,
                                            params = mapOf(
                                                "month" to previousMonth.toString(),
                                                "mode" to "auto",
                                            ),
                                        ),
                                    ),
                                )
                            }
                            add(
                                PluginDataAction(
                                    label = "清零",
                                    action = PluginAction.Host(
                                        actionId = ACTION_CLOSE_MONTH,
                                        params = mapOf(
                                            "month" to previousMonth.toString(),
                                            "mode" to SAVINGS_MODE_RESET,
                                        ),
                                        confirm = PluginConfirmDialog(
                                            title = "清零上月结余",
                                            message = "清零后上月结余不会进入本月预算，也不存入存钱罐。",
                                            confirmLabel = "清零",
                                        ),
                                    ),
                                ),
                            )
                        },
                    ),
                )
            }
            if (lastCloseAdjustment != null && lastClose != null) {
                add(
                    PluginDataItem(
                        id = "budget-close-adjust",
                        title = "补记账差额",
                        subtitle = "${lastClose.month} 结余增加 ${formatMinor(lastCloseAdjustment)}",
                        trailing = "补存",
                        leadingText = "➕",
                        groupTitle = "预算结转",
                        badge = "待处理",
                        clickAction = PluginAction.Host(
                            actionId = ACTION_CLOSE_MONTH,
                            params = mapOf(
                                "month" to lastClose.month,
                                "mode" to "adjust",
                            ),
                        ),
                    ),
                )
            }
            add(
                PluginDataItem(
                    id = "budget-destination",
                    title = "结余去向",
                    subtitle = if (
                        record.carryDestination == CARRY_DESTINATION_POT && carryPot != null
                    ) {
                        "存入 ${carryPot.name}"
                    } else {
                        "结转到下月预算"
                    },
                    trailing = if (
                        record.carryDestination == CARRY_DESTINATION_POT && carryPot != null
                    ) {
                        carryPot.name
                    } else {
                        "下月预算"
                    },
                    leadingText = "🎯",
                    groupTitle = "预算设置",
                    actions = buildList {
                        add(
                            PluginDataAction(
                                label = "结转到预算",
                                action = PluginAction.Host(
                                    actionId = ACTION_SET_CARRY_DESTINATION,
                                    params = mapOf("destination" to CARRY_DESTINATION_BUDGET),
                                ),
                            ),
                        )
                        add(
                            PluginDataAction(
                                label = if (carryPot != null) {
                                    "存入 ${carryPot.name}"
                                } else {
                                    "选择存钱罐"
                                },
                                action = if (carryPot != null) {
                                    PluginAction.Host(
                                        actionId = ACTION_SET_CARRY_DESTINATION,
                                        params = mapOf(
                                            "destination" to CARRY_DESTINATION_POT,
                                            "potId" to carryPot.id,
                                        ),
                                    )
                                } else {
                                    PluginAction.Navigate(PAGE_SAVINGS)
                                },
                            ),
                        )
                    },
                ),
            )
        }
    }

    private fun closeMonth(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val month = runCatching { YearMonth.parse(params["month"]?.trim().orEmpty()) }
            .getOrElse { return PluginActionResult.Failure("月份格式应为 YYYY-MM") }
        val requestedMode = params["mode"]?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (requestedMode !in setOf(
                "auto",
                "adjust",
                SAVINGS_MODE_TO_POT,
                SAVINGS_MODE_CARRY_NEXT,
                SAVINGS_MODE_RESET,
            )
        ) {
            return PluginActionResult.Failure("结算方式不合法")
        }
        val now = System.currentTimeMillis()
        val budget = readBudgetRecord(storage) ?: LedgerBudget(amountMinor = 0L, updatedAt = now)
        val entries = readAllEntries(storage)
        val months = readSavingsMonths(storage)
        val pots = readSavingsPots(storage)
        val transfers = readSavingsTransfers(storage)
        val budgetMinor = budgetForMonth(budget, month)
        val carryIn = closingCarryInMinor(entries, budget, month, months)
        val monthEntries = entriesInPeriod(entries, "month", month.atDay(1))
        val income = monthEntries.filter { it.direction == "income" }.sumOf { it.amountMinor }
        val expense = monthEntries.filter { it.direction == "expense" }.sumOf { it.amountMinor }
        val surplus = budgetMinor + carryIn - expense

        if (requestedMode == "adjust") {
            val close = months.firstOrNull {
                it.month == month.toString() && it.mode == SAVINGS_MODE_TO_POT
            } ?: return PluginActionResult.Failure("该月份没有可补存的存钱罐结算")
            val difference = surplus - close.amountMinor
            if (difference <= 0L) return PluginActionResult.Failure("没有需要补存的差额")
            val note = "调整 ${close.month} 预算结余"
            if (transfers.any { it.source == SAVINGS_SOURCE_BUDGET_CLOSE && it.note == note }) {
                return PluginActionResult.Failure("该月份差额已补存")
            }
            val pot = pots.firstOrNull { it.id == close.potId && !it.archived }
                ?: return PluginActionResult.Failure("接收存钱罐已归档或不存在")
            val transfer = SavingsTransfer(
                id = "st_${UUID.randomUUID()}",
                potId = pot.id,
                direction = SAVINGS_DIRECTION_IN,
                amountMinor = difference,
                occurredOn = today().toString(),
                source = SAVINGS_SOURCE_BUDGET_CLOSE,
                note = note,
                createdAt = now,
            )
            return runCatching {
                storage.transaction {
                    storage.insert(
                        SAVINGS_TRANSFER_COLLECTION,
                        json.encodeToString(transfer),
                        transfer.id,
                    )
                }
                PluginActionResult.Refresh(
                    message = "已补存 ${formatMinor(difference)}",
                    sourceIds = listOf(SOURCE_BUDGET, SOURCE_SAVINGS, SOURCE_SAVINGS_DETAIL),
                )
            }.getOrElse { error ->
                PluginActionResult.Failure("补存失败：${error.message ?: "未知错误"}")
            }
        }

        if (month >= YearMonth.from(today())) {
            return PluginActionResult.Failure("只能结算已过去的月份")
        }
        if (months.any { it.month == month.toString() }) {
            return PluginActionResult.Failure("该月份已结算")
        }
        if (budgetMinor <= 0L) {
            return PluginActionResult.Failure("该月份没有设置预算")
        }
        val carryMode = effectiveCarryMode(budget)
        val mode = when (requestedMode) {
            "auto" -> if (carryMode == CARRY_BOTH || surplus > 0L) {
                SAVINGS_MODE_CARRY_NEXT
            } else {
                SAVINGS_MODE_RESET
            }

            SAVINGS_MODE_TO_POT -> if (surplus > 0L) SAVINGS_MODE_TO_POT else SAVINGS_MODE_RESET
            SAVINGS_MODE_CARRY_NEXT -> if (carryMode == CARRY_BOTH || surplus > 0L) {
                SAVINGS_MODE_CARRY_NEXT
            } else {
                SAVINGS_MODE_RESET
            }

            else -> SAVINGS_MODE_RESET
        }
        val potId = if (mode == SAVINGS_MODE_TO_POT) {
            val candidates = listOf(
                budget.carryPotId,
                params["potId"]?.trim().orEmpty(),
            ).filter { it.isNotBlank() }
            val pot = candidates.firstNotNullOfOrNull { id ->
                pots.firstOrNull { it.id == id && !it.archived }
            } ?: return PluginActionResult.Failure("请先在存钱罐列表设置默认接收罐")
            pot.id
        } else {
            ""
        }
        val amount = when (mode) {
            SAVINGS_MODE_TO_POT -> surplus
            SAVINGS_MODE_CARRY_NEXT -> if (carryMode == CARRY_BOTH) {
                surplus
            } else {
                surplus.coerceAtLeast(0L)
            }

            else -> 0L
        }
        val close = SavingsMonth(
            id = month.toString(),
            month = month.toString(),
            mode = mode,
            potId = potId,
            amountMinor = amount,
            snapshotBudgetMinor = budgetMinor,
            snapshotCarryMinor = carryIn,
            snapshotIncomeMinor = income,
            snapshotExpenseMinor = expense,
            closedAt = now,
        )
        return runCatching {
            storage.transaction {
                storage.insert(SAVINGS_MONTH_COLLECTION, json.encodeToString(close), close.id)
                if (mode == SAVINGS_MODE_TO_POT) {
                    val transfer = SavingsTransfer(
                        id = "st_${UUID.randomUUID()}",
                        potId = potId,
                        direction = SAVINGS_DIRECTION_IN,
                        amountMinor = surplus,
                        occurredOn = today().toString(),
                        source = SAVINGS_SOURCE_BUDGET_CLOSE,
                        note = "${month} 预算结余转入",
                        createdAt = now,
                    )
                    storage.insert(
                        SAVINGS_TRANSFER_COLLECTION,
                        json.encodeToString(transfer),
                        transfer.id,
                    )
                }
            }
            PluginActionResult.Refresh(
                message = when (mode) {
                    SAVINGS_MODE_TO_POT -> "已将 ${formatMinor(surplus)} 存入存钱罐"
                    SAVINGS_MODE_CARRY_NEXT -> "上月结余已结转到本月预算"
                    else -> "已清零上月结余"
                },
                sourceIds = listOf(SOURCE_BUDGET, SOURCE_SAVINGS, SOURCE_SAVINGS_DETAIL),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("结算失败：${error.message ?: "未知错误"}")
        }
    }

    private fun setCarryDestination(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val destination = params["destination"]?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (destination !in CARRY_DESTINATIONS) {
            return PluginActionResult.Failure("结余去向不合法")
        }
        val now = System.currentTimeMillis()
        val existing = readBudgetRecord(storage) ?: LedgerBudget(amountMinor = 0L, updatedAt = now)
        val updated = if (destination == CARRY_DESTINATION_POT) {
            val potId = params["potId"]?.trim().orEmpty()
            val pot = readSavingsPots(storage).firstOrNull { it.id == potId && !it.archived }
                ?: return PluginActionResult.Failure("请选择可用的存钱罐")
            existing.copy(
                carryDestination = CARRY_DESTINATION_POT,
                carryPotId = pot.id,
                updatedAt = now,
            )
        } else {
            existing.copy(carryDestination = CARRY_DESTINATION_BUDGET, updatedAt = now)
        }
        return runCatching {
            writeBudget(storage, updated)
            PluginActionResult.Refresh(
                message = "已更新结余去向",
                sourceIds = listOf(SOURCE_BUDGET, SOURCE_SAVINGS),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("结余去向保存失败：${error.message ?: "未知错误"}")
        }
    }

    private fun plainAmount(amountMinor: Long): String =
        BigDecimal.valueOf(amountMinor, 2).setScale(2).toPlainString()

    private fun loadEntries(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
            )
        val mode = parsePeriodMode(context.request.params["period"])
        val anchor = parseAnchor(context.request.params["anchor"])
        purgeExpiredTrash(storage, System.currentTimeMillis())
        // 搜索与方向筛选只属于账本页；从账本跳到统计时会带上页面输入，统计不应被这些参数收窄。
        val listPage = context.request.pageId == PAGE_LIST
        val query = if (listPage) context.request.params["query"]?.trim().orEmpty() else ""
        val directionFilter = if (listPage) {
            normalizeDirection(context.request.params["direction"])
        } else {
            null
        }

        val allEntries = readAllEntries(storage)
        val emojiByCategory = categoryEmojiMap(storage)
        val periodEntries = entriesInPeriod(allEntries, mode, anchor)
        val entries = periodEntries
            .filter { entry ->
                directionFilter == null || entry.direction == directionFilter
            }
            .filter { entry ->
                query.isBlank() ||
                    entry.category.contains(query, ignoreCase = true) ||
                    entry.note.contains(query, ignoreCase = true)
            }
            .sortedWith(
                compareByDescending<LedgerEntry> { it.occurredOn }
                    .thenByDescending { it.updatedAt },
            )

        val periodExpenseMinor = periodEntries
            .filter { it.direction == "expense" }
            .sumOf { it.amountMinor }
        val periodIncomeMinor = periodEntries
            .filter { it.direction == "income" }
            .sumOf { it.amountMinor }
        val expenseMinor = entries.filter { it.direction == "expense" }.sumOf { it.amountMinor }
        val maxMinor = maxOf(periodExpenseMinor, periodIncomeMinor, 1L).toFloat()
        // 顶部摘要只反映所选周期，不随搜索与方向筛选变化，避免“结余”被筛选为 0 造成误解。
        val metrics = buildList {
            add(
                PluginMetric(
                    label = "结余",
                    value = formatSignedMinor(periodIncomeMinor - periodExpenseMinor),
                ),
            )
            add(
                PluginMetric(
                    label = "支出",
                    value = formatMinor(periodExpenseMinor),
                    ratio = (periodExpenseMinor / maxMinor).coerceIn(0f, 1f),
                    tone = PluginDataTone.NEGATIVE,
                ),
            )
            add(
                PluginMetric(
                    label = "收入",
                    value = formatMinor(periodIncomeMinor),
                    ratio = (periodIncomeMinor / maxMinor).coerceIn(0f, 1f),
                    tone = PluginDataTone.POSITIVE,
                ),
            )
            if (context.request.pageId == PAGE_LIST) {
                val budgetRecord = readBudgetRecord(storage)
                val monthBudget = budgetForMonth(budgetRecord, YearMonth.from(anchor))
                if (budgetRecord != null && monthBudget > 0L) {
                    val monthExpense = entriesInPeriod(allEntries, "month", anchor)
                        .filter { it.direction == "expense" }
                        .sumOf { it.amountMinor }
                    val availableMinor = monthBudget +
                        budgetCarryMinor(
                            allEntries,
                            budgetRecord,
                            anchor,
                            readSavingsMonths(storage),
                        )
                    val remaining = availableMinor - monthExpense
                    val usedRatio = if (availableMinor > 0L) {
                        (monthExpense.toFloat() / availableMinor).coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    add(
                        PluginMetric(
                            label = "预算剩余",
                            value = formatSignedMinor(remaining),
                            // ratio 供主页小组件的单色进度条使用；consumedRatio 让页面显示红绿双色。
                            ratio = usedRatio,
                            consumedRatio = usedRatio,
                            tone = if (remaining < 0L) {
                                PluginDataTone.NEGATIVE
                            } else {
                                PluginDataTone.POSITIVE
                            },
                        ),
                    )
                }
            }
            if (query.isNotBlank() || directionFilter != null) {
                val filteredIncome = entries
                    .filter { it.direction == "income" }
                    .sumOf { it.amountMinor }
                val value = when (directionFilter) {
                    "income" -> "${entries.size} 笔 · 收入 ${formatMinor(filteredIncome)}"
                    "expense" -> "${entries.size} 笔 · 支出 ${formatMinor(expenseMinor)}"
                    else -> "${entries.size} 笔 · 净额 ${
                        formatSignedMinor(filteredIncome - expenseMinor)
                    }"
                }
                add(PluginMetric(label = "筛选结果", value = value))
            }
        }

        val returnParams = buildMap {
            put("returnPeriod", mode)
            put("returnAnchor", anchor.toString())
            if (query.isNotBlank()) put("returnQuery", query)
            directionFilter?.let { put("returnDirection", it) }
        }
        val items = entries.groupBy { it.occurredOn }
            .flatMap { (date, dayEntries) ->
                val dayNet = dayEntries.sumOf { entry ->
                    if (entry.direction == "income") entry.amountMinor else -entry.amountMinor
                }
                val groupTitle = formatGroupDate(date)
                val groupTotal = formatSignedMinor(dayNet)
                dayEntries.mapIndexed { index, entry ->
                    toDataItem(
                        entry = entry,
                        groupTitle = groupTitle,
                        groupTotal = if (index == 0) groupTotal else "",
                        returnParams = returnParams,
                        emojiByCategory = emojiByCategory,
                    )
                }
            }
            .take(PluginDataLimits.MAX_ITEMS)

        val periodLabel = formatPeriodLabel(mode, anchor)
        return PluginDataResult(
            items = items,
            metrics = metrics,
            bars = buildBars(mode, anchor, entries),
            segments = buildSegments(entries, expenseMinor),
            chartTotal = formatMinor(expenseMinor),
            periodLabel = periodLabel,
            emptyTitle = when {
                query.isNotBlank() -> "没有匹配的记录"
                directionFilter != null -> "当前方向下没有记录"
                mode == "day" -> "该日期没有记录"
                mode == "month" -> "${anchor.monthValue}月没有记录"
                else -> "${anchor.year}年没有记录"
            },
            emptyMessage = when {
                query.isNotBlank() -> "尝试更换关键词，或清空搜索。"
                directionFilter != null -> "切换到“全部”查看所有记录。"
                else -> "切换周期或新增一条记账。"
            },
        )
    }

    private fun buildBars(
        mode: String,
        anchor: LocalDate,
        entries: List<LedgerEntry>,
    ): List<PluginBar> {
        val expenses = entries.filter { it.direction == "expense" }
        if (expenses.isEmpty()) return emptyList()

        val grouped: Map<String, Long> = when (mode) {
            "day" -> expenses.groupBy { it.category }
                .mapValues { (_, items) -> items.sumOf { it.amountMinor } }
                .entries
                .sortedByDescending { it.value }
                .take(10)
                .associate { it.key to it.value }

            "month" -> {
                val month = YearMonth.from(anchor)
                (1..month.lengthOfMonth()).associate { day ->
                    day.toString() to expenses
                        .filter { entry ->
                            runCatching { LocalDate.parse(entry.occurredOn).dayOfMonth }
                                .getOrNull() == day
                        }
                        .sumOf { it.amountMinor }
                }
            }

            else -> (1..12).associate { month ->
                "${month}月" to expenses
                    .filter { entry ->
                        runCatching { LocalDate.parse(entry.occurredOn).monthValue }
                            .getOrNull() == month
                    }
                    .sumOf { it.amountMinor }
            }
        }

        val max = grouped.values.maxOrNull()?.coerceAtLeast(1L) ?: 1L
        return grouped.map { (label, amount) ->
            PluginBar(
                label = label,
                value = formatMinor(amount),
                ratio = (amount.toFloat() / max.toFloat()).coerceIn(0f, 1f),
            )
        }
    }

    private fun buildSegments(
        entries: List<LedgerEntry>,
        expenseMinor: Long,
    ): List<PluginSegment> {
        if (expenseMinor <= 0L) return emptyList()

        val totals = entries.filter { it.direction == "expense" }
            .groupBy { it.category }
            .mapValues { (_, items) -> items.sumOf { it.amountMinor } }
            .entries
            .sortedByDescending { it.value }

        val top = totals.take(PluginDataLimits.MAX_SEGMENTS - 1)
        val restTotal = totals.drop(PluginDataLimits.MAX_SEGMENTS - 1).sumOf { it.value }
        val grouped = buildList {
            top.forEach { add(it.key to it.value) }
            if (restTotal > 0L) add("其他" to restTotal)
        }

        return grouped.map { (label, amount) ->
            PluginSegment(
                label = label,
                value = formatMinor(amount),
                ratio = (amount.toFloat() / expenseMinor.toFloat()).coerceIn(0f, 1f),
            )
        }
    }

    private fun formatPeriodLabel(mode: String, anchor: LocalDate): String = when (mode) {
        "day" -> anchor.format(DateTimeFormatter.ofPattern("yyyy年M月d日 E", Locale.CHINA))
        "month" -> anchor.format(DateTimeFormatter.ofPattern("yyyy年M月", Locale.CHINA))
        else -> "${anchor.year}年"
    }

    private fun parsePeriodMode(raw: String?): String =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "day", "日" -> "day"
            "month", "月" -> "month"
            "year", "年" -> "year"
            else -> "month"
        }

    private fun parseAnchor(raw: String?): LocalDate =
        raw?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today()

    private fun toDataItem(
        entry: LedgerEntry,
        groupTitle: String,
        groupTotal: String,
        returnParams: Map<String, String>,
        emojiByCategory: Map<String, String>,
    ): PluginDataItem {
        val subtitle = entry.note.ifBlank {
            if (entry.direction == "income") "收入" else "支出"
        }
        val editParams = editParams(entry, returnParams, emojiByCategory)
        val deleteAction = PluginAction.Host(
            actionId = ACTION_DELETE,
            params = mapOf("id" to entry.id),
        )

        return PluginDataItem(
            id = entry.id,
            title = entry.category,
            subtitle = subtitle,
            trailing = formatAmount(entry),
            leadingText = emojiByCategory[entry.category] ?: categoryEmoji(entry.category),
            groupTitle = groupTitle,
            groupTotal = groupTotal,
            tone = if (entry.direction == "income") {
                PluginDataTone.POSITIVE
            } else {
                PluginDataTone.NEGATIVE
            },
            clickAction = PluginAction.Navigate(PAGE_EDIT, editParams),
            actions = listOf(
                PluginDataAction(
                    label = "复制",
                    action = PluginAction.Host(
                        actionId = ACTION_COPY,
                        params = mapOf("id" to entry.id),
                    ),
                ),
                PluginDataAction(label = "删除", action = deleteAction),
            ),
            actionsInMenu = true,
        )
    }

    private fun formatGroupDate(date: String): String = runCatching {
        LocalDate.parse(date).format(DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA))
    }.getOrDefault(date)

    private fun categoryEmoji(category: String): String = when {
        category.contains("借") -> "🤝"
        category.contains("还") -> "🔁"
        category.contains("垫付") -> "🧾"
        category.contains("报销") -> "📮"
        category.contains("餐") || category.contains("食") -> "🍜"
        category.contains("交通") -> "🚕"
        category.contains("购物") -> "🛍️"
        category.contains("住") || category.contains("房") -> "🏠"
        category.contains("娱乐") -> "🎮"
        category.contains("医") -> "💊"
        category.contains("工资") || category.contains("薪") -> "💰"
        else -> "📦"
    }

    private fun formatSignedMinor(minor: Long, currency: String = "CNY"): String {
        val sign = if (minor < 0) "-" else "+"
        return sign + formatMinor(kotlin.math.abs(minor), currency)
    }

    private fun editParams(
        entry: LedgerEntry,
        returnParams: Map<String, String>,
        emojiByCategory: Map<String, String> = emptyMap(),
    ): Map<String, String> = buildMap {
        putAll(returnParams)
        put("id", entry.id)
        put("amount", BigDecimal.valueOf(entry.amountMinor, 2).setScale(2).toPlainString())
        put("direction", if (entry.direction == "income") "收入" else "支出")
        put("category", entry.category)
        put("categoryEmoji", emojiByCategory[entry.category] ?: categoryEmoji(entry.category))
        put("date", entry.occurredOn)
        put("note", entry.note)
        entry.loanKind.takeIf { it.isNotBlank() }?.let { put("loanKind", it) }
        entry.counterparty.takeIf { it.isNotBlank() }?.let { put("counterparty", it) }
        entry.linkId.takeIf { it.isNotBlank() }?.let { put("linkId", it) }
    }

    private fun formatAmount(entry: LedgerEntry): String {
        val symbol = if (entry.currency == "CNY") "¥" else "${entry.currency} "
        val sign = if (entry.direction == "income") "+" else "-"
        return sign + symbol + BigDecimal.valueOf(entry.amountMinor, 2)
            .setScale(2)
            .toPlainString()
    }

    private fun formatMinor(amountMinor: Long, currency: String = "CNY"): String {
        val symbol = if (currency == "CNY") "¥" else "$currency "
        return symbol + BigDecimal.valueOf(amountMinor, 2)
            .setScale(2)
            .toPlainString()
    }

    // ---- 存钱罐：阶段 2（手动存取、列表、详情） ----

    private fun readSavingsPots(storage: PluginStorage): List<SavingsPot> =
        storage.readAllRecords(SAVINGS_POT_COLLECTION).mapNotNull { record ->
            runCatching { json.decodeFromString<SavingsPot>(record.payload) }.getOrNull()
        }

    private fun readSavingsTransfers(storage: PluginStorage): List<SavingsTransfer> =
        storage.readAllRecords(SAVINGS_TRANSFER_COLLECTION).mapNotNull { record ->
            runCatching { json.decodeFromString<SavingsTransfer>(record.payload) }.getOrNull()
        }

    private fun readSavingsMonths(storage: PluginStorage): List<SavingsMonth> =
        storage.readAllRecords(SAVINGS_MONTH_COLLECTION).mapNotNull { record ->
            runCatching { json.decodeFromString<SavingsMonth>(record.payload) }.getOrNull()
        }

    private fun savingsBalanceMinor(
        transfers: List<SavingsTransfer>,
        potId: String,
    ): Long = transfers
        .filter { it.potId == potId }
        .sumOf { if (it.direction == SAVINGS_DIRECTION_IN) it.amountMinor else -it.amountMinor }

    private fun savingsTotalMinor(transfers: List<SavingsTransfer>): Long = transfers.sumOf {
        if (it.direction == SAVINGS_DIRECTION_IN) it.amountMinor else -it.amountMinor
    }

    private fun netCashflowMinor(entries: List<LedgerEntry>): Long =
        entries.sumOf { if (it.direction == "income") it.amountMinor else -it.amountMinor }

    private fun potParams(pot: SavingsPot): Map<String, String> = buildMap {
        put("id", pot.id)
        put("name", pot.name)
        put("emoji", pot.emoji)
        if (pot.targetMinor > 0L) put("target", plainAmount(pot.targetMinor))
        if (pot.deadline.isNotBlank()) put("deadline", pot.deadline)
        if (pot.monthlyPlanMinor > 0L) put("monthlyPlan", plainAmount(pot.monthlyPlanMinor))
        if (pot.autoSaveDay > 0) put("autoSaveDay", pot.autoSaveDay.toString())
    }

    private fun parseOptionalAmount(raw: String?, label: String): Long {
        val input = raw?.trim().orEmpty()
        if (input.isEmpty()) return 0L
        val amount = try {
            BigDecimal(input)
        } catch (error: NumberFormatException) {
            throw IllegalArgumentException("$label 格式不正确", error)
        }
        require(amount >= BigDecimal.ZERO) { "$label 不能为负数" }
        val minor = try {
            amount.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException("$label 最多保留两位小数，且不能超过上限", error)
        }
        require(minor <= MAX_AMOUNT_MINOR) { "$label 超出支持范围" }
        return minor
    }

    private fun requiredMonthlyMinor(pot: SavingsPot, balanceMinor: Long): Long? {
        if (pot.targetMinor <= 0L || pot.deadline.isBlank()) return null
        val deadline = runCatching { LocalDate.parse(pot.deadline) }.getOrNull() ?: return null
        val today = today()
        if (deadline.isBefore(today)) return null
        val months = java.time.temporal.ChronoUnit.MONTHS
            .between(YearMonth.from(today), YearMonth.from(deadline))
            .toInt()
            .coerceAtLeast(1)
        val remaining = (pot.targetMinor - balanceMinor).coerceAtLeast(0L)
        return (remaining + months - 1) / months
    }

    private fun savingsSourceLabel(source: String): String = when (source) {
        SAVINGS_SOURCE_BUDGET_CLOSE -> "预算结余"
        SAVINGS_SOURCE_SPEND_REDEEM -> "核销支出"
        SAVINGS_SOURCE_AUTO -> "自动存入"
        SAVINGS_SOURCE_ROUND_UP -> "零钱攒入"
        else -> "手动"
    }

    private fun loadSavings(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        applySavingsAutomation(storage)
        val pots = readSavingsPots(storage).sortedWith(
            compareBy<SavingsPot> { it.archived }.thenByDescending { it.updatedAt },
        )
        val transfers = readSavingsTransfers(storage)
        val budget = readBudgetRecord(storage)
        val defaultPotId = budget?.carryPotId.orEmpty()
        val roundUpEnabled = budget?.roundUpEnabled == true
        val roundUpPot = (budget?.roundUpPotId?.takeIf { it.isNotBlank() }
            ?: defaultPotId.takeIf { it.isNotBlank() })
            ?.let { id -> pots.firstOrNull { it.id == id && !it.archived } }
        val salaryEnabled = budget?.salaryAutoEnabled == true
        val salaryPot = (budget?.salaryPotId?.takeIf { it.isNotBlank() }
            ?: defaultPotId.takeIf { it.isNotBlank() })
            ?.let { id -> pots.firstOrNull { it.id == id && !it.archived } }
        val active = pots.filter { !it.archived }
        val totalSaved = savingsTotalMinor(transfers)
        val available = netCashflowMinor(readAllEntries(storage)) - totalSaved
        val monthlyPlan = active.sumOf { it.monthlyPlanMinor }
        val achieved = active.count { pot ->
            pot.targetMinor > 0L && savingsBalanceMinor(transfers, pot.id) >= pot.targetMinor
        }
        val items = pots.take(PluginDataLimits.MAX_ITEMS).map { pot ->
            val balance = savingsBalanceMinor(transfers, pot.id)
            val progress = pot.targetMinor.takeIf { it > 0L }?.let {
                (balance.toFloat() / it.toFloat()).coerceIn(0f, 1f)
            }
            val subtitle = buildList {
                if (pot.archived) add("已归档")
                if (pot.targetMinor > 0L) {
                    add("目标 ${formatMinor(pot.targetMinor)}")
                } else {
                    add("自由罐")
                }
                if (pot.deadline.isNotBlank()) add("截止 ${pot.deadline}")
                if (pot.monthlyPlanMinor > 0L) add("每月 ${formatMinor(pot.monthlyPlanMinor)}")
                if (pot.autoSaveDay > 0) add("每月 ${pot.autoSaveDay} 日自动存入")
                if (!pot.archived && pot.id == defaultPotId) add("默认接收罐")
            }.joinToString(" · ")
            PluginDataItem(
                id = pot.id,
                title = "${pot.emoji} ${pot.name}",
                subtitle = subtitle,
                trailing = formatSignedMinor(balance),
                leadingText = pot.emoji,
                badge = when {
                    pot.archived -> "已归档"
                    pot.targetMinor > 0L && balance >= pot.targetMinor -> "已达成"
                    else -> ""
                },
                progress = progress,
                progressLabel = if (pot.targetMinor > 0L) {
                    "${formatMinor(balance.coerceAtLeast(0L))} / ${formatMinor(pot.targetMinor)}"
                } else {
                    "自由罐"
                },
                tone = if (balance < 0L) PluginDataTone.NEGATIVE else PluginDataTone.NEUTRAL,
                clickAction = PluginAction.Navigate(
                    PAGE_SAVINGS_DETAIL,
                    mapOf("potId" to pot.id),
                ),
                actionsInMenu = true,
                actions = listOf(
                    PluginDataAction(
                        label = "编辑",
                        action = PluginAction.Navigate(PAGE_SAVINGS_EDIT, potParams(pot)),
                    ),
                    PluginDataAction(
                        label = if (pot.archived) "恢复" else "归档",
                        action = PluginAction.Host(
                            actionId = ACTION_ARCHIVE_POT,
                            params = mapOf(
                                "id" to pot.id,
                                "archived" to (!pot.archived).toString(),
                            ),
                            confirm = PluginConfirmDialog(
                                title = if (pot.archived) "恢复存钱罐" else "归档存钱罐",
                                message = if (pot.archived) {
                                    "恢复「${pot.name}」后会重新出现在存钱罐列表。"
                                } else {
                                    "归档「${pot.name}」后不再显示在默认列表，流水与余额保留。"
                                },
                                confirmLabel = if (pot.archived) "恢复" else "归档",
                            ),
                        ),
                    ),
                ),
            )
        } + PluginDataItem(
            id = "savings-round-up",
            title = "零钱攒入",
            subtitle = if (roundUpEnabled) {
                "每天支出向上取整，月末存入 ${roundUpPot?.name ?: "默认接收罐"}"
            } else {
                "按日累计，月末汇总存入默认接收罐"
            },
            trailing = if (roundUpEnabled) "已开启" else "已关闭",
            leadingText = "🪙",
            groupTitle = "自动化",
            badge = if (roundUpEnabled) "已开启" else "",
            clickAction = if (roundUpPot != null) {
                PluginAction.Host(
                    actionId = ACTION_SET_ROUND_UP,
                    params = mapOf(
                        "enabled" to (!roundUpEnabled).toString(),
                        "potId" to roundUpPot.id,
                    ),
                )
            } else {
                null
            },
        ) + PluginDataItem(
            id = "savings-salary-auto",
            title = "工资日转入",
            subtitle = if (salaryEnabled) {
                "工资收入入账时存入 ${salaryPot?.name ?: "默认接收罐"} 的每月计划"
            } else {
                "工资收入入账时自动存入默认接收罐"
            },
            trailing = if (salaryEnabled) "已开启" else "已关闭",
            leadingText = "💼",
            groupTitle = "自动化",
            badge = if (salaryEnabled) "已开启" else "",
            clickAction = if (salaryPot != null) {
                PluginAction.Host(
                    actionId = ACTION_SET_SALARY_AUTO,
                    params = mapOf(
                        "enabled" to (!salaryEnabled).toString(),
                        "potId" to salaryPot.id,
                    ),
                )
            } else {
                null
            },
        )
        return PluginDataResult(
            items = items,
            metrics = listOf(
                PluginMetric(
                    label = "已存总额",
                    value = formatMinor(totalSaved),
                    tone = PluginDataTone.POSITIVE,
                ),
                PluginMetric(
                    label = "可用余额",
                    value = formatSignedMinor(available),
                    tone = if (available < 0L) PluginDataTone.NEGATIVE else PluginDataTone.NEUTRAL,
                ),
                PluginMetric(label = "每月计划", value = formatMinor(monthlyPlan)),
                PluginMetric(label = "进行中", value = "${active.size} 个"),
                PluginMetric(label = "已达成", value = "$achieved 个"),
            ),
            emptyTitle = "还没有存钱罐",
            emptyMessage = "新建一个存钱罐，把预算结余或闲置资金存起来。",
        )
    }

    private fun loadSavingsDetail(context: PluginPageDataContext): PluginDataResult {
        val storage = context.storage
            ?: return PluginDataResult(
                emptyTitle = "无法加载",
                emptyMessage = "插件未获得私有存储授权",
                isError = true,
            )
        applySavingsAutomation(storage)
        val potId = context.request.params["potId"]?.trim().orEmpty()
        if (potId.isBlank()) {
            return PluginDataResult(
                emptyTitle = "缺少存钱罐",
                emptyMessage = "请返回列表重新选择存钱罐。",
                isError = true,
            )
        }
        val pot = readSavingsPots(storage).firstOrNull { it.id == potId }
            ?: return PluginDataResult(
                emptyTitle = "存钱罐不存在",
                emptyMessage = "该存钱罐可能已被删除。",
                isError = true,
            )
        val transfers = readSavingsTransfers(storage)
            .filter { it.potId == potId }
            .sortedWith(
                compareByDescending<SavingsTransfer> { it.occurredOn }
                    .thenByDescending { it.createdAt },
            )
        val balance = savingsBalanceMinor(transfers, potId)
        val progress = pot.targetMinor.takeIf { it > 0L }?.let {
            (balance.toFloat() / it.toFloat()).coerceIn(0f, 1f)
        }
        val required = requiredMonthlyMinor(pot, balance)
        val offset = context.request.offset.coerceAtLeast(0)
        val items = transfers.drop(offset).take(SAVINGS_TRANSFER_PAGE_SIZE).map { transfer ->
            val incoming = transfer.direction == SAVINGS_DIRECTION_IN
            PluginDataItem(
                id = transfer.id,
                title = if (incoming) "存入" else "取出",
                subtitle = buildString {
                    append(transfer.occurredOn)
                    if (transfer.source != SAVINGS_SOURCE_MANUAL) {
                        append(" · ")
                        append(savingsSourceLabel(transfer.source))
                    }
                    if (transfer.note.isNotBlank()) {
                        append(" · ")
                        append(transfer.note)
                    }
                },
                trailing = (if (incoming) "+" else "-") + formatMinor(transfer.amountMinor),
                leadingText = if (incoming) "⬇️" else "⬆️",
                tone = if (incoming) PluginDataTone.POSITIVE else PluginDataTone.NEGATIVE,
                actionsInMenu = transfer.source == SAVINGS_SOURCE_MANUAL,
                actions = if (transfer.source == SAVINGS_SOURCE_MANUAL) {
                    listOf(
                        PluginDataAction(
                            label = "删除",
                            action = PluginAction.Host(
                                actionId = ACTION_DELETE_SAVINGS_TRANSFER,
                                params = mapOf("id" to transfer.id),
                                confirm = PluginConfirmDialog(
                                    title = "删除流水",
                                    message = "删除后存钱罐余额会相应调整，且无法恢复。",
                                    confirmLabel = "删除",
                                ),
                            ),
                        ),
                    )
                } else {
                    emptyList()
                },
            )
        }
        return PluginDataResult(
            items = items,
            metrics = listOf(
                PluginMetric(
                    label = "当前余额",
                    value = formatSignedMinor(balance),
                    tone = if (balance < 0L) PluginDataTone.NEGATIVE else PluginDataTone.POSITIVE,
                ),
                PluginMetric(
                    label = "目标金额",
                    value = if (pot.targetMinor > 0L) formatMinor(pot.targetMinor) else "自由罐",
                ),
                PluginMetric(
                    label = "完成进度",
                    value = progress?.let { "${(it * 100).toInt()}%" } ?: "—",
                    ratio = progress,
                ),
                PluginMetric(
                    label = "每月建议",
                    value = required?.let { formatMinor(it) }
                        ?: if (pot.deadline.isNotBlank()) "已到期" else "—",
                ),
                PluginMetric(
                    label = "目标日期",
                    value = pot.deadline.ifBlank { "未设置" },
                ),
            ),
            emptyTitle = "暂无流水",
            emptyMessage = "存入第一笔钱，开始记录这个目标。",
        )
    }

    private fun savePot(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val id = params["id"]?.trim().orEmpty()
        val name = params["name"]?.trim().orEmpty()
        if (name.isBlank()) return PluginActionResult.Failure("存钱罐名称不能为空")
        if (name.length > MAX_POT_NAME_LENGTH) {
            return PluginActionResult.Failure("存钱罐名称最多 $MAX_POT_NAME_LENGTH 个字")
        }
        val existing = readSavingsPots(storage).firstOrNull { it.id == id }
        val emoji = params["emoji"]?.trim().orEmpty()
            .ifBlank { existing?.emoji ?: DEFAULT_SAVINGS_EMOJI }
        if (emoji.length > MAX_POT_EMOJI_LENGTH) {
            return PluginActionResult.Failure("存钱罐图标不合法")
        }
        val targetMinor = runCatching { parseOptionalAmount(params["target"], "目标金额") }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "目标金额不合法") }
        val monthlyPlanMinor = runCatching {
            parseOptionalAmount(params["monthlyPlan"], "每月计划")
        }.getOrElse { return PluginActionResult.Failure(it.message ?: "每月计划不合法") }
        val deadline = params["deadline"]?.trim().orEmpty().let { raw ->
            if (raw.isBlank()) {
                ""
            } else {
                runCatching { parseDate(raw) }
                    .getOrElse { return PluginActionResult.Failure(it.message ?: "目标日期不合法") }
            }
        }
        val autoSaveDay = params["autoSaveDay"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            raw.toIntOrNull()?.takeIf { it in 0..28 }
                ?: return PluginActionResult.Failure("自动存入日需在 0 到 28 之间，0 表示关闭")
        } ?: 0
        val now = System.currentTimeMillis()
        if (id.isNotBlank() && existing == null) {
            return PluginActionResult.Failure("存钱罐不存在")
        }
        if (existing == null &&
            readSavingsPots(storage).count { !it.archived } >= MAX_SAVINGS_POTS
        ) {
            return PluginActionResult.Failure("最多只能创建 $MAX_SAVINGS_POTS 个存钱罐")
        }
        val pot = if (existing == null) {
            SavingsPot(
                id = "pot_${UUID.randomUUID()}",
                name = name,
                emoji = emoji,
                targetMinor = targetMinor,
                deadline = deadline,
                monthlyPlanMinor = monthlyPlanMinor,
                autoSaveDay = autoSaveDay,
                createdAt = now,
                updatedAt = now,
            )
        } else {
            existing.copy(
                name = name,
                emoji = emoji,
                targetMinor = targetMinor,
                deadline = deadline,
                monthlyPlanMinor = monthlyPlanMinor,
                autoSaveDay = autoSaveDay,
                updatedAt = now,
            )
        }
        return runCatching {
            storage.transaction {
                if (existing == null) {
                    storage.insert(SAVINGS_POT_COLLECTION, json.encodeToString(pot), pot.id)
                } else {
                    storage.update(SAVINGS_POT_COLLECTION, pot.id, json.encodeToString(pot))
                }
            }
            PluginActionResult.Navigate(
                PAGE_SAVINGS_DETAIL,
                mapOf("potId" to pot.id),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("存钱罐保存失败：${error.message ?: "未知错误"}")
        }
    }

    private fun archivePot(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["id"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少存钱罐 ID")
        val pot = readSavingsPots(storage).firstOrNull { it.id == id }
            ?: return PluginActionResult.Failure("存钱罐不存在")
        val archived = context.request.params["archived"]
            ?.trim()
            ?.toBooleanStrictOrNull()
            ?: !pot.archived
        return runCatching {
            storage.update(
                SAVINGS_POT_COLLECTION,
                id,
                json.encodeToString(pot.copy(archived = archived, updatedAt = System.currentTimeMillis())),
            )
            PluginActionResult.Refresh(
                message = if (archived) "已归档存钱罐" else "已恢复存钱罐",
                sourceIds = listOf(SOURCE_SAVINGS, SOURCE_SAVINGS_DETAIL),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("存钱罐状态更新失败：${error.message ?: "未知错误"}")
        }
    }

    private fun editCurrentPot(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["potId"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少存钱罐 ID")
        val pot = readSavingsPots(storage).firstOrNull { it.id == id }
            ?: return PluginActionResult.Failure("存钱罐不存在")
        return PluginActionResult.Navigate(PAGE_SAVINGS_EDIT, potParams(pot))
    }

    private fun transferSavings(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val potId = params["potId"]?.trim().orEmpty()
        if (potId.isBlank()) return PluginActionResult.Failure("缺少存钱罐 ID")
        val pot = readSavingsPots(storage).firstOrNull { it.id == potId }
            ?: return PluginActionResult.Failure("存钱罐不存在")
        if (pot.archived) return PluginActionResult.Failure("请先恢复该存钱罐")
        val direction = when (params["direction"]?.trim()?.lowercase(Locale.ROOT)) {
            SAVINGS_DIRECTION_IN, "存入" -> SAVINGS_DIRECTION_IN
            SAVINGS_DIRECTION_OUT, "取出" -> SAVINGS_DIRECTION_OUT
            else -> return PluginActionResult.Failure("资金方向不合法")
        }
        val amountMinor = runCatching { parseAmount(params["amount"]) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "金额不合法") }
        val occurredOn = runCatching {
            params["date"]?.trim()?.takeIf { it.isNotBlank() }?.let(::parseDate)
                ?: today().toString()
        }.getOrElse { return PluginActionResult.Failure(it.message ?: "日期不合法") }
        val note = params["note"]?.trim().orEmpty()
        if (note.length > MAX_SAVINGS_NOTE_LENGTH) {
            return PluginActionResult.Failure("备注最多 $MAX_SAVINGS_NOTE_LENGTH 个字")
        }
        if (direction == SAVINGS_DIRECTION_OUT) {
            val balance = savingsBalanceMinor(readSavingsTransfers(storage), potId)
            if (amountMinor > balance) {
                return PluginActionResult.Failure("取出金额不能超过当前余额")
            }
        }
        val transfer = SavingsTransfer(
            id = "st_${UUID.randomUUID()}",
            potId = potId,
            direction = direction,
            amountMinor = amountMinor,
            occurredOn = occurredOn,
            source = SAVINGS_SOURCE_MANUAL,
            note = note,
            createdAt = System.currentTimeMillis(),
        )
        return runCatching {
            storage.transaction {
                storage.insert(
                    SAVINGS_TRANSFER_COLLECTION,
                    json.encodeToString(transfer),
                    transfer.id,
                )
            }
            PluginActionResult.Refresh(
                message = if (direction == SAVINGS_DIRECTION_IN) {
                    "已存入 ${formatMinor(amountMinor)}"
                } else {
                    "已取出 ${formatMinor(amountMinor)}"
                },
                clearInputIds = listOf("amount", "note"),
                sourceIds = listOf(SOURCE_SAVINGS, SOURCE_SAVINGS_DETAIL),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("存取失败：${error.message ?: "未知错误"}")
        }
    }

    private fun deleteSavingsTransfer(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val id = context.request.params["id"]?.trim().orEmpty()
        if (id.isBlank()) return PluginActionResult.Failure("缺少流水 ID")
        val record = storage.get(SAVINGS_TRANSFER_COLLECTION, id)
            ?: return PluginActionResult.Failure("流水不存在")
        val transfer = runCatching {
            json.decodeFromString<SavingsTransfer>(record.payload)
        }.getOrNull() ?: return PluginActionResult.Failure("流水数据损坏")
        if (transfer.source != SAVINGS_SOURCE_MANUAL) {
            return PluginActionResult.Failure("只能删除手动存取流水")
        }
        if (transfer.direction == SAVINGS_DIRECTION_IN) {
            val balance = savingsBalanceMinor(readSavingsTransfers(storage), transfer.potId)
            if (transfer.amountMinor > balance) {
                return PluginActionResult.Failure("当前余额不足以删除这笔存入记录")
            }
        }
        return runCatching {
            storage.transaction {
                storage.delete(SAVINGS_TRANSFER_COLLECTION, id)
            }
            PluginActionResult.Refresh(
                message = "已删除流水",
                sourceIds = listOf(SOURCE_SAVINGS, SOURCE_SAVINGS_DETAIL),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("删除流水失败：${error.message ?: "未知错误"}")
        }
    }

    private fun roundUpAmountMinor(entries: List<LedgerEntry>, month: YearMonth): Long {
        val dailyExpenses = entries
            .filter { it.direction == "expense" }
            .filter { entry ->
                runCatching {
                    YearMonth.from(LocalDate.parse(entry.occurredOn)) == month
                }.getOrDefault(false)
            }
            .groupBy { it.occurredOn }
            .mapValues { (_, items) -> items.sumOf { it.amountMinor } }
        return dailyExpenses.values.sumOf { total ->
            val remainder = total % 100L
            if (remainder == 0L) 0L else 100L - remainder
        }
    }

    /**
     * 打开存钱罐页面时执行一次懒自动化：
     * - 到自动存入日的存钱罐各存入一次（按月幂等）；
     * - 开启零钱攒入时，为上一个自然月生成一条汇总流入。
     */
    private fun applySavingsAutomation(storage: PluginStorage) {
        val today = today()
        val currentMonth = YearMonth.from(today)
        val budget = readBudgetRecord(storage)
        val pots = readSavingsPots(storage)
        if (pots.isEmpty()) return
        val entries = readAllEntries(storage)
        val existing = readSavingsTransfers(storage).toMutableList()
        var available = netCashflowMinor(entries) - savingsTotalMinor(existing)
        val now = System.currentTimeMillis()
        val pending = mutableListOf<SavingsTransfer>()

        pots.filter { !it.archived && it.autoSaveDay > 0 && it.monthlyPlanMinor > 0L }
            .forEach { pot ->
                if (today.dayOfMonth >= pot.autoSaveDay) {
                    val note = "自动存入 $currentMonth"
                    val exists = existing.any {
                        it.potId == pot.id && it.source == SAVINGS_SOURCE_AUTO && it.note == note
                    }
                    if (!exists && available >= pot.monthlyPlanMinor) {
                        pending += SavingsTransfer(
                            id = "st_${UUID.randomUUID()}",
                            potId = pot.id,
                            direction = SAVINGS_DIRECTION_IN,
                            amountMinor = pot.monthlyPlanMinor,
                            occurredOn = today.toString(),
                            source = SAVINGS_SOURCE_AUTO,
                            note = note,
                            createdAt = now,
                        )
                        available -= pot.monthlyPlanMinor
                    }
                }
            }

        if (budget?.roundUpEnabled == true) {
            val previousMonth = currentMonth.minusMonths(1)
            val potId = budget.roundUpPotId.ifBlank { budget.carryPotId }
            val pot = pots.firstOrNull { it.id == potId && !it.archived }
            if (pot != null) {
                val note = "零钱攒入 $previousMonth"
                val exists = existing.any {
                    it.potId == pot.id && it.source == SAVINGS_SOURCE_ROUND_UP && it.note == note
                }
                if (!exists) {
                    val amount = roundUpAmountMinor(entries, previousMonth)
                    if (amount > 0L && available >= amount) {
                        pending += SavingsTransfer(
                            id = "st_${UUID.randomUUID()}",
                            potId = pot.id,
                            direction = SAVINGS_DIRECTION_IN,
                            amountMinor = amount,
                            occurredOn = previousMonth.atEndOfMonth().toString(),
                            source = SAVINGS_SOURCE_ROUND_UP,
                            note = note,
                            createdAt = now,
                        )
                    }
                }
            }
        }

        if (pending.isEmpty()) return
        runCatching {
            storage.transaction {
                pending.forEach { transfer ->
                    storage.insert(
                        SAVINGS_TRANSFER_COLLECTION,
                        json.encodeToString(transfer),
                        transfer.id,
                    )
                }
            }
        }
    }

    private fun spendRedeem(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val potId = params["potId"]?.trim().orEmpty()
        if (potId.isBlank()) return PluginActionResult.Failure("缺少存钱罐 ID")
        val pot = readSavingsPots(storage).firstOrNull { it.id == potId }
            ?: return PluginActionResult.Failure("存钱罐不存在")
        if (pot.archived) return PluginActionResult.Failure("请先恢复该存钱罐")
        val amountMinor = runCatching { parseAmount(params["amount"]) }
            .getOrElse { return PluginActionResult.Failure(it.message ?: "金额不合法") }
        val category = params["category"]?.trim().orEmpty().ifBlank { "其他" }
        if (category.length > 40) return PluginActionResult.Failure("分类最多 40 个字")
        val occurredOn = runCatching {
            params["date"]?.trim()?.takeIf { it.isNotBlank() }?.let(::parseDate)
                ?: today().toString()
        }.getOrElse { return PluginActionResult.Failure(it.message ?: "日期不合法") }
        val note = params["note"]?.trim().orEmpty()
        if (note.length > MAX_SAVINGS_NOTE_LENGTH) {
            return PluginActionResult.Failure("备注最多 $MAX_SAVINGS_NOTE_LENGTH 个字")
        }
        val requestId = params["requestId"]?.trim().orEmpty()
        val transfers = readSavingsTransfers(storage)
        if (requestId.isNotBlank() &&
            transfers.any { it.requestId == requestId && it.source == SAVINGS_SOURCE_SPEND_REDEEM }
        ) {
            return PluginActionResult.Refresh(
                message = "该核销请求已处理",
                sourceIds = listOf(SOURCE_ENTRIES, SOURCE_SUMMARY, SOURCE_SAVINGS, SOURCE_SAVINGS_DETAIL),
            )
        }
        val balance = savingsBalanceMinor(transfers, potId)
        if (amountMinor > balance) {
            return PluginActionResult.Failure("存款余额不足，当前可用 ${formatMinor(balance)}")
        }
        val now = System.currentTimeMillis()
        val entry = LedgerEntry(
            id = UUID.randomUUID().toString(),
            amountMinor = amountMinor,
            direction = "expense",
            category = category,
            occurredOn = occurredOn,
            note = note,
            createdAt = now,
            updatedAt = now,
        )
        val transfer = SavingsTransfer(
            id = "st_${UUID.randomUUID()}",
            potId = potId,
            direction = SAVINGS_DIRECTION_OUT,
            amountMinor = amountMinor,
            occurredOn = occurredOn,
            source = SAVINGS_SOURCE_SPEND_REDEEM,
            linkedEntryId = entry.id,
            note = note,
            createdAt = now,
            requestId = requestId,
        )
        return runCatching {
            storage.transaction {
                storage.insert(COLLECTION, json.encodeToString(entry), entry.id)
                storage.insert(
                    SAVINGS_TRANSFER_COLLECTION,
                    json.encodeToString(transfer),
                    transfer.id,
                )
            }
            runCatching { rememberCategory(storage, category, "") }
            PluginActionResult.Refresh(
                message = "已使用存款记一笔支出 ${formatMinor(amountMinor)}",
                clearInputIds = listOf("amount", "category", "note"),
                sourceIds = listOf(
                    SOURCE_ENTRIES,
                    SOURCE_SUMMARY,
                    SOURCE_BUDGET,
                    SOURCE_SAVINGS,
                    SOURCE_SAVINGS_DETAIL,
                ),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("使用存款失败：${error.message ?: "未知错误"}")
        }
    }

    private fun setRoundUp(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val enabled = params["enabled"]?.trim()?.toBooleanStrictOrNull()
            ?: return PluginActionResult.Failure("缺少零钱攒入开关")
        val now = System.currentTimeMillis()
        val budget = readBudgetRecord(storage) ?: LedgerBudget(amountMinor = 0L, updatedAt = now)
        if (enabled) {
            val potId = params["potId"]?.trim().orEmpty().ifBlank {
                budget.roundUpPotId.ifBlank { budget.carryPotId }
            }
            val pot = readSavingsPots(storage).firstOrNull { it.id == potId && !it.archived }
                ?: return PluginActionResult.Failure("请先设置默认接收罐")
            return runCatching {
                writeBudget(
                    storage,
                    budget.copy(
                        roundUpEnabled = true,
                        roundUpPotId = pot.id,
                        updatedAt = now,
                    ),
                )
                PluginActionResult.Refresh(
                    message = "已开启零钱攒入：${pot.name}",
                    sourceIds = listOf(SOURCE_BUDGET, SOURCE_SAVINGS),
                )
            }.getOrElse { error ->
                PluginActionResult.Failure("零钱攒入设置失败：${error.message ?: "未知错误"}")
            }
        }
        return runCatching {
            writeBudget(storage, budget.copy(roundUpEnabled = false, updatedAt = now))
            PluginActionResult.Refresh(
                message = "已关闭零钱攒入",
                sourceIds = listOf(SOURCE_BUDGET, SOURCE_SAVINGS),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("零钱攒入设置失败：${error.message ?: "未知错误"}")
        }
    }

    private fun maybeSalaryAutoSave(
        storage: PluginStorage,
        entry: LedgerEntry,
        now: Long,
    ) {
        if (entry.direction != "income" || !entry.category.contains("工资")) return
        val budget = readBudgetRecord(storage) ?: return
        if (!budget.salaryAutoEnabled) return
        val potId = budget.salaryPotId.ifBlank { budget.carryPotId }
        val pot = readSavingsPots(storage).firstOrNull { it.id == potId && !it.archived }
            ?: return
        if (pot.monthlyPlanMinor <= 0L) return
        val transfers = readSavingsTransfers(storage)
        if (transfers.any {
                it.linkedEntryId == entry.id && it.source == SAVINGS_SOURCE_AUTO
            }
        ) {
            return
        }
        val available = netCashflowMinor(readAllEntries(storage)) - savingsTotalMinor(transfers)
        if (available < pot.monthlyPlanMinor) return
        val transfer = SavingsTransfer(
            id = "st_${UUID.randomUUID()}",
            potId = pot.id,
            direction = SAVINGS_DIRECTION_IN,
            amountMinor = pot.monthlyPlanMinor,
            occurredOn = entry.occurredOn,
            source = SAVINGS_SOURCE_AUTO,
            linkedEntryId = entry.id,
            note = "工资日转入",
            createdAt = now,
        )
        storage.insert(SAVINGS_TRANSFER_COLLECTION, json.encodeToString(transfer), transfer.id)
    }

    private fun setSalaryAuto(context: PluginActionContext): PluginActionResult {
        val storage = context.storage
            ?: return PluginActionResult.Failure("插件未获得私有存储授权")
        val params = context.request.params
        val enabled = params["enabled"]?.trim()?.toBooleanStrictOrNull()
            ?: return PluginActionResult.Failure("缺少工资日转入开关")
        val now = System.currentTimeMillis()
        val budget = readBudgetRecord(storage) ?: LedgerBudget(amountMinor = 0L, updatedAt = now)
        if (enabled) {
            val potId = params["potId"]?.trim().orEmpty().ifBlank {
                budget.salaryPotId.ifBlank { budget.carryPotId }
            }
            val pot = readSavingsPots(storage).firstOrNull { it.id == potId && !it.archived }
                ?: return PluginActionResult.Failure("请先设置默认接收罐")
            return runCatching {
                writeBudget(
                    storage,
                    budget.copy(
                        salaryAutoEnabled = true,
                        salaryPotId = pot.id,
                        updatedAt = now,
                    ),
                )
                PluginActionResult.Refresh(
                    message = "已开启工资日转入：${pot.name}",
                    sourceIds = listOf(SOURCE_BUDGET, SOURCE_SAVINGS),
                )
            }.getOrElse { error ->
                PluginActionResult.Failure("工资日转入设置失败：${error.message ?: "未知错误"}")
            }
        }
        return runCatching {
            writeBudget(storage, budget.copy(salaryAutoEnabled = false, updatedAt = now))
            PluginActionResult.Refresh(
                message = "已关闭工资日转入",
                sourceIds = listOf(SOURCE_BUDGET, SOURCE_SAVINGS),
            )
        }.getOrElse { error ->
            PluginActionResult.Failure("工资日转入设置失败：${error.message ?: "未知错误"}")
        }
    }

    private fun parseAmount(raw: String?): Long {
        val input = raw?.trim().orEmpty()
        require(input.isNotEmpty()) { "金额不能为空" }
        val amount = try {
            BigDecimal(input)
        } catch (error: NumberFormatException) {
            throw IllegalArgumentException("金额格式不正确", error)
        }
        require(amount > BigDecimal.ZERO) { "金额必须大于 0" }
        val minor = try {
            amount.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException("金额最多保留两位小数，且不能超过上限", error)
        }
        require(minor in 1..MAX_AMOUNT_MINOR) { "金额超出支持范围" }
        return minor
    }

    private fun parseDate(raw: String?): String {
        val input = raw?.trim().orEmpty()
        require(input.isNotEmpty()) { "日期不能为空" }
        return try {
            LocalDate.parse(input).toString()
        } catch (error: DateTimeParseException) {
            throw IllegalArgumentException("日期格式应为 YYYY-MM-DD", error)
        }
    }

    private fun parseDirection(raw: String?): String =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "支出", "expense" -> "expense"
            "收入", "income" -> "income"
            else -> throw IllegalArgumentException("收支方向只能填写支出或收入")
        }

    private fun normalizeDirection(value: String?): String? =
        when (value?.trim()?.lowercase(Locale.ROOT)) {
            "支出", "expense" -> "expense"
            "收入", "income" -> "income"
            else -> null
        }

    private fun listParams(params: Map<String, String>): Map<String, String> = buildMap {
        put("period", parsePeriodMode(params["period"]))
        put("anchor", parseAnchor(params["anchor"]).toString())
        params["query"]?.trim()?.takeIf { it.isNotBlank() }?.let { put("query", it) }
        normalizeDirection(params["direction"])?.let { put("direction", it) }
    }

    private const val MAX_AMOUNT_MINOR = 1_000_000_000_000L
}
