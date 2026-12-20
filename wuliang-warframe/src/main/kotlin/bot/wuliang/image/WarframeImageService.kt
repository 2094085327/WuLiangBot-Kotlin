package bot.wuliang.image

import bot.wuliang.translation.PublicExportService
import org.springframework.stereotype.Service
import java.util.concurrent.*
import javax.annotation.PreDestroy

data class WarframeImageRef(val source: String, val id: String, val variant: String = "thumb") {
    fun valid(): Boolean = if (source == "fixed") {
        variant == "thumb" && FixedWarframeImages.contains(id)
    } else (source == "de" || MarketCollection.entries.any { it.source == source }) &&
            variant in setOf("thumb", "icon", "subIcon") && (source != "de" || variant != "subIcon") &&
            id.length in 1..512 && id.isNotBlank() && ID.matches(id) && ".." !in id && "//" !in id &&
            (source == "de" || '/' !in id)

    private companion object {
        val ID = Regex("""[A-Za-z0-9_./+() -]+""")
    }
}

/** 截图前准备图片与浏览器按需读取共用同一批任务。图片请求不占用截图线程。 */
@Service
class WarframeImageService(
    private val translations: PublicExportService,
    private val market: MarketImageCatalog,
    private val cache: ImageFileCache,
) {
    private val workers = ThreadPoolExecutor(
        4, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue(32),
    ) { task ->
        Thread(task, "warframe-image").apply {
            isDaemon = true
            contextClassLoader = WarframeImageService::class.java.classLoader
        }
    }.apply { allowCoreThreadTimeOut(true) }
    private val pending = ConcurrentHashMap<WarframeImageRef, CompletableFuture<CachedImage?>>()

    /** 只查询部件标识。冷启动时用有界任务加载目录，目录暂不可用仍可返回走势。 */
    fun marketThumbnail(slug: String): WarframeImageRef {
        val fallback = WarframeImageRef("market", slug)
        val item = try {
            market.findCachedItem(slug) ?: CompletableFuture.supplyAsync(
                { market.find(MarketCollection.ITEMS, slug) }, workers,
            ).get(500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return fallback
        } catch (_: TimeoutException) {
            return fallback
        } catch (_: ExecutionException) {
            return fallback
        } catch (_: RejectedExecutionException) {
            return fallback
        }
        val id = FixedWarframeImages.partId(item?.subIcon) ?: return fallback
        return WarframeImageRef("fixed", id)
    }

    /** 未收录的物品返回空值。上游不可用或队列满时由调用方决定降级方式。 */
    fun get(ref: WarframeImageRef): CompletableFuture<CachedImage?> {
        require(ref.valid()) { "无效的图片参数" }
        val result = CompletableFuture<CachedImage?>()
        pending.putIfAbsent(ref, result)?.let { return it.copy() }
        try {
            workers.execute {
                try {
                    result.complete(resolve(ref))
                } catch (e: Throwable) {
                    result.completeExceptionally(e)
                    if (e is Error) throw e
                } finally {
                    pending.remove(ref, result)
                }
            }
        } catch (e: RejectedExecutionException) {
            pending.remove(ref, result)
            result.completeExceptionally(e)
        }
        return result.copy()
    }

    private fun resolve(ref: WarframeImageRef): CachedImage? {
        if (ref.source == "fixed") return FixedWarframeImages.read(ref.id, cache)
        if (ref.source == "de") return official(ref.id)
        val collection = MarketCollection.entries.first { it.source == ref.source }
        val item = market.find(collection, ref.id) ?: return null
        // WM 部分有效的缩略图地址也会返回 403。只按同一物品的游戏 ID 回退，不用原图代替角标。
        val gameRef = item.gameRef?.takeIf {
            ref.variant != "subIcon" && translations.ready && it.startsWith("/Lotus/", ignoreCase = true)
        }
        val location = item.location(ref.variant) ?: return gameRef?.let(::official)
        if (ref.variant != "thumb" || gameRef == null) return cache.read(false, location)

        // 本地已有对应的 DE 图片时，不再等 WM 连接超时才出图。
        cache.read(false, location, localOnly = true)?.let { return it }
        val fallback = translations.index().imageLocation(gameRef) ?: return cache.read(false, location)
        cache.read(true, fallback, localOnly = true)?.let { return it }
        return try {
            cache.read(false, location)
        } catch (failure: Exception) {
            if (Thread.currentThread().isInterrupted ||
                (failure !is java.io.IOException && failure !is IllegalStateException)
            ) throw failure
            cache.read(true, fallback) ?: throw failure
        }
    }

    private fun official(id: String): CachedImage? =
        translations.index().imageLocation(id)?.let { cache.read(true, it) }

    /** 按本次报告需要准备图片。超时、缺图或失败时只返回已备好的条目，不中断文字出图。 */
    fun preload(refs: Collection<WarframeImageRef>, timeoutMillis: Long = 3000): Set<WarframeImageRef> =
        prepare(refs, timeoutMillis).keys

    /** 固定图的标识已随报告参与成图缓存。仅动态图片需要预下载并补充 ETag。 */
    internal fun prepare(
        refs: Collection<WarframeImageRef>, timeoutMillis: Long = 3000,
    ): Map<WarframeImageRef, String> {
        val jobs = refs.asSequence().filter { it.valid() }.distinct().take(36).associateWith { ref ->
            if (ref.source == "fixed") CompletableFuture.completedFuture("")
            else get(ref).thenApply { it?.etag }.exceptionally { null }
        }
        try {
            CompletableFuture.allOf(*jobs.values.toTypedArray()).get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // 已经派发的任务继续填充磁盘缓存。
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return buildMap {
            jobs.forEach { (ref, job) -> job.getNow(null)?.let { put(ref, it) } }
        }
    }

    @PreDestroy
    fun close() {
        workers.shutdownNow()
        pending.values.forEach { it.cancel(false) }
        pending.clear()
    }
}