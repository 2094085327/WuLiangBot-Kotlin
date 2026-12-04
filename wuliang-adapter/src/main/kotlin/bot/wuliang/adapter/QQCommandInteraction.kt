package bot.wuliang.adapter

import bot.wuliang.adapter.context.ExecutionContext
import bot.wuliang.adapter.context.RequestContext
import bot.wuliang.adapter.message.ImageSource
import bot.wuliang.adapter.message.MessageSegment
import bot.wuliang.adapter.message.MessageSender
import bot.wuliang.adapter.message.UniversalMessage
import bot.wuliang.botLog.logUtil.LoggerUtils.logInfo
import bot.wuliang.message.BotMessage
import com.alibaba.fastjson.JSONObject
import io.github.kloping.qqbot.api.event.InterActionEvent
import io.github.kloping.qqbot.entities.qqpd.Channel
import io.github.kloping.qqbot.http.BaseV2
import io.github.kloping.qqbot.http.data.V2Result
import io.github.kloping.qqbot.network.Events
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.lang.reflect.UndeclaredThrowableException
import java.net.SocketTimeoutException
import java.util.*

/** 标识由机器人生成的指令按钮回调数据。发送端和接收端共用此前缀。 */
internal const val QQ_COMMAND_CALLBACK_PREFIX = "wuliang:command:"
private const val MESSAGE_BUTTON = 11
private const val GROUP_CHAT = 1
private const val PRIVATE_CHAT = 2

/**
 * 一次可交给消息总线处理的 QQ 指令按钮点击。
 *
 * @property id 事件体的 `d.id`，供回调去重和确认点击使用。
 * @property context 以实际点击者执行指令的上下文，包含绑定到当前会话的回复发送器。
 */
internal data class QQCommandInteraction(val id: String, val context: ExecutionContext)

/**
 * 解析 QQ 群聊或单聊中的指令按钮点击，并构建普通指令的执行上下文。
 *
 * 回复使用事件包外层 ID 作为 `event_id`，SDK 将它保存在 [Events.EXTEND_ID] 对应的元数据中。
 * 外层 ID 缺失时，按 `INTERACTION_CREATE:{d.id}` 补全。点击确认仍使用事件体的 `d.id`。
 *
 * @receiver QQ SDK 收到的互动事件。
 * @return 可分发的指令回调。事件类型或会话不支持、数据不完整、前缀不匹配或指令无效时返回 `null`。
 */
internal fun InterActionEvent.toQQCommandInteraction(): QQCommandInteraction? {
    val action = interAction
    if (action.type != MESSAGE_BUTTON) return null
    val interactionId = action.id?.takeIf(String::isNotBlank) ?: return null
    val data = action.data?.resolved?.button_data ?: return null
    if (!data.startsWith(QQ_COMMAND_CALLBACK_PREFIX)) return null
    val command = data.removePrefix(QQ_COMMAND_CALLBACK_PREFIX)
    if (command.isBlank() || command.any(Char::isISOControl)) return null

    val userId: String
    val groupId: String?
    val api: BaseV2
    when (action.chatType) {
        GROUP_CHAT -> {
            groupId = action.groupOpenid?.takeIf(String::isNotBlank) ?: return null
            userId = action.groupMemberOpenid?.takeIf(String::isNotBlank) ?: return null
            api = bot.groupBaseV2
        }

        PRIVATE_CHAT -> {
            groupId = null
            userId = action.userOpenid?.takeIf(String::isNotBlank) ?: return null
            api = bot.userBaseV2
        }

        else -> return null
    }

    val eventId = metadata?.getString(Events.EXTEND_ID)?.takeIf(String::isNotBlank)
        ?: "INTERACTION_CREATE:$interactionId"
    val botId = bot.id
    return QQCommandInteraction(interactionId, object : ExecutionContext {
        override val sender: MessageSender = QQInteractionMessageSender(api, groupId ?: userId, eventId)
        override val requestContext = RequestContext(
            platform = "QQ",
            botId = botId,
            userId = userId,
            groupId = groupId,
            messageType = if (groupId == null) "private" else "group",
            rawMessage = command,
            isAtBot = true,
        )
        override val messages = listOf(BotMessage.Text(command))
    })
}

/**
 * 使用 `event_id` 向按钮所在的 QQ 会话发送被动回复。
 *
 * @property api 与当前群聊或单聊匹配的 QQ 消息接口。
 * @property target 接收会话的 OpenID。群聊使用群 OpenID，单聊使用点击者的 OpenID。
 * @property eventId 用于回复的外层事件 ID。
 */
private class QQInteractionMessageSender(
    private val api: BaseV2,
    private val target: String,
    private val eventId: String,
) : MessageSender {
    private var sequence = 0

    /**
     * 优先发送一条 Markdown 和按钮组合消息。
     * 无法整体渲染时，按顺序逐段发送正文。图片上传后使用返回的 `file_info` 回复。
     *
     * @param msg 指令产生的回复消息。
     * @throws IllegalStateException QQ 的发送响应缺少消息 ID，或上传响应缺少 `file_info`。
     * @throws UnsupportedOperationException 图片来源是本地文件路径。
     */
    override suspend fun send(msg: UniversalMessage) {
        val richReply = msg.toQQRichReply()
        if (richReply != null) {
            richReply.send(api, target, replyBody()).checkReply()
            return
        }

        for (segment in msg.plainBody()) {
            val body = JSONObject()
            when (segment) {
                is MessageSegment.Text -> {
                    if (segment.content.isBlank()) continue
                    body["msg_type"] = 0
                    body["content"] = segment.content
                }

                is MessageSegment.Image -> {
                    body["msg_type"] = 7
                    body["media"] = JSONObject().apply { put("file_info", uploadImage(segment.source)) }
                }

                is MessageSegment.Markdown -> {
                    body["msg_type"] = 2
                    body["markdown"] = JSONObject().apply { put("content", segment.content) }
                }

                is MessageSegment.RichText -> error("结构化正文应已转换为纯文本")
            }

            api.send(target, replyBody(body).toJSONString(), Channel.SEND_MESSAGE_HEADERS).checkReply()
        }
    }

    /**
     * 为一条回复填入事件 ID，并分配该事件内的下一个回复序号。
     *
     * @param body 待补全的请求体，默认创建空对象。
     * @return 补全后的同一个请求体。
     */
    private fun replyBody(body: JSONObject = JSONObject()): JSONObject = body.apply {
        put("event_id", eventId)
        put("msg_seq", ++sequence)
    }

    /**
     * 检查发送响应是否包含消息 ID。
     *
     * @receiver QQ 消息接口的发送响应。
     * @throws IllegalStateException 未收到响应或响应中的消息 ID 为空。
     */
    private fun V2Result?.checkReply() {
        check(!this?.id.isNullOrBlank()) { "QQ按钮回复发送失败: ${this?.msg}" }
    }

    /**
     * 将图片上传为 QQ 富媒体素材。上传时关闭直接投递，首次上传超时只重试一次。
     *
     * @param source 图片的 HTTP 或 HTTPS 地址，或图片字节。
     * @return 用于发送图片消息的 `file_info`。
     * @throws UnsupportedOperationException 图片来源是本地文件路径。
     * @throws IllegalStateException QQ 未返回有效的 `file_info`。
     */
    private suspend fun uploadImage(source: ImageSource): String {
        val body = JSONObject().apply {
            put("file_type", 1)
            put("srv_send_msg", false)
            when (source) {
                is ImageSource.Url -> put("url", source.url)
                is ImageSource.Bytes -> put("file_data", Base64.getEncoder().encodeToString(source.bytes))
                is ImageSource.File -> throw UnsupportedOperationException("QQ互动回复的图片须使用 URL 或 Bytes")
            }
        }
        val payload = body.toJSONString()
        val result = try {
            api.sendFile(target, payload, Channel.SEND_MESSAGE_HEADERS)
        } catch (e: Exception) {
            // Java SDK 动态代理会把未声明的 IO 异常包一层。
            val cause = (e as? UndeclaredThrowableException)?.undeclaredThrowable ?: e
            if (cause !is SocketTimeoutException) throw e
            currentCoroutineContext().ensureActive()
            logInfo("QQ按钮回复图片上传超时，重试一次 $eventId")
            api.sendFile(target, payload, Channel.SEND_MESSAGE_HEADERS)
        }
        return checkNotNull(result?.file_info?.takeIf(String::isNotBlank)) { "QQ按钮回复图片上传失败: ${result?.msg}" }
    }
}