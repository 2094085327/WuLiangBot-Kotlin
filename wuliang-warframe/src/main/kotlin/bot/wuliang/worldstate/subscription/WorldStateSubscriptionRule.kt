package bot.wuliang.worldstate.subscription

/** 每种玩法注册一个处理器。先解析一次快照，再按规范化的条件匹配。 */
interface WorldStateSubscriptionRule {
    val kind: String

    /** 帮助目录中的主玩法名称，必须对应 topics 中的正式入口。 */
    val mainTopic: String

    /** 可识别的全部入口，包含主玩法和快捷入口。 */
    val topics: List<WorldStateSubscriptionTopic>

    /** 玩法的条件、示例和快捷入口，无需加载词库。 */
    val help: String

    val notificationTitle: String get() = mainTopic

    /**
     * 将用户条件解析为可持久化的稳定标识
     *
     * @param topic 路由已将别名还原后的玩法名称。
     * @param input 玩法名称之后的条件文本。
     * @return 用于去重和匹配的条件键，以及本次订阅的显示名称。
     * @throws IllegalArgumentException 条件缺失、冲突或无法唯一解释时抛出，并提供用户提示。
     */
    fun parse(topic: String, input: String): WorldStateSubscriptionRequest

    /**
     * 将保存的条件键还原为列表显示名称
     *
     * @param condition 由本玩法解析并保存的条件键。
     * @return 包含玩法名称的完整条件描述。
     * @throws IllegalArgumentException 条件键结构无效时抛出。
     */
    fun describe(condition: String): String

    /**
     * 在领取通知的锁外读取本玩法的数据。同一轮的全部条件复用一个匹配器。
     * 订阅变更时 cachedOnly 为 true，只能读有效缓存。无可用数据时返回 null。
     */
    fun prepare(now: Long, cachedOnly: Boolean): WorldStateSubscriptionMatcher?
}

data class WorldStateSubscriptionTopic(val name: String, val aliases: List<String> = emptyList())

data class WorldStateSubscriptionRequest(val condition: String, val description: String)

fun interface WorldStateSubscriptionMatcher {
    fun match(condition: String): List<WorldStateSubscriptionEvent>
}

/** 没有固定结束时间的玩法。只有完整、有效的快照才能确认哪些事件仍可发送。 */
internal interface OpenEndedSubscriptionMatcher : WorldStateSubscriptionMatcher {
    val activeEventIds: List<String>
    val confirmedUntil: Long
}

data class WorldStateSubscriptionEvent(
    /** 同种玩法中，同一次事件的 ID 在刷新和重启后保持一致。 */
    val id: String,
    val startsAt: Long,
    /** 无固定结束时间时使用 Long.MAX_VALUE，确认结束后再写入实际失效时间。 */
    val expiresAt: Long,
    val text: String,
)