package bot.wuliang.market

import bot.wuliang.botLog.logUtil.LoggerUtils.logInfo
import bot.wuliang.httpUtil.HttpUtil
import bot.wuliang.jacksonUtil.JacksonUtil
import com.fasterxml.jackson.databind.JsonNode
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.springframework.stereotype.Component
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** 所有 WM HTTP 请求的公共入口，用户查询和后台采集共用预算。 */
@Component
class MarketApiClient(
    private val limiter: MarketRequestLimiter,
    private val properties: MarketProperties,
) {
    private val client = HttpUtil.newClientBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(properties.requestTimeoutSeconds, TimeUnit.SECONDS)
        .callTimeout(properties.requestTimeoutSeconds, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()

    fun getJson(
        url: String,
        headers: Map<String, Any>? = null,
        params: Map<String, Any>? = null,
        priority: MarketRequestPriority = MarketRequestPriority.INTERACTIVE,
        attempts: Int = properties.maxAttempts,
        budgetWaitMillis: Long? = null,
    ): JsonNode = checkNotNull(fetchJson(url, headers, params, priority, attempts, budgetWaitMillis)) {
        "等待 Market 请求额度超时"
    }

    /** 只有 wm 查询使用短超时。 */
    fun getOrderJson(
        query: MarketOrderQuery,
        url: String,
        headers: Map<String, Any>,
        params: Map<String, Any>?,
    ): JsonNode = fetchJson(
        url, headers, params, MarketRequestPriority.INTERACTIVE,
        attempts = minOf(MarketOrderQuery.MAX_ATTEMPTS, properties.maxAttempts), budgetWaitMillis = null,
        callTimeoutMillis = MarketOrderQuery.CALL_TIMEOUT_MILLIS, orderQuery = query,
    ) ?: throw MarketOrderWaitException()

    /** 单次请求。取得共享额度后才占采集日额度，两者任一不足就跳过。 */
    fun getJsonIfAllowed(
        url: String,
        headers: Map<String, Any>,
        params: Map<String, Any>,
        priority: MarketRequestPriority,
        budgetWaitMillis: Long,
        callTimeoutMillis: Long?,
        reserve: () -> Boolean,
    ): JsonNode? = fetchJson(
        url, headers, params, priority, attempts = 1, budgetWaitMillis = budgetWaitMillis,
        callTimeoutMillis = callTimeoutMillis, reserve = reserve
    )

    private fun fetchJson(
        url: String,
        headers: Map<String, Any>?,
        params: Map<String, Any>?,
        priority: MarketRequestPriority,
        attempts: Int,
        budgetWaitMillis: Long?,
        callTimeoutMillis: Long? = null,
        reserve: (() -> Boolean)? = null,
        orderQuery: MarketOrderQuery? = null,
    ): JsonNode? {
        require(attempts in 1..properties.maxAttempts)
        val target = url.toHttpUrl().newBuilder().apply {
            params?.forEach { (key, value) -> addQueryParameter(key, value.toString()) }
        }.build()
        val request = Request.Builder().url(target).apply {
            header("Accept", "application/json")
            headers?.forEach { (key, value) -> header(key, value.toString()) }
            header("User-Agent", properties.userAgent)
        }.build()

        for (attempt in 1..attempts) {
            val waitMillis = orderQuery?.remainingMillis ?: budgetWaitMillis
            if (orderQuery != null && waitMillis == 0L) return null
            val ticket = limiter.acquire(priority, target.encodedPath == "/v1/auctions/search", waitMillis)
                ?: return null
            if (reserve != null) {
                var reserved = false
                try {
                    reserved = reserve()
                } finally {
                    if (!reserved) limiter.releaseUnused(ticket)
                }
                if (!reserved) return null
            }
            val call = client.newCall(request)
            if (callTimeoutMillis != null) {
                val timeout = minOf(
                    callTimeoutMillis, TimeUnit.SECONDS.toMillis(properties.requestTimeoutSeconds),
                    orderQuery?.remainingMillis ?: Long.MAX_VALUE,
                )
                // OkHttp 的零值表示不限时。排队用完时间后归还额度，不再发请求。
                if (timeout <= 0L) {
                    limiter.releaseUnused(ticket)
                    return null
                }
                call.timeout().timeout(timeout, TimeUnit.MILLISECONDS)
            }
            val backoff = 1_000L shl (attempt - 1)
            fun canRetry(): Boolean = attempt < attempts && !Thread.currentThread().isInterrupted &&
                    (orderQuery == null || orderQuery.remainingMillis > backoff)

            try {
                call.execute().use { response ->
                    val body = response.body.string()
                    if (response.isSuccessful) return JacksonUtil.readTree(body)
                    val retryable = when (response.code) {
                        429, 509 -> {
                            val delay = limiter.cooldown(retryDelay(response.header("Retry-After"), body))
                            logInfo(
                                "WM HTTP ${response.code}：path=${target.encodedPath}, priority=$priority, " +
                                        "attempt=$attempt/$attempts，共享退避=${delay}ms"
                            )
                            // 全局退避超过剩余时间时直接提示，不再排队。
                            orderQuery == null || delay < orderQuery.remainingMillis
                        }

                        500, 502, 503, 504 -> true
                        else -> false
                    }
                    if (!retryable || !canRetry()) {
                        throw HttpUtil.HttpException(response.code, body)
                    }
                }
            } catch (error: IOException) {
                if (!canRetry()) throw error
            }
            Thread.sleep(backoff)
        }
        error("Market 请求未返回结果")
    }

    private fun retryDelay(retryAfter: String?, body: String): Long {
        val headerDelay = retryAfter?.toLongOrNull()?.let(::secondsToMillis) ?: runCatching {
            if (retryAfter == null) null else {
                ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                    .minus(System.currentTimeMillis()).coerceAtLeast(0)
            }
        }.getOrNull() ?: 0L
        val bodyDelay = runCatching {
            JacksonUtil.readTree(body).path("retry_after").asText().toLongOrNull()?.let(::secondsToMillis)
        }.getOrNull() ?: 0L
        return maxOf(headerDelay, bodyDelay)
    }

    private fun secondsToMillis(seconds: Long): Long = seconds.coerceIn(0, 31_536_000) * 1_000
}