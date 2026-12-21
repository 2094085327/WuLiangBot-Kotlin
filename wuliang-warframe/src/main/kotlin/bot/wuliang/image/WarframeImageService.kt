package bot.wuliang.image

import bot.wuliang.translation.PublicExportService
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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

internal data class PreparedThumbnail(val ref: WarframeImageRef, val etag: String? = null)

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

    // 排行只向共享线程池派发两张缺图。排队期间单图查询仍能直接走 get。
    private val warming = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backlog = Channel<WarframeImageRef>(128)
    private val queued = ConcurrentHashMap<WarframeImageRef, CompletableFuture<PreparedThumbnail?>>()

    init {
        repeat(2) {
            warming.launch {
                for (ref in backlog) {
                    val job = queued.getValue(ref)
                    try {
                        val result = CompletableDeferred<CachedImage?>()
                        get(ref).whenComplete { image: CachedImage?, _: Throwable? -> result.complete(image) }
                        job.complete(result.await()?.let { PreparedThumbnail(ref, it.etag) })
                    } finally {
                        queued.remove(ref, job)
                    }
                }
            }
        }
    }

    private fun warm(ref: WarframeImageRef): CompletableFuture<PreparedThumbnail?> {
        val job = CompletableFuture<PreparedThumbnail?>()
        queued.putIfAbsent(ref, job)?.let { return it }
        if (backlog.trySend(ref).isFailure) {
            queued.remove(ref, job)
            job.complete(null)
        }
        return job
    }

    /** 整榜共用一个等待期限。先查每个物品的固定图和磁盘缓存，缺图在超时后继续补。 */
    internal fun prepareMarketThumbnails(ids: Collection<String>): Map<String, PreparedThumbnail> {
        if (ids.isEmpty()) return emptyMap()
        val ready = ConcurrentHashMap<String, PreparedThumbnail>()
        try {
            CompletableFuture.supplyAsync({
                ids.distinct().mapNotNull { id ->
                    val item = market.find(MarketCollection.ITEMS, id) ?: return@mapNotNull null
                    val ref = thumbnailRef(item, item.slug)
                    if (!ref.valid()) return@mapNotNull null
                    if (ref.source == "fixed") {
                        ready[id] = PreparedThumbnail(ref)
                        return@mapNotNull null
                    }
                    val cached = try {
                        marketImage(item, "thumb", localOnly = true)
                    } catch (_: Exception) {
                        null
                    }
                    if (cached != null) {
                        ready[id] = PreparedThumbnail(ref, cached.etag)
                        return@mapNotNull null
                    }
                    warm(ref).thenAccept { if (it != null) ready[id] = it }
                }
            }, workers).thenCompose { CompletableFuture.allOf(*it.toTypedArray()) }.get(4, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: TimeoutException) {
            // 已提交的任务继续填充磁盘缓存。
        } catch (_: ExecutionException) {
            // 目录暂不可用时保留榜单正文。
        } catch (_: RejectedExecutionException) {
            // 图片服务繁忙。
        }
        return ready.toMap()
    }

    private fun thumbnailRef(item: MarketImage, slug: String): WarframeImageRef =
        FixedWarframeImages.partId(item.subIcon)?.let { WarframeImageRef("fixed", it) }
            ?: WarframeImageRef("market", slug)

    /** 目录未就绪时先查本地 DE 索引。未能确定类型的物品不能直接当作动态图下载。 */
    fun marketThumbnail(slug: String, gameRef: String?): WarframeImageRef? {
        market.findCachedItem(slug)?.let { return thumbnailRef(it, slug) }
        if (translations.ready && gameRef?.startsWith("/Lotus/", ignoreCase = true) == true) {
            val location = translations.index().imageLocation(gameRef)
            FixedWarframeImages.partIdByTexture(location)?.let { return WarframeImageRef("fixed", it) }
        }
        val item = try {
            CompletableFuture.supplyAsync(
                { market.find(MarketCollection.ITEMS, slug) }, workers,
            ).get(3, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } catch (_: TimeoutException) {
            // 保留正在加载的目录，后续查询可以复用。
            return null
        } catch (_: ExecutionException) {
            return null
        } catch (_: RejectedExecutionException) {
            return null
        }
        return item?.let { thumbnailRef(it, slug) }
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
        if (ref.source == "fixed") {
            FixedWarframeImages.deItem(ref.id)?.let { return official(it) }
            return FixedWarframeImages.read(ref.id, cache)
        }
        if (ref.source == "de") return official(ref.id)
        val collection = MarketCollection.entries.first { it.source == ref.source }
        val item = market.find(collection, ref.id) ?: return null
        return marketImage(item, ref.variant)
    }

    private fun marketImage(item: MarketImage, variant: String, localOnly: Boolean = false): CachedImage? {
        val location = item.location(variant)
        val gameRef = item.gameRef?.takeIf {
            variant != "subIcon" && translations.ready && it.startsWith("/Lotus/", ignoreCase = true)
        }
        if (variant != "thumb" || gameRef == null) {
            if (location == null) return gameRef?.let { official(it, localOnly) }
            return cache.read(false, location, localOnly)
        }

        if (location != null) cache.read(false, location, localOnly = true)?.let { return it }
        val texture = translations.index().imageLocation(gameRef)
        // 这两个目录只有 MOD 插画或赋能投影。即使本地已有图层，也改用同一商品的 WM 原图。
        val useDe = texture != null && !texture.startsWith("/Lotus/Interface/Cards/Images/") &&
                !texture.startsWith("/Lotus/Interface/Icons/CosmeticEnhancers/Arcanes/Projections/")
        val fallback = when {
            texture == null -> null
            useDe -> texture
            else -> item.location("icon")?.takeUnless { it == location }
        }
        if (location == null) return fallback?.let { cache.read(useDe, it, localOnly) }
        if (fallback == null) return if (localOnly) null else cache.read(false, location)

        cache.read(useDe, fallback, localOnly = true)?.let { return it }
        if (localOnly) return null
        try {
            cache.read(false, location)?.let { return it }
        } catch (failure: Exception) {
            if (Thread.currentThread().isInterrupted ||
                (failure !is java.io.IOException && failure !is IllegalStateException)
            ) throw failure
            return cache.read(useDe, fallback) ?: throw failure
        }
        return cache.read(useDe, fallback)
    }

    private fun official(id: String, localOnly: Boolean = false): CachedImage? =
        translations.index().imageLocation(id)?.let { cache.read(true, it, localOnly) }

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
        backlog.close()
        warming.cancel()
        queued.values.forEach { it.cancel(false) }
        workers.shutdownNow()
        pending.values.forEach { it.cancel(false) }
        pending.clear()
    }
}