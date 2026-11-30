package bot.wuliang.worldstate.subscription

/** 订阅列表 */
internal data class SubscriptionListReport(
    val page: Int,
    val totalPages: Long,
    val total: Long,
    val scope: String,
    val items: List<SubscriptionListItem>,
)

/** id 是本会话的固定订阅编号。取消后不重排、不复用，与数据库全局主键分开。 */
internal data class SubscriptionListItem(val id: String, val topic: String, val condition: String)