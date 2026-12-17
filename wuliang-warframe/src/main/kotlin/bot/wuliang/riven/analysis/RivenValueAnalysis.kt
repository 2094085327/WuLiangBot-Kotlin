package bot.wuliang.riven.analysis

import bot.wuliang.riven.samples.RivenMarketReference
import org.springframework.stereotype.Component
import kotlin.math.max
import kotlin.math.min

/**
 * 图片或文字解析得到的单条词条，供等级反推和理论数值计算使用。
 * 词条正负面与数值符号分开保存，例如减后坐力是正面词条。
 */
data class ParsedRivenAttribute(
    val definition: RivenValueDefinition, // 当前武器类别中的词条定义，包含基础值、单位和合法方向。
    val value: Double, // 用于计算的带符号数值；145.9%记为145.9，阵营倍率先换算为百分比增量。
    val positive: Boolean, // 是否为正面词条，不能直接按数值是否大于0判断。
    val cardDisplayValue: String? = null, // 解析后保留的显示数值，含符号和单位；null时由展示端格式化。
    val roundingTolerance: Double? = null, // 等级合法性判断的绝对容差，与value同单位；null时使用单位默认容差。
)

/**
 * 进入数值分析前的整张紫卡解析结果，供图片和文字入口共用。
 * 只保存解析信息，不包含理论范围、市场参考或融合预测。
 */
data class ParsedRiven(
    val weaponName: String, // 匹配后的武器显示名称。
    val weaponSlug: String, // WM武器标识，用于查询和市场参考。
    val rivenType: String, // 数值词库使用的紫卡类别，如rifle、melee。
    val rank: Int?, // 用户指定的0至8级；null时由全部词条数值反推。
    val attributes: List<ParsedRivenAttribute>, // 按解析顺序保存的全部词条，包含已识别的融合词条。
    val warnings: List<String>, // 解析阶段的校正、置信度和卡面取整等提示。
    val suffix: String? = null, // 从卡面标题识别的拉丁后缀；未识别时为null。
    val valuesNeedReview: Boolean = false, // OCR 有多个同样可信的数值读法时为 true。
)

/**
 * 单条词条在分析等级下的理论范围和卡面数值偏差。
 * 偏差和位置均按实际值与标准值的比值计算，不因负面词条而反向调整。
 */
data class RivenAttributeRange(
    val rank: Int, // 当前范围对应的紫卡等级，取值0至8。
    val minimum: Double, // 带符号的理论下限，取标准值0.9倍与1.1倍中的较小值。
    val maximum: Double, // 带符号的理论上限，取标准值0.9倍与1.1倍中的较大值。
    val standard: Double, // 该等级的标准值，包含固定倾向和正负词条组合修正，不含随机浮动。
    val deviation: Double, // 相对标准值的偏差百分比，计算为(value / standard - 1) × 100。
    val rollPosition: Double, // 量条位置限制为0至100，偏差保留实际值。
    val outOfRange: Boolean, // 包含卡面取整容差后，输入值是否仍超出该等级的理论范围。
)

/** 单条词条的分析结果；范围取整卡的分析等级。 */
data class RivenAnalyzedAttribute(
    val tag: String, // 官方数值词条标识game_ref，不能直接当作WM词条标识。
    val name: String, // 数值词库中的词条显示名称。
    val value: Double, // 用于计算的带符号数值，沿用解析结果；百分比按145.9而不是1.459保存。
    val unit: String, // 显示单位：%、米、秒；整数类词条为空字符串。
    val positive: Boolean, // 是否为正面词条，与卡面加减号分开判断。
    val baseValue: Double, // 满级基础值，不含倾向、词条组合和随机浮动修正。
    val ranges: List<RivenAttributeRange>, // 只含分析等级的理论范围；数值无法辨认时为空。
    val cardDisplayValue: String? = null, // 保留的显示数值，如阵营倍率或文字输入；null时使用value和unit。
)

/**
 * 供分析图片展示的整张紫卡报告，汇总数值结果、提示、市场参考和融合预测。
 * 唯一合法候选才写入 rank；参考等级仅用于词条对照。
 */
data class RivenAnalysisReport(
    val weaponName: String, // 武器显示名称。
    val weaponSlug: String, // WM武器标识，用于后续市场参考查询。
    val rivenType: String, // 本次使用的紫卡数值词库类别。
    val disposition: Double, // 本次计算采用的倾向，当前固定为1.2，不是武器的实时倾向。
    val rank: Int?, // 唯一合法的紫卡等级；无合法候选或存在多个候选时为null。
    val rankCandidates: List<Int>, // 满足全部词条数值和指定等级约束的候选；数值待核对时为空。
    val positiveCount: Int, // 正面词条数量，包含已有的融合词条。
    val negativeCount: Int, // 负面词条数量。
    val positiveMultiplier: Double, // 根据正负词条数量选取的正面组合系数。
    val negativeMultiplier: Double, // 负面组合系数，存在负面词条时为负值，无负面时为0。
    val attributes: List<RivenAnalyzedAttribute>, // 各词条的输入数值和分析用范围。
    val warnings: List<String>, // 解析提示与等级反推、数值待核对等分析提示。
    val generatedAt: Long, // 报告生成时间，单位为毫秒时间戳。
    val suffix: String? = null, // 从卡面标题识别的拉丁后缀；未识别时为null。
    val marketReference: RivenMarketReference? = null, // 由命令流程后续补入的市场参考；尚未补入时为null。
    val fusionAnalysis: List<RivenFusionGroup> = emptyList(), // 当前卡面的可融合或可锁定预测，无可展示结果时为空。
    val referenceRank: Int? = null, // 无共同合法等级时用于对照数值，不能用于同级市场匹配或融合预测。
)

@Component
class RivenValueAnalysis(private val values: RivenValueCatalog) {
    private fun combinationOf(attributes: List<ParsedRivenAttribute>): RivenCombination? {
        val positives = attributes.count { it.positive }
        return RivenCombination.forCounts(positives, attributes.size - positives)
    }

    private fun ParsedRivenAttribute.standardAt(rank: Int, combination: RivenCombination): Double {
        val multiplier = if (positive) combination.positiveMultiplier else combination.negativeMultiplier
        return definition.baseValue * DISPOSITION * multiplier * (rank + 1) / 9
    }

    private fun bounds(standard: Double) = min(standard * .9, standard * 1.1)..max(standard * .9, standard * 1.1)

    private fun ParsedRivenAttribute.fits(limits: ClosedFloatingPointRange<Double>): Boolean {
        val tolerance = roundingTolerance ?: if (definition.unit == RivenValueUnit.NUMBER) .501 else .051
        return value >= limits.start - tolerance && value <= limits.endInclusive + tolerance
    }

    private fun candidateRanks(
        attributes: List<ParsedRivenAttribute>, combination: RivenCombination, requestedRank: Int?,
    ) = (0..8).asSequence().filter { rank ->
        (requestedRank == null || rank == requestedRank) && attributes.all { attribute ->
            attribute.fits(bounds(attribute.standardAt(rank, combination)))
        }
    }

    /** OCR 候选已经过词条组合检查，只需判断是否有共同合法等级。 */
    fun hasMatchingRank(attributes: List<ParsedRivenAttribute>, requestedRank: Int?): Boolean {
        val combination = combinationOf(attributes) ?: return false
        return candidateRanks(attributes, combination, requestedRank).any()
    }

    /** 图片和文字共用同一份报告。候选等级全部保留，普通和融合词条只按最高候选计算。 */
    fun analyze(riven: ParsedRiven): RivenAnalysisReport {
        if (riven.attributes.count { RivenFusionAnalysis.isFused(it.definition.tag) } > 1) {
            throw RivenAnalysisException("一张紫卡只能有一条融合词条，请检查输入。")
        }
        val combination = combinationOf(riven.attributes)
            ?: throw RivenAnalysisException("未识别到完整紫卡：应为两条或三条正面词条，至多一条负面词条。请重新截图后重试。")
        val ranks = if (riven.valuesNeedReview) emptyList()
        else candidateRanks(riven.attributes, combination, riven.rank).toList()
        // 参考等级优先用指定等级。否则选能解释最多词条的等级，并列时取较高者。
        val referenceRank = if (ranks.isEmpty() && !riven.valuesNeedReview) {
            riven.rank ?: (8 downTo 0).maxBy { rank ->
                riven.attributes.count { it.fits(bounds(it.standardAt(rank, combination))) }
            }
        } else null
        val analysisRank = ranks.lastOrNull() ?: referenceRank
        val warnings = riven.warnings.toMutableList()
        if (referenceRank != null) {
            warnings += "词条没有共同合法等级，按数据源类别和参考等级 LV$referenceRank 比较。"
        } else if (riven.valuesNeedReview) {
            warnings += "卡面数值有多种读法，请核对。"
        } else if (riven.rank == null && ranks.size == 1) {
            warnings += "等级根据全部词条数值推算为 ${ranks.single()} 级。"
        }
        if (riven.attributes.any { it.definition.unit == RivenValueUnit.NUMBER }) warnings += "初始连击等整数显示词条的浮动位置受卡面取整影响较大。"
        return RivenAnalysisReport(
            riven.weaponName,
            riven.weaponSlug,
            riven.rivenType,
            DISPOSITION,
            ranks.singleOrNull(),
            ranks,
            combination.positiveCount,
            combination.negativeCount,
            combination.positiveMultiplier,
            combination.negativeMultiplier,
            riven.attributes.map { attribute ->
                val range = analysisRank?.let { rank ->
                    val standard = attribute.standardAt(rank, combination)
                    val limits = bounds(standard)
                    val factor = attribute.value / standard
                    val deviation = (factor - 1) * 100
                    if (!deviation.isFinite()) return@let null
                    RivenAttributeRange(
                        rank, limits.start, limits.endInclusive, standard,
                        deviation, ((factor - .9) / .2 * 100).coerceIn(0.0, 100.0), !attribute.fits(limits)
                    )
                }
                RivenAnalyzedAttribute(
                    attribute.definition.tag, attribute.definition.name, attribute.value,
                    attribute.definition.unit.symbol, attribute.positive, attribute.definition.baseValue,
                    listOfNotNull(range), attribute.cardDisplayValue
                )
            },
            warnings,
            System.currentTimeMillis(),
            riven.suffix,
            referenceRank = referenceRank,
        ).let { report ->
            report.copy(
                fusionAnalysis = RivenFusionAnalysis.analyze(
                    report,
                    values.forType(riven.rivenType)
                )
            )
        }
    }

    companion object {
        const val DISPOSITION = 1.2
    }
}