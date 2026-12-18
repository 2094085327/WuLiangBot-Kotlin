package bot.wuliang.worldstate.subscription

import bot.wuliang.adapter.message.ProactiveMessageTarget
import bot.wuliang.adapter.message.ProactiveSendResult
import bot.wuliang.adapter.message.ProactiveSendStatus
import bot.wuliang.mapper.WorldStateSubscriptionMapper
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import kotlin.time.Duration.Companion.milliseconds

internal data class WorldStateSubscription(
    val id: Long,
    val condition: String,
    val target: ProactiveMessageTarget,
    val createdAt: Long,
)

internal data class ManagedWorldStateSubscription(
    val id: Long,
    val number: Long,
    val kind: String,
    val condition: String,
)

internal data class SubscriptionNotification(
    val kind: String,
    val eventId: String,
    val target: ProactiveMessageTarget,
    val text: String,
    val dueAt: Long,
    val expiresAt: Long,
)

internal data class QueuedNotification(
    val id: Long,
    val kind: String,
    val target: ProactiveMessageTarget,
    val text: String,
    val dueAt: Long,
    val expiresAt: Long,
    val attempts: Int,
)

internal data class QueuedNotificationBatch(val dueAt: Long, val notifications: List<QueuedNotification>)

@Repository
internal class WorldStateSubscriptionStore(
    private val mapper: WorldStateSubscriptionMapper,
    transactionManager: PlatformTransactionManager,
) {
    private val notificationChanges = Channel<Unit>(Channel.CONFLATED)
    private val subscriptionChanges = Channel<Unit>(Channel.CONFLATED)
    private val notificationCollection = Mutex()
    // 仅在收集锁内读写。重启后必须先取得新快照，才能领取没有固定结束时间的通知。
    private val confirmedUntil = mutableMapOf<String, Long>()
    private val transactions = TransactionTemplate(transactionManager).apply { timeout = 5 }

    /**
     * 创建用户在本会话的固定编号订阅，或重新启用本人同一条件的原记录。
     *
     * 在短事务内先创建或锁定用户在本会话的计数记录，再定位原订阅或分配新号。计数只在新记录成功提交时递增，
     * 取消订阅不会降低计数。已有同条件记录直接启用并沿用原编号，不消耗新号。
     *
     * @param kind 玩法标识。
     * @param condition 已规范化的订阅条件。
     * @param target 编号所属的完整会话及订阅者身份。
     * @param now 生效时间，单位为 Unix 毫秒；已启用的同条件记录保留原时间。
     */
    fun subscribe(kind: String, condition: String, target: ProactiveMessageTarget, now: Long) {
        transactions.executeWithoutResult {
            mapper.ensureSubscriptionSequence(target)
            val existingId = mapper.existingSubscriptionId(kind, condition, target)
            if (existingId == null) {
                val number = mapper.nextSubscriptionNumber(target)
                mapper.subscribe(kind, condition, target, number, now)
                mapper.advanceSubscriptionNumber(target, Math.addExact(number, 1L))
            } else {
                mapper.enableSubscription(target, existingId, now)
            }
        }
        subscriptionChanges.trySend(Unit)
    }

    suspend fun awaitSubscriptionChanges(waitMillis: Long) {
        withTimeoutOrNull(waitMillis.milliseconds) { subscriptionChanges.receive() }
    }

    fun hasSubscriptions(kind: String): Boolean = mapper.hasSubscriptions(kind)

    fun subscriptions(kind: String, after: WorldStateSubscription?): List<WorldStateSubscription> =
        mapper.subscriptions(kind, after)

    fun countSubscriptions(target: ProactiveMessageTarget): Long = mapper.countTargetSubscriptions(target)

    fun listSubscriptions(target: ProactiveMessageTarget, page: Int): List<ManagedWorldStateSubscription> {
        require(page > 0)
        return mapper.targetSubscriptions(target, (page - 1L) * PAGE_SIZE, PAGE_SIZE)
    }

    /**
     * 在匹配协调锁内停用本人订阅，并取消本人在当前会话中对应玩法的待发任务。
     *
     * 事务提交后只发送变更信号，由检查任务用有效缓存恢复其他条件仍然命中的通知。
     * 已领取的任务可以完成本次投递，取消标记会阻止其继续重试。
     *
     * 按本人在本会话的固定编号定位记录。定位和停用在同一事务内完成，其他订阅的编号保持不变。
     *
     * @param target 完整会话及订阅者身份，不能只凭订阅编号操作他人的订阅。
     * @param number 本人在本会话的固定编号；为空时取消本人在本会话的全部有效订阅。
     * @return 实际停用的订阅数，编号不存在或已经停用时返回 0。
     */
    suspend fun cancelSubscriptions(target: ProactiveMessageTarget, number: Long?): Int = notificationCollection.withLock {
        require(number == null || number > 0)
        val changed = transactions.execute {
            val subscription = number?.let { mapper.targetSubscription(target, it) ?: return@execute 0 }
            val count = mapper.disableSubscriptions(target, subscription?.id)
            if (count > 0) mapper.cancelNotifications(target, subscription?.kind)
            count
        } ?: 0
        if (changed > 0) {
            subscriptionChanges.trySend(Unit)
            wakeSender()
        }
        changed
    }

    fun confirmActiveEvents(kind: String, matcher: OpenEndedSubscriptionMatcher, now: Long) {
        // 多人订阅触发即时检查时，同一份缓存只需核对一次队列。
        if (confirmedUntil[kind] == matcher.confirmedUntil) return
        confirmedUntil.remove(kind)
        mapper.closeMissingEvents(kind, matcher.activeEventIds, now)
        confirmedUntil[kind] = matcher.confirmedUntil
    }

    fun enqueue(notifications: List<SubscriptionNotification>) {
        if (notifications.isEmpty()) return
        mapper.enqueue(notifications)
        wakeSender()
    }

    /** 等本轮全部玩法匹配完成后，再允许发送器组装摘要。 */
    suspend fun collectNotifications(work: suspend () -> Unit) {
        try {
            notificationCollection.withLock { work() }
        } finally {
            wakeSender()
        }
    }

    /** 只传唤醒信号。通知正文和状态仍以数据库为准。 */
    fun wakeSender() {
        notificationChanges.trySend(Unit)
    }

    suspend fun awaitNotifications(waitMillis: Long? = null) {
        if (waitMillis == null) notificationChanges.receive()
        else withTimeoutOrNull(waitMillis.milliseconds) { notificationChanges.receive() }
    }

    /**
     * 从队首用户在该会话的通知中选择一条摘要，并在短事务内加锁、复核有效期和领取任务。
     *
     * 匹配协调锁防止本轮收集途中提前发送。数据库事务只覆盖领取过程，返回前已提交；
     * HTTP 投递必须由调用方在返回后执行。返回记录中的 attempts 是本次领取前的次数。
     *
     * @param select 从同一用户在该会话的到期候选项中，按摘要容量选择本次任务，不执行网络调用。
     * @return 没有有效待发任务时返回 null；尚未到期时返回到期时间和空任务列表。
     */
    suspend fun nextBatch(select: (List<QueuedNotification>) -> List<QueuedNotification>): QueuedNotificationBatch? =
        notificationCollection.withLock {
            val now = System.currentTimeMillis()
            val confirmed = confirmedUntil.filterValues { it > now }.keys
            val first = mapper.nextNotification(now, confirmed) ?: return@withLock null
            if (first.dueAt > now) return@withLock QueuedNotificationBatch(first.dueAt, emptyList())
            val candidates = mapper.dueNotifications(first.target, now, SubscriptionNotificationDigest.MAX_ITEMS, confirmed)
            val selected = select(candidates)
            if (selected.isEmpty()) return@withLock QueuedNotificationBatch(now, emptyList())
            val claimed = transactions.execute {
                val claimAt = System.currentTimeMillis()
                val locked = mapper.lockNotifications(selected.map { it.id }, claimAt)
                if (locked.isNotEmpty()) {
                    check(mapper.claim(locked.map { it.id }, claimAt, claimAt + 60_000) == locked.size)
                }
                locked
            }.orEmpty()
            QueuedNotificationBatch(now, claimed)
        }

    fun expire(notifications: List<QueuedNotification>, now: Long) {
        if (notifications.isEmpty()) return
        transactions.executeWithoutResult {
            mapper.finish(notifications.map { it.id }, "EXPIRED", "expired-before-send", now)
        }
    }

    /**
     * 在短事务中回写一条摘要内所有事件的投递结果。
     *
     * 可重试结果按各事件的领取次数安排 15 秒、30 秒延迟，并检查取消标记与有效期。
     * UNKNOWN 直接保留为终态，不自动重发。
     *
     * @param notifications 已领取的任务，attempts 为本次领取前的次数。
     * @param result 本次 HTTP 投递的共同结果。
     * @param now 回写时间，单位为 Unix 毫秒。
     * @return 按最终队列状态统计的事件数。
     */
    fun finish(notifications: List<QueuedNotification>, result: ProactiveSendResult, now: Long): Map<String, Int> {
        data class Completion(val status: String, val dueAt: Long)
        if (notifications.isEmpty()) return emptyMap()
        return transactions.execute {
            val canceled = if (result.status == ProactiveSendStatus.RETRY) {
                mapper.cancellationMarkedNotifications(notifications.map { it.id }).toSet()
            } else emptySet()
            val groups = notifications.groupBy { notification ->
                val retryAt = now + 15_000 * (notification.attempts + 1L)
                when {
                    notification.id in canceled -> Completion("CANCELED", retryAt)
                    result.status == ProactiveSendStatus.RETRY && notification.attempts < 2 && retryAt < notification.expiresAt ->
                        Completion("PENDING", retryAt)

                    result.status == ProactiveSendStatus.RETRY -> Completion("FAILED", now)
                    else -> Completion(result.status.name, now)
                }
            }
            for ((completion, items) in groups) {
                val code = if (completion.status == "CANCELED") "subscription-canceled" else result.code
                check(mapper.finish(items.map { it.id }, completion.status, code, completion.dueAt) == items.size)
            }
            groups.entries.groupingBy { it.key.status }.fold(0) { count, entry -> count + entry.value.size }
        }.orEmpty()
    }

    fun maintain(now: Long, purgeBefore: Long) {
        mapper.markInterrupted(now)
        mapper.markExpired(now)
        mapper.purgeExpired(purgeBefore)
    }

    companion object {
        const val PAGE_SIZE = 10
    }
}