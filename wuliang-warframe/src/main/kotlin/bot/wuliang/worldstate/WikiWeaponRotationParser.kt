package bot.wuliang.worldstate

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.JsonNode
import org.jsoup.Jsoup
import java.time.Instant

enum class WeaponRotationKind(val title: String, val page: String, val anchor: Long) {
    TENET("信条武器", "Tenet_Weapons", Instant.parse("2015-12-03T00:00:00Z").toEpochMilli()),
    CODA("终幕武器", "Coda_Weapons", Instant.parse("2025-03-18T00:00:00Z").toEpochMilli());

    /** 根据固定锚点计算 [now] 所处的四日轮换区间，并为终幕武器确定 A/B 批次。 */
    fun period(now: Long): WeaponRotationPeriod {
        val cycle = Math.floorDiv(now - anchor, PERIOD_MILLIS)
        val start = anchor + cycle * PERIOD_MILLIS
        return WeaponRotationPeriod(
            start, start + PERIOD_MILLIS,
            if (this == CODA) if (Math.floorMod(cycle, 2L) == 0L) "A" else "B" else null
        )
    }

    companion object {
        const val PERIOD_MILLIS = 4 * 24 * 60 * 60 * 1000L
    }
}

data class WeaponRotationPeriod(val activation: Long, val expiry: Long, val batch: String?)
data class WikiWeaponOffer(
    val name: String, val element: String, val bonus: Double,
    @get:JsonInclude(JsonInclude.Include.NON_NULL) val displayName: String? = null
)

data class WikiWeaponPage(val updatedAt: Long, val batches: Map<String, List<WikiWeaponOffer>>)

/** 从 Wiki API 的最新修订读取 Wikitext 加成表，不执行 Lua、模板或页面脚本。 */
object WikiWeaponRotationParser {
    private val tables =
        Regex("<table\\b[^>]*>.*?</table>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val weapon = Regex("\\{\\{\\s*Weapon\\s*\\|\\s*([^|{}]+)\\s*}}", RegexOption.IGNORE_CASE)
    private val element = Regex("\\{\\{\\s*D\\s*\\|\\s*([A-Za-z]+)\\s*}}", RegexOption.IGNORE_CASE)
    private val bonus =
        Regex("\\{\\{\\s*ValenceBonusPercentageColor\\s*\\|\\s*([0-9]+(?:\\.[0-9]+)?)\\s*}}", RegexOption.IGNORE_CASE)
    private val batch = Regex("Weapon\\s*\\(Batch\\s+([AB])\\)", RegexOption.IGNORE_CASE)
    private val elements = setOf("Electricity", "Cold", "Heat", "Impact", "Magnetic", "Radiation", "Toxin")

    /**
     * 校验 Wiki API 响应，读取最新修订的武器加成表和修订时间。
     *
     * @param payload Wiki API 的 JSON 响应，使用 formatversion=2 和 rvslots=main。
     * @param kind 信条或终幕武器轮换类型。
     * @return 经过校验的修订时间及各批次武器列表。
     */
    fun parse(payload: JsonNode, kind: WeaponRotationKind): WikiWeaponPage {
        require(!payload.hasNonNull("error")) {
            "Wiki API 错误：${payload.path("error").path("code").asText("unknown")}"
        }
        val pages = payload.path("query").path("pages")
        require(pages.isArray && pages.size() == 1) { "Wiki API 未返回指定轮换页面" }
        val page = pages[0]
        require(!page.has("missing") && !page.has("invalid") &&
                page.path("title").asText().replace(' ', '_') == kind.page) {
            "Wiki API 轮换页面不存在或标题不符"
        }
        val revisions = page.path("revisions")
        require(revisions.isArray && revisions.size() == 1) { "Wiki API 未返回最新修订" }
        val revision = revisions[0]
        val source = revision.path("slots").path("main").path("content")
            .takeIf { it.isTextual }?.asText()?.takeIf(String::isNotBlank)
            ?: error("Wiki API 未包含轮换数据")
        val timestamp = revision.path("timestamp").asText().takeIf(String::isNotBlank)
            ?: error("Wiki API 未包含修订时间")
        val updatedAt = Instant.parse(timestamp).toEpochMilli()
        val result = linkedMapOf<String, List<WikiWeaponOffer>>()
        for (match in tables.findAll(source)) {
            val table = Jsoup.parseBodyFragment(match.value).selectFirst("table") ?: continue
            // 排除武器介绍、基础属性和分组清单等其他表格。
            if (table.select("th").none { it.text().trim().equals("Bonus %", ignoreCase = true) }) continue
            val key = if (kind == WeaponRotationKind.CODA) {
                batch.find(table.select("th").text())?.groupValues?.get(1)?.uppercase()
                    ?: error("终幕轮换表缺少批次")
            } else "TENET"
            val offers = table.select("tr").filter { it.select("td").isNotEmpty() }.map { row ->
                val cells = row.select("td")
                require(cells.size == 3) { "Wiki 武器轮换表列数已变化" }
                val rawName = cells[0].text().trim()
                val name = weapon.matchEntire(rawName)?.groupValues?.get(1)?.trim() ?: rawName
                require(
                    name.isNotBlank() && !name.contains("{{") &&
                            (if (kind == WeaponRotationKind.TENET) name.startsWith("Tenet ") else name.contains("Coda "))
                ) {
                    "Wiki 武器名称格式错误"
                }
                val elementName = element.matchEntire(cells[1].text().trim())?.groupValues?.get(1)
                    ?: error("Wiki 武器元素格式错误")
                require(elementName in elements) { "Wiki 武器元素未识别：$elementName" }
                val percentage = bonus.matchEntire(cells[2].text().trim())?.groupValues?.get(1)?.toDouble()
                    ?: error("Wiki 武器加成格式错误")
                require(percentage in 25.0..60.0) { "Wiki 武器加成超出范围" }
                WikiWeaponOffer(name, elementName, percentage)
            }
            require(offers.isNotEmpty() && offers.map { it.name }
                .distinct().size == offers.size) { "Wiki 轮换表为空或存在重复武器" }
            require(result.put(key, offers) == null) { "Wiki 存在重复轮换表" }
        }
        require(result.keys == if (kind == WeaponRotationKind.CODA) setOf("A", "B") else setOf("TENET")) {
            "Wiki 武器轮换表不完整"
        }
        return WikiWeaponPage(updatedAt, result)
    }
}