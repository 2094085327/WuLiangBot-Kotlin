package bot.wuliang.worldstate.subscription

import bot.wuliang.arbitration.ArbitrationSchedule
import bot.wuliang.arbitration.ArbitrationScheduleSource
import bot.wuliang.arbitration.ArbitrationUnavailableException
import bot.wuliang.translation.PublicExportIndex
import bot.wuliang.translation.PublicExportService
import org.springframework.stereotype.Component
import java.lang.ref.WeakReference
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Component
internal class ArbitrationSubscriptionRule(
    private val translations: PublicExportService,
    private val source: ArbitrationScheduleSource,
) : WorldStateSubscriptionRule {
    override val kind = "arbitration"
    override val mainTopic = "仲裁"
    override val topics = listOf(WorldStateSubscriptionTopic(mainTopic))
    override val help = """
        仲裁订阅

        节点、星球、任务类型任选 1 到 3 项，每项最多一个。
        用空格分隔，顺序不限。当前仲裁满足全部条件时提醒。
        支持中英文名称和节点 ID。

        任务类型
        防御、生存、拦截、挖掘、中断、叛逃、资源回收、
        元素转换、虚空洪流、虚空覆涌、虚空决战

        订阅 仲裁 死灵塔
        订阅 仲裁 木星
        订阅 仲裁 生存
        订阅 仲裁 赛德娜 Hydron 防御
    """.trimIndent()

    private var indexed = WeakReference<PublicExportIndex>(null)
    private var cached: ArbitrationCatalog? = null

    @Synchronized
    private fun catalog(): ArbitrationCatalog {
        val index = translations.index()
        cached?.takeIf { indexed.get() === index }?.let { return it }
        return ArbitrationCatalog(index).also {
            indexed = WeakReference(index)
            cached = it
        }
    }

    override fun parse(topic: String, input: String): WorldStateSubscriptionRequest {
        require(input.isNotBlank()) { help }
        require(input.length <= 160) { "订阅条件太长了，请填写 1 到 3 项条件。" }
        val catalog = catalog()
        val schedule = try {
            source.snapshot(System.currentTimeMillis()).schedule
        } catch (error: ArbitrationUnavailableException) {
            throw IllegalArgumentException(error.message, error)
        }
        val condition = catalog.parse(input, schedule)
        return WorldStateSubscriptionRequest(condition, "$mainTopic ${catalog.describe(condition)}")
    }

    override fun describe(condition: String): String = "$mainTopic ${catalog().describe(condition)}"

    override fun prepare(now: Long, cachedOnly: Boolean): WorldStateSubscriptionMatcher? {
        if (!translations.ready) return null
        val snapshot = if (cachedOnly) source.cachedSnapshot(now) ?: return null else source.snapshot(now)
        val schedule = snapshot.schedule
        val current = schedule.currentIndex(now)
        val nodeId = schedule.nodeIdAt(current)
        val node = catalog().nodes[nodeId.lowercase()] ?: return null
        val start = schedule.activationAt(current)
        val expiry = schedule.expiryAt(current)
        val event = WorldStateSubscriptionEvent(
            "$nodeId:$start", start, expiry,
            "${node.mission.label} ${node.name.label} (${node.planet.label})\n" +
                    "${expiryFormat.format(Instant.ofEpochMilli(expiry))} 结束（北京时间）",
        )
        val events = listOf(event)
        return WorldStateSubscriptionMatcher { condition ->
            if (node.matches(condition)) events else emptyList()
        }
    }

    private companion object {
        val expiryFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"))
    }
}

private class ArbitrationCatalog(index: PublicExportIndex) {
    class Option(val id: String, val label: String, vararg names: String) {
        val aliases = (listOf(label) + names).map(::normalize).filter(String::isNotEmpty).toSet()
    }

    class Node(val planet: Option, val name: Option, val mission: Option) {
        val fields = listOf(planet, name, mission)

        fun matches(condition: String): Boolean {
            val parts = condition.split('|')
            return parts.size == fields.size && parts.any(String::isNotEmpty) &&
                    parts.indices.all { parts[it].isEmpty() || parts[it] == fields[it].id }
        }
    }

    private val planets = mutableMapOf<String, Option>()
    private val missions = mutableMapOf<String, Option>()
    val nodes = buildMap {
        for (region in index.regionNodes()) {
            val missionId = region.missionType?.lowercase() ?: continue
            if (!ArbitrationSchedule.isNodeId(region.id)) continue
            val planet = planets.getOrPut(region.planet.lowercase()) {
                val label = index.field(region.id, "systemName") ?: index.name(region.planet)
                val english = index.field(region.id, "systemName", "en") ?: index.name(region.planet, "en")
                Option(region.planet.lowercase(), label, english)
            }
            val mission = missions.getOrPut(missionId) {
                val label = index.name(missionId)
                // 官方中文名为「INFESTED 资源回收」，也接受中文简称。
                Option(missionId, label, index.name(missionId, "en"), missionId, label.removePrefix("INFESTED "))
            }
            val name = Option(region.id.lowercase(), index.name(region.id), index.name(region.id, "en"), region.id)
            put(name.id, Node(planet, name, mission))
        }
    }

    fun describe(condition: String): String {
        val parts = condition.split('|')
        require(parts.size == 3 && parts.any(String::isNotEmpty)) { "订阅条件无效" }
        return listOf(
            planets[parts[0]]?.label ?: parts[0],
            nodes[parts[1]]?.name?.label ?: parts[1],
            missions[parts[2]]?.label ?: parts[2],
        ).filter(String::isNotEmpty).joinToString(" ")
    }

    /** 在同一节点内匹配所有条件。一次消费完整名称，保留 V Prime 等带空格的名称。 */
    fun parse(input: String, schedule: ArbitrationSchedule): String {
        val text = normalize(input)
        require(text.isNotEmpty()) { "请填写仲裁订阅条件。" }
        val matches = mutableSetOf<String>()
        val selected = arrayOfNulls<String>(3)
        fun resolve(node: Node, rest: String) {
            if (matches.size > 1) return
            if (rest.isEmpty()) {
                matches += selected.joinToString("|") { it.orEmpty() }
                return
            }
            for ((position, field) in node.fields.withIndex()) {
                if (selected[position] != null) continue
                for (alias in field.aliases) {
                    if (rest != alias && !rest.startsWith("$alias ")) continue
                    selected[position] = field.id
                    resolve(node, rest.substring(alias.length).trimStart())
                    selected[position] = null
                }
            }
        }
        for (id in schedule.nodeIds) {
            nodes[id.lowercase()]?.let { resolve(it, text) }
        }
        require(matches.isNotEmpty()) { "仲裁排期中没有符合这些条件的节点。发送「订阅 仲裁」查看用法。" }
        require(matches.size == 1) { "这些条件对应多个结果，请补充星球或使用节点 ID。" }
        return matches.single()
    }

    private companion object {
        val whitespace = Regex("\\s+")
        fun normalize(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFKC).trim().lowercase().replace(whitespace, " ")
    }
}