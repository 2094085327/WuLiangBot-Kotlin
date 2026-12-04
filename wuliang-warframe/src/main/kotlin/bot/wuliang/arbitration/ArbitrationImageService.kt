package bot.wuliang.arbitration

import bot.wuliang.adapter.message.MessageAction
import bot.wuliang.adapter.message.MessageSegment
import bot.wuliang.adapter.message.UniversalMessage
import bot.wuliang.imageProcess.WebImgUtil
import bot.wuliang.tencentCos.CosFileServiceImpl
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import java.io.IOException
import java.util.UUID
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

@Service
class ArbitrationImageService(
    private val service: ArbitrationService,
    private val images: WebImgUtil,
    private val cos: CosFileServiceImpl,
    private val mapper: ObjectMapper,
) {
    private val rendering = Semaphore(1)

    suspend fun message(query: ArbitrationQuery): UniversalMessage = rendering.withPermit {
        withContext(Dispatchers.IO) {
            cos.ensureLifecycleRule("arbitration-", 1)
            if (query.table) {
                tableMessage(query)
            } else {
                val report = service.query(false, query.filter, query.page)
                val url = render(report, "arbitration-${UUID.randomUUID()}")
                UniversalMessage.Builder().image(url).build()
            }
        }
    }

    private fun tableMessage(query: ArbitrationQuery): UniversalMessage {
        // 使用解析后的参数，省略页码、参数顺序及空白差异不会生成重复图片。
        val parameters = UUID.nameUUIDFromBytes("${query.filter}:${query.page}".toByteArray(Charsets.UTF_8))
        while (true) {
            // 排队结束后取时间，避免等待渲染的请求命中上一小时。
            val now = System.currentTimeMillis()
            val hour = now / HOUR_MILLIS
            val imageName = "arbitration-table-$hour-$parameters"
            val report = service.query(true, query.filter, query.page, now)
            if (report.items.isEmpty()) {
                throw ArbitrationUnavailableException("已知排期内没有符合「${query.filter}」的仲裁，可以查询「仲裁表」。")
            }
            val prefix = cos.readFilePrefix(imageName, "jpeg", IMAGE_HEADER_BYTES)
            val (url, header) = if (prefix != null) {
                cos.getFileUrl(imageName, "jpeg") to prefix
            } else {
                val bytes = images.getImgByte(imageData(report, imageName))
                val uploadedUrl = bytes.inputStream().use { input ->
                    cos.uploadFile(imageName, input, "jpeg", bytes.size.toLong())
                }
                check(uploadedUrl.isNotBlank()) { "仲裁图片上传失败" }
                uploadedUrl to bytes
            }
            // 查询云端或生成图片期间若跨过整点，重新取得新小时的图片。
            if (System.currentTimeMillis() / HOUR_MILLIS != hour) continue

            val command = if (report.filter == "所有") "仲裁表" else "仲裁表 ${report.filter}"
            val actions = buildList {
                if (report.page > 1) add(MessageAction.InvokeCommand("上一页", "$command -${report.page - 1}"))
                if (report.hasNext) add(MessageAction.InvokeCommand("下一页", "$command -${report.page + 1}"))
                add(MessageAction.InvokeCommand("高价值", "仲裁表 高价值"))
            }
            return UniversalMessage.Builder().image(url, readImageSize(header)).actionRow(*actions.toTypedArray()).build()
        }
    }

    private fun render(report: ArbitrationReport, imageName: String): String {
        val url = images.getImgUrl(imageData(report, imageName))
        check(url.isNotBlank() && cos.checkFileExist(imageName, "jpeg")) { "仲裁图片上传失败" }
        return url
    }

    private fun imageData(report: ArbitrationReport, imageName: String) = WebImgUtil.ImgData(
        url = "http://${images.frontendAddress}/${if (report.mode == "table") "arbitrationTable" else "arbitration"}",
        data = mapper.writeValueAsString(report), imgName = imageName, width = 660,
        element = "#app", waitElement = ".arbitration-image[data-ready='true']",
    )

    private companion object {
        const val HOUR_MILLIS = 60 * 60 * 1000L
        const val IMAGE_HEADER_BYTES = 4096
    }
}

/** 按实际图片格式读取宽高，无需解码整张图。 */
private fun readImageSize(header: ByteArray): MessageSegment.Image.Size? {
    return try {
        MemoryCacheImageInputStream(header.inputStream()).use { input ->
            val readers = ImageIO.getImageReaders(input)
            if (!readers.hasNext()) return null
            val reader = readers.next()
            try {
                reader.setInput(input, true, true)
                MessageSegment.Image.Size(reader.getWidth(0), reader.getHeight(0))
            } finally {
                reader.dispose()
            }
        }
    } catch (_: IOException) {
        null
    }
}