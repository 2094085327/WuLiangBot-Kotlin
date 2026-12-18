package bot.wuliang.totalDistribution

import bot.wuliang.adapter.command.CommandRegistry
import bot.wuliang.adapter.context.ExecutionContext
import bot.wuliang.botLog.database.entity.LogEntity
import bot.wuliang.botLog.database.service.LogService
import bot.wuliang.botLog.logUtil.LoggerUtils.logError
import bot.wuliang.config.DirectivesConfig.DIRECTIVES_KEY
import bot.wuliang.entity.DirectivesEntity
import bot.wuliang.message.BotMessage
import bot.wuliang.message.MessageBus
import bot.wuliang.message.MessageContinuation
import bot.wuliang.message.MessageFileHandler
import bot.wuliang.otherUtil.OtherUtil
import bot.wuliang.redis.RedisService
import bot.wuliang.service.BotConfigService
import bot.wuliang.service.DirectivesService
import bot.wuliang.text.Convert
import kotlinx.coroutines.CancellationException
import org.springframework.stereotype.Service
import java.time.LocalDateTime

/**
 * 机器人消息总线服务类
 *
 * 负责处理机器人接收到的消息，进行指令匹配、分发和执行。
 * 实现了MessageBus接口，作为消息处理的核心入口
 *
 * @property otherUtil 其他工具类实例
 * @property directivesService 指令服务实例
 * @property botConfigService 机器人配置服务实例
 * @property redisService Redis服务实例
 * @property logService 日志服务实例
 */
@Service
class BotMessageBus(
    private val otherUtil: OtherUtil,
    private val directivesService: DirectivesService,
    private val botConfigService: BotConfigService,
    private val redisService: RedisService,
    private val logService: LogService,
    private val continuations: List<MessageContinuation> = emptyList(),
    private val fileHandlers: List<MessageFileHandler> = emptyList(),
) : MessageBus {

    /**
     * 分发消息到对应的处理器
     *
     * 主要流程：
     * 1. 检查指令总开关是否启用
     * 2. 提取并匹配用户输入的指令
     * 3. 执行匹配到的命令或返回未知指令提示
     *
     * @param context 执行上下文，包含请求信息和发送器
     */
    override suspend fun dispatch(context: ExecutionContext) {
        val startTime = System.currentTimeMillis()

        // 指令总开关
        val allEnableConfig = Convert.toBool(botConfigService.selectConfigByKey("bot.directives.allEnable"))
        if (!allEnableConfig) {
            context.sender.sendText("无量姬当前所有的指令都被关闭了，可能正在维护中~")
            return
        }

        // 纯图片没有指令文本，必须在提取文本之前交给已开启的等待会话。
        if (context.messages.any { it is BotMessage.Image }) {
            for (continuation in continuations) {
                val enabled = directivesService.selectDirectivesMatch(continuation.commandText).any {
                    it.regex?.toRegex()?.matches(continuation.commandText) == true
                }
                if (enabled && continuation.handleIfPending(context)) return
            }
        }

        if (context.messages.any { it is BotMessage.File }) {
            for (handler in fileHandlers) {
                val enabled = directivesService.selectDirectivesMatch(handler.commandText).any {
                    it.directiveName == handler.commandText && it.regex?.toRegex()?.matches(handler.commandText) == true
                }
                if (enabled && handler.handleFile(context)) return
            }
        }

        val match = extractMatch(context.messages) ?: return

        val directivesList = directivesService.selectDirectivesMatch(match)
        val directivesMatch = directivesList.firstOrNull { directive ->
            directive.regex?.toRegex()?.matches(match) ?: false
        }

        // 未匹配处理
        if (directivesMatch == null) {
            handleUnknownCommand(context, match, startTime)
            return
        }

        // 命令执行
        val commandWithMatcher = CommandRegistry.getCommandWithMatcher(match)
        if (commandWithMatcher != null) {
            val (command, cmdMatcher, _, _) = commandWithMatcher
            try {
                val result = command.execute(context, cmdMatcher)
                if (result is String && result.isNotEmpty()) {
                    context.sender.sendText(result)
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError(
                    "指令执行失败，指令={}，耗时={}ms",
                    directivesMatch.directiveName, System.currentTimeMillis() - startTime, e
                )
                context.sender.sendText("指令执行失败，请稍后重试。")
                return
            }
        } else {
            context.sender.sendText("找不到命令")
            return
        }
    }

    /**
     * 处理未知指令
     *
     * 当用户输入的指令无法匹配时，提供相似指令建议并记录日志
     *
     * @param context 执行上下文
     * @param match 用户输入的指令文本
     * @param startTime 消息处理开始时间戳，用于计算耗时
     */
    private suspend fun handleUnknownCommand(context: ExecutionContext, match: String, startTime: Long) {
        val directivesList = redisService.getValueTyped<List<DirectivesEntity>>(DIRECTIVES_KEY)

        val matchedCommands = directivesList?.let { directive ->
            otherUtil.findMatchingStrings(
                match,
                directive.filter { it.enable == 1 }.map { it.directiveName!! }
            )
        }

        // 全量消息模式下，只有 @了机器人才提示未知指令，避免普通聊天被干扰
        if (!context.requestContext.isAtBot) {
            return
        }
        try {
            context.sender.sendText("未知指令，你可能在找这些指令：$matchedCommands")
        } finally {
            val endTime = System.currentTimeMillis()
            val logEntity = LogEntity(
                businessName = "未知指令",
                classPath = "BotMessageBus",
                methodName = "handleUnknownCommand",
                cmdText = match,
                eventType = context.requestContext.let { "${it.platform}_${it.messageType}" },
                groupId = context.requestContext.groupId,
                userId = context.requestContext.userId,
                botId = context.requestContext.botId,
                success = false,
                costTime = endTime - startTime,
                createTime = LocalDateTime.now()
            )
            logService.insertLog(logEntity)
        }
    }

    /**
     * 从消息列表中提取指令文本
     *
     * 合并文本片段，跳过剥离 @ 提及后留下的空文本，再去除前后空格和前缀"/"。
     *
     * @param message 机器人消息列表
     * @return 提取后的指令文本，如果没有文本消息则返回null
     */
    private fun extractMatch(message: List<BotMessage>): String? {
        return message.filterIsInstance<BotMessage.Text>().map { it.content.trim() }
            .filter(String::isNotEmpty).joinToString(" ").trim().removePrefix("/")
            .takeIf(String::isNotBlank)
    }
}