package bot.wuliang.moudles

import bot.wuliang.image.WarframeImageRef
import com.fasterxml.jackson.annotation.JsonInclude

data class Modifiers(
    val value: String? = null,
    val num: Int? = null,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val thumbnail: WarframeImageRef? = null,
)