package bot.wuliang.market

import java.util.concurrent.TimeUnit

/** 一条 wm 指令共用一个截止时间，包括物品匹配、限流等待、重试和精选无结果后的普通订单。 */
class MarketOrderQuery {
    private val started = System.nanoTime()
    val elapsedMillis: Long get() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    val remainingMillis: Long get() = (TOTAL_TIMEOUT_MILLIS - elapsedMillis).coerceAtLeast(0L)

    companion object {
        const val MAX_ATTEMPTS = 2
        const val CALL_TIMEOUT_MILLIS = 10_000L
        private const val TOTAL_TIMEOUT_MILLIS = 20_000L
    }
}

internal class MarketOrderWaitException : Exception("WM 订单查询没有足够的请求时间或额度")