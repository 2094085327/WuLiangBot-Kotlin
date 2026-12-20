package bot.wuliang.image

import bot.wuliang.botLog.logUtil.LoggerUtils.logWarn
import bot.wuliang.config.WarframeProperties
import bot.wuliang.httpUtil.HttpUtil
import bot.wuliang.market.MarketProperties
import okhttp3.Request
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** 同目录临时文件校验通过后才可见。并发读者不会读到半张图。 */
internal fun writeImageFile(target: Path, write: (Path) -> Unit) {
    Files.createDirectories(target.parent)
    val temp = Files.createTempFile(target.parent, "image-", ".tmp")
    try {
        write(temp)
        Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temp)
    }
}

data class CachedImage(val file: Path, val type: MediaType, val etag: String)

/** 只接收索引中的相对路径。目录和文件名都不使用请求参数。 */
@Component
class ImageFileCache(properties: WarframeProperties, market: MarketProperties) {
    private val root = Path.of(properties.imageDirectory)
    private val userAgent = market.userAgent
    private val client = HttpUtil.newClientBuilder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private data class Stamp(val size: Long, val modified: Long)
    private class Bucket {
        val verified = object : LinkedHashMap<Path, Stamp>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Path, Stamp>) = size > 64
        }
        val failures = object : LinkedHashMap<Path, Long>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Path, Long>) = size > 16
        }
    }

    // 共享纹理及 WM 角标按真实 URL 合并下载。锁和热缓存都有固定上限。
    private val buckets = Array(64) { Bucket() }

    internal fun read(de: Boolean, location: String, localOnly: Boolean = false): CachedImage? {
        val pattern = if (de) DE_PATH else MARKET_PATH
        if (!pattern.matches(location) || location.split('/').any { it == "." || it == ".." }) return null
        val url = (if (de) DE_BASE else MARKET_BASE) + location
        return readUrl(de, url, localOnly)
    }

    internal fun readPlatinum(): CachedImage? =
        readUrl(true, PLATINUM_URL)

    // 只限制静态图片实际回源。磁盘命中和 WM 目录 API 不占用这个间隔。
    private var nextDownload = System.nanoTime()

    @Synchronized
    private fun awaitDownloadSlot() {
        val wait = nextDownload - System.nanoTime()
        if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait)
        nextDownload = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(350)
    }

    private fun readUrl(de: Boolean, url: String, localOnly: Boolean = false): CachedImage? {
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(url.toByteArray()))
        val extension = url.substringBefore('!').substringAfterLast('.').lowercase()
        val type = when (extension) {
            "png" -> MediaType.IMAGE_PNG
            "webp" -> WEBP
            else -> MediaType.IMAGE_JPEG
        }
        val file = root.resolve(if (de) "de" else "market").resolve(hash.take(1))
            .resolve("$hash.$extension")
        val bucket = buckets[hash.hashCode() and (buckets.size - 1)]
        // 文件原子发布。本地读取只锁校验记录，不等同桶其他图片下载。
        fun cached(): CachedImage? = synchronized(bucket.verified) {
            val stamp = stamp(file) ?: return null
            if (stamp != bucket.verified[file] && !valid(file, type)) return null
            bucket.verified[file] = stamp
            CachedImage(file, type, hash)
        }
        if (localOnly) return cached()
        cached()?.let { return it }
        synchronized(bucket) {
            cached()?.let { return it }
            check(System.currentTimeMillis() >= bucket.failures.getOrDefault(file, 0L)) { "图片等待重试" }
            try {
                writeImageFile(file) { temp ->
                    download(url, temp)
                    check(valid(temp, type)) { "图片格式或尺寸错误" }
                }
                bucket.failures.remove(file)
            } catch (e: Exception) {
                bucket.failures[file] = System.currentTimeMillis() + 60_000
                logWarn("Warframe 图片下载失败 {}：{}", hash.take(12), e.message)
                throw e
            }
            synchronized(bucket.verified) { bucket.verified[file] = checkNotNull(stamp(file)) }
            return CachedImage(file, type, hash)
        }
    }

    private fun stamp(file: Path): Stamp? {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        val attrs = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        return Stamp(attrs.size(), attrs.lastModifiedTime().toMillis())
    }

    private fun download(url: String, file: Path) {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
        awaitDownloadSlot()
        client.newCall(request).execute().use { response ->
            check(response.code == 200) { "HTTP ${response.code}" }
            val body = response.body
            require(body.contentLength() <= MAX_BYTES) { "图片过大" }
            body.byteStream().use { input ->
                Files.newOutputStream(file).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var size = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        size += count
                        require(size <= MAX_BYTES) { "图片过大" }
                        output.write(buffer, 0, count)
                    }
                }
            }
        }
    }

    // DE 响应可能缺 Content-Type。按实际文件解码，拒绝错误页和过大像素图。
    private fun valid(file: Path, type: MediaType): Boolean = try {
        if (Files.size(file) !in 1L..MAX_BYTES) false
        else ImageIO.createImageInputStream(file.toFile()).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return@use false
            try {
                reader.input = input
                if (!reader.formatName.equals(type.subtype, true)) return@use false
                if (reader.getWidth(0) !in 1..2048 || reader.getHeight(0) !in 1..2048) return@use false
                var warning = false
                reader.addIIOReadWarningListener { _, _ -> warning = true }
                reader.read(0).flush()
                !warning
            } finally {
                reader.dispose()
            }
        }
    } catch (_: Exception) {
        false
    }

    private companion object {
        const val MAX_BYTES = 4 * 1024 * 1024L
        const val DE_BASE = "https://content.warframe.com/PublicExport"
        const val MARKET_BASE = "https://warframe.market/static/assets/"

        // 白金图标来自 DE 商店，不能从 Public Export 获取。只允许这个固定地址。
        const val PLATINUM_URL = "https://www-static.warframe.com/images/icons/material/platinum.png"
        val WEBP = MediaType("image", "webp")
        val DE_PATH = Regex("""/Lotus/[A-Za-z0-9_./+'() -]+\.(?:png|jpe?g)![A-Za-z0-9_+\-]+""", RegexOption.IGNORE_CASE)
        val MARKET_PATH = Regex(
            """(?:(?:items|riven_item|lich_weapons|sister_weapons)/images|sub_icons)/[\p{L}0-9_./+’'() -]+\.(?:png|webp|jpe?g)""",
            RegexOption.IGNORE_CASE,
        )
    }
}