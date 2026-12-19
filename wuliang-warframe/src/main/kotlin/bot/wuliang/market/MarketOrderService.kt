package bot.wuliang.market

import bot.wuliang.adapter.context.ExecutionContext
import bot.wuliang.adapter.message.MessageAction
import bot.wuliang.adapter.message.RichTextBlock
import bot.wuliang.adapter.message.UniversalMessage
import bot.wuliang.botLog.logUtil.LoggerUtils.logError
import bot.wuliang.botLog.logUtil.LoggerUtils.logWarn
import bot.wuliang.config.WARFRAME_MARKET_ITEMS_ORDERS_V2
import bot.wuliang.config.WfMarketConfig.WF_MARKET_CACHE_KEY
import bot.wuliang.entity.WfMarketItemEntity
import bot.wuliang.httpUtil.HttpUtil
import bot.wuliang.jacksonUtil.JacksonUtil
import bot.wuliang.redis.RedisService
import bot.wuliang.utils.paginate
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import java.io.IOException
import java.io.InterruptedIOException
import java.math.RoundingMode
import java.util.concurrent.TimeUnit

private const val ORDERS_PER_PAGE = 5

/** 查询市场订单并生成正文和快捷操作。 */
@Service
class MarketOrderService(
    private val redisService: RedisService,
    private val marketApi: MarketApiClient,
) {
    private data class MarketOrder(
        val hasRank: Boolean,
        val rank: Int?,
        val type: String,
        val visible: Boolean,
        val tradePrice: Int,
        val perTrade: Int,
        val quantity: Int,
        val inGameName: String,
        val status: String,
    ) {
        val unitPrice: Double get() = tradePrice.toDouble() / perTrade
    }

    private data class MarketOrderSelection(
        val orders: List<MarketOrder>,
        val rankQuery: String?,
    )

    private data class MarketOrderPage(
        val orders: List<MarketOrder>,
        val pageInfo: String,
        val previousPage: Int?,
        val nextPage: Int?,
    )

    /** 按等级和页码生成订单消息，缺少精选订单时回退到普通卖单。 */
    suspend fun sendMarketItemInfo(
        context: ExecutionContext,
        item: WfMarketItemEntity,
        query: MarketOrderQuery,
        modLevel: String? = null,
        page: Int? = null
    ) {
        val topRequested = page == null && modLevel != "满级"
        val requestedRank = modLevel?.toIntOrNull()
        var usingFallback = false
        var orders = fetchMarketOrdersOrNotify(context, item, query, requestedRank, topRequested) ?: return
        if (topRequested && orders.isEmpty()) {
            usingFallback = true
            orders = fetchMarketOrdersOrNotify(context, item, query, requestedRank, top = false) ?: return
        }

        val selection = selectMarketOrders(
            orders = orders,
            modLevel = modLevel,
            applyFilters = !topRequested || usingFallback,
        )
        val marketPage = paginateMarketOrders(
            orders = selection.orders,
            requestedPage = page,
            topRequested = topRequested,
            usingFallback = usingFallback,
        )
        context.sender.send(
            renderMarketItemMessage(item, selection.rankQuery, modLevel, marketPage, page != null || usingFallback)
        )
    }

    /**
     * 在 IO 调度器中读取订单缓存或请求 Market，再转换为内部订单列表。
     *
     * @param item 需要查询订单的物品。
     * @param requestedRank 指定模组等级，为 null 时不传等级过滤参数。
     * @param top 是否查询精选订单接口。
     */
    private suspend fun fetchMarketOrders(
        item: WfMarketItemEntity,
        query: MarketOrderQuery,
        requestedRank: Int?,
        top: Boolean,
    ): List<MarketOrder> = withContext(Dispatchers.IO) {
        val headers = mutableMapOf<String, Any>(
            "accept" to "application/json",
            "language" to "en",
            "platform" to "pc",
        )
        val suffix = if (top) "/top" else ""
        val url = "$WARFRAME_MARKET_ITEMS_ORDERS_V2/${item.urlName}$suffix"
        val cacheKey = "${WF_MARKET_CACHE_KEY}orders:$url:rank=${requestedRank ?: "all"}"
        val cachedOrders = redisService.getValueTyped<String>(cacheKey)
        val orderNodes = if (cachedOrders != null) {
            JacksonUtil.readTree(cachedOrders).toList()
        } else {
            val json = marketApi.getOrderJson(
                query = query,
                url = url,
                headers = headers,
                params = requestedRank?.let { mapOf("rank" to it) },
            )
            val data = json["data"]
            val orderNode = when {
                data.isArray -> data
                data["sell"]?.isArray == true -> data["sell"]
                else -> JacksonUtil.readTree("[]")
            }
            redisService.setValueWithExpiry(
                cacheKey,
                JacksonUtil.toJsonString(orderNode),
                1L,
                TimeUnit.MINUTES
            )
            orderNode.toList()
        }
        orderNodes.map(::parseMarketOrder)
    }

    /** 处理查询失败。发送错误交给消息总线。 */
    private suspend fun fetchMarketOrdersOrNotify(
        context: ExecutionContext,
        item: WfMarketItemEntity,
        query: MarketOrderQuery,
        requestedRank: Int?,
        top: Boolean,
    ): List<MarketOrder>? {
        val message = try {
            return fetchMarketOrders(item, query, requestedRank, top)
        } catch (e: HttpUtil.HttpException) {
            when {
                requestedRank != null && e.statusCode == 400 &&
                        e.responseBody.contains("app.field.unsupportedValue") ->
                    "「${item.zhName}」不支持${requestedRank}级，请输入该物品允许的等级"

                e.statusCode == 429 || e.statusCode == 509 -> "无量姬短时间查询WM太多次被Ban啦，请稍后再试"
                else -> {
                    logWarn("WM 查询失败，物品={}，HTTP={}，耗时={}ms", item.urlName, e.statusCode, query.elapsedMillis)
                    "WM的网络可能出了点问题，暂时无法返回数据，请稍后再试"
                }
            }
        } catch (_: MarketOrderWaitException) {
            logWarn("WM 查单等待额度超时，物品={}，耗时={}ms", item.urlName, query.elapsedMillis)
            "无量姬查询繁忙，请等一会再试试吧~"
        } catch (e: IOException) {
            logError("WM 查单失败，物品={}，耗时={}ms", item.urlName, query.elapsedMillis, e)
            when (e) {
                is InterruptedIOException -> "无量姬查询超时了，请稍后重试"
                is JsonProcessingException -> "无量姬暂时无法读取市场订单，请稍后重试"
                else -> "WM的网络又抽风了，请过一会再试试吧"
            }
        }
        context.sendFailure(message)
        return null
    }

    /** 读取卖单价格、数量、等级、可见性和卖家状态，转换为排序与分页使用的内部模型。 */
    private fun parseMarketOrder(node: JsonNode): MarketOrder {
        val user = node["user"]
        return MarketOrder(
            hasRank = node.has("rank"),
            rank = node["rank"].takeIf { node.has("rank") }?.intValue(),
            type = node["type"].textValue().orEmpty(),
            visible = node["visible"].asBoolean(false),
            tradePrice = node["platinum"].intValue(),
            perTrade = node.path("perTrade").asInt(1).coerceAtLeast(1),
            quantity = node["quantity"].intValue(),
            inGameName = user["ingameName"].textValue().orEmpty(),
            status = user["status"].textValue().orEmpty(),
        )
    }

    /** 按模组等级与展示策略筛选卖单，并生成等级说明；需要过滤时保留可见且在线的卖单。 */
    private fun selectMarketOrders(
        orders: List<MarketOrder>,
        modLevel: String?,
        applyFilters: Boolean,
    ): MarketOrderSelection {
        val supportsRank = orders.any { it.hasRank }
        val rankQuery = modLevel.takeIf { supportsRank }
        val requestedRank = modLevel?.toIntOrNull()
        val maxModRank = if (rankQuery == "满级") {
            orders.asSequence()
                .filter { it.hasRank }
                .mapNotNull { it.rank }
                .maxOrNull()
        } else {
            requestedRank
        }

        if (!applyFilters) {
            return MarketOrderSelection(orders, rankQuery)
        }

        val filteredOrders = orders.asSequence()
            .filter { it.visible }
            .filter { order ->
                when {
                    rankQuery == null -> true
                    requestedRank != null -> !order.hasRank || order.rank == requestedRank
                    else -> order.hasRank && order.rank == maxModRank
                }
            }
            .filter { it.type == "sell" && it.status in setOf("online", "ingame") }
            .sortedBy { it.unitPrice }
            .toList()

        return MarketOrderSelection(filteredOrders, rankQuery)
    }

    /** WM 最多返回 5 条精选卖单。只有满页时才提供普通订单第 2 页入口。 */
    private fun paginateMarketOrders(
        orders: List<MarketOrder>,
        requestedPage: Int?,
        topRequested: Boolean,
        usingFallback: Boolean,
    ): MarketOrderPage {
        if (topRequested && !usingFallback) {
            return MarketOrderPage(
                orders = orders,
                pageInfo = "\n精选订单",
                previousPage = null,
                nextPage = 2.takeIf { orders.size >= ORDERS_PER_PAGE },
            )
        }

        val page = orders.paginate(requestedPage ?: 1, ORDERS_PER_PAGE)

        return MarketOrderPage(
            orders = page.items,
            pageInfo = "\n页码：${page.currentPage}/${page.totalPages}",
            previousPage = (page.currentPage - 1).takeIf { it >= 1 },
            nextPage = page.nextPage,
        )
    }

    /** 保留订单正文，并用同一页的订单和查询条件生成按钮。 */
    private fun renderMarketItemMessage(
        item: WfMarketItemEntity,
        rankQuery: String?,
        modLevel: String?,
        page: MarketOrderPage,
        showVisibleOrderMessage: Boolean,
    ): UniversalMessage {
        val orderString = if (page.orders.isEmpty()) {
            if (showVisibleOrderMessage) {
                "当前没有可见的玩家出售${item.zhName}"
            } else {
                "当前没有任何在线的玩家出售${item.zhName}"
            }
        } else {
            page.orders.joinToString("\n\n", transform = ::formatMarketOrder)
        }
        val modLevelString = when {
            rankQuery == "满级" -> "满级"
            rankQuery != null -> "${rankQuery}级"
            else -> ""
        }
        val previousCommand = page.previousPage?.let { marketPageCommand(item.zhName, modLevel, it) }
        val nextCommand = page.nextPage?.let { marketPageCommand(item.zhName, modLevel, it) }
        val body = listOfNotNull(
            RichTextBlock.Paragraph("你查询的物品是 ${modLevelString}「${item.zhName}」${page.pageInfo}\n$orderString"),
            page.orders.firstOrNull()
                ?.let { RichTextBlock.Code(marketWhisper(it, item.enName)) },
            nextCommand?.let { RichTextBlock.Paragraph("使用'$it' 查看下一页") },
        )

        val sellerActions = page.orders.drop(1).take(3).mapIndexedNotNull { index, order ->
            if (order.inGameName.isBlank()) return@mapIndexedNotNull null
            MessageAction.PrefillCommand("${index + 2}号", marketWhisper(order, item.enName))
        }
        val pageActions = listOfNotNull(
            previousCommand?.let { MessageAction.InvokeCommand("上一页", it) },
            nextCommand?.let { MessageAction.InvokeCommand("下一页", it) },
        )
        val itemName = item.zhName?.takeIf(String::isNotBlank) ?: item.enName?.takeIf(String::isNotBlank)
        val message = UniversalMessage.Builder()
            .richText(*body.toTypedArray())
            .actionRow(*sellerActions.toTypedArray())
            .actionRow(*pageActions.toTypedArray())
        if (itemName != null) {
            val trendCommand = "走势 $itemName"
            message.actionRow(MessageAction.InvokeCommand(trendCommand, trendCommand))
        }
        return message.build()
    }

    private fun formatMarketOrder(order: MarketOrder): String {
        val status = when (order.status) {
            "online" -> "在线中"
            "ingame" -> "游戏中"
            else -> "离线"
        }
        val price = if (order.perTrade > 1) {
            val unit =
                order.unitPrice.toBigDecimal().setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            "单价 $unit | 每笔交易 ${order.perTrade} | 共 ${order.tradePrice}p |"
        } else {
            "单价 ${order.tradePrice}"
        }
        return "| ${escapeMarketUserName(order.inGameName)}  $status\n| $price  库存 ${order.quantity}"
    }

    private fun marketWhisper(order: MarketOrder, itemName: String?): String {
        val amount = if (order.perTrade > 1) "${order.perTrade}x " else ""
        val total = if (order.perTrade > 1) " total" else ""
        return "/w ${order.inGameName} Hi! I want to buy: $amount\"$itemName\" for ${order.tradePrice} platinum$total.(wf.m WuLiang-Bot)"
    }

    private fun marketPageCommand(itemName: String?, modLevel: String?, page: Int): String = buildString {
        append("wm ").append(itemName)
        when (modLevel) {
            null -> Unit
            "满级" -> append(" 满级")
            else -> append(' ').append(modLevel).append('级')
        }
        append(" -").append(page)
    }

    /** 替换卖家名称中的句点，避免机器人消息中的名称被识别为链接。 */
    private fun escapeMarketUserName(name: String): String = name.replace(".", "ׅ")
}