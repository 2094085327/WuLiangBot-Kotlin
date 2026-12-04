package bot.wuliang.adapter.message

/**
 * 消息段
 */
sealed class MessageSegment {
    /**
     * 纯文本
     * @param content 文本内容
     */
    data class Text(val content: String) : MessageSegment()

    /**
     * 图片 (支持 URL 或 本地文件路径)
     * @param source 图片来源
     * @param size 原图尺寸，供支持内嵌预览的平台等比缩放。
     */
    data class Image(val source: ImageSource, val size: Size? = null) : MessageSegment() {
        data class Size(val width: Int, val height: Int) {
            init {
                require(width > 0 && height > 0)
            }
        }
    }

    data class RichText(val blocks: List<RichTextBlock>) : MessageSegment() {
        fun toPlainText(): String = blocks.joinToString("\n\n") { block ->
            when (block) {
                is RichTextBlock.Heading -> block.text
                is RichTextBlock.Paragraph -> block.text
                is RichTextBlock.Code -> block.text
                is RichTextBlock.BulletList -> block.items.joinToString("\n") { "- $it" }
                is RichTextBlock.Link -> "${block.label}（${block.url}）"
            }
        }
    }

    /**
     * Markdown
     * @param content Markdown 内容
     */
    data class Markdown(val content: String) : MessageSegment()
}