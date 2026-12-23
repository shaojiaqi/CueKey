package com.cuekey.keyboard.core

import java.time.Clock
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Provides deterministic, unit-testable local real-time anchors and Chinese time-of-day periods
 * for cross-day relative date resolution across Judge, Draft, DraftCheck, Refine, and AskAI.
 */
data class TimeContextAnchor(
    val dateIso: String,
    val monthDay: String,
    val weekdayZh: String,
    val timeHm: String,
    val periodZh: String,
    val yesterdayMonthDay: String,
    val yesterdayWeekdayZh: String,
    val tomorrowMonthDay: String,
    val tomorrowWeekdayZh: String
) {
    fun formatPromptHeader(): String {
        return "当前真实时间：$dateIso（$weekdayZh）$timeHm，当前时段：$periodZh" +
            "（凌晨/早上/上午/中午/下午/傍晚/晚上/深夜）；" +
            "昨天=$yesterdayMonthDay（$yesterdayWeekdayZh），今天=$monthDay（$weekdayZh），明天=$tomorrowMonthDay（$tomorrowWeekdayZh）"
    }

    fun cacheBucketKey(): String = "$dateIso|$periodZh"
}

object TimeContextProvider {

    private val dateIsoFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val timeHmFmt = DateTimeFormatter.ofPattern("HH:mm")

    fun now(clock: Clock = Clock.systemDefaultZone()): ZonedDateTime = ZonedDateTime.now(clock)

    fun anchor(now: ZonedDateTime): TimeContextAnchor {
        val yesterday = now.minusDays(1)
        val tomorrow = now.plusDays(1)
        return TimeContextAnchor(
            dateIso = now.format(dateIsoFmt),
            monthDay = "${now.monthValue}月${now.dayOfMonth}日",
            weekdayZh = weekdayZh(now.dayOfWeek),
            timeHm = now.format(timeHmFmt),
            periodZh = resolvePeriodZh(now.hour, now.minute),
            yesterdayMonthDay = "${yesterday.monthValue}月${yesterday.dayOfMonth}日",
            yesterdayWeekdayZh = weekdayZh(yesterday.dayOfWeek),
            tomorrowMonthDay = "${tomorrow.monthValue}月${tomorrow.dayOfMonth}日",
            tomorrowWeekdayZh = weekdayZh(tomorrow.dayOfWeek)
        )
    }

    fun anchor(clock: Clock = Clock.systemDefaultZone()): TimeContextAnchor = anchor(now(clock))

    fun resolvePeriodZh(hour: Int, minute: Int = 0): String {
        val totalMinutes = hour * 60 + minute
        return when {
            totalMinutes < 5 * 60 -> "凌晨"
            totalMinutes < 8 * 60 -> "早上"
            totalMinutes < 11 * 60 + 30 -> "上午"
            totalMinutes < 13 * 60 + 30 -> "中午"
            totalMinutes < 17 * 60 + 30 -> "下午"
            totalMinutes < 19 * 60 -> "傍晚"
            totalMinutes < 22 * 60 + 30 -> "晚上"
            else -> "深夜"
        }
    }

    fun weekdayZh(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }

    val TEMPORAL_REASONING_RULES: String = """
- 跨天相对日期换算：必须结合对话中的「[时间: ...]」锚点与上方「当前真实时间」判断每条消息何时发出；若对方在昨天说「明天……」，今天回复必须换算成「今天……」；同理准确换算「今天/明天/后天/昨天/这周/下周/下个月」，绝不机械照搬过时的相对词。
- 当前时段一致：回复语气、称呼与关怀必须符合「当前真实时段」（例如现在是早上，绝不能说「大晚上」「早点睡」「晚安」；若是今早回复昨晚消息，应自然按今早语境承接）。
- 记忆事实绝对日期化：提炼待写入长期档案的新事实时，必须把相对时间换算成具体日期（如把昨天说的「明天一早带外婆去医院」提炼为具体「X月X日一早带外婆去医院」），禁止保留过几天就失效的相对时间词。
""".trimIndent()
}
