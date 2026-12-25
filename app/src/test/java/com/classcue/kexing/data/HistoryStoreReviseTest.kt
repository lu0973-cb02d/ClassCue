package com.classcue.kexing.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.classcue.kexing.engine.CueResult
import com.classcue.kexing.engine.CueType
import com.classcue.kexing.engine.RiskLevel
import com.classcue.kexing.model.CueFeedback
import com.classcue.kexing.model.HistoryEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HistoryStoreReviseTest {
    private val store = HistoryStore(ApplicationProvider.getApplicationContext())

    @After
    fun tearDown() = store.close()

    private fun event(at: Long, text: String) = HistoryEvent(
        createdAt = at, type = CueType.ROLL_CALL, risk = RiskLevel.HIGH, transcript = text,
        confidence = 0.9, reason = "句子未完即提醒", recordingName = "class_1000.wav", courseName = "高数"
    )

    @Test
    fun theWholeSentenceReplacesTheEarlyOneAndNothingElse() {
        val other = store.insert(event(1_000L, "上一条提醒"))
        val id = store.insert(event(1_500L, "陈思远你来"))
        store.setFeedback(id, CueFeedback.USEFUL)

        store.reviseEvent(id, CueResult(CueType.DIRECT_QUESTION, RiskLevel.MEDIUM, 0.8, "检测到称呼和提问语气", true), "陈思远你来分析一下为什么")

        // Both the database and the list on screen.
        listOf(store.getEvent(id), store.events.value.first { it.id == id }).forEach { saved ->
            assertEquals("陈思远你来分析一下为什么", saved?.transcript)
            assertEquals(CueType.DIRECT_QUESTION, saved?.type)
            assertEquals(RiskLevel.MEDIUM, saved?.risk)
            assertEquals("检测到称呼和提问语气", saved?.reason)
            assertEquals(CueFeedback.USEFUL, saved?.feedback)
            assertEquals(1_500L, saved?.createdAt)
            assertEquals("高数", saved?.courseName)
        }
        assertEquals("上一条提醒", store.getEvent(other)?.transcript)
    }
}
