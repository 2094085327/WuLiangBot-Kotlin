package bot.wuliang.api

import bot.wuliang.image.WarframeImageRef
import bot.wuliang.image.WarframeImageService
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.CompletableFuture

/** 公开图片只接受目录标识。稳定 URL 通过 ETag 重新验证，切换词库后可立即使用新图。 */
@RestController
class WarframeImageController(private val images: WarframeImageService) {
    @GetMapping("/warframe/images/{source}")
    fun image(
        @PathVariable source: String,
        @RequestParam(defaultValue = "") id: String,
        @RequestParam(defaultValue = "thumb") variant: String,
    ): CompletableFuture<ResponseEntity<Resource>> {
        val ref = WarframeImageRef(source, id, variant)
        if (!ref.valid()) return CompletableFuture.completedFuture(errorResponse(400))
        return images.get(ref).handle { image, failure ->
            when {
                failure != null -> errorResponse(503)
                image == null -> errorResponse(404)
                else -> ResponseEntity.ok().cacheControl(CacheControl.noCache()).eTag(image.etag)
                    .header("X-Content-Type-Options", "nosniff")
                    .contentType(image.type).body(FileSystemResource(image.file))
            }
        }
    }

    private fun errorResponse(status: Int): ResponseEntity<Resource> =
        ResponseEntity.status(status).cacheControl(CacheControl.noStore()).build()
}