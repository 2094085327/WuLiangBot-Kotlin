package bot.wuliang.translation

import com.fasterxml.jackson.databind.JsonNode

/** 与词库快照一起发布。只保存物品 ID 和带版本的路径，不保留原始图片对象。 */
internal class ExportImageIndex {
    private val locations = HashMap<String, String>()

    // 短名只接受唯一匹配。正常业务应传完整 uniqueName。
    private val shortIds by lazy {
        val ids = HashMap<String, String>()
        for (key in locations.keys) {
            ids.merge(key.substringAfterLast('/'), key) { _, _ -> "" }
        }
        ids
    }

    fun resolve(id: String): String? = if ('/' in id) id else shortIds[id]?.takeIf { it.isNotEmpty() }

    operator fun get(id: String): String? = locations[id]

    fun put(id: String, location: String) {
        locations[id] = location
    }

    /** 复用原有 Plus 遍历。官方 Manifest 随后覆盖相同物品的路径。 */
    inner class Builder {
        private val icons = HashMap<String, String>()
        private val textures = HashMap<String, String>()

        fun collect(file: String, id: String, key: String, node: JsonNode) {
            if (file == "ExportImages.json") {
                val hash = node["contentHash"]?.textValue()?.takeIf { it.isNotBlank() } ?: return
                textures[key] = "$key!$hash"
            } else {
                node["icon"]?.textValue()?.takeIf { it.isNotBlank() }?.let { icons.putIfAbsent(id, it) }
            }
        }

        fun finishPlus() {
            for ((id, icon) in icons) {
                val location = textures[icon] ?: if (icon.endsWith(".png")) {
                    textures[icon.removeSuffix(".png") + ".jpg"]
                } else null
                if (location != null) put(id, location)
            }
            icons.clear()
            textures.clear()
        }
    }
}