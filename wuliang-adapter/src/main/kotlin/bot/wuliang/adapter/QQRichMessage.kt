package bot.wuliang.adapter

import bot.wuliang.adapter.message.*
import com.alibaba.fastjson.JSONObject
import io.github.kloping.qqbot.api.SendAble
import io.github.kloping.qqbot.api.SenderV2
import io.github.kloping.qqbot.api.exc.RequestException
import io.github.kloping.qqbot.entities.ex.Keyboard
import io.github.kloping.qqbot.entities.ex.Markdown
import io.github.kloping.qqbot.entities.qqpd.Channel
import io.github.kloping.qqbot.http.BaseV2
import io.github.kloping.qqbot.http.data.Result
import io.github.kloping.qqbot.http.data.V2Result
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val markdownBacktickFence = Regex("`{3,}")
private const val MAX_BUTTON_LABEL_LENGTH = 10
private const val INVALID_KEYBOARD_STYLE = 305007

/**
 * 为普通 QQ 群聊或单聊消息构建 Markdown 回复。
 * 发送时由 [SenderV2] 提供原消息 ID 和回复序号。
 *
 * @receiver 待回复的通用消息。
 * @return 交给 QQ SDK 发送的富文本回复。无法整体渲染时返回 `null`，由调用方发送原正文。
 */
internal fun UniversalMessage.toQQRichMessage(): SendAble? {
    val richReply = toQQRichReply() ?: return null
    return SendAble { reply ->
        val sender = reply as SenderV2
        val body = JSONObject().apply {
            reply.mid?.let { put("msg_id", it) }
            put("msg_seq", sender.msgSeq)
        }
        Result(richReply.send(sender.v2, reply.cid, body))
    }
}

/** 已生成正文和按钮布局的 QQ Markdown 回复，可用于普通消息或按钮互动。 */
internal fun interface QQRichReply {
    /**
     * 把 Markdown 正文和顶层键盘写入请求体，并发送到目标会话。
     * QQ 返回键盘样式错误且存在长标签时，缩短标签后用同一回复序号重试一次。
     *
     * @param api 与目标会话类型匹配的 QQ 消息接口。
     * @param target 群或单聊用户的 OpenID。
     * @param body 由调用方填写的请求体。使用 `msg_id` 或 `event_id` 其中之一，并带上 `msg_seq`。此方法会修改该对象。
     * @return QQ 消息接口返回的发送结果。
     * @throws RequestException QQ 拒绝发送且未能通过短标签重试恢复。
     */
    fun send(api: BaseV2, target: String, body: JSONObject): V2Result?
}

/**
 * 将通用消息的正文和按钮行渲染成一条 QQ Markdown 回复。
 * 无效操作会被跳过。有效按钮保留原来的行序和行内顺序。
 *
 * @receiver 待渲染的通用消息。
 * @return 延迟发送的回复。没有可用按钮且没有结构化正文、正文为空白，或有消息段无法渲染时返回 `null`。
 */
internal fun UniversalMessage.toQQRichReply(): QQRichReply? {
    val rows = actionRows.map { actions -> actions.mapNotNull { it.toQQButton() } }.filter { it.isNotEmpty() }
    val keyboard = rows.toQQKeyboard()
    if (keyboard == null && segments.none { it is MessageSegment.RichText }) return null

    val content = segments.map { it.toQQMarkdown() ?: return null }
        .filter(String::isNotBlank)
        .joinToString("\n\n")
    if (content.isBlank()) return null

    return QQRichReply { api, target, body ->
        body["msg_type"] = 2
        body["markdown"] = Markdown().setContent(content)
        // QQ v2 接口使用顶层 keyboard。Markdown.setKeyboard 会把键盘也写入正文。
        if (keyboard != null) body["keyboard"] = keyboard
        try {
            api.send(target, body.toJSONString(), Channel.SEND_MESSAGE_HEADERS)
        } catch (e: RequestException) {
            if (e.code != INVALID_KEYBOARD_STYLE || rows.none { row -> row.any { it.label.isLongButtonLabel() } }) throw e
            // QQ 明确拒绝键盘样式时缩短长标签再发。回调数据保持完整。
            body["keyboard"] = rows.toQQKeyboard(shortenLabels = true)
            api.send(target, body.toJSONString(), Channel.SEND_MESSAGE_HEADERS)
        }
    }
}

/**
 * 将消息段转换为 QQ Markdown。纯文本会转义，已有 Markdown 直接使用。
 *
 * @receiver 文本、结构化正文、Markdown 或图片消息段。
 * @return 该段的 Markdown。图片无法通过 HTTP 或 HTTPS 地址嵌入时返回 `null`。
 */
private fun MessageSegment.toQQMarkdown(): String? = when (this) {
    is MessageSegment.Text -> content.escapeQQMarkdown()
    is MessageSegment.Markdown -> content
    is MessageSegment.RichText -> blocks.joinToString("\n\n") { block ->
        when (block) {
            is RichTextBlock.Heading -> "## ${block.text.escapeQQMarkdown()}"
            is RichTextBlock.Paragraph -> block.text.toQQMarkdownParagraph()
            is RichTextBlock.Code -> block.text.toQQMarkdownCode()
            is RichTextBlock.BulletList -> block.items.joinToString("\n") { "- ${it.escapeQQMarkdown()}" }
            is RichTextBlock.Link -> {
                val label = block.label.escapeQQMarkdown()
                val url = block.url.toQQMarkdownUrl()
                if (url == null) "$label（${block.url.escapeQQMarkdown()}）" else "[$label]($url)"
            }
        }
    }

    is MessageSegment.Image -> (source as? ImageSource.Url)?.url?.toQQMarkdownUrl()?.let { url ->
        val dimensions = size?.let { (width, height) -> " #${width}px #${height}px" }.orEmpty()
        "![图片$dimensions]($url)"
    }
}

/**
 * 规范化链接地址，并编码圆括号，避免它们截断 Markdown 链接或图片地址。
 *
 * @receiver 待检查的原始 URL 字符串。
 * @return 可用于 QQ Markdown 的 HTTP 或 HTTPS 地址。解析失败时返回 `null`。
 */
private fun String.toQQMarkdownUrl(): String? = toHttpUrlOrNull()?.toString()
    ?.replace("(", "%28")
    ?.replace(")", "%29")

/**
 * 用反引号围栏包裹原文。围栏比正文中连续的反引号更长，避免代码块提前结束。
 *
 * @receiver 需要按原字符显示的文本，例如订单中的游戏密语。
 * @return 保留原文内容的 Markdown 代码块。
 */
private fun String.toQQMarkdownCode(): String {
    val longestFence = markdownBacktickFence.findAll(this).maxOfOrNull { it.value.length } ?: 2
    val fence = "`".repeat(longestFence + 1)
    return "$fence\n$this\n$fence"
}

/**
 * 已校验的 QQ 按钮数据。
 *
 * @property label 显示在按钮上的文字。
 * @property type QQ 的动作类型。0 为跳转，1 为回调，2 为预填指令。
 * @property data 对应动作使用的网址、回调数据或预填指令。
 */
private data class QQButton(val label: String, val type: Int, val data: String)

/**
 * 将按钮行组装成 QQ SDK 的键盘对象。每行都要调用构建方法才会加入键盘。
 *
 * @receiver 已校验的按钮行列表。
 * @param shortenLabels 为 `true` 时缩短长标签并加省略号，按钮的动作数据保持原值。
 * @return 可放入消息顶层的键盘。没有按钮行时返回 `null`。
 */
private fun List<List<QQButton>>.toQQKeyboard(shortenLabels: Boolean = false): Keyboard? {
    if (isEmpty()) return null

    val keyboard = Keyboard.KeyboardBuilder.create()
    for (buttons in this) {
        val row = keyboard.addRow()
        for (button in buttons) {
            val label = button.label
            val visibleLabel = if (shortenLabels && label.isLongButtonLabel()) {
                label.substring(0, label.offsetByCodePoints(0, MAX_BUTTON_LABEL_LENGTH - 1)).trimEnd() + "…"
            } else label
            row.addButton()
                .setLabel(visibleLabel)
                .setStyle(1)
                .setActionType(button.type)
                .setActionData(button.data)
                .setActionEnter(false)
                .setPermissionType(2)
                .build()
        }
        row.build()
    }
    return keyboard.build()
}

/**
 * 将通用消息操作转换为 QQ 按钮。点击即执行的指令会加上回调前缀。
 *
 * @receiver 待转换的通用消息操作。
 * @return QQ 按钮。标签为空、非回调标签过长、链接无效或指令为空时返回 `null`。
 */
private fun MessageAction.toQQButton(): QQButton? {
    if (label.isBlank()) return null
    if (this !is MessageAction.InvokeCommand && label.isLongButtonLabel()) return null
    return when (this) {
        is MessageAction.OpenUrl -> url.toHttpUrlOrNull()?.let { QQButton(label, 0, it.toString()) }
        is MessageAction.PrefillCommand -> command.takeIf(String::isNotBlank)?.let { QQButton(label, 2, it) }
        is MessageAction.InvokeCommand -> command.takeIf(String::isNotBlank)
            ?.let { QQButton(label, 1, QQ_COMMAND_CALLBACK_PREFIX + it) }
    }
}

/** 按 Unicode 码点判断按钮标签是否超过 [MAX_BUTTON_LABEL_LENGTH]。 */
private fun String.isLongButtonLabel(): Boolean = codePointCount(0, length) > MAX_BUTTON_LABEL_LENGTH

/**
 * 逐行转义段落，在相邻非空行之间插入 Markdown 硬换行，并保留空行。
 *
 * @receiver 需要按行显示的纯文本段落。
 * @return 可用于 QQ Markdown 的段落正文。
 */
private fun String.toQQMarkdownParagraph(): String = buildString(length) {
    val lines = this@toQQMarkdownParagraph.lines()
    for ((index, line) in lines.withIndex()) {
        if (index > 0) {
            if (line.isNotBlank() && lines[index - 1].isNotBlank()) append("  ")
            append('\n')
        }
        append(line.escapeQQMarkdown())
    }
}

/** 为纯文本中的 Markdown 特殊符号添加反斜杠，避免 QQ 将它们解析为排版语法。 */
private fun String.escapeQQMarkdown(): String = buildString(length) {
    for (character in this@escapeQQMarkdown) {
        if (character in "\\`*_{}[]()#+-.!<>|~&") append('\\')
        append(character)
    }
}