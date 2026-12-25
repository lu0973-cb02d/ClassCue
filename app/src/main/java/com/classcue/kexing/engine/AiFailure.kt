package com.classcue.kexing.engine

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Why a model did not answer, in words a student can act on; never with a key or an address in it. */
object AiFailure {
    fun describe(error: Throwable): String = when (error) {
        is AiAnswerClient.HttpError -> http(error.code, providerMessage(error.body))
        is SocketTimeoutException -> "等太久没有回应，可以在设置里把超时调大"
        is UnknownHostException -> "没有网络，或接口地址写错了"
        is SSLException -> "安全连接失败，可能是校园网还没登录"
        is MalformedURLException -> "接口地址不完整"
        is IOException -> "网络中断或连不上服务器"
        is JSONException -> "返回的不是聊天接口的内容，请检查接口地址"
        else -> error.message?.takeIf { message -> message.any { it in '\u4e00'..'\u9fff' } }
            ?: "出错了（${error.javaClass.simpleName}）"
    }

    private fun http(code: Int, message: String): String {
        val reason = when (code) {
            401, 403 -> return "Key 无效或没有权限（$code）"
            402 -> return "账户余额不足（$code）"
            429 -> return "请求太频繁，或额度用完了（$code）"
            404 -> "接口地址或模型名不对（$code）"
            in 500..599 -> "服务商出错，稍后再试（$code）"
            else -> "请求被拒绝（$code）"
        }
        return if (message.isEmpty()) reason else "$reason：$message"
    }

    /** What the provider says about it, shortened, without anything that could be a key. */
    private fun providerMessage(body: String): String {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return ""
        val message = json.optJSONObject("error")?.optString("message")
            ?: json.optString("message").ifEmpty { json.optString("error") }
        return message.replace(LOOKS_LIKE_A_KEY, "…").replace(Regex("\\s+"), " ").trim().take(MAX_MESSAGE)
    }

    private val LOOKS_LIKE_A_KEY = Regex("(?i)sk-[\\w-]+|bearer\\s+\\S+|[\\w-]{20,}")
    private const val MAX_MESSAGE = 80
}
