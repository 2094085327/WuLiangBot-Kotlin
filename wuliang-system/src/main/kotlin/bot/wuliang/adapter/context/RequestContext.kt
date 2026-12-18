package bot.wuliang.adapter.context

import bot.wuliang.adapter.message.ProactiveMessageTarget

/**
 * 请求上下文
 */
data class RequestContext(
    val platform: String,    // 平台标识
    val botId: String,    // 机器人ID
    val userId: String,    // 用户ID
    val groupId: String?,    // 群组ID（可选）
    val messageType: String,    // 消息类型
    val rawMessage: String?,      // 原始消息内容
    val isAtBot: Boolean = false,   // 是否@了机器人
    val incomingMessageId: String? = null,
    val proactiveTarget: ProactiveMessageTarget? = null,
) {
    /** 指令自行处理错误后仍会正常返回，单独标记本次请求的失败结果。 */
    @Volatile
    var commandFailed: Boolean = false
        private set

    fun markFailed() {
        commandFailed = true
    }
}