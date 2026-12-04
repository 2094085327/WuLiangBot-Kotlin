package bot.wuliang.adapter.message

/** 附在消息上的可选操作。目标会话不支持时可以省略。 */
sealed interface MessageAction {
    val label: String

    data class OpenUrl(override val label: String, val url: String) : MessageAction

    /** 填入输入框。用户确认后发送。 */
    data class PrefillCommand(override val label: String, val command: String) : MessageAction

    /** 点击后由机器人执行指令。 */
    data class InvokeCommand(override val label: String, val command: String) : MessageAction
}