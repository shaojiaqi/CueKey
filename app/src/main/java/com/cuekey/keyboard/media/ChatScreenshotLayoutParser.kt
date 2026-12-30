package com.cuekey.keyboard.media

import kotlin.math.abs
import kotlin.math.max

/**
 * Optional color hint sampled from the bubble background around a recognized text line.
 * Helps disambiguate very short 1-2 character messages (e.g. "好", "嗯") near the center.
 */
enum class PixelToneHint {
    UNKNOWN,
    SELF_TINT,
    OTHER_TINT
}

/**
 * Normalized OCR text line in [0.0, 1.0] screen coordinates.
 */
data class OcrTextLine(
    val text: String,
    val leftRatio: Float,
    val topRatio: Float,
    val rightRatio: Float,
    val bottomRatio: Float,
    val pixelToneHint: PixelToneHint = PixelToneHint.UNKNOWN
) {
    val centerXRatio: Float get() = (leftRatio + rightRatio) / 2f
    val widthRatio: Float get() = (rightRatio - leftRatio).coerceAtLeast(0f)
    val heightRatio: Float get() = (bottomRatio - topRatio).coerceAtLeast(0f)
}

enum class MessageSpeaker {
    OTHER,
    SELF
}

data class ParsedChatMessage(
    val speaker: MessageSpeaker,
    val senderName: String? = null,
    val text: String,
    val topRatio: Float,
    val bottomRatio: Float
)

data class ParsedChatScreenshot(
    val detectedContactName: String?,
    val messages: List<ParsedChatMessage>,
    val formattedTranscript: String,
    val totalCharCount: Int,
    val looksLikeImageHeavy: Boolean,
    val rawLineCount: Int,
    val timestamps: List<String> = emptyList(),
    val isGroupChat: Boolean = false,
    val hasRecentImageOrUncertainMedia: Boolean = false
)

/**
 * Pure Kotlin deterministic parser that converts on-device OCR lines + normalized bounding boxes
 * into structured chat transcripts (`[对方]` / `[我]` / `[对方·群成员]` + top-bar contact name).
 */
object ChatScreenshotLayoutParser {

    private const val STATUS_BAR_MAX_Y = 0.045f
    private const val HEADER_MAX_Y = 0.105f
    private const val HEADER_CORE_MIN_Y = 0.045f
    private const val HEADER_CORE_MAX_Y = 0.095f
    private const val BOTTOM_INPUT_FALLBACK_MIN_Y = 0.925f
    private const val BOTTOM_INPUT_DETECT_MIN_Y = 0.88f
    const val IMAGE_HEAVY_CHAR_THRESHOLD = 12
    const val IMAGE_PLACEHOLDER = "[图片]"
    private const val TINY_IMAGE_HEIGHT_RATIO_TO_BODY = 0.50f

    private val timestampRegex = Regex(
        "^(?:" +
            "(?:(?:昨天|前天|今天)\\s*)?(?:上午|下午|晚上|凌晨|中午|早上)?\\s*\\d{1,2}[:：]\\d{2}" +
            "|(?:AM|PM)\\s*\\d{1,2}[:：]\\d{2}" +
            "|\\d{1,2}[:：]\\d{2}\\s*(?:AM|PM)" +
            "|\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}日?(?:\\s*(?:星期|周)[一二三四五六日天])?(?:\\s*(?:上午|下午|晚上|凌晨|中午|早上|AM|PM)?\\s*\\d{1,2}[:：]\\d{2})?" +
            "|\\d{1,2}月\\d{1,2}日(?:\\s*(?:星期|周)[一二三四五六日天])?(?:\\s*(?:上午|下午|晚上|凌晨|中午|早上|AM|PM)?\\s*\\d{1,2}[:：]\\d{2})?" +
            "|(?:星期|周)[一二三四五六日天](?:\\s*(?:上午|下午|晚上|凌晨|中午|早上|AM|PM)?\\s*\\d{1,2}[:：]\\d{2})?" +
            "|(?:Yesterday|Today|Mon|Tue|Wed|Thu|Fri|Sat|Sun)(?:,?\\s*(?:AM|PM)?\\s*\\d{1,2}:\\d{2}(?:\\s*(?:AM|PM))?)?" +
            ")$",
        RegexOption.IGNORE_CASE
    )

    private val systemNoticeRegex = Regex(
        "(?:撤回了一条消息|已是好友|以下为新消息|拍了拍|邀请.*加入群聊|移出群聊|修改群名为|开启了朋友验证|以上是打招呼的内容|你已添加了|现在可以开始聊天了|消息已发出，但被对方拒收|对方正在输入|^重新编辑$|YOU MATCHED WITH|end-to-end encrypted|messages and calls are end-to-end|Security code changed)",
        RegexOption.IGNORE_CASE
    )

    // Structured WeChat / IM non-text cards (red packets, transfers, call statuses, mini-program footers)
    private val structuredCardNoiseRegex = Regex(
        "^(?:微信红包|恭喜发财[，,\\s]*大吉大利|微信转账|待收款|已收款|已退还|已过期|通话时长\\s*\\d{1,2}:\\d{2}(?::\\d{2})?|对方已拒绝|对方已取消|已取消|已拒绝|未接听|小程序|视频号|公众号名片|个人名片|位置共享)$",
        RegexOption.IGNORE_CASE
    )

    private val currencyAmountOnlyRegex = Regex("^[¥￥$€£]\\s*\\d+(?:\\.\\d{1,2})?$")

    // Inline WhatsApp / Telegram / Tinder bubble timestamp with optional read checkmarks (e.g. "14:32 ✓✓")
    private val inlineBubbleTimeCheckRegex = Regex(
        "^(?:\\d{1,2}:\\d{2}(?:\\s*(?:AM|PM))?\\s*[✓✔]{1,2}|[✓✔]{1,2}\\s*\\d{1,2}:\\d{2})$",
        RegexOption.IGNORE_CASE
    )

    private val bottomChromeKeywords = listOf(
        "按住说话", "按住 说话", "复制示例消息", "填入直白草稿",
        "沙盒输入框", "在这里测试", "点击键盘里的候选", "先研判局势"
    )

    private val bottomInputPlaceholderRegex = Regex(
        "^(?:信息(?:\\.{2,3}|…)?|发消息(?:\\.{2,3}|…)?|输入消息(?:\\.{2,3}|…)?|输入内容(?:\\.{2,3}|…)?|按住\\s*说话|说点什么(?:\\.{2,3}|…)?|聊点什么(?:\\.{2,3}|…)?|Message(?:\\.{2,3}|…)?|Type a message(?:\\.{2,3}|…)?|Send a message(?:\\.{2,3}|…)?|Write a message(?:\\.{2,3}|…)?|Say something(?:\\.{2,3}|…)?)$",
        RegexOption.IGNORE_CASE
    )

    private val bottomSendButtonRegex = Regex("^(?:发送|Send)$", RegexOption.IGNORE_CASE)

    private val bubbleDeliveryStatusRegex = Regex(
        "^(?:已发送|已送达|已送達|已读|已讀|未读|未讀|发送中|发送失败|Sent|Delivered|Read|Seen|Sending)$",
        RegexOption.IGNORE_CASE
    )

    // Distinctive UI strings belonging to our own IME panel (for auto-cropping if user forgot to hide keyboard)
    private val ownKeyboardStrongSignatures = listOf(
        "读剪贴板", "体检草稿", "换一批", "读输入框问", "读剪贴板问", "读截图问",
        "+追加剪贴板", "用 VL 看图", "改用 VL 看画面", "先研判局势，再生成建议"
    )

    private val ownKeyboardToolbarTokens = setOf(
        "回消息", "问 AI", "问AI", "读截图", "帮我写", "破冰", "清屏", "收起",
        "切键盘", "语音改", "@符", "自然接话", "轻松幽默", "情绪承接", "温和推进", "留白拉扯", "礼貌收尾"
    )

    private val headerIgnoreTokens = setOf(
        "<", "←", "‹", "«", "×", "x", "X", "...", "···", "•••", "⋮", "返回", "搜索", "微信",
        "CueKey", "CueKey · 分寸键盘", "CueKey 分寸键盘", "分寸键盘",
        "AI 研判键盘", "AI研判键盘", "引导", "模型", "档案", "风格", "沙盒"
    )

    private val commonShortReplies = setOf(
        "好", "嗯", "行", "哦", "噢", "是", "对", "不", "没", "哈", "好的", "嗯嗯", "行啊",
        "收到", "可以", "没问题", "谢谢", "晚安", "早安", "ok", "OK", "Ok", "yes", "no"
    )

    private val groupCountSuffixRegex = Regex("\\s*[（(]\\s*\\d+\\s*[)）]\\s*$")
    private val leadingUnreadBadgeRegex = Regex("^\\s*(?:[（(\\[]\\d+\\+?[)）\\]]\\s*|\\d+\\+?\\s+)")
    private val pureUnreadBadgeRegex = Regex("^[<←‹«\\s（(\\[]*\\d+\\+?[)）\\]\\s>]*$")
    private val leadingArrowRegex = Regex("^[<←‹«\\s]+")
    private val trailingMenuRegex = Regex("[…·•⋮\\s]+$")
    private val mockHeaderRegex = Regex("^(?:模拟对话|聊天记录|对话)\\s*[·.•:：\\-\\s]+\\s*(.+)$")
    private val quoteBarPrefixRegex = Regex("^([^:：\\n]{1,22})([:：])\\s*(\\S.*)$")
    private val nonQuoteSchemeRegex = Regex("^(?:https?|ftp|mailto|tel|file|ssh|\\d{1,2})$", RegexOption.IGNORE_CASE)
    private val voiceDurationRegex = Regex("^\\d{1,3}\\s*[\"”'’″]+$")
    private val stickerSleepNoiseRegex = Regex("^[zZ]{2,6}$")
    private val pinnedBannerKeywords = listOf("群公告", "置顶", "Pinned")
    private val nonChatSettingsHeaders = setOf(
        "设置", "系统设置", "Settings", "通用", "General", "辅助功能", "无障碍",
        "应用信息", "App info", "关于手机", "关于本机"
    )
    private val nonChatSettingsMenuTokens = setOf(
        "WLAN", "Wi-Fi", "无线局域网", "蓝牙", "Bluetooth", "移动网络", "蜂窝网络",
        "飞行模式", "个人热点", "通知", "Notifications", "声音", "声音与振动",
        "显示", "显示与亮度", "壁纸", "壁纸与个性化", "电池", "Battery",
        "存储", "存储空间", "隐私", "安全", "安全与隐私", "无障碍", "辅助功能",
        "通用", "系统", "系统更新", "软件更新", "关于手机", "关于本机",
        "应用", "应用管理", "密码与账号", "面容 ID 与密码", "位置信息", "VPN"
    )
    private val headerFileStatusNoiseRegex = Regex(
        "(?:(?:^|[^A-Za-z])\\d+(?:\\.\\d+)?\\s*(?:KB|MB|GB|TB)(?![A-Za-z])|未下载|已下载|已过期|下载中|正在下载|已失效|查看原图)",
        RegexOption.IGNORE_CASE
    )
    private val standaloneFileCardStatusRegex = Regex(
        "^(?:\\d+(?:\\.\\d+)?\\s*(?:KB|MB|GB|TB)(?:\\s*(?:未下载|已下载|已过期|下载中|正在下载|已失效))?|未下载|已下载|已过期|下载中|正在下载|已失效|查看原图)$",
        RegexOption.IGNORE_CASE
    )

    fun parse(rawLines: List<OcrTextLine>): ParsedChatScreenshot {
        val cleaned = rawLines
            .map { it.copy(text = it.text.trim()) }
            .filter { it.text.isNotEmpty() }
            .sortedWith(compareBy<OcrTextLine>({ it.topRatio }, { it.leftRatio }))

        if (cleaned.isEmpty()) {
            return ParsedChatScreenshot(
                detectedContactName = null,
                messages = emptyList(),
                formattedTranscript = "",
                totalCharCount = 0,
                looksLikeImageHeavy = true,
                rawLineCount = 0
            )
        }

        // 0. Detect if our own AI keyboard is visible in the screenshot and crop everything from its top bar down
        val ownKeyboardCutoffY = detectOwnKeyboardTopY(cleaned)
        // 0.5 Dynamically anchor bottom cutoff just above the host app's input bar when present,
        //     falling back to 0.925f so bottom-most replies at y ~ 0.88-0.91 are preserved after IME hides.
        val dynamicBottomInputY = detectBottomInputBarTopY(cleaned, ownKeyboardCutoffY)
        val effectiveBottomCutoffY = dynamicBottomInputY?.let { it - 0.008f }
            ?: BOTTOM_INPUT_FALLBACK_MIN_Y

        // 1. Remove top status bar, our own keyboard area (if open), & bottom keyboard/input area
        val bodyAndHeader = cleaned.filter { line ->
            val inStatusBar = line.bottomRatio <= STATUS_BAR_MAX_Y || line.topRatio < 0.036f
            val inOwnKeyboard = ownKeyboardCutoffY != null && line.topRatio >= ownKeyboardCutoffY - 0.006f
            val inBottomArea = line.topRatio >= effectiveBottomCutoffY
            val isBottomControl = line.topRatio >= 0.72f && (
                isBottomChromeLine(line.text) ||
                    isBottomSendButton(line) ||
                    isBottomInputPlaceholder(line.text)
                )
            val isAppChrome = isAppChromeLine(line.text)
            !inStatusBar && !inOwnKeyboard && !inBottomArea && !isBottomControl && !isAppChrome
        }

        // 2. Extract contact name from header band (or sandbox mock chat header)
        val headerResult = extractHeaderContact(bodyAndHeader)
        val detectedContactName = headerResult.contactName
        val headerCutoffY = headerResult.cutoffY

        // 3. Separate preserved chat timestamp anchors from speaker lines (still filtering non-time system notices)
        val timestampLines = mutableListOf<OcrTextLine>()
        val chatLines = mutableListOf<OcrTextLine>()
        for (line in bodyAndHeader) {
            if (line.topRatio <= headerCutoffY) continue
            if (isSystemNotice(line)) continue
            if (isBottomChromeLine(line.text)) continue
            if (isBubbleDeliveryStatus(line)) continue
            if (isStandaloneFileCardStatus(line.text)) continue
            if (isStructuredCardNoise(line, bodyAndHeader)) continue
            if (isInlineBubbleTimeWithChecks(line)) continue
            if (isGroupPinnedAnnouncement(line, headerCutoffY, headerResult.isGroupChat)) continue
            if (isStickerOrEmojiNoise(line)) continue
            if (isChatTimestamp(line)) {
                timestampLines.add(line)
            } else {
                chatLines.add(line)
            }
        }

        // 3.5 Guard against non-chat system settings/menu pages being misparsed as chat turns
        if (looksLikeNonChatSettingsPage(detectedContactName, chatLines, timestampLines)) {
            return ParsedChatScreenshot(
                detectedContactName = null,
                messages = emptyList(),
                formattedTranscript = "",
                totalCharCount = 0,
                looksLikeImageHeavy = true,
                rawLineCount = cleaned.size,
                timestamps = emptyList(),
                isGroupChat = false
            )
        }

        // 4. Classify each speaker line as OTHER / SELF (with explicit prefix & pixel-tone support)
        val initialClassified = chatLines.map { line ->
            classifyLine(line, detectedContactName)
        }

        // 5. Reconcile wrapped trailing short lines inside multi-line right-aligned SELF bubbles
        //    (e.g., a short URL tail or short final line left-aligned inside a green bubble with centerX < 0.5)
        val timestampYs = timestampLines.map { it.topRatio }
        val reconciled = reconcileSameBubbleContinuations(initialClassified, timestampYs)

        // 5.5 Isolate dense tiny-font text inside chat image thumbnails so it never pollutes normal bubbles
        val referenceBodyHeight = computeReferenceBodyHeight(chatLines)
        val classified = collapseDenseTinyImageBlocks(reconciled, timestampYs, referenceBodyHeight)

        // 6. Merge multi-line bubbles, attach WeChat/IM quote bars, and detect optional group sender names
        val messages = mergeBubblesAndGroupSenders(classified, timestampYs)

        // 7. Format structured transcript interleaving [时间: ...] anchors in exact chronological vertical order
        data class TimelineEntry(val topRatio: Float, val orderPriority: Int, val formatted: String)
        val timeline = mutableListOf<TimelineEntry>()
        for (ts in timestampLines) {
            timeline.add(TimelineEntry(ts.topRatio, 0, "[时间: ${ts.text}]"))
        }
        for (msg in messages) {
            val tag = when {
                msg.speaker == MessageSpeaker.SELF -> "[我]"
                !msg.senderName.isNullOrBlank() -> "[对方·${msg.senderName}]"
                else -> "[对方]"
            }
            timeline.add(TimelineEntry(msg.topRatio, 1, "$tag ${msg.text}"))
        }
        timeline.sortWith(compareBy<TimelineEntry>({ it.topRatio }, { it.orderPriority }))

        val transcriptLines = mutableListOf<String>()
        if (!detectedContactName.isNullOrBlank()) {
            transcriptLines.add("聊天对象：$detectedContactName")
        }
        for (entry in timeline) {
            transcriptLines.add(entry.formatted)
        }

        val totalChars = messages.sumOf { msg ->
            if (msg.text == IMAGE_PLACEHOLDER) 0 else msg.text.replace(Regex("\\s+"), "").length
        }
        val recentHasImage = messages.takeLast(2).any { it.text == IMAGE_PLACEHOLDER }
        val unknownTintRatio = if (chatLines.isNotEmpty()) {
            chatLines.count { it.pixelToneHint == PixelToneHint.UNKNOWN }.toFloat() / chatLines.size.toFloat()
        } else {
            0f
        }
        val highUnknownWallpaper = chatLines.size >= 3 && unknownTintRatio >= 0.75f
        return ParsedChatScreenshot(
            detectedContactName = detectedContactName,
            messages = messages,
            formattedTranscript = transcriptLines.joinToString("\n"),
            totalCharCount = totalChars,
            looksLikeImageHeavy = totalChars < IMAGE_HEAVY_CHAR_THRESHOLD,
            rawLineCount = cleaned.size,
            timestamps = timestampLines.map { it.text },
            isGroupChat = headerResult.isGroupChat || messages.any { !it.senderName.isNullOrBlank() },
            hasRecentImageOrUncertainMedia = recentHasImage || highUnknownWallpaper
        )
    }

    private data class HeaderExtraction(
        val contactName: String?,
        val cutoffY: Float,
        val isGroupChat: Boolean = false
    )

    private fun extractHeaderContact(lines: List<OcrTextLine>): HeaderExtraction {
        // First check explicit mock/card header like "模拟对话 · 林晚" up to y=0.22
        val mockHeader = lines.firstOrNull { line ->
            line.topRatio <= 0.22f && mockHeaderRegex.containsMatchIn(line.text)
        }
        if (mockHeader != null) {
            val rawGroup = mockHeaderRegex.find(mockHeader.text)?.groupValues?.get(1)?.trim()
            val name = rawGroup?.let { cleanContactName(it) }
            val isGroup = rawGroup != null && groupCountSuffixRegex.containsMatchIn(rawGroup)
            return HeaderExtraction(contactName = name, cutoffY = mockHeader.bottomRatio + 0.008f, isGroupChat = isGroup)
        }

        // Standard chat app top bar: 0.040 <= y <= HEADER_MAX_Y (0.105f), keeping chat content below out of header
        val headerBandLines = lines.filter { line ->
            line.topRatio in 0.040f..HEADER_MAX_Y &&
                line.bottomRatio <= 0.120f
        }

        val navEdgeAnchorY = headerBandLines
            .filter { isHeaderEdgeRegion(it) || it.text in headerIgnoreTokens || isUnreadBadgeToken(it.text) }
            .minOfOrNull { it.topRatio }

        val headerCandidates = headerBandLines.filter { line ->
            !timestampRegex.matches(line.text) &&
                line.text !in headerIgnoreTokens &&
                !isUnreadBadgeToken(line.text) &&
                !isHeaderEdgeRegion(line) &&
                !isHeaderFileStatusNoise(line.text)
        }

        var bestLine: OcrTextLine? = null
        var bestName: String? = null
        var bestScore = -1

        for (line in headerCandidates) {
            val cleanedName = cleanContactName(line.text) ?: continue
            // Ignore obvious long sentences (chat messages that happen to sit high)
            if (cleanedName.length > 28 || cleanedName.contains("。") || cleanedName.contains("？")) continue
            var score = 10
            if (line.centerXRatio in 0.22f..0.78f) {
                score += 40 // strongly prefer centered title body over edge badges/icons
                // Extra tie-breaker for horizontally centered WeChat-style title
                val centerProximity = ((0.30f - abs(line.centerXRatio - 0.50f)).coerceAtLeast(0f) * 40f).toInt()
                score += centerProximity
            }
            if (line.topRatio in HEADER_CORE_MIN_Y..HEADER_CORE_MAX_Y) {
                score += 20
            } else {
                score += 5
            }
            if (navEdgeAnchorY != null && abs(line.topRatio - navEdgeAnchorY) <= 0.018f) {
                score += 8
            }
            if (cleanedName.length in 1..24) score += 10
            if (score > bestScore) {
                bestScore = score
                bestName = cleanedName
                bestLine = line
            }
        }

        val cutoffY = if (bestLine != null) {
            val sameRowBottom = headerBandLines
                .filter { abs(it.topRatio - bestLine.topRatio) <= 0.025f }
                .maxOfOrNull { it.bottomRatio } ?: bestLine.bottomRatio
            max(bestLine.bottomRatio, sameRowBottom) + 0.008f
        } else {
            0f
        }

        val isGroup = bestLine != null && groupCountSuffixRegex.containsMatchIn(bestLine.text)
        return HeaderExtraction(contactName = bestName, cutoffY = cutoffY, isGroupChat = isGroup)
    }

    private fun isHeaderFileStatusNoise(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        return headerFileStatusNoiseRegex.containsMatchIn(trimmed)
    }

    private fun isStandaloneFileCardStatus(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        return standaloneFileCardStatusRegex.matches(trimmed)
    }

    private fun isUnreadBadgeToken(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return true
        return pureUnreadBadgeRegex.matches(trimmed)
    }

    private fun isHeaderEdgeRegion(line: OcrTextLine): Boolean {
        // Strictly exclude left/right edge icon & unread-badge zones (e.g. "<", "268", "99+", "...")
        if (line.rightRatio <= 0.20f) return true
        if (line.leftRatio >= 0.80f) return true
        if (line.centerXRatio < 0.18f || line.centerXRatio > 0.82f) return true
        return false
    }

    private fun cleanContactName(raw: String): String? {
        var name = raw.trim()
        if (isUnreadBadgeToken(name) || isHeaderFileStatusNoise(name)) return null
        name = leadingArrowRegex.replace(name, "")
        name = trailingMenuRegex.replace(name, "")
        name = groupCountSuffixRegex.replace(name, "")
        name = leadingUnreadBadgeRegex.replace(name, "")
        name = name.trim()
        if (name.isEmpty() || name in headerIgnoreTokens) return null
        if (isUnreadBadgeToken(name) || isHeaderFileStatusNoise(name)) return null
        // Pure digits/symbols are not a contact name (e.g. unread badge "99+", "268", or time)
        if (name.matches(Regex("^[0-9+:：\\-/.%()（）\\[\\]]+$"))) return null
        return name
    }

    private fun isSystemNotice(line: OcrTextLine): Boolean {
        return systemNoticeRegex.containsMatchIn(line.text.trim())
    }

    private fun isStructuredCardNoise(line: OcrTextLine, allLines: List<OcrTextLine>): Boolean {
        val t = line.text.trim()
        if (structuredCardNoiseRegex.matches(t)) return true
        // Filter standalone transfer amount ("¥128.00") when accompanied by a nearby "微信转账" card label
        if (currencyAmountOnlyRegex.matches(t)) {
            val hasNearbyTransfer = allLines.any { other ->
                other.text.trim() == "微信转账" &&
                    abs(other.topRatio - line.topRatio) <= 0.12f
            }
            if (hasNearbyTransfer) return true
        }
        return false
    }

    private fun isInlineBubbleTimeWithChecks(line: OcrTextLine): Boolean {
        val t = line.text.trim()
        return inlineBubbleTimeCheckRegex.matches(t)
    }

    private fun isChatTimestamp(line: OcrTextLine): Boolean {
        val text = line.text.trim()
        if (!timestampRegex.matches(text)) return false
        val isCentered = line.centerXRatio in 0.25f..0.75f && line.widthRatio <= 0.56f
        val isCompactStandaloneTime = text.matches(
            Regex("^(?:(?:AM|PM)\\s*)?\\d{1,2}[:：]\\d{2}(?:\\s*(?:AM|PM))?$", RegexOption.IGNORE_CASE)
        )
        return isCentered || isCompactStandaloneTime
    }

    private fun detectOwnKeyboardTopY(lines: List<OcrTextLine>): Float? {
        // Keyboard can occupy at most 62% of screen height (top >= ~0.35), so scan from y >= 0.30
        val lowerLines = lines.filter { it.topRatio >= 0.30f }
        if (lowerLines.isEmpty()) return null

        val strongHits = lowerLines.filter { line ->
            val t = line.text.trim()
            ownKeyboardStrongSignatures.any { sig -> t.contains(sig) } ||
                (t == "回消息" && line.widthRatio <= 0.25f) ||
                (t.startsWith("回消息") && t.contains("问") && t.length <= 12)
        }

        val toolbarHits = lowerLines.filter { line ->
            val t = line.text.trim()
            t in ownKeyboardToolbarTokens ||
                t.startsWith("已自动识别对象：") ||
                t.startsWith("识别到对象：") ||
                t.startsWith("云端 VL：")
        }

        val anchorY = when {
            strongHits.isNotEmpty() -> strongHits.minOf { it.topRatio }
            toolbarHits.size >= 2 -> toolbarHits.minOf { it.topRatio }
            else -> return null
        }

        // If the anchor was Row 2 / bottom bar (e.g. "读剪贴板" or "换一批"), expand slightly up to include Row 1 ("回消息" / "清屏" / "收起")
        val row1Above = toolbarHits
            .filter { it.topRatio in (anchorY - 0.16f)..anchorY }
            .minOfOrNull { it.topRatio }

        return if (row1Above != null) minOf(anchorY, row1Above) else anchorY
    }

    private fun detectBottomInputBarTopY(
        lines: List<OcrTextLine>,
        ownKeyboardCutoffY: Float?
    ): Float? {
        val candidates = lines.filter { line ->
            val inBottomZone = line.topRatio >= BOTTOM_INPUT_DETECT_MIN_Y
            val justAboveOwnKeyboard = ownKeyboardCutoffY != null &&
                line.topRatio in (ownKeyboardCutoffY - 0.09f)..(ownKeyboardCutoffY - 0.006f)
            (inBottomZone || justAboveOwnKeyboard) &&
                (isBottomInputPlaceholder(line.text) || isBottomSendButton(line) || isBottomChromeLine(line.text))
        }
        return candidates.minOfOrNull { it.topRatio }
    }

    private fun isBottomInputPlaceholder(text: String): Boolean {
        return bottomInputPlaceholderRegex.matches(text.trim())
    }

    private fun isBottomSendButton(line: OcrTextLine): Boolean {
        val t = line.text.trim()
        if (!bottomSendButtonRegex.matches(t)) return false
        return line.leftRatio >= 0.70f || line.widthRatio <= 0.25f
    }

    private fun isBubbleDeliveryStatus(line: OcrTextLine): Boolean {
        val t = line.text.trim()
        if (!bubbleDeliveryStatusRegex.matches(t)) return false
        // Small delivery/read status caption right underneath a right-side self bubble
        // (e.g., Tinder/iMessage "已发送", "已读", "Sent", "Delivered", "Read"), never a left-side reply.
        return line.rightRatio >= 0.72f &&
            line.centerXRatio >= 0.65f &&
            line.widthRatio <= 0.24f &&
            line.pixelToneHint != PixelToneHint.SELF_TINT
    }

    private fun isBottomChromeLine(text: String): Boolean {
        val t = text.trim()
        if (t in headerIgnoreTokens) return true
        return bottomChromeKeywords.any { t.contains(it, ignoreCase = true) }
    }

    private fun isAppChromeLine(text: String): Boolean {
        val t = text.trim()
        return t == "CueKey" ||
            t == "CueKey · 分寸键盘" ||
            t == "CueKey 分寸键盘" ||
            t == "AI 研判键盘" ||
            t == "AI研判键盘" ||
            t.startsWith("先研判局势")
    }

    private data class ClassifiedLine(
        val line: OcrTextLine,
        val speaker: MessageSpeaker,
        val text: String,
        val isImagePlaceholder: Boolean = false
    )

    private fun classifyLine(line: OcrTextLine, contactName: String?): ClassifiedLine {
        val raw = line.text
        val leftMargin = line.leftRatio
        val rightMargin = (1f - line.rightRatio).coerceAtLeast(0f)
        val center = line.centerXRatio
        val isShort = line.widthRatio < 0.25f

        val isStrongRightGeometry = center >= 0.56f && leftMargin > rightMargin + 0.05f
        val isRightAlignedQuotePosition = line.rightRatio >= 0.72f && leftMargin > rightMargin + 0.04f

        // Explicit speaker prefixes (for sandbox or plain forwarded transcripts only;
        // never override right-aligned SELF bubbles or right-aligned quote bars that quote the contact)
        if (!isRightAlignedQuotePosition && line.pixelToneHint != PixelToneHint.SELF_TINT) {
            if (raw.startsWith("我：") || raw.startsWith("我:")) {
                return ClassifiedLine(line, MessageSpeaker.SELF, raw.substring(2).trim())
            }
            if (!contactName.isNullOrBlank() &&
                (raw.startsWith("${contactName}：") || raw.startsWith("${contactName}:"))
            ) {
                return ClassifiedLine(line, MessageSpeaker.OTHER, raw.substring(contactName.length + 1).trim())
            }
        }

        val isStrictLeftAvatarEdge = line.leftRatio < 0.15f && center <= 0.44f && rightMargin > leftMargin + 0.05f

        val speaker = when {
            // Very clear right-side bubble (also keeps right-aligned gray quote bars on the SELF side)
            isStrongRightGeometry -> MessageSpeaker.SELF
            // Colored self-bubble tint (e.g., WeChat dark/light green or Feishu blue) wins over centerX <= 0.44
            // for short left-aligned trailing lines inside a multi-line right-side bubble.
            line.pixelToneHint == PixelToneHint.SELF_TINT && !isStrictLeftAvatarEdge -> MessageSpeaker.SELF
            // Very clear left-side bubble
            center <= 0.44f && rightMargin > leftMargin + 0.05f -> MessageSpeaker.OTHER
            // Ambiguous / short single-character or wide bubble: pixel tint breaks ties accurately!
            line.pixelToneHint == PixelToneHint.SELF_TINT -> MessageSpeaker.SELF
            line.pixelToneHint == PixelToneHint.OTHER_TINT -> MessageSpeaker.OTHER
            // Margin geometry fallback (WeChat/Feishu right bubble ends near 0.84, left starts near 0.16)
            isShort && center > 0.50f -> MessageSpeaker.SELF
            isShort && center <= 0.50f -> MessageSpeaker.OTHER
            leftMargin > rightMargin + 0.025f -> MessageSpeaker.SELF
            else -> MessageSpeaker.OTHER
        }

        return ClassifiedLine(line, speaker, raw)
    }

    /**
     * Propagates [MessageSpeaker.SELF] to wrapped short trailing lines inside a multi-line right-aligned
     * bubble even when [PixelToneHint] is [PixelToneHint.UNKNOWN] (e.g., short URL tail left-aligned
     * inside a wide right bubble so its centerX falls below 0.5).
     */
    private fun reconcileSameBubbleContinuations(
        lines: List<ClassifiedLine>,
        timestampYs: List<Float>
    ): List<ClassifiedLine> {
        if (lines.size < 2) return lines
        val adjusted = lines.toMutableList()

        var bubbleSpeaker = adjusted[0].speaker
        var bubbleLeft = adjusted[0].line.leftRatio
        var bubbleRight = adjusted[0].line.rightRatio
        var prevLine = adjusted[0].line

        for (i in 1 until adjusted.size) {
            val curr = adjusted[i]
            val hasInterveningTimestamp = timestampYs.any { ty ->
                ty > prevLine.bottomRatio && ty < curr.line.topRatio
            }
            val verticalGap = curr.line.topRatio - prevLine.bottomRatio
            val maxIntraBubbleGap = max(0.022f, prevLine.heightRatio * 1.25f)

            val isWrappedSelfTail = bubbleSpeaker == MessageSpeaker.SELF &&
                curr.speaker == MessageSpeaker.OTHER &&
                !hasInterveningTimestamp &&
                verticalGap in -0.008f..maxIntraBubbleGap &&
                curr.line.leftRatio >= 0.15f &&
                abs(curr.line.leftRatio - bubbleLeft) <= 0.045f &&
                curr.line.rightRatio <= bubbleRight + 0.04f &&
                curr.line.pixelToneHint != PixelToneHint.OTHER_TINT

            if (isWrappedSelfTail) {
                adjusted[i] = curr.copy(speaker = MessageSpeaker.SELF)
                bubbleRight = max(bubbleRight, curr.line.rightRatio)
                prevLine = curr.line
            } else if (curr.speaker == bubbleSpeaker &&
                !hasInterveningTimestamp &&
                verticalGap in -0.01f..maxIntraBubbleGap &&
                abs(curr.line.leftRatio - bubbleLeft) <= 0.085f
            ) {
                bubbleRight = max(bubbleRight, curr.line.rightRatio)
                prevLine = curr.line
            } else {
                bubbleSpeaker = curr.speaker
                bubbleLeft = curr.line.leftRatio
                bubbleRight = curr.line.rightRatio
                prevLine = curr.line
            }
        }
        return adjusted
    }

    /**
     * Estimates the normal chat bubble line height from body text lines while staying immune to
     * dozens of tiny lines inside an embedded screenshot/image thumbnail.
     */
    private fun computeReferenceBodyHeight(chatLines: List<OcrTextLine>): Float {
        if (chatLines.isEmpty()) return 0f
        val normalBand = chatLines.filter { it.heightRatio in 0.010f..0.055f }
        if (normalBand.isEmpty()) {
            // Pure tiny-text screenshot: return a nominal phone bubble height so dense tiny clusters still isolate
            return 0.016f
        }
        val tintedNormal = normalBand.filter { it.pixelToneHint != PixelToneHint.UNKNOWN }
        val pool = if (tintedNormal.isNotEmpty()) tintedNormal else normalBand

        val maxH = pool.maxOf { it.heightRatio }
        val minH = pool.minOf { it.heightRatio }
        val effectivePool = if (minH > 0f && maxH / minH >= 2.0f) {
            val upper = pool.filter { it.heightRatio >= maxH * 0.60f }
            if (upper.size >= 2) upper else pool
        } else {
            pool
        }

        val sortedHeights = effectivePool.map { it.heightRatio }.sorted()
        return sortedHeights[sortedHeights.size / 2]
    }

    /**
     * Detects dense clusters of tiny-height OCR lines (height < 0.50 * referenceBodyHeight) that come
     * from embedded image thumbnails (e.g., dense code/document screenshots sent in chat) and collapses
     * each cluster into a single `[图片]` placeholder so its small text never pollutes normal bubbles.
     */
    private fun collapseDenseTinyImageBlocks(
        lines: List<ClassifiedLine>,
        timestampYs: List<Float>,
        referenceBodyHeight: Float
    ): List<ClassifiedLine> {
        if (lines.isEmpty() || referenceBodyHeight <= 0f) return lines
        val tinyThreshold = referenceBodyHeight * TINY_IMAGE_HEIGHT_RATIO_TO_BODY
        val maxClusterGap = max(0.030f, referenceBodyHeight * 2.2f)

        val result = mutableListOf<ClassifiedLine>()
        var i = 0
        while (i < lines.size) {
            val curr = lines[i]
            if (curr.line.heightRatio >= tinyThreshold || isVoiceDurationToken(curr.text)) {
                result.add(curr)
                i++
                continue
            }

            // Collect contiguous tiny lines forming a single embedded image thumbnail region
            val cluster = mutableListOf(curr)
            var clusterMinLeft = curr.line.leftRatio
            var clusterMaxRight = curr.line.rightRatio
            var lastBottom = curr.line.bottomRatio
            var j = i + 1
            while (j < lines.size) {
                val cand = lines[j]
                if (cand.line.heightRatio >= tinyThreshold) break
                val hasTs = timestampYs.any { ty -> ty > lastBottom && ty < cand.line.topRatio }
                if (hasTs) break
                val gap = cand.line.topRatio - lastBottom
                if (gap < -0.012f || gap > maxClusterGap) break
                val horizontallyRelated = cand.speaker == curr.speaker ||
                    (cand.line.leftRatio <= clusterMaxRight + 0.08f && cand.line.rightRatio >= clusterMinLeft - 0.08f)
                if (!horizontallyRelated) break

                cluster.add(cand)
                clusterMinLeft = minOf(clusterMinLeft, cand.line.leftRatio)
                clusterMaxRight = max(clusterMaxRight, cand.line.rightRatio)
                lastBottom = max(lastBottom, cand.line.bottomRatio)
                j++
            }

            val isDenseTinyBlock = cluster.size >= 3
            val isStrayMicrotext = cluster.all { item ->
                item.line.heightRatio <= 0.0095f &&
                    item.line.heightRatio < referenceBodyHeight * 0.48f &&
                    !looksLikeQuoteBarText(item.text) &&
                    !(item.speaker == MessageSpeaker.OTHER &&
                        lines.getOrNull(j)?.let { nextNormal ->
                            nextNormal.speaker == MessageSpeaker.OTHER && looksLikeGroupSenderName(item, nextNormal)
                        } == true)
            }

            if (isDenseTinyBlock) {
                val selfCount = cluster.count { it.speaker == MessageSpeaker.SELF }
                val blockSpeaker = if (selfCount > cluster.size / 2) MessageSpeaker.SELF else MessageSpeaker.OTHER
                val placeholderBox = OcrTextLine(
                    text = IMAGE_PLACEHOLDER,
                    leftRatio = clusterMinLeft,
                    topRatio = cluster.first().line.topRatio,
                    rightRatio = clusterMaxRight,
                    bottomRatio = lastBottom,
                    pixelToneHint = if (blockSpeaker == MessageSpeaker.SELF) PixelToneHint.SELF_TINT else PixelToneHint.OTHER_TINT
                )
                result.add(
                    ClassifiedLine(
                        line = placeholderBox,
                        speaker = blockSpeaker,
                        text = IMAGE_PLACEHOLDER,
                        isImagePlaceholder = true
                    )
                )
            } else if (!isStrayMicrotext) {
                result.addAll(cluster)
            }
            i = j
        }
        return result
    }

    private fun mergeBubblesAndGroupSenders(
        lines: List<ClassifiedLine>,
        timestampYs: List<Float> = emptyList()
    ): List<ParsedChatMessage> {
        if (lines.isEmpty()) return emptyList()
        val result = mutableListOf<ParsedChatMessage>()
        var pendingGroupSender: String? = null

        var i = 0
        while (i < lines.size) {
            val current = lines[i]
            val next = lines.getOrNull(i + 1)

            // Detect group chat sender nickname directly above an OTHER bubble
            if (pendingGroupSender == null &&
                current.speaker == MessageSpeaker.OTHER &&
                next != null &&
                next.speaker == MessageSpeaker.OTHER &&
                looksLikeGroupSenderName(current, next)
            ) {
                pendingGroupSender = current.text
                i++
                continue
            }

            // Merge consecutive lines belonging to the same bubble
            val sb = StringBuilder(current.text)
            var lastLine = current.line
            var bubbleLeft = current.line.leftRatio
            var bubbleRight = current.line.rightRatio
            var bubbleHasSelfTint = current.line.pixelToneHint == PixelToneHint.SELF_TINT
            var j = i + 1
            while (j < lines.size) {
                val cand = lines[j]
                if (cand.speaker != current.speaker) break
                // Never merge an isolated image thumbnail placeholder with an adjacent text bubble
                if (current.isImagePlaceholder || cand.isImagePlaceholder) break
                // Never merge a standalone voice-duration bubble (e.g. `3"`) with an adjacent text bubble
                if (isVoiceDurationToken(current.text) || isVoiceDurationToken(cand.text)) break
                // Never swallow the next message's group sender nickname into the current bubble
                val nextAfterCand = lines.getOrNull(j + 1)
                if (current.speaker == MessageSpeaker.OTHER &&
                    nextAfterCand != null &&
                    nextAfterCand.speaker == MessageSpeaker.OTHER &&
                    looksLikeGroupSenderName(cand, nextAfterCand)
                ) {
                    break
                }
                // Never merge across an intervening timestamp separator
                val hasInterveningTimestamp = timestampYs.any { ty ->
                    ty > lastLine.bottomRatio && ty < cand.line.topRatio
                }
                if (hasInterveningTimestamp) break
                // Stop before an attached quote bar so it is formatted explicitly as （引用：...） below
                if (isAttachedQuoteBar(current.speaker, bubbleLeft, bubbleRight, bubbleHasSelfTint, lastLine, cand, timestampYs)) {
                    break
                }
                val verticalGap = cand.line.topRatio - lastLine.bottomRatio
                val maxGap = max(0.022f, lastLine.heightRatio * 1.25f)
                if (verticalGap < -0.01f || verticalGap > maxGap) break

                val sameAlignment = if (current.speaker == MessageSpeaker.OTHER) {
                    abs(cand.line.leftRatio - current.line.leftRatio) <= 0.085f
                } else {
                    abs(cand.line.leftRatio - current.line.leftRatio) <= 0.10f ||
                        abs(cand.line.rightRatio - current.line.rightRatio) <= 0.085f
                }
                if (!sameAlignment) break

                // Never merge a smaller background line (e.g. unparsed sender label) into a larger tinted bubble
                if (current.speaker == MessageSpeaker.OTHER &&
                    lastLine.pixelToneHint == PixelToneHint.UNKNOWN &&
                    cand.line.pixelToneHint == PixelToneHint.OTHER_TINT &&
                    lastLine.heightRatio <= cand.line.heightRatio * 0.88f
                ) {
                    break
                }

                sb.append(cand.text)
                lastLine = cand.line
                bubbleLeft = minOf(bubbleLeft, cand.line.leftRatio)
                bubbleRight = max(bubbleRight, cand.line.rightRatio)
                if (cand.line.pixelToneHint == PixelToneHint.SELF_TINT) bubbleHasSelfTint = true
                j++
            }

            // Fold an attached WeChat/IM reply quote bar (e.g. right-aligned gray "Name: quoted text"
            // directly under a SELF green bubble) into this message instead of splitting it into a separate speaker turn.
            if (j < lines.size &&
                isAttachedQuoteBar(current.speaker, bubbleLeft, bubbleRight, bubbleHasSelfTint, lastLine, lines[j], timestampYs)
            ) {
                val quoteFirst = lines[j]
                val quoteSb = StringBuilder(quoteFirst.text)
                var quoteLast = quoteFirst.line
                j++
                // Merge wrapped 2nd line inside the same quote bar if present
                while (j < lines.size) {
                    val qCont = lines[j]
                    val hasTs = timestampYs.any { ty -> ty > quoteLast.bottomRatio && ty < qCont.line.topRatio }
                    val qGap = qCont.line.topRatio - quoteLast.bottomRatio
                    val maxQGap = max(0.020f, quoteLast.heightRatio * 1.20f)
                    val sameQuoteBox = !hasTs &&
                        qGap in -0.008f..maxQGap &&
                        abs(qCont.line.leftRatio - quoteFirst.line.leftRatio) <= 0.045f &&
                        qCont.line.rightRatio <= max(quoteFirst.line.rightRatio, bubbleRight) + 0.04f &&
                        (current.speaker != MessageSpeaker.SELF || qCont.line.pixelToneHint != PixelToneHint.SELF_TINT)
                    if (!sameQuoteBox) break
                    quoteSb.append(qCont.text)
                    quoteLast = qCont.line
                    j++
                }
                sb.append("（引用：").append(quoteSb.toString().trim()).append("）")
                lastLine = quoteLast
            }

            result.add(
                ParsedChatMessage(
                    speaker = current.speaker,
                    senderName = if (current.speaker == MessageSpeaker.OTHER) pendingGroupSender else null,
                    text = sb.toString().trim(),
                    topRatio = current.line.topRatio,
                    bottomRatio = lastLine.bottomRatio
                )
            )
            pendingGroupSender = null
            i = j
        }
        return result
    }

    private fun isAttachedQuoteBar(
        parentSpeaker: MessageSpeaker,
        parentBubbleLeft: Float,
        parentBubbleRight: Float,
        parentHasSelfTint: Boolean,
        parentLastLine: OcrTextLine,
        cand: ClassifiedLine,
        timestampYs: List<Float>
    ): Boolean {
        val hasInterveningTimestamp = timestampYs.any { ty ->
            ty > parentLastLine.bottomRatio && ty < cand.line.topRatio
        }
        if (hasInterveningTimestamp) return false

        val verticalGap = cand.line.topRatio - parentLastLine.bottomRatio
        val maxQuoteGap = max(0.048f, parentLastLine.heightRatio * 2.6f)
        if (verticalGap < 0f || verticalGap > maxQuoteGap) return false

        if (!looksLikeQuoteBarText(cand.line.text)) return false

        return when (parentSpeaker) {
            MessageSpeaker.SELF -> {
                // WeChat/IM quote bars under a SELF bubble are neutral gray (never green/blue SELF_TINT),
                // positioned on the right side aligned with the parent bubble's right edge.
                if (cand.line.pixelToneHint == PixelToneHint.SELF_TINT) return false
                if (cand.line.leftRatio < 0.15f) return false
                val rightAligned = cand.line.rightRatio >= 0.68f ||
                    abs(cand.line.rightRatio - parentBubbleRight) <= 0.10f ||
                    cand.line.centerXRatio >= 0.50f
                val tintTransitionOrCompact = (parentHasSelfTint && cand.line.pixelToneHint != PixelToneHint.SELF_TINT) ||
                    cand.line.heightRatio <= parentLastLine.heightRatio * 1.05f
                rightAligned && tintTransitionOrCompact
            }
            MessageSpeaker.OTHER -> {
                // Left-aligned quote bar under an OTHER bubble uses smaller font directly beneath the bubble
                val leftAligned = abs(cand.line.leftRatio - parentBubbleLeft) <= 0.06f &&
                    cand.line.centerXRatio <= 0.62f
                val compactQuoteFont = cand.line.heightRatio <= parentLastLine.heightRatio * 0.96f
                leftAligned && compactQuoteFont
            }
        }
    }

    internal fun looksLikeQuoteBarText(raw: String): Boolean {
        val trimmed = raw.trim()
        val match = quoteBarPrefixRegex.matchEntire(trimmed) ?: return false
        val author = match.groupValues[1].trim()
        val separator = match.groupValues[2]
        val body = match.groupValues[3]
        if (author.isEmpty()) return false
        if (nonQuoteSchemeRegex.matches(author)) return false
        // Exclude raw URLs such as "https://example.com/..."
        if (separator == ":" && body.startsWith("//")) return false
        return true
    }

    private fun isGroupPinnedAnnouncement(
        line: OcrTextLine,
        headerCutoffY: Float,
        isGroupChat: Boolean
    ): Boolean {
        if (!isGroupChat) return false
        if (line.pixelToneHint == PixelToneHint.SELF_TINT) return false
        val upperBandLimit = max(0.185f, headerCutoffY + 0.075f)
        if (line.topRatio > upperBandLimit || line.bottomRatio > upperBandLimit + 0.03f) return false
        val t = line.text.trim()
        if (pinnedBannerKeywords.any { t.contains(it, ignoreCase = true) }) return true
        // WeChat pinned group message strip sits right under the group title bar and starts with "Sender: ..."
        return line.leftRatio <= 0.24f && looksLikeQuoteBarText(t)
    }

    private fun isStickerOrEmojiNoise(line: OcrTextLine): Boolean {
        val t = line.text.trim()
        if (t.isEmpty()) return true
        if (t in commonShortReplies || isVoiceDurationToken(t)) return false
        // Sleep/sticker artifacts such as "ZZZ" / "zzz"
        if (line.pixelToneHint != PixelToneHint.SELF_TINT && stickerSleepNoiseRegex.matches(t)) {
            return true
        }
        // Broken 1-3 char sticker OCR shards with unmatched parentheses/brackets (e.g., "小）", "）", "（小")
        if (t.length <= 3) {
            val openCount = t.count { it in "(（[【" }
            val closeCount = t.count { it in ")）]】" }
            if (openCount != closeCount && !t.startsWith(":") && !t.startsWith(";")) {
                return true
            }
        }
        return false
    }

    private fun looksLikeNonChatSettingsPage(
        headerName: String?,
        chatLines: List<OcrTextLine>,
        timestampLines: List<OcrTextLine>
    ): Boolean {
        if (timestampLines.isNotEmpty()) return false
        val hasAnyChatBubbleTint = chatLines.any {
            it.pixelToneHint == PixelToneHint.SELF_TINT || it.pixelToneHint == PixelToneHint.OTHER_TINT
        }
        if (hasAnyChatBubbleTint) return false

        val matchedMenuCount = chatLines.count { line ->
            val t = line.text.trim()
            t in nonChatSettingsMenuTokens ||
                nonChatSettingsMenuTokens.any { token -> token.equals(t, ignoreCase = true) }
        }
        val headerIsSettings = headerName != null &&
            nonChatSettingsHeaders.any { it.equals(headerName.trim(), ignoreCase = true) }
        return (headerIsSettings && matchedMenuCount >= 2) || matchedMenuCount >= 3
    }

    private fun isVoiceDurationToken(raw: String): Boolean {
        return voiceDurationRegex.matches(raw.trim())
    }

    private fun looksLikeGroupSenderName(current: ClassifiedLine, next: ClassifiedLine): Boolean {
        if (current.isImagePlaceholder) return false
        val text = current.text.trim()
        if (text.length !in 1..28) return false
        if (text in commonShortReplies) return false
        if (isVoiceDurationToken(text)) return false
        if (text.any { it in "。！？?!，,；;：" }) return false

        val hasEnterpriseAtSuffix = text.contains("@") && !text.startsWith("@") && !text.endsWith("@")

        // A tinted bubble line (OTHER_TINT) sitting above an untinted background line (UNKNOWN) is the
        // bottom of a bubble above the next message's nickname, NEVER a sender nickname itself.
        if (current.line.pixelToneHint == PixelToneHint.OTHER_TINT &&
            next.line.pixelToneHint == PixelToneHint.UNKNOWN
        ) return false

        // A group sender nickname sits on the chat background (UNKNOWN), never inside an OTHER_TINT bubble
        // (allow WeCom-style `Name@Company` even in light mode where canvas & bubble both read OTHER_TINT)
        if (!hasEnterpriseAtSuffix &&
            current.line.pixelToneHint == PixelToneHint.OTHER_TINT &&
            next.line.pixelToneHint == PixelToneHint.OTHER_TINT
        ) return false
        if (current.line.widthRatio > 0.55f) return false

        val verticalGap = next.line.topRatio - current.line.bottomRatio
        if (verticalGap < 0f || verticalGap > 0.036f) return false

        // Sender nickname sits right above the bubble/image with similar left alignment and usually smaller height
        val leftDelta = abs(next.line.leftRatio - current.line.leftRatio)
        if (leftDelta > 0.08f) return false

        val backgroundToBubbleTransition = current.line.pixelToneHint == PixelToneHint.UNKNOWN &&
            next.line.pixelToneHint == PixelToneHint.OTHER_TINT
        val slightlySmallerOrShorter = next.isImagePlaceholder ||
            (hasEnterpriseAtSuffix && current.line.heightRatio <= next.line.heightRatio * 0.98f) ||
            current.line.heightRatio <= next.line.heightRatio * 0.92f ||
            (current.line.widthRatio < next.line.widthRatio * 0.65f && backgroundToBubbleTransition)
        return slightlySmallerOrShorter
    }
}
