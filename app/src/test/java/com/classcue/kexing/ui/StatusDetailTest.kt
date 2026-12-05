package com.classcue.kexing.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatusDetailTest {
    @Test
    fun dropsSegmentsThatOnlyRepeatTheTitle() {
        assertNull(statusDetail("正在听课 · 离线转写已就绪", "正在听课"))
        assertNull(statusDetail("正在听课 · 离线转写已就绪 · 原始录音已开启", "正在听课"))
        assertNull(statusDetail("尚未开始", "准备好了"))
        assertNull(statusDetail("", "准备好了"))
    }

    @Test
    fun keepsInformationTheTitleDoesNotGive() {
        assertEquals("麦克风已恢复", statusDetail("麦克风已恢复 · 正在听课", "正在听课"))
        assertEquals("保存录音并识别最后一句…", statusDetail("正在收尾：保存录音并识别最后一句…", "正在收尾"))
        assertEquals("本节课已结束，录音已保存", statusDetail("本节课已结束，录音已保存", "准备好了"))
        assertEquals(
            "离线转写异常：模型损坏；原始录音仍在继续",
            statusDetail("离线转写异常：模型损坏；原始录音仍在继续", "部分功能需要恢复")
        )
        assertEquals("麦克风被占用 · 8 秒没有声音", statusDetail("麦克风被占用 · 8 秒没有声音", "正在听课"))
    }
}
