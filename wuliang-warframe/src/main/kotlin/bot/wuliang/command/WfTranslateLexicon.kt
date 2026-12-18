package bot.wuliang.command

import bot.wuliang.adapter.context.ExecutionContext
import bot.wuliang.botLog.logUtil.LoggerUtils.logError
import bot.wuliang.botLog.logUtil.LoggerUtils.logInfo
import bot.wuliang.config.WfMarketConfig.WF_MARKET_ITEMS_VERSION_KEY
import bot.wuliang.config.WfMarketConfig.WF_MARKET_ITEM_LEXICON_KEY_PREFIX
import bot.wuliang.config.WfMarketConfig.WF_MARKET_LICHES_VERSION_KEY
import bot.wuliang.config.WfMarketConfig.WF_MARKET_RIVENS_VERSION_KEY
import bot.wuliang.config.WfMarketConfig.WF_MARKET_SISTERS_VERSION_KEY
import bot.wuliang.distribute.annotation.AParameter
import bot.wuliang.distribute.annotation.ActionService
import bot.wuliang.distribute.annotation.Executor
import bot.wuliang.logAop.SystemLog
import bot.wuliang.market.MarketCatalogSource
import bot.wuliang.redis.RedisService
import bot.wuliang.riven.RivenCatalogSync
import bot.wuliang.service.WfMarketItemService
import bot.wuliang.service.WfRivenService
import bot.wuliang.translation.PublicExportService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Component

/**
 * @description: Warframe 翻译词库
 * @author Nature Zero
 * @date 2024/5/20 下午11:38
 */
@Component
@ActionService
class WfTranslateLexicon(
    private val marketCatalogSource: MarketCatalogSource,
    private val wfRivenService: WfRivenService,
    private val wfMarketItemService: WfMarketItemService,
    private val redisService: RedisService,
    private val rivenCatalogSync: RivenCatalogSync,
    private val translations: PublicExportService,
) {
    private val updateLock = Mutex()

    @SystemLog(businessName = "检查Warframe世界状态词库")
    @AParameter
    @Executor(action = "检查世界状态词库更新")
    suspend fun checkWorldStateTranslations(context: ExecutionContext) {
        sendOperationNotice(context, "开始检查官方对象导出、Plus 补充数据和完整游戏语言表版本", "开始")
        val result = syncTranslations(context, apply = false)
        sendOperationNotice(context, result, "完成")
    }

    /** 先应用世界状态快照，再用同一版本同步 Market 武器译名。 */
    @SystemLog(businessName = "更新Warframe词库")
    @AParameter
    @Executor(action = "更新词库")
    suspend fun updateLexicon(context: ExecutionContext) {
        if (!updateLock.tryLock()) {
            sendOperationNotice(context, "词库正在更新，请稍候", "重复请求")
            return
        }
        try {
            sendOperationNotice(context, "开始更新世界状态词库和 Market 翻译词库，可能需要几分钟", "开始")
            val worldState = syncTranslations(context, apply = true)
            val market = syncMarket(context)
            sendOperationNotice(context, "$worldState\nMarket 翻译词库：$market", "完成")
        } finally {
            updateLock.unlock()
        }
    }

    private suspend fun syncTranslations(context: ExecutionContext, apply: Boolean): String {
        val result = try {
            withContext(Dispatchers.IO) { if (apply) translations.update() else translations.check() }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            context.requestContext.markFailed()
            logError("世界状态词库操作失败", error)
            return when {
                !apply -> "世界状态词库检查失败：${error.message}"
                translations.ready -> "世界状态词库更新失败，继续使用原词库"
                else -> "世界状态词库更新失败，暂无可用词库"
            }
        }
        val sources = result.sources.entries.joinToString("，") { (source, commit) -> "$source ${commit.take(12)}" }
        val message = "世界状态词库${if (apply) "已应用" else "检查完成"}：" +
                "变化或待修复 ${result.changed.size} 个文件，移除 ${result.removed.size} 个文件" +
                if (!apply) "；本次未应用更新" else ""
        logInfo("$message，版本：${sources.ifBlank { result.commit.take(12) }}")
        return message
    }

    /** 通知投递失败不改变后台操作结果，协程取消仍向上传播。 */
    private suspend fun sendOperationNotice(context: ExecutionContext, message: String, phase: String) {
        try {
            context.sender.sendText(message)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            logError("Warframe 词库 ${phase}通知发送失败，不影响操作结果", error)
        }
    }

    private suspend fun syncMarket(context: ExecutionContext): String = withContext(Dispatchers.IO) {
        val versions = try {
            marketCatalogSource.getMarketCollectionVersions()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            context.requestContext.markFailed()
            logError("获取 Warframe Market Collection 版本失败，跳过市场词库更新", error)
            return@withContext "获取版本失败，未同步"
        }

        // 各目录独立更新。只在写入成功后记录版本，失败的目录下次仍可重试。
        fun sync(name: String, version: String, key: String, updater: () -> Unit) = async {
            try {
                if (redisService.getValue(key)?.toString() == version) {
                    logInfo("Warframe Market $name 版本未变化，跳过更新")
                    return@async "${name}无变化"
                }
                updater()
                redisService.setValue(key, version)
                logInfo("Warframe Market $name 更新完成，版本：$version")
                "${name}已更新"
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                context.requestContext.markFailed()
                logError("${name}词库更新失败", error)
                "${name}更新失败"
            }
        }

        val items = sync("物品", "${versions.getValue("items")}:market-zh-v1", WF_MARKET_ITEMS_VERSION_KEY) {
            wfMarketItemService.updateMarketItem(marketCatalogSource.getMarketItems())
            // 查询缓存保存完整物品实体，写入成功后清理，避免继续展示旧名称。
            val keys = redisService.getListKey("$WF_MARKET_ITEM_LEXICON_KEY_PREFIX*")
            if (keys.isNotEmpty()) redisService.deleteKey(keys)
        }
        if (!translations.ready) {
            return@withContext "${items.await()}，跳过紫卡、赤毒玄骸和信条玄骸"
        }

        val revision = translations.revision
        val rivens = sync(
            "紫卡", "${versions.getValue("rivens")}:$revision:market-attributes-v1", WF_MARKET_RIVENS_VERSION_KEY
        ) {
            rivenCatalogSync.sync()
        }
        val liches = sync("赤毒玄骸", "${versions.getValue("liches")}:$revision", WF_MARKET_LICHES_VERSION_KEY) {
            wfRivenService.insertRiven(marketCatalogSource.getLichItems())
        }
        val sisters = sync("信条玄骸", "${versions.getValue("sisters")}:$revision", WF_MARKET_SISTERS_VERSION_KEY) {
            wfRivenService.insertRiven(marketCatalogSource.getSisterItems())
        }
        awaitAll(items, rivens, liches, sisters).joinToString("，")
    }
}