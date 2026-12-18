package bot.wuliang.logAop

import bot.wuliang.adapter.context.ExecutionContext
import bot.wuliang.adapter.context.RequestContext
import bot.wuliang.botLog.database.entity.LogEntity
import bot.wuliang.botLog.database.entity.PlatformStats
import bot.wuliang.botLog.database.service.LogService
import bot.wuliang.botLog.database.service.PlatformStatsService
import bot.wuliang.botLog.logUtil.LoggerUtils.logError
import kotlinx.coroutines.Job
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.reflect.MethodSignature
import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED


/**
 * @description: 日志AOP切面类
 * @author Nature Zero
 * @date 2024/12/16 19:15
 */
@Aspect
@Component
class LogAspect(
    private val logService: LogService,
    private val platformStatsService: PlatformStatsService
) {

    @Around("@annotation(bot.wuliang.logAop.SystemLog)")
    fun logRecode(joinPoint: ProceedingJoinPoint): Any? {
        val signature = joinPoint.signature as MethodSignature
        val annotation = signature.method.getAnnotation(SystemLog::class.java)
        val args = joinPoint.args
        val request = extractRequestContext(args)
        val start = System.nanoTime()

        fun finish(completed: Boolean) {
            val now = LocalDateTime.now()
            val log = LogEntity(
                businessName = annotation.businessName,
                classPath = signature.declaringTypeName,
                methodName = signature.name,
                cmdText = request?.rawMessage,
                eventType = request?.let { "${it.platform}_${it.messageType}" },
                groupId = request?.groupId,
                userId = request?.userId,
                botId = request?.botId,
                success = completed && request?.commandFailed != true,
                costTime = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                createTime = now
            )
            logService.insertLog(log)
            try {
                platformStatsService.insertOrUpdatePlatformStats(
                    PlatformStats(timestamp = now.withMinute(0).withSecond(0).withNano(0), count = 1)
                )
            } catch (error: Exception) {
                logError("更新指令统计失败，方法={}", log.methodName, error)
            }
        }

        // 挂起函数可能直接返回，也可能在恢复协程时才给出最终结果。两条路径只记录一次。
        @Suppress("UNCHECKED_CAST")
        val continuation = args.lastOrNull() as? Continuation<Any?>
        if (continuation != null) {
            args[args.lastIndex] = Continuation(continuation.context) { result ->
                finish(result.isSuccess && result.getOrNull() != false)
                continuation.resumeWith(result)
            }
        }
        val result = try {
            if (continuation == null) joinPoint.proceed() else joinPoint.proceed(args)
        } catch (error: Throwable) {
            finish(false)
            throw error
        }
        when {
            result === COROUTINE_SUSPENDED -> return result
            result is Job -> result.invokeOnCompletion { error -> finish(error == null) }
            else -> finish(result != false)
        }
        return result
    }

    private fun extractRequestContext(args: Array<Any?>): RequestContext? {
        for (arg in args) {
            when (arg) {
                is ExecutionContext -> return arg.requestContext
                is RequestContext -> return arg
            }
        }
        return null
    }
}