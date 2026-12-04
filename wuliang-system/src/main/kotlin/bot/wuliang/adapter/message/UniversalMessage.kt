package bot.wuliang.adapter.message

/**
 * 通用消息类
 */
data class UniversalMessage(
    val segments: List<MessageSegment> = emptyList(),
    val actionRows: List<List<MessageAction>> = emptyList(),
) {
    /** 取出原正文。结构化排版转成可读文本，图片和已有消息段直接保留。 */
    fun plainBody(): List<MessageSegment> = segments.map { segment ->
        if (segment is MessageSegment.RichText) MessageSegment.Text(segment.toPlainText()) else segment
    }

    /**
     * 消息构建器
     */
    class Builder {
        private val segments = mutableListOf<MessageSegment>()
        private val actionRows = mutableListOf<List<MessageAction>>()

        // 添加文本、图片等消息段
        fun text(content: String) = apply { segments.add(MessageSegment.Text(content)) }
        fun image(url: String, size: MessageSegment.Image.Size? = null) = apply {
            segments.add(MessageSegment.Image(ImageSource.Url(url), size))
        }
        fun imageLocal(path: String) = apply { segments.add(MessageSegment.Image(ImageSource.File(path))) }
        fun imageBytes(bytes: ByteArray) = apply { segments.add(MessageSegment.Image(ImageSource.Bytes(bytes))) }

        fun markdown(content: String) = apply { segments.add(MessageSegment.Markdown(content)) }
        fun richText(vararg blocks: RichTextBlock) = apply {
            if (blocks.isNotEmpty()) segments.add(MessageSegment.RichText(blocks.toList()))
        }

        fun actionRow(vararg actions: MessageAction) = apply {
            if (actions.isNotEmpty()) actionRows.add(actions.toList())
        }

        fun build() = UniversalMessage(segments.toList(), actionRows.toList())
    }
}