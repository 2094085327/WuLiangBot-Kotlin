package bot.wuliang.worldstate.subscription

import bot.wuliang.translation.PublicExportIndex
import bot.wuliang.translation.PublicExportService
import bot.wuliang.translation.WorldStateCatalog
import bot.wuliang.worldstate.parser.FissureParser
import bot.wuliang.worldstate.source.WorldStateSource
import org.springframework.stereotype.Component
import java.lang.ref.WeakReference
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 集中配置裂缝大类的入口名称和条件名称。枚举名称用于保存条件和事件编号，调整文案时保持不变。
 *
 * @property topicName 订阅入口的正式名称。
 * @property topicAliases 订阅入口的其他名称。
 * @property conditionName 条件和通知中使用的标准名称。
 * @property conditionAliases 条件的其他写法，标准名称由注册方法自动加入。
 */
internal enum class FissureMode(
    val topicName: String,
    val topicAliases: List<String>,
    val conditionName: String,
    val conditionAliases: List<String>,
) {
    NORMAL(
        topicName = "普通裂缝",
        topicAliases = listOf("普通裂隙"),
        conditionName = "普通",
        conditionAliases = listOf("normal"),
    ),
    STEEL(
        topicName = "钢铁裂缝",
        topicAliases = listOf("钢铁裂隙"),
        conditionName = "钢铁之路",
        conditionAliases = listOf("钢铁", "steel", "steel path"),
    ),
    STORM(
        topicName = "九重天裂缝",
        topicAliases = listOf("九重天裂隙", "虚空风暴"),
        conditionName = "九重天",
        conditionAliases = listOf("railjack"),
    ),
}

private enum class FissureField { MODE, PLANET, NODE, ERA, MISSION }

@Component
internal class FissureSubscriptionRule(
    private val translations: PublicExportService,
    private val source: WorldStateSource,
) : WorldStateSubscriptionRule {
    override val kind = "fissure"
    override val mainTopic = "虚空裂缝"
    override val topics = listOf(
        WorldStateSubscriptionTopic(mainTopic, listOf("虚空裂隙", "裂缝", "裂隙")),
    ) + FissureMode.entries.map { mode ->
        WorldStateSubscriptionTopic(mode.topicName, mode.topicAliases)
    }

    override val help = buildString {
        appendLine("${mainTopic}订阅")
        appendLine()
        appendLine("条件：类型、星球、节点、纪元、任务类型")
        appendLine("填写 1 到 5 项，每项最多一个，空格分隔，顺序不限。")
        appendLine("类型：${FissureMode.entries.joinToString("、") { it.conditionName }}")
        appendLine("不填类型时，匹配全部三类。")
        appendLine("任务类型：${FissureSubscriptionCatalog.missionTypes.values.joinToString("、")}")
        appendLine()
        appendLine("示例：")
        appendLine("订阅 $mainTopic 钢铁 古纪 歼灭")
        appendLine("订阅 $mainTopic 虚空 生存")
        appendLine()
        appendLine("快捷入口（已指定类型）：")
        append(FissureMode.entries.joinToString("\n") { "订阅 ${it.topicName} 条件" })
    }

    private var indexed = WeakReference<PublicExportIndex>(null)
    private var cached: FissureSubscriptionCatalog? = null

    @Synchronized
    private fun catalog(): FissureSubscriptionCatalog {
        val index = translations.index()
        cached?.takeIf { indexed.get() === index }?.let { return it }
        return FissureSubscriptionCatalog(index).also {
            indexed = WeakReference(index)
            cached = it
        }
    }

    override fun parse(topic: String, input: String): WorldStateSubscriptionRequest {
        val mode = if (topic == mainTopic) null else FissureMode.entries.single { it.topicName == topic }
        require(input.isNotBlank()) { help }
        require(input.length <= 160) { "订阅条件太长了，请填写 1 到 5 项条件" }
        return catalog().parse(mode, input)
    }

    override fun describe(condition: String): String = catalog().describe(condition)

    override fun prepare(now: Long, cachedOnly: Boolean): WorldStateSubscriptionMatcher? {
        if (!translations.ready) return null
        val snapshot = if (cachedOnly) source.cachedSnapshot() ?: return null else source.snapshot()
        if (snapshot.stale) return null
        val catalog = catalog()
        val records = FissureParser.parse(snapshot.data.path("ActiveMissions"), false, now) +
                FissureParser.parse(snapshot.data.path("VoidStorms"), true, now)
        val active = records.mapNotNull { fissure ->
            if (fissure.node.isBlank()) return@mapNotNull null
            val mode = when {
                fissure.storm -> FissureMode.STORM
                fissure.hard -> FissureMode.STEEL
                else -> FissureMode.NORMAL
            }
            val nodeId = identifier(fissure.node)
            val node = catalog.nodes[nodeId]
            val era = identifier(fissure.tier)
            val declaredMission = fissure.missionType?.takeIf { it.isNotBlank() }?.let(::identifier)
            val mission = declaredMission ?: (node?.mission ?: declaredMission.orEmpty())
            val key = fissure.id.ifBlank { "${fissure.node}:${fissure.tier}:$mission" }
            FissureMatch(
                mode, node?.planet.orEmpty(), nodeId, era, mission,
                WorldStateSubscriptionEvent(
                    "${mode.name}:$key:${fissure.activation}", fissure.activation, fissure.expiry,
                    "${mode.conditionName} ${catalog.eras[era] ?: fissure.tier} " +
                            "${catalog.missions[mission] ?: fissure.missionType.orEmpty()}\n" +
                            "${node?.display ?: fissure.node} ${expiryFormat.format(Instant.ofEpochMilli(fissure.expiry))} 结束（北京时间）",
                ),
            )
        }

        return WorldStateSubscriptionMatcher { key ->
            val filters = key.split('|')
            if (filters.size != 5) emptyList()
            else {
                val normalized = filters.toMutableList().apply { this[1] = catalog.planetId(this[1]) }
                active.filter { it.matches(normalized) }.map { it.event }
            }
        }
    }

    private data class FissureMatch(
        val mode: FissureMode,
        val planet: String,
        val node: String,
        val era: String,
        val mission: String,
        val event: WorldStateSubscriptionEvent,
    ) {
        fun matches(filters: List<String>): Boolean =
            filters[0].accepts(mode.name) && filters[1].accepts(planet) && filters[2].accepts(node) &&
                    filters[3].accepts(era) && filters[4].accepts(mission)

        private fun String.accepts(value: String): Boolean = isEmpty() || this == value
    }

    private companion object {
        val expiryFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"))
    }
}

private fun identifier(value: String): String = PublicExportIndex.normalize(value)

private class FissureSubscriptionCatalog(index: PublicExportIndex) {
    data class Node(val planet: String, val mission: String, val display: String)
    private data class Option(val field: FissureField, val id: String, val label: String)

    companion object {
        /** 裂缝可订阅的任务标识和名称 */
        val missionTypes = mapOf(
            "mt_intel" to "间谍",
            "mt_sabotage" to "破坏",
            "mt_rescue" to "救援",
            "mt_railjack" to "前哨战",
            "mt_extermination" to "歼灭",
            "mt_survival" to "生存",
            "mt_artifact" to "爆发",
            "mt_capture" to "捕获",
            "mt_defense" to "防御",
            "mt_territory" to "拦截",
            "mt_assault" to "强袭",
            "mt_hive" to "清巢",
            "mt_mobile_defense" to "移动防御",
            "mt_alchemy" to "元素转换",
            "mt_corruption" to "虚空洪流",
            "mt_void_cascade" to "虚空覆涌",
        )

        // 九重天节点的 MT_RAILJACK 只表示大类，具体任务由 missionName 区分。
        private val railjackMissions = mapOf(
            "RailjackExterminate" to "mt_extermination",
            "RailjackDefense" to "mt_defense",
            "RailjackSurvival" to "mt_survival",
            "RailjackSpy" to "mt_intel",
        ).mapKeys { (name) -> identifier("/Lotus/Language/Missions/MissionName_$name") }
    }

    val nodes = mutableMapOf<String, Node>()
    val eras = WorldStateCatalog.fissureTierLabels.mapKeys { (id) -> identifier(id) }
    val missions = mutableMapOf<String, String>()

    private val regions = index.regionNodes()

    // 同一星球可能使用短名或本地化路径。优先短名，再按标识排序，避免词库顺序影响订阅键。
    private val planetIds = regions.map { it.planet }.distinct().groupBy { identifier(index.name(it, "en")) }
        .values.flatMap { values ->
            val canonical = identifier(values.minWith(compareBy<String> { it.startsWith('/') }.thenBy(::identifier)))
            values.map { identifier(it) to canonical }
        }.toMap()
    private val aliases = mutableMapOf<String, MutableSet<Option>>()
    private val whitespace = Regex("\\s+")
    private val maxAliasWords: Int
    private val labels: Map<Pair<FissureField, String>, String>

    init {
        for (mode in FissureMode.entries) {
            registerMode(mode)
        }

        for ((code, label) in eras) {
            add(Option(FissureField.ERA, code, label), code, label)
        }

        for ((mission, alias) in missionTypes) {
            // MT_RAILJACK 的任务目录没有名称，前哨战名称由节点的本地化键提供。
            val nameKey = if (mission == "mt_railjack") "/Lotus/Language/Missions/MissionName_Railjack" else mission
            val label = index.name(nameKey).takeUnless { identifier(it) == identifier(nameKey) } ?: alias
            missions[mission] = label
            add(Option(FissureField.MISSION, mission, label), alias, label, index.name(nameKey, "en"), mission)
        }

        for ((id, planet, missionType, missionName) in regions) {
            val planetId = planetId(planet)
            val nodeId = identifier(id)
            // 从节点字段取星球译名，避免 Void 等英文短名的反查歧义。
            val planetName = index.field(id, "systemName") ?: index.name(planet)
            val nodeName = index.name(id)
            val declaredMission = missionType?.let(::identifier).orEmpty()
            val mission = railjackMissions[identifier(missionName.orEmpty())] ?: declaredMission
            nodes[nodeId] = Node(planetId, mission, "$nodeName ($planetName)")

            // 保留全部节点供世界状态展示，但只注册裂缝支持的任务节点，避免用名称或 ID 绕过限制。
            if (mission !in missions) continue
            add(Option(FissureField.PLANET, planetId, planetName), planetName, index.name(planet, "en"))
            add(Option(FissureField.NODE, nodeId, nodeName), nodeName, index.name(id, "en"), id)
        }
        maxAliasWords = aliases.keys.maxOf { name -> name.count { it == ' ' } + 1 }
        labels = aliases.values.flatten().associate { (field, id, label) -> (field to id) to label }
    }

    fun planetId(value: String): String = planetIds[identifier(value)] ?: identifier(value)

    fun describe(condition: String): String {
        val fields = condition.split('|')
        require(fields.size == FissureField.entries.size) { "订阅条件无效" }
        return (listOf("虚空裂缝") + FissureField.entries.mapIndexedNotNull { position, field ->
            val id = if (field == FissureField.PLANET) planetId(fields[position]) else fields[position]
            id.takeIf(String::isNotEmpty)?.let { labels[field to it] ?: it }
        }).joinToString(" ")
    }

    /**
     * 解析任意顺序的裂缝条件，合并同义名称，并校验星球与节点的所属关系。
     *
     * @param mode 由玩法名称限定的大类；为空时允许在条件中指定大类。
     * @param input 已通过入口长度校验的条件文本。
     * @return 以大类、星球、节点、纪元、任务类型为固定顺序的五段条件键，空段表示不限。
     * @throws IllegalArgumentException 条件无法识别、同类条件重复或存在多种解释时抛出。
     */
    fun parse(mode: FissureMode?, input: String): WorldStateSubscriptionRequest {
        val words = normalize(input).split(' ')
        val matches = linkedSetOf<Map<FissureField, Option>>()

        fun resolve(start: Int, selected: Map<FissureField, Option>) {
            if (matches.size > 1) return
            if (start == words.size) {
                matches += selected
                return
            }
            if (selected.size == FissureField.entries.size) return

            for (end in (start + 1)..minOf(words.size, start + maxAliasWords)) {
                for (option in aliases[words.subList(start, end).joinToString(" ")].orEmpty()) {
                    if (option.field in selected) continue
                    val next = selected + (option.field to option)
                    val planet = next[FissureField.PLANET]?.id
                    val node = next[FissureField.NODE]?.id
                    if (planet != null && node != null && nodes.getValue(node).planet != planet) continue
                    resolve(end, next)
                }
            }
        }

        val initial =
            mode?.let { mapOf(FissureField.MODE to Option(FissureField.MODE, it.name, it.conditionName)) }.orEmpty()
        resolve(0, initial)
        require(matches.isNotEmpty()) { "无法识别这些条件。发送「订阅 虚空裂缝」查看用法。" }
        require(matches.size == 1) { "这些条件有好几个可能，为了避免错误订阅，请补充更详细的条件吧。" }
        val fields = FissureField.entries.map { matches.single()[it] }
        val condition = fields.joinToString("|") { it?.id.orEmpty() }
        val description = (listOf("虚空裂缝") + fields.mapNotNull { it?.label }).joinToString(" ")
        return WorldStateSubscriptionRequest(condition, description)
    }

    /** 将大类的标准条件名称和别名注册到同一筛选项。 */
    private fun registerMode(mode: FissureMode) {
        val option = Option(
            field = FissureField.MODE,
            id = mode.name,
            label = mode.conditionName,
        )
        for (name in listOf(mode.conditionName) + mode.conditionAliases) {
            add(option, name)
        }
    }

    private fun add(option: Option, vararg names: String) {
        for (name in names) {
            val normalized = normalize(name)
            if (normalized.isNotEmpty()) aliases.getOrPut(normalized, ::linkedSetOf).add(option)
        }
    }

    private fun normalize(value: String): String =
        identifier(Normalizer.normalize(value, Normalizer.Form.NFKC).trim()).replace(whitespace, " ")
}