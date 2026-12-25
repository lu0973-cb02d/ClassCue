package com.classcue.kexing.engine

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class AiFailureTest {
    private fun http(code: Int, body: String = "") = AiFailure.describe(AiAnswerClient.HttpError(code, body))

    @Test
    fun httpErrorsSayWhatToDoAbout() {
        assertEquals("Key 无效或没有权限（401）", http(401, """{"error":{"message":"Your api key: ****abcd is invalid"}}"""))
        assertEquals("账户余额不足（402）", http(402))
        assertEquals("请求太频繁，或额度用完了（429）", http(429))
        assertEquals("服务商出错，稍后再试（503）", http(503, "<html>upstream</html>"))
        assertEquals("接口地址或模型名不对（404）：model not found", http(404, """{"error":{"message":"model not found"}}"""))
        assertEquals("请求被拒绝（400）：模型不存在", http(400, """{"message":"\u6a21\u578b\u4e0d\u5b58\u5728"}"""))
        assertEquals("请求被拒绝（422）：bad input", http(422, """{"error":"bad input"}"""))
    }

    @Test
    fun keysNeverShowUp() {
        val text = http(400, """{"error":{"message":"bad header Bearer sk-abc123def456 for key ABCDEFGHIJKLMNOPQRSTUVWX"}}""")
        listOf("sk-", "abc123", "ABCDEFGH").forEach { assertFalse(text, it in text) }
        assertTrue(http(400, """{"error":{"message":"${"很长".repeat(200)}"}}""").length < 100)
    }

    @Test
    fun networkErrorsAreNamed() {
        assertTrue("超时" in AiFailure.describe(SocketTimeoutException("timeout")))
        assertTrue("没有网络" in AiFailure.describe(UnknownHostException("api.deepseek.com")))
        assertTrue("校园网" in AiFailure.describe(SSLHandshakeException("x")))
        assertTrue("连不上" in AiFailure.describe(ConnectException("refused 1.2.3.4")))
        assertTrue("接口地址" in AiFailure.describe(JSONException("No value for choices")))
        // The app's own messages are already meant for the student.
        assertEquals("请先在设置中填写 API Key", AiFailure.describe(IllegalArgumentException("请先在设置中填写 API Key")))
        assertEquals("出错了（IllegalStateException）", AiFailure.describe(IllegalStateException("internal detail")))
    }
}
