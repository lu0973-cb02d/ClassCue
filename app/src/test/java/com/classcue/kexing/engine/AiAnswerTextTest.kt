package com.classcue.kexing.engine

import com.classcue.kexing.model.AiTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAnswerTextTest {
    private val fast = AiAnswerText.Answer(AiTier.FAST, "deepseek-flash", " 机会成本是放弃的最高价值。 ")
    private val strong = AiAnswerText.Answer(AiTier.STRONG, "deepseek-v4-pro", "更完整的回答")

    @Test
    fun theStrongAnswerComesFirstAndMissingOnesAreExplained() {
        assertEquals(
            "【强力 · deepseek-v4-pro】\n更完整的回答\n\n【极速 · deepseek-flash】\n机会成本是放弃的最高价值。",
            AiAnswerText.answered(listOf(fast, strong), question = null)
        )
        assertEquals(
            "【本次发送】\n什么是机会成本\n\n【极速 · deepseek-flash】\n机会成本是放弃的最高价值。\n\n（deepseek-v4-pro 没有回答：账户余额不足（402））",
            AiAnswerText.answered(listOf(fast), "什么是机会成本", mapOf("deepseek-v4-pro" to "账户余额不足（402）"))
        )
    }

    @Test
    fun aFailedAttemptKeepsTheLastAnswer() {
        val saved = AiAnswerText.answered(listOf(fast), question = null)
        val reasons = mapOf("deepseek-flash" to "没有网络，或接口地址写错了")
        val calling = AiAnswerText.calling(listOf("deepseek-flash"), "再问一次", saved)
        assertTrue(calling.startsWith("【本次发送】\n再问一次\n\n正在调用 deepseek-flash…"))
        assertTrue(calling.endsWith(saved))

        // The answer is found in what the attempt itself saved meanwhile, and is not nested.
        val failed = AiAnswerText.failed(reasons, "再问一次", calling)
        assertTrue(failed, "AI 没有回答\ndeepseek-flash：没有网络，或接口地址写错了" in failed)
        assertTrue(failed.endsWith(saved))
        val again = AiAnswerText.failed(reasons, "第三次", failed)
        assertEquals(1, Regex("上次的回答").findAll(again).count())
        assertTrue(again.endsWith(saved))
    }

    @Test
    fun aMessageIsNotKeptAsAnAnswer() {
        val limited = "自动 AI 回答已达上限（10 分钟内 3 次），约 4 分钟后恢复；需要时可点「AI 重答」手动发送"
        val failed = AiAnswerText.failed(mapOf("m" to "账户余额不足（402）"), "问题", limited)
        assertFalse("上次的回答" in failed)
        assertEquals("AI 没有回答\nm：账户余额不足（402）", AiAnswerText.failed(mapOf("m" to "账户余额不足（402）"), null, null))
    }
}
