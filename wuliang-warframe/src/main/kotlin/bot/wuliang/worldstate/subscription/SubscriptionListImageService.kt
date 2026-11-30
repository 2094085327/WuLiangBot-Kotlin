package bot.wuliang.worldstate.subscription

import bot.wuliang.imageProcess.WebImgUtil
import bot.wuliang.tencentCos.CosFileServiceImpl
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.stereotype.Service
import java.util.*

@Service
internal class SubscriptionListImageService(
    private val images: WebImgUtil,
    private val cos: CosFileServiceImpl,
    private val mapper: ObjectMapper,
) {
    fun imageUrl(report: SubscriptionListReport): String {
        require(report.items.size <= WorldStateSubscriptionStore.PAGE_SIZE)
        cos.ensureLifecycleRule("subscription-list-", 1)
        val name = "subscription-list-${UUID.randomUUID()}"
        val url = images.getImgUrl(
            WebImgUtil.ImgData(
                url = "http://${images.frontendAddress}/subscriptionList",
                data = mapper.writeValueAsString(report), imgName = name, width = 760,
                element = "#app", waitElement = ".subscription-list-image[data-ready='true']",
            )
        )
        check(url.isNotBlank() && cos.checkFileExist(name, "jpeg")) { "订阅列表图片上传失败" }
        return url
    }
}