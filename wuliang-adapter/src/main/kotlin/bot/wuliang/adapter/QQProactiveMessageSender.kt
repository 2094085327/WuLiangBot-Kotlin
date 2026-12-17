package bot.wuliang.adapter

import bot.wuliang.adapter.message.*
import bot.wuliang.httpUtil.HttpUtil
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.github.kloping.qqbot.Start0
import io.github.kloping.qqbot.Starter
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.springframework.stereotype.Component
import java.io.IOException
import java.util.concurrent.TimeUnit

@Component
class QQProactiveMessageSender(private val starter: Starter) : ProactiveMessageSender {
    override val platform = "QQ"

    private val mapper = jacksonObjectMapper()
    private val client = HttpUtil.newClientBuilder()
        .callTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()

    /**
     * 使用当前机器人凭据执行一次主动投递，群聊和私聊分别使用对应的 OpenID。
     *
     * 请求不会自动重试。未取得响应、服务端异常或成功响应缺少消息编号时，返回 UNKNOWN。
     * 只有凭据暂不可用或接口明确限流时返回 RETRY，避免对结果不明的请求重复投递。
     *
     * @param target 接收目标，机器人标识须与当前实例一致。
     * @param text 已完成长度校验的正文。
     * @return 本次投递结果及可用于排查的错误代码。
     */
    override fun sendText(target: ProactiveMessageTarget, text: String): ProactiveSendResult {
        if (target.platform != platform || target.botId != starter.config.appid) {
            return ProactiveSendResult(ProactiveSendStatus.FAILED, "bot-mismatch")
        }

        val authorization = try {
            val auth = starter.APPLICATION.INSTANCE.contextManager.getContextEntity(Start0::class.java)
            auth?.let { synchronized(it) { it.getHeaders()["Authorization"] } }
        } catch (_: Exception) {
            null
        }
        if (authorization.isNullOrBlank()) return ProactiveSendResult(ProactiveSendStatus.RETRY, "auth-unavailable")

        val resource = when (target.type) {
            ProactiveTargetType.PRIVATE -> "users"
            ProactiveTargetType.GROUP -> "groups"
        }
        val base = if (starter.config.sandbox) Starter.SANDBOX_NET_MAIN else "https://api.bot.qq.com/"
        val url = base.toHttpUrl().newBuilder().addPathSegment("v2").addPathSegment(resource)
            .addPathSegment(target.openId).addPathSegment("messages").build()
        val body = mapper.createObjectNode()
        val content = messageContent(target, text)
        if (target.type == ProactiveTargetType.GROUP) {
            body.put("msg_type", 2).putObject("markdown").put("content", content)
        } else {
            body.put("msg_type", 0).put("content", content)
        }
        val request = Request.Builder().url(url).header("Authorization", authorization)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()

        return try {
            client.newCall(request).execute().use { response ->
                val payload = try {
                    response.body.byteStream().use { mapper.readTree(it) }
                } catch (_: JsonProcessingException) {
                    null
                }
                val code = payload?.get("code")?.asText()?.toIntOrNull()
                when {
                    response.isSuccessful && !payload?.path("id")?.asText().isNullOrBlank() ->
                        ProactiveSendResult(ProactiveSendStatus.SENT)

                    response.code == 429 || code == 40034100 ->
                        ProactiveSendResult(ProactiveSendStatus.RETRY, code?.toString() ?: "http-429")

                    response.code in 400..499 || (code != null && response.code < 500) ->
                        ProactiveSendResult(ProactiveSendStatus.FAILED, code?.toString() ?: "http-${response.code}")

                    else -> ProactiveSendResult(
                        ProactiveSendStatus.UNKNOWN,
                        code?.toString() ?: "http-${response.code}"
                    )
                }
            }
        } catch (_: IOException) {
            ProactiveSendResult(ProactiveSendStatus.UNKNOWN, "response-unavailable")
        }
    }

    override fun textLength(target: ProactiveMessageTarget, text: String): Int {
        val content = messageContent(target, text)
        return content.codePointCount(0, content.length)
    }

    private fun messageContent(target: ProactiveMessageTarget, text: String): String {
        if (target.type != ProactiveTargetType.GROUP) return text
        return buildString {
            append("<qqbot-at-user id=\"").append(attribute(target.subscriberOpenId)).append("\" />")
            append('\n')
            for (character in text) {
                if (character in "\\`*_{}[]()#+-.!<>|~&") append('\\')
                append(character)
            }
        }
    }

    private fun attribute(value: String): String = value.replace("&", "&amp;")
        .replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
}