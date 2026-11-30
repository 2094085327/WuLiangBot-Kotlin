package bot.wuliang.adapter.message

enum class ProactiveTargetType { PRIVATE, GROUP }

data class ProactiveMessageTarget(
    val platform: String,
    val botId: String,
    val type: ProactiveTargetType,
    val openId: String,
    val subscriberOpenId: String,
)

interface ProactiveMessageSender {
    val platform: String

    /**
     * 向指定会话同步发送文本，可在群聊中提及指定成员。调用方须在允许阻塞的线程中执行。
     *
     * @param target 由入站事件提取的完整接收目标，包含平台、机器人、会话和订阅者身份。
     * @param text 已完成排版和长度校验的正文。
     * @return SENT 表示确认成功，RETRY 表示可安全重试，FAILED 表示明确失败；
     * UNKNOWN 表示无法确认是否送达，调用方不得自动重发。
     */
    fun sendText(target: ProactiveMessageTarget, text: String): ProactiveSendResult

    /** 返回实际发送正文的 Unicode 字符数，包含平台的提及标签和转义字符。 */
    fun textLength(target: ProactiveMessageTarget, text: String): Int
}

enum class ProactiveSendStatus { SENT, RETRY, FAILED, UNKNOWN }

data class ProactiveSendResult(val status: ProactiveSendStatus, val code: String? = null)