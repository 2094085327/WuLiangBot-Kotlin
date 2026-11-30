package bot.wuliang.command

import bot.wuliang.adapter.context.ExecutionContext
import bot.wuliang.adapter.message.ProactiveMessageTarget
import bot.wuliang.adapter.message.ProactiveTargetType
import bot.wuliang.distribute.annotation.ActionService
import bot.wuliang.distribute.annotation.Executor
import bot.wuliang.translation.PublicExportUnavailableException
import bot.wuliang.worldstate.subscription.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Component
import java.util.regex.Matcher

@Component
@ActionService
internal class SubscriptionCommands(
    rules: List<WorldStateSubscriptionRule>,
    private val store: WorldStateSubscriptionStore,
    private val images: SubscriptionListImageService,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val rendering = Semaphore(1)
    private val rulesByKind = rules.associateBy { it.kind }

    private data class Route(val rule: WorldStateSubscriptionRule, val topic: String)

    private val helpNames = setOf("帮助", "help", "?")
    private val reservedNames = setOf("列表", "查看", "取消") + helpNames

    private val routes = buildMap {
        for (rule in rules) {
            require(rule.topics.any { it.name == rule.mainTopic }) {
                "订阅主玩法未注册入口：${rule.mainTopic}"
            }
            for (topic in rule.topics) {
                val route = Route(rule, topic.name)

                for (name in listOf(topic.name) + topic.aliases) {
                    require(name.isNotBlank() && name.none(Char::isWhitespace)) {
                        "订阅玩法名称无效"
                    }
                    require(name.lowercase() !in reservedNames) {
                        "订阅玩法名称与管理指令重复：$name"
                    }
                    require(put(name, route) == null) {
                        "订阅玩法名称重复：$name"
                    }
                }
            }
        }
    }
    private val help = "可订阅玩法：\n" +
            rules.joinToString("\n") { it.mainTopic } +
            "\n\n用法：订阅 玩法 条件" +
            "\n发送「订阅 玩法」查看用法。" +
            "\n\n查看全部订阅：「订阅 列表 页码」" +
            "\n取消订阅：「订阅 取消 编号」" +
            "\n取消全部：「订阅 取消 全部」"

    @Executor(action = "^订阅(?:\\s+([\\s\\S]*))?$")
    suspend fun subscribe(context: ExecutionContext, matcher: Matcher) {
        val arguments = matcher.group(1).orEmpty().trim()
        if (arguments.isEmpty() || arguments.lowercase() in helpNames) {
            context.sender.sendText(help)
            return
        }
        val parts = arguments.split(Regex("\\s+"), limit = 2)
        val input = parts.getOrElse(1) { "" }.trim()
        val target = context.requestContext.proactiveTarget
        if (parts[0] in setOf("列表", "查看", "取消")) {
            if (target == null) {
                context.sender.sendText("请在私聊或群聊中管理订阅。")
            } else if (parts[0] == "取消") {
                cancel(context, input, target)
            } else {
                list(context, input, target)
            }
            return
        }
        val route = routes[parts[0]]
        if (route == null) {
            context.sender.sendText("暂不支持这项订阅。\n$help")
            return
        }
        if (input.isEmpty() || input.lowercase() in helpNames) {
            context.sender.sendText(route.rule.help)
            return
        }
        if (target == null) {
            context.sender.sendText("请在私聊或群聊中进行订阅。")
            return
        }

        val subscription = try {
            route.rule.parse(route.topic, input)
        } catch (error: IllegalArgumentException) {
            context.sender.sendText(error.message.orEmpty())
            return
        } catch (error: PublicExportUnavailableException) {
            context.sender.sendText(error.message.orEmpty())
            return
        }

        try {
            store.subscribe(route.rule.kind, subscription.condition, target, System.currentTimeMillis())
        } catch (error: DataAccessException) {
            logger.warn("创建 {} 订阅失败，异常类型 {}", route.rule.kind, error.javaClass.simpleName)
            context.sender.sendText("暂时无法保存订阅，请稍后重试。")
            return
        }
        context.sender.sendText("已订阅 ${subscription.description}。有符合条件的任务时无量姬会提醒你的！")
    }

    private suspend fun list(context: ExecutionContext, input: String, target: ProactiveMessageTarget) {
        val page = if (input.isEmpty()) 1 else input.toIntOrNull()
        if (page == null || page <= 0) {
            context.sender.sendText("用法：订阅 列表 [页码]。例：订阅 列表 2。")
            return
        }
        if (!rendering.tryAcquire()) {
            context.sender.sendText("订阅列表图片正在生成，请稍后重试。")
            return
        }
        try {
            val total = store.countSubscriptions(target)
            val pages =
                ((total + WorldStateSubscriptionStore.PAGE_SIZE - 1) / WorldStateSubscriptionStore.PAGE_SIZE).coerceAtLeast(
                    1
                )
            if (page > pages) {
                context.sender.sendText("当前只有 $pages 页。发送「订阅 列表」查看第一页。")
                return
            }
            val subscriptions = if (total == 0L) emptyList() else store.listSubscriptions(target, page)
            if (total > 0 && subscriptions.isEmpty()) {
                context.sender.sendText("订阅列表已发生变化，请重新发送「订阅 列表」。")
                return
            }
            val items = subscriptions.map { item ->
                val rule = rulesByKind[item.kind]
                val topic = rule?.notificationTitle ?: "这个功能还无法使用，试试其他的功能吧~"
                val condition = try {
                    rule?.describe(item.condition)?.removePrefix("$topic ")?.takeUnless { it == topic || it.isBlank() }
                        ?: if (rule == null) "条件暂不可用" else "全部"
                } catch (_: PublicExportUnavailableException) {
                    "名称暂不可用"
                } catch (_: IllegalArgumentException) {
                    "条件暂不可用"
                }
                SubscriptionListItem(item.number.toString(), topic, condition)
            }
            val report = SubscriptionListReport(
                page, pages, total, if (target.type == ProactiveTargetType.GROUP) "本群" else "私聊", items,
            )
            val url = withContext(Dispatchers.IO) { images.imageUrl(report) }
            context.sender.sendImage(url)
        } catch (error: CancellationException) {
            throw error
        } catch (error: DataAccessException) {
            logger.warn("查询订阅失败，异常类型 {}", error.javaClass.simpleName)
            context.sender.sendText("暂时无法查询订阅，请稍后重试。")
        } catch (error: Exception) {
            logger.warn("生成订阅列表图片失败，异常类型 {}", error.javaClass.simpleName)
            context.sender.sendText("订阅列表图片生成或发送失败，请稍后重试。")
        } finally {
            rendering.release()
        }
    }

    private suspend fun cancel(context: ExecutionContext, input: String, target: ProactiveMessageTarget) {
        val all = input == "全部"
        val number = input.removePrefix("#").toLongOrNull()?.takeIf { it > 0 }
        if (!all && number == null) {
            context.sender.sendText("用法：订阅 取消 编号，或订阅 取消 全部。发送「订阅 列表」查看编号。")
            return
        }
        val text = try {
            val count = store.cancelSubscriptions(target, number)
            when {
                count == 0 && all -> "你在当前会话暂无订阅。"
                count == 0 -> "你在当前会话没有这个编号。发送「订阅 列表」查看最新编号。"
                all -> "已取消你在当前会话的 $count 条订阅。"
                else -> "已取消订阅 #$number。"
            }
        } catch (error: DataAccessException) {
            logger.warn("取消订阅失败，异常类型 {}", error.javaClass.simpleName)
            "暂时无法取消订阅，请稍后重试。"
        }
        context.sender.sendText(text)
    }
}