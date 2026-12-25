package com.classcue.kexing.engine

import com.classcue.kexing.model.AiProfile
import com.classcue.kexing.model.AiTier
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatProtocolTest {
    private val profile = AiProfile("p", AiTier.FAST, "https://example.com", "some-model")

    @Test
    fun streamingRequestCarriesLimitsAndStreamFlag() {
        val body = JSONObject(ChatProtocol.requestBody(profile, "", "什么是机会成本", "上下文", stream = true))
        assertTrue(body.getBoolean("stream"))
        assertEquals(1_024, body.getInt("max_tokens"))
        assertEquals(2, body.getJSONArray("messages").length())
        val bare = JSONObject(ChatProtocol.requestBody(profile, "", "q", "c", stream = false, includeSamplingLimits = false))
        assertFalse(bare.has("max_tokens") || bare.has("temperature") || bare.has("stream"))
    }

    @Test
    fun deepSeekThinksOnlyInTheStrongTier() {
        fun body(tier: AiTier, base: String) =
            JSONObject(ChatProtocol.requestBody(AiProfile("p", tier, base, "deepseek-flash"), "", "q", "c", stream = true))
        val fast = body(AiTier.FAST, "https://api.deepseek.com")
        assertEquals("disabled", fast.getJSONObject("thinking").getString("type"))
        assertEquals(1_024, fast.getInt("max_tokens"))
        val strong = body(AiTier.STRONG, "https://api.deepseek.com/v1/")
        assertFalse(strong.has("thinking"))
        assertEquals(8_192, strong.getInt("max_tokens"))
        // Other providers may not know the field and have their own limits.
        val elsewhere = body(AiTier.FAST, "https://api.siliconflow.cn/v1")
        assertFalse(elsewhere.has("thinking"))
        assertEquals(2_048, body(AiTier.STRONG, "https://api.siliconflow.cn/v1").getInt("max_tokens"))
    }

    @Test
    fun discontinuedDeepSeekNamesAreReplacedOnlyOnItsOwnApi() {
        fun model(base: String, name: String) = AiProfile("p", AiTier.FAST, base, name).withCurrentModel().model
        assertEquals("deepseek-flash", model("https://api.deepseek.com", "deepseek-chat"))
        assertEquals("deepseek-flash", model(" https://API.deepseek.com/v1/ ", " deepseek-reasoner "))
        assertEquals("deepseek-v4-pro", model("https://api.deepseek.com", "deepseek-v4-pro"))
        assertEquals("deepseek-chat", model("https://example.com/api.deepseek.com", "deepseek-chat"))
        assertEquals("deepseek-flash", AiProfile.defaultFast().model)
    }

    @Test
    fun theApiVersionInABaseUrlIsKept() {
        mapOf(
            "https://api.deepseek.com" to "https://api.deepseek.com/v1/chat/completions",
            "https://api.moonshot.cn/v1/" to "https://api.moonshot.cn/v1/chat/completions",
            " https://ark.cn-beijing.volces.com/api/v3 " to "https://ark.cn-beijing.volces.com/api/v3/chat/completions",
            "https://open.bigmodel.cn/api/paas/v4" to "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            "https://generativelanguage.googleapis.com/v1beta/openai/" to
                "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            "https://example.com/v1/chat/completions" to "https://example.com/v1/chat/completions",
            "https://v3.example.com" to "https://v3.example.com/v1/chat/completions",
            "https://example.com/video" to "https://example.com/video/v1/chat/completions"
        ).forEach { (base, url) -> assertEquals(url, ChatProtocol.endpoint(base)) }
    }

    @Test
    fun recognisesProvidersThatRejectMaxTokens() {
        val openAi = """{"error":{"message":"Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead."}}"""
        assertTrue(ChatProtocol.rejectsSamplingLimits(400, openAi))
        assertTrue(ChatProtocol.rejectsSamplingLimits(400, """{"error":"temperature does not support 0.2 with this model"}"""))
        assertFalse(ChatProtocol.rejectsSamplingLimits(401, openAi))
        assertFalse(ChatProtocol.rejectsSamplingLimits(400, """{"error":"invalid api key"}"""))
    }

    @Test
    fun accumulatesStreamedDeltasAndStopsAtDone() {
        val stream = ChatStreamAccumulator()
        val lines = listOf(
            ": keep-alive",
            """data: {"choices":[{"delta":{"role":"assistant","content":null}}]}""",
            """data: {"choices":[{"delta":{"content":"机会成本"}}]}""",
            "",
            """data: {"choices":[{"delta":{"content":"是放弃的最高价值。"}}]}""",
            "data: [DONE]",
            """data: {"choices":[{"delta":{"content":"不应出现"}}]}"""
        )
        val updates = mutableListOf<String>()
        for (line in lines) {
            if (stream.done) break
            if (stream.accept(line)) updates += stream.text
        }
        assertEquals(listOf("机会成本", "机会成本是放弃的最高价值。"), updates)
        assertTrue(stream.done)
    }

    @Test
    fun reasoningOnlyStreamIsDetected() {
        val stream = ChatStreamAccumulator()
        stream.accept("""data: {"choices":[{"delta":{"reasoning_content":"先想一想……","content":null}}]}""")
        assertTrue(stream.sawReasoning)
        assertEquals("", stream.text)
    }

    @Test
    fun parsesNonStreamingAnswersIncludingNullContent() {
        assertEquals("答案", ChatProtocol.parseCompletion("""{"choices":[{"message":{"content":" 答案 "}}]}"""))
        assertEquals("", ChatProtocol.parseCompletion("""{"choices":[{"message":{"content":null}}]}"""))
    }
}
