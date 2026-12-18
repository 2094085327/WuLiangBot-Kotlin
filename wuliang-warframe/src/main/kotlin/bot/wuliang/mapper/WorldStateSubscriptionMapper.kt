package bot.wuliang.mapper

import bot.wuliang.adapter.message.ProactiveMessageTarget
import bot.wuliang.worldstate.subscription.ManagedWorldStateSubscription
import bot.wuliang.worldstate.subscription.QueuedNotification
import bot.wuliang.worldstate.subscription.SubscriptionNotification
import bot.wuliang.worldstate.subscription.WorldStateSubscription
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Param

@Mapper
internal interface WorldStateSubscriptionMapper {
    fun subscribe(
        @Param("kind") kind: String,
        @Param("condition") condition: String,
        @Param("target") target: ProactiveMessageTarget,
        @Param("number") number: Long,
        @Param("now") now: Long,
    )

    /** 创建或锁定用户在本会话的计数记录，同一事务中的订阅写入据此串行分配号码。 */
    fun ensureSubscriptionSequence(@Param("target") target: ProactiveMessageTarget)
    fun nextSubscriptionNumber(@Param("target") target: ProactiveMessageTarget): Long
    fun advanceSubscriptionNumber(
        @Param("target") target: ProactiveMessageTarget,
        @Param("nextNumber") nextNumber: Long,
    )
    /** 须先锁定会话计数记录，再查找同条件记录，避免并发创建重复领号。 */
    fun existingSubscriptionId(
        @Param("kind") kind: String,
        @Param("condition") condition: String,
        @Param("target") target: ProactiveMessageTarget,
    ): Long?
    fun enableSubscription(
        @Param("target") target: ProactiveMessageTarget,
        @Param("id") id: Long,
        @Param("now") now: Long,
    )

    fun hasSubscriptions(@Param("kind") kind: String): Boolean
    fun subscriptions(
        @Param("kind") kind: String,
        @Param("after") after: WorldStateSubscription?
    ): List<WorldStateSubscription>

    fun countTargetSubscriptions(@Param("target") target: ProactiveMessageTarget): Long
    fun targetSubscriptions(
        @Param("target") target: ProactiveMessageTarget,
        @Param("offset") offset: Long,
        @Param("limit") limit: Int,
    ): List<ManagedWorldStateSubscription>

    /** 按用户在本会话的固定编号锁定有效订阅，只在取消事务中调用。 */
    fun targetSubscription(
        @Param("target") target: ProactiveMessageTarget,
        @Param("number") number: Long,
    ): ManagedWorldStateSubscription?
    fun disableSubscriptions(@Param("target") target: ProactiveMessageTarget, @Param("id") id: Long?): Int
    fun cancelNotifications(@Param("target") target: ProactiveMessageTarget, @Param("kind") kind: String?)
    fun cancellationMarkedNotifications(@Param("ids") ids: List<Long>): List<Long>

    fun enqueue(@Param("notifications") notifications: List<SubscriptionNotification>)
    fun closeMissingEvents(
        @Param("kind") kind: String,
        @Param("activeIds") activeIds: List<String>,
        @Param("now") now: Long,
    )
    fun nextNotification(@Param("now") now: Long, @Param("confirmed") confirmed: Set<String>): QueuedNotification?
    fun dueNotifications(
        @Param("target") target: ProactiveMessageTarget,
        @Param("now") now: Long,
        @Param("limit") limit: Int,
        @Param("confirmed") confirmed: Set<String>,
    ): List<QueuedNotification>

    fun lockNotifications(@Param("ids") ids: List<Long>, @Param("now") now: Long): List<QueuedNotification>
    fun claim(@Param("ids") ids: List<Long>, @Param("now") now: Long, @Param("reviewAt") reviewAt: Long): Int

    fun finish(
        @Param("ids") ids: List<Long>,
        @Param("status") status: String,
        @Param("code") code: String?,
        @Param("dueAt") dueAt: Long,
    ): Int

    fun markInterrupted(@Param("now") now: Long)
    fun markExpired(@Param("now") now: Long)
    fun purgeExpired(@Param("purgeBefore") purgeBefore: Long)
}