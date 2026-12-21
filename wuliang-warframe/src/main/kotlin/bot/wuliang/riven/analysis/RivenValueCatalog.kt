package bot.wuliang.riven.analysis

import bot.wuliang.riven.RivenAttributeAliases
import bot.wuliang.translation.PublicExportIndex
import bot.wuliang.translation.PublicExportService
import com.fasterxml.jackson.databind.JsonNode
import org.springframework.stereotype.Component
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.sign

enum class RivenValueUnit(val symbol: String, val scale: Double) {
    PERCENT("%", 100.0), METRES("米", 1.0), SECONDS("秒", 1.0), NUMBER("", 1.0),
}

data class RivenValueDefinition(
    val tag: String,
    val name: String,
    val aliases: Set<String>,
    val rawValue: Double,
    val unit: RivenValueUnit,
    val canBePositive: Boolean,
    val canBeNegative: Boolean,
    val reverseValueSymbol: Boolean,
) {
    val isFactionDamage: Boolean
        get() = tag.startsWith("WeaponFactionDamage") || tag.startsWith("WeaponMeleeFactionDamage") ||
                RivenFusionAnalysis.isFaction(tag)
    val positiveSign: Double get() = rawValue.sign * if (reverseValueSymbol) -1 else 1

    // 单向词条由词条池决定增益或减益。卡面符号冲突时保留原值，由范围分析标记异常。
    val fixedPositive: Boolean? get() = if (canBePositive == canBeNegative) null else canBePositive

    fun isPositive(sign: Double): Boolean = fixedPositive ?: (sign == positiveSign)

    /** Wiki 满级基础值 */
    val baseValue: Double get() = rawValue * 90 * unit.scale * if (reverseValueSymbol) -1 else 1
}

class RivenAnalysisException(message: String) : RuntimeException(message)

/** 从 Public Export 读取数值和合法词条池 */
@Component
class RivenValueCatalog(private val translations: PublicExportService) {
    @Volatile
    private var cached: Snapshot? = null

    // 仅比较索引身份，不让数值缓存延长整份旧词库的生命周期。
    private data class Snapshot(val index: WeakReference<PublicExportIndex>, val types: Map<String, List<RivenValueDefinition>>)

    fun forType(type: String): List<RivenValueDefinition> {
        val index = translations.index()
        val snapshot = cached?.takeIf { it.index.get() === index } ?: synchronized(this) {
            cached?.takeIf { it.index.get() === index } ?: Snapshot(WeakReference(index), TYPES.mapValues { (_, mod) ->
                val key = "/Lotus/Upgrades/Mods/Randomized/$mod"
                val entries = index.metadata(key)?.get("upgradeEntries")
                val supplemental = index.supplementalMetadata(key)?.get("upgradeEntries")
                    ?.groupBy { it.path("tag").asText() }.orEmpty()
                entries?.mapNotNull { entry ->
                    val tag = entry["tag"]?.asText() ?: return@mapNotNull null
                    val value = entry["upgradeValues"]?.firstOrNull() ?: return@mapNotNull null
                    val raw = value["value"]?.asDouble()?.takeIf { it.isFinite() && it != 0.0 }
                        ?: return@mapNotNull null
                    val locTag = value["locTag"]?.asText()
                    val labels = listOfNotNull(
                        locTag?.let { index.field(it, "name", "zh") },
                        locTag?.let { index.field(it, "name", "en") }).map(::cleanLabel).filter(String::isNotBlank)
                    val aliases = (labels + RivenAttributeAliases.namesForGameRef(tag)).toSet()
                    if (aliases.isEmpty()) return@mapNotNull null
                    val canBePositive = entry["canBeBuff"]?.asBoolean() ?: entry.path("prefixTag").asText().isNotBlank()
                    val canBeNegative = !RivenFusionAnalysis.isFused(tag) &&
                            (entry["canBeCurse"]?.asBoolean() ?: (tag !in POSITIVE_ONLY))
                    if (!canBePositive && !canBeNegative) return@mapNotNull null
                    RivenValueDefinition(
                        tag, RivenAttributeDisplayNames.nameFor(tag) ?: aliases.first(), aliases, raw,
                        when (tag) {
                            "WeaponPunctureDepthMod", "WeaponMeleeRangeIncMod" -> RivenValueUnit.METRES
                            "ComboDurationMod" -> RivenValueUnit.SECONDS
                            "WeaponMeleeComboInitialBonusMod" -> RivenValueUnit.NUMBER
                            else -> RivenValueUnit.PERCENT
                        },
                        canBePositive, canBeNegative,
                        value["reverseValueSymbol"]?.takeIf { it.isBoolean }?.asBoolean()
                            ?: supplementalSymbol(supplemental[tag]?.singleOrNull(), raw)
                            ?: (tag == "WeaponAmmoEfficiency" && raw < 0),
                    )
                }.orEmpty()
            }).also { cached = it }
        }
        return snapshot.types[type.lowercase()]?.takeIf { it.isNotEmpty() }
            ?: throw RivenAnalysisException("当前词库缺少该类紫卡的数值参数，请联系管理员更新词库。")
    }

    companion object {
        val TYPES = mapOf(
            "rifle" to "LotusRifleRandomModRare", "shotgun" to "LotusShotgunRandomModRare",
            "pistol" to "LotusPistolRandomModRare", "melee" to "PlayerMeleeWeaponRandomModRare",
            "archgun" to "LotusArchgunRandomModRare", "arch-gun" to "LotusArchgunRandomModRare",
            "kitgun" to "LotusModularPistolRandomModRare", "zaw" to "LotusModularMeleeRandomModRare",
        )
        private val POSITIVE_ONLY = setOf(
            "WeaponElectricityDamageMod", "WeaponFireDamageMod",
            "WeaponFreezeDamageMod", "WeaponToxinDamageMod", "WeaponPunctureDepthMod", "WeaponMeleeComboBonusOnHitMod",
            "WeaponMeleeComboInitialBonusMod"
        )

        // 仅补同类、同标识、同系数的显示标记。Plus 的正负池与融合规则不同。
        private fun supplementalSymbol(entry: JsonNode?, raw: Double): Boolean? {
            val value = entry?.get("upgradeValues")?.singleOrNull() ?: return null
            val other = value["value"]?.asDouble() ?: return null
            if (abs(other - raw) > abs(raw) * 1e-6) return null
            return value["reverseValueSymbol"]?.takeIf { it.isBoolean }?.asBoolean()
        }

        private fun cleanLabel(value: String): String = PublicExportIndex.clean(value)
            .replace(Regex("\\|[^|]+\\||[%％]|[（(].*?[）)]|<[^>]+>"), "")
            .trim().trimStart('+', '-').trim()
    }
}