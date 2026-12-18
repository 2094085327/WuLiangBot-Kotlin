package bot.wuliang.worldstate.subscription

import bot.wuliang.adapter.message.ProactiveMessageSender
import bot.wuliang.adapter.message.ProactiveSendResult
import bot.wuliang.adapter.message.ProactiveSendStatus
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicBoolean
import javax.annotation.PreDestroy
import kotlin.time.Duration.Companion.milliseconds

@Component
internal class WorldStateSubscriptionWorker(
    private val store: WorldStateSubscriptionStore,
    rules: List<WorldStateSubscriptionRule>,
    senders: List<ProactiveMessageSender>,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val started = AtomicBoolean()
    private val rulesByKind = rules.associateBy { it.kind }
    private val sendersByPlatform = senders.associateBy { it.platform }
    private val digest = SubscriptionNotificationDigest(rulesByKind.mapValues { it.value.notificationTitle }) { target, text ->
        sendersByPlatform[target.platform]?.textLength(target, text) ?: text.codePointCount(0, text.length)
    }

    init {
        require(rulesByKind.size == rules.size) { "世界状态订阅类型重复" }
        require(sendersByPlatform.size == senders.size) { "主动消息平台重复" }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            every(300_000, "检查订阅") { cachedOnly ->
                if (!cachedOnly) {
                    // 独立于官方接口结果，定期恢复数据库中的待发任务。
                    store.wakeSender()
                    val now = System.currentTimeMillis()
                    store.maintain(now, now - 86_400_000)
                }
                checkWorldState(cachedOnly)
            }
        }
        scope.launch { sendNotifications() }
    }

    @PreDestroy
    fun stop() = scope.cancel()

    /**
     * 按固定间隔检查订阅，并响应合并后的订阅变更信号。
     *
     * @param interval 两次定时检查之间的等待时间，单位为毫秒。
     * @param action 写入失败日志的操作名称。
     * @param work 参数为 true 时只检查有效缓存，为 false 时执行完整定时检查；
     * 订阅变更不会推迟下一轮定时检查。
     */
    private suspend fun every(interval: Long, action: String, work: suspend (Boolean) -> Unit) {
        var nextScheduledAt = 0L
        while (currentCoroutineContext().isActive) {
            val cachedOnly = System.currentTimeMillis() < nextScheduledAt
            var scheduledDelay = interval
            try {
                work(cachedOnly)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logger.warn("{}失败，异常类型 {}", action, error.javaClass.simpleName)
                scheduledDelay = maxOf(interval, 30_000)
            } finally {
                // 订阅变更只检查缓存，不重置下一轮定时检查的时间。
                if (!cachedOnly) nextScheduledAt = System.currentTimeMillis() + scheduledDelay
            }
            store.awaitSubscriptionChanges((nextScheduledAt - System.currentTimeMillis()).coerceAtLeast(1))
        }
    }

    private suspend fun checkWorldState(cachedOnly: Boolean) {
        // 各玩法独立准备数据。上游超时或缓存失效只跳过对应玩法，不占用通知领取锁。
        val matchers = rulesByKind.values.mapNotNull { rule ->
            try {
                if (!store.hasSubscriptions(rule.kind)) return@mapNotNull null
                rule.prepare(System.currentTimeMillis(), cachedOnly)?.let { rule.kind to it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logger.warn("订阅类型 {} 数据准备失败，异常类型 {}", rule.kind, error.javaClass.simpleName)
                null
            }
        }
        if (matchers.isEmpty()) return
        val now = System.currentTimeMillis()
        store.collectNotifications {
            for ((kind, matcher) in matchers) {
                try {
                    collectMatches(kind, matcher, now)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    logger.warn("订阅类型 {} 匹配失败，异常类型 {}", kind, error.javaClass.simpleName)
                }
            }
        }
    }

    /**
     * 按条件键分页读取有效订阅，同一条件只匹配一次，并以最多 100 项分批入队。
     *
     * @param kind 当前玩法标识。
     * @param matcher 本轮快照准备好的匹配器。
     * @param now 本轮时间，只有已经开始且尚未结束的事件可以入队。
     */
    private suspend fun collectMatches(kind: String, matcher: WorldStateSubscriptionMatcher, now: Long) {
        if (matcher is OpenEndedSubscriptionMatcher) {
            if (matcher.confirmedUntil <= now) return
            store.confirmActiveEvents(kind, matcher, now)
        }
        var lastSubscription: WorldStateSubscription? = null
        var condition: String? = null
        var events = emptyList<WorldStateSubscriptionEvent>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = store.subscriptions(kind, lastSubscription)
            if (page.isEmpty()) return
            val notifications = ArrayList<SubscriptionNotification>(100)
            for (subscription in page) {
                if (condition != subscription.condition) {
                    condition = subscription.condition
                    events = matcher.match(subscription.condition).filter { it.startsAt <= now && now < it.expiresAt }
                }
                for (event in events) {
                    notifications += SubscriptionNotification(
                        kind,
                        event.id,
                        subscription.target,
                        event.text,
                        now,
                        event.expiresAt
                    )
                    if (notifications.size == 100) {
                        store.enqueue(notifications)
                        notifications.clear()
                    }
                }
            }
            store.enqueue(notifications)
            lastSubscription = page.last()
        }
    }

    private suspend fun sendNotifications() {
        while (currentCoroutineContext().isActive) {
            try {
                val batch = store.nextBatch(digest::select)
                if (batch == null) {
                    store.awaitNotifications()
                    continue
                }
                val wait = batch.dueAt - System.currentTimeMillis()
                if (wait > 0) {
                    store.awaitNotifications(wait)
                    continue
                }
                currentCoroutineContext().ensureActive()
                val now = System.currentTimeMillis()
                store.expire(batch.notifications.filter { it.expiresAt <= now }, now)
                val active = batch.notifications.filter { it.expiresAt > now }
                if (active.isNotEmpty()) send(active)
                delay(4_000.milliseconds)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logger.warn("发送订阅通知失败，异常类型 {}", error.javaClass.simpleName)
                delay(30_000.milliseconds)
            }
        }
    }

    private fun send(notifications: List<QueuedNotification>) {
        val target = notifications.first().target
        check(notifications.all { it.target == target }) { "摘要不能包含不同会话的通知" }
        val sender = sendersByPlatform[target.platform]
        val result = try {
            sender?.sendText(target, digest.render(notifications))
                ?: ProactiveSendResult(ProactiveSendStatus.FAILED, "unsupported-platform")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logger.warn("订阅摘要发送异常，异常类型 {}", error.javaClass.simpleName)
            ProactiveSendResult(ProactiveSendStatus.UNKNOWN, "sender-error")
        }
        val statuses = store.finish(notifications, result, System.currentTimeMillis())
        for ((status, count) in statuses) {
            if (status != "SENT" && status != "PENDING" && status != "CANCELED") {
                logger.warn("订阅摘要中 {} 项投递结果 {}，代码 {}", count, status, result.code)
            }
        }
    }
}