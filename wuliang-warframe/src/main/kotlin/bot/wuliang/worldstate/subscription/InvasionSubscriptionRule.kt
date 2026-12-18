package bot.wuliang.worldstate.subscription

import bot.wuliang.config.WarframeProperties
import bot.wuliang.translation.PublicExportIndex
import bot.wuliang.translation.PublicExportService
import bot.wuliang.worldstate.parser.InvasionParser
import bot.wuliang.worldstate.parser.InvasionState
import bot.wuliang.worldstate.parser.RewardState
import bot.wuliang.worldstate.presentation.WorldStateDisplay
import bot.wuliang.worldstate.source.WorldStateSource
import org.springframework.stereotype.Component
import java.lang.ref.WeakReference
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Component
internal class InvasionSubscriptionRule(
    private val translations: PublicExportService,
    private val source: WorldStateSource,
    properties: WarframeProperties,
) : WorldStateSubscriptionRule {
    private val cacheMillis = properties.worldState.cacheSeconds * 1_000L
    override val kind = "invasion"
    override val mainTopic = "入侵"
    override val topics = listOf(WorldStateSubscriptionTopic(mainTopic))
    override val help = """
        入侵订阅

        订阅 入侵 全部
        订阅 入侵 武器
        订阅 入侵 斯特朗
        订阅 入侵 福马
        订阅 入侵 土豆

        武器可换成具体武器的中文名或英文名。
        福马也可写 Forma 或 Forma 蓝图。
        土豆包含奥罗金反应堆和催化剂，可单独订阅金土豆或银土豆。
    """.trimIndent()

    private var indexed = WeakReference<PublicExportIndex>(null)
    private var cached: InvasionWeapons? = null

    @Synchronized
    private fun weapons(index: PublicExportIndex = translations.index()): InvasionWeapons {
        cached?.takeIf { indexed.get() === index }?.let { return it }
        return InvasionWeapons(index).also {
            indexed = WeakReference(index)
            cached = it
        }
    }

    override fun parse(topic: String, input: String): WorldStateSubscriptionRequest {
        require(input.isNotBlank() && input.length <= 160) { help }
        val text = normalizeInvasionName(input)
        val filter = InvasionFilter.entries.firstOrNull { it.accepts(text) }
        if (filter != null) return WorldStateSubscriptionRequest(filter.key, "$mainTopic ${filter.label}")
        val weapons = weapons()
        val key = weapons.resolve(text.removePrefix("武器"))
        return WorldStateSubscriptionRequest(key, "$mainTopic ${weapons.label(key)}")
    }

    override fun describe(condition: String): String {
        val label = InvasionFilter.entries.firstOrNull { it.key == condition }?.label ?: weapons().label(condition)
        return "$mainTopic $label"
    }

    override fun prepare(now: Long, cachedOnly: Boolean): WorldStateSubscriptionMatcher? {
        if (!translations.ready) return null
        val snapshot = if (cachedOnly) source.cachedSnapshot() ?: return null else source.snapshot()
        val records = snapshot.data.path("Invasions")
        // 缺失数组不能当作所有入侵都已结束。
        if (snapshot.isStaleAt(now) || !records.isArray) return null
        val index = translations.index()
        val display = WorldStateDisplay(index)
        val weapons = weapons(index)
        val matches = mutableMapOf<String, MutableList<WorldStateSubscriptionEvent>>()
        for (invasion in InvasionParser.parse(records, now)) {
            val start = invasion.activation ?: continue
            if (start > now || invasion.node.isBlank() || invasion.id.isBlank()) continue
            val event = WorldStateSubscriptionEvent(invasion.id, start, Long.MAX_VALUE, message(invasion, display, now))
            val conditions = mutableSetOf(InvasionFilter.ALL.key)
            for (reward in listOf(invasion.attackerReward, invasion.defenderReward)) {
                reward.items.forEach { collectConditions(it, weapons, conditions) }
                reward.countedItems.forEach { collectConditions(it.item, weapons, conditions) }
            }
            for (condition in conditions) matches.getOrPut(condition) { mutableListOf() }.add(event)
        }
        return object : OpenEndedSubscriptionMatcher {
            // 用全部入侵核对队列，不能因某个订阅条件未命中就关闭其他订阅的事件。
            override val activeEventIds = matches[InvasionFilter.ALL.key].orEmpty().map { it.id }
            override val confirmedUntil = snapshot.fetchedAt + cacheMillis
            override fun match(condition: String) = matches[condition].orEmpty()
        }
    }

    private fun collectConditions(item: String, weapons: InvasionWeapons, conditions: MutableSet<String>) {
        val id = rewardId(item)
        when {
            id.startsWith("${WEAPON_PATH}WeaponParts/") || isWeaponBlueprint(id) -> {
                conditions.add(InvasionFilter.WEAPON.key)
                conditions.addAll(weapons.keysFor(id))
            }
            id == "/Lotus/Types/Recipes/Components/FormaBlueprint" -> conditions.add(InvasionFilter.FORMA.key)
            id == "/Lotus/Types/Recipes/Components/OrokinReactorBlueprint" -> {
                conditions.add(InvasionFilter.POTATO.key)
                conditions.add(InvasionFilter.REACTOR.key)
            }
            id == "/Lotus/Types/Recipes/Components/OrokinCatalystBlueprint" -> {
                conditions.add(InvasionFilter.POTATO.key)
                conditions.add(InvasionFilter.CATALYST.key)
            }
        }
    }

    private fun message(value: InvasionState, display: WorldStateDisplay, now: Long): String = buildString {
        fun side(label: String, faction: String, reward: RewardState) {
            val items = display.reward(reward).joinToString("、").ifEmpty { "无" }
            append("\n$label「${translations.faction(faction)}」$items")
        }
        append(display.node(value.node))
        side("进攻方", value.faction, value.attackerReward)
        side("防守方", value.defenderFaction, value.defenderReward)
        // 排队期间倒计时会变化，只显示估算时刻，不用于判断入侵是否结束。
        value.remainingMillis?.takeIf { it > 0 }?.let {
            append("\n预计 ${timeFormat.format(Instant.ofEpochMilli(now + it))} 结束（北京时间）")
        }
    }

    private companion object {
        val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"))
    }
}

private enum class InvasionFilter(val key: String, val label: String, vararg aliases: String) {
    ALL("all", "全部"),
    WEAPON("weapon", "武器"),
    FORMA("forma", "福马", "Forma", "福玛"),
    POTATO("potato", "土豆"),
    REACTOR("reactor", "奥罗金反应堆", "反应堆", "Orokin 反应堆", "Orokin Reactor", "Reactor", "金土豆", "黄土豆"),
    CATALYST("catalyst", "奥罗金催化剂", "催化剂", "Orokin 催化剂", "Orokin Catalyst", "Catalyst", "蓝土豆", "银土豆");

    private val names = (aliases.toList() + label).map(::normalizeInvasionName).toSet()

    fun accepts(text: String): Boolean =
        text in names || (this != ALL && this != WEAPON && text.removeBlueprintSuffix() in names)
}

private fun normalizeInvasionName(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().filterNot { it.isWhitespace() || it in "·・•" }

private fun String.removeBlueprintSuffix(): String = when {
    endsWith("蓝图") -> removeSuffix("蓝图")
    endsWith("blueprint") -> removeSuffix("blueprint")
    else -> removeSuffix("bp")
}

private const val WEAPON_PATH = "/Lotus/Types/Recipes/Weapons/"

private fun rewardId(path: String) = path.replaceFirst("/Lotus/StoreItems/", "/Lotus/")

private fun isWeaponBlueprint(id: String): Boolean =
    id.startsWith(WEAPON_PATH) && id.endsWith("Blueprint") && '/' !in id.removePrefix(WEAPON_PATH)

/** 只注册入侵奖励池里的武器。希芙的蓝图和部件 ID 前缀不同，按配方关联。 */
private class InvasionWeapons(index: PublicExportIndex) {
    private val labels = mutableMapOf<String, String>()
    private val names = mutableMapOf<String, MutableSet<String>>()
    private val rewards = mutableMapOf<String, MutableSet<String>>()

    init {
        val pool = index.metadata("/Lotus/Types/Game/MissionDecks/InvasionRewards")
        val blueprints = pool?.flatMap { group -> group.map { rewardId(it.path("type").asText()) } }
            .orEmpty().filter(::isWeaponBlueprint).distinct()
        for (id in blueprints) {
            val recipe = index.metadata(id) ?: continue
            val result = recipe.path("resultType").asText()
            val zh = index.field(result, "name") ?: continue
            val en = index.field(result, "name", "en")
            val key = "weapon:" + id.removePrefix(WEAPON_PATH).lowercase()
            labels[key] = zh
            for (name in listOfNotNull(zh, en, zh.substringBefore('·'), en?.removeSuffix(" Vandal")?.removeSuffix(" Wraith"))) {
                names.getOrPut(normalizeInvasionName(name)) { mutableSetOf() }.add(key)
            }
            rewards.getOrPut(id) { mutableSetOf() }.add(key)
            for (part in recipe.path("weaponParts")) {
                rewards.getOrPut(rewardId(part.asText())) { mutableSetOf() }.add(key)
            }
        }
    }

    fun keysFor(id: String): Set<String> = rewards[id].orEmpty()

    fun label(key: String): String = requireNotNull(labels[key]) { "入侵武器名称暂不可用。" }

    fun resolve(text: String): String {
        require(labels.isNotEmpty()) { "入侵武器奖励表暂不可用，请稍后再试。" }
        val keys = names[text].orEmpty()
        require(keys.isNotEmpty()) { "请填写一种入侵奖励或武器名。可选武器：${labels.values.joinToString("、")}。发送「订阅 入侵」查看用法。" }
        require(keys.size == 1) { "匹配到多把入侵武器，请填写完整武器名。" }
        return keys.single()
    }
}