package bot.wuliang.adapter.message

/** 正文内容。各平台自行选择排版语法。 */
sealed interface RichTextBlock {
    data class Heading(val text: String) : RichTextBlock

    data class Paragraph(val text: String) : RichTextBlock

    /** 需要原样展示和复制的命令或代码。 */
    data class Code(val text: String) : RichTextBlock

    data class BulletList(val items: List<String>) : RichTextBlock

    data class Link(val label: String, val url: String) : RichTextBlock
}