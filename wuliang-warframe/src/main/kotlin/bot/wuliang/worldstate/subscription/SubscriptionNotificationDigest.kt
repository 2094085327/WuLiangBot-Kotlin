package bot.wuliang.worldstate.subscription

import bot.wuliang.adapter.message.ProactiveMessageTarget

/** 限制每条摘要的任务数和字符数。超出的任务留在队列中，下一条继续发送。 */
internal class SubscriptionNotificationDigest(
    private val titles: Map<String, String>,
    private val textLength: (ProactiveMessageTarget, String) -> Int,
) {
    /**
     * 按队列顺序选择本条摘要，超过任务数或 Unicode 字符数上限的任务留待下次发送。
     *
     * @param candidates 同一用户在本会话已经到期的候选任务。
     * @return 保持候选顺序的任务子集，不截断任何任务正文。
     * @throws IllegalStateException 首项正文已超过本地字符上限时抛出。
     */
    fun select(candidates: List<QueuedNotification>): List<QueuedNotification> {
        val selected = ArrayList<QueuedNotification>(MAX_ITEMS)
        for (notification in candidates.take(MAX_ITEMS)) {
            val next = selected + notification
            if (textLength(notification.target, render(next)) > MAX_CHARACTERS) break
            selected += notification
        }
        check(candidates.isEmpty() || selected.isNotEmpty()) { "订阅通知正文超过发送上限" }
        return selected
    }

    fun render(notifications: List<QueuedNotification>): String {
        require(notifications.isNotEmpty() && notifications.size <= MAX_ITEMS)
        val groups = notifications.sortedWith(compareBy<QueuedNotification> { it.expiresAt }.thenBy { it.id })
            .groupBy { it.kind }
        val text = buildString {
            append("订阅提醒 ").append(notifications.size).append(" 项")
            var number = 1
            for ((kind, items) in groups) {
                append("\n\n").append(titles[kind] ?: kind)
                for (item in items) {
                    append('\n').append(number++).append(". ").append(item.text.replace("\n", "\n   "))
                }
            }
        }
        // 单项已经接近本地字段上限时，保留完整正文，省去摘要包装。
        return if (notifications.size == 1 && textLength(notifications.single().target, text) > MAX_CHARACTERS) {
            notifications.single().text
        } else text
    }

    companion object {
        const val MAX_ITEMS = 6

        // 输出上限
        const val MAX_CHARACTERS = 2_000
    }
}