package bot.wuliang.worldstate.model

import com.fasterxml.jackson.annotation.JsonInclude

/** 世界状态面板与图片共用的条目，时间统一使用 Unix 毫秒。 */
data class WorldEntry(
    val id: String,
    val title: String,
    val category: String = "",
    val subtitle: String = "",
    val details: List<String> = emptyList(),
    val rewards: List<String> = emptyList(),
    val activation: Long? = null,
    val expiry: Long? = null,
    val progress: Double? = null,
    // 入侵结束时间由当前进度估算，不能用作任务失效判断。
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val estimatedExpiry: Long? = null,
)

data class WorldSection(val id: String, val title: String, val entries: List<WorldEntry>, val note: String? = null)

data class AlertReport(val entries: List<WorldEntry>, val serverTime: Long, val stale: Boolean)

data class WorldPanel(
    val fetchedAt: Long,
    val worldTime: Long,
    val serverTime: Long,
    val stale: Boolean,
    val refreshAfterSeconds: Int = 300,
    val cycles: List<WorldEntry>,
    val sections: List<WorldSection>,
)