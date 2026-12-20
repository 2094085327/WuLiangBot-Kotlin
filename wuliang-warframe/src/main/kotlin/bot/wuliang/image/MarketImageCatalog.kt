package bot.wuliang.image

import bot.wuliang.botLog.logUtil.LoggerUtils.logWarn
import bot.wuliang.config.*
import bot.wuliang.market.MarketApiClient
import bot.wuliang.market.MarketRequestPriority
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.stereotype.Service
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** 各目录独立。相同 slug 在普通交易和紫卡武器中可能对应不同图片。 */
internal enum class MarketCollection(val source: String, val url: String) {
    ITEMS("market", WARFRAME_MARKET_ITEMS_V2),
    RIVENS("riven", WARFRAME_MARKET_RIVEN_ITEMS_V2),
    LICHES("lich", WARFRAME_MARKET_LICH_WEAPONS_V2),
    SISTERS("sister", WARFRAME_MARKET_SISTER_WEAPONS_V2);

    val headers get() = if (this == ITEMS) LANGUAGE_ZH_HANS else LANGUAGE_EN
}

internal data class MarketImage(
    val id: String, val slug: String, val icon: String?, val thumb: String?, val subIcon: String?,
    val gameRef: String?,
) {
    /** 部件的 thumb 通常是整件装备。按 WM 部件目录复用图标，保留总蓝图的装备图。 */
    private fun componentIcon(): String? = subIcon?.takeIf {
        it.startsWith("sub_icons/") && it.indexOf('/', "sub_icons/".length) >= 0
    }

    fun location(variant: String): String? = when (variant) {
        "thumb" -> componentIcon() ?: thumb?.takeUnless { it.endsWith("/unknown.thumb.png") } ?: location("icon")
        "icon" -> icon?.takeUnless { it.endsWith("/unknown.png") }
        "subIcon" -> subIcon
        else -> null
    }
}

/** 复用 WM 批量同步，保存独立的精简目录。没有本地目录时才按需请求一次。 */
@Service
class MarketImageCatalog(properties: WarframeProperties, private val api: MarketApiClient) {
    private val root = Path.of(properties.imageDirectory, "catalog")
    private val mapper = jacksonObjectMapper()
    private val catalogs = ConcurrentHashMap<MarketCollection, Map<String, MarketImage>>()
    private val retryAt = ConcurrentHashMap<MarketCollection, Long>()

    internal fun findCachedItem(slug: String): MarketImage? = catalogs[MarketCollection.ITEMS]?.get(slug)

    internal fun find(collection: MarketCollection, id: String): MarketImage? =
        (catalogs[collection] ?: load(collection))[id]

    /** 目录文件缺失或无效时走现有全局限流器。只允许加载预定义目录。 */
    private fun load(collection: MarketCollection): Map<String, MarketImage> = synchronized(collection) {
        catalogs[collection]?.let { return it }
        check(System.currentTimeMillis() >= retryAt.getOrDefault(collection, 0L)) { "WM 图片目录等待重试" }
        val file = file(collection)
        if (Files.isRegularFile(file)) {
            try {
                val entries = mapper.readValue<List<MarketImage>>(file.toFile())
                if (entries.isNotEmpty()) return publish(collection, entries)
            } catch (e: Exception) {
                logWarn("WM 图片目录读取失败，重新获取 {}：{}", collection, e.message)
            }
        }
        try {
            val response = api.getJsonIfAllowed(
                collection.url, collection.headers, emptyMap(), MarketRequestPriority.BACKGROUND,
                budgetWaitMillis = 2000, callTimeoutMillis = 8000,
            ) { true } ?: error("WM 图片目录请求额度不足")
            save(collection, response.path("data"))
        } catch (e: Exception) {
            retryAt[collection] = System.currentTimeMillis() + 60_000
            logWarn("WM 图片目录获取失败 {}：{}", collection, e.message)
            throw e
        }
    }

    /** 图片路径写入失败不能阻断交易物品或紫卡的正常同步。 */
    internal fun capture(collection: MarketCollection, items: JsonNode) = synchronized(collection) {
        try {
            save(collection, items)
        } catch (e: Exception) {
            logWarn("WM 图片目录保存失败 {}：{}", collection, e.message)
        }
        Unit
    }

    private fun save(collection: MarketCollection, items: JsonNode): Map<String, MarketImage> {
        require(items.isArray && !items.isEmpty) { "WM 图片目录为空" }
        val entries = items.map { item ->
            val languages = item.path("i18n")
            fun field(name: String): String? =
                languages.path("zh-hans").path(name).textValue()?.takeIf(String::isNotBlank)
                    ?: languages.path("en").path(name).textValue()?.takeIf(String::isNotBlank)
            MarketImage(
                requireNotNull(item["id"]?.textValue()), requireNotNull(item["slug"]?.textValue()),
                field("icon"), field("thumb"), field("subIcon"), item["gameRef"]?.textValue(),
            )
        }
        require(entries.any { it.icon != null || it.thumb != null }) { "WM 目录缺少图片" }
        writeImageFile(file(collection)) { mapper.writeValue(it.toFile(), entries) }
        return publish(collection, entries)
    }

    private fun file(collection: MarketCollection) = root.resolve("${collection.source}.json")

    private fun publish(collection: MarketCollection, entries: List<MarketImage>): Map<String, MarketImage> {
        val index = buildMap {
            for (entry in entries) {
                put(entry.id, entry)
                put(entry.slug, entry)
            }
        }
        catalogs[collection] = index
        retryAt.remove(collection)
        return index
    }
}