package com.classcue.kexing.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RollCallPhrasesTest {
    @Test
    fun separableVerbsAreRecognized() {
        listOf(
            "我们先点个名", "下面我点一下名", "点名了点名了", "趁大家刚坐下我先把名点了", "大家签个到", "签一下到",
            "先考个勤", "扫一下码签个到", "我数一下人数", "花名册呢我找一下", "看看谁没来", "人来齐了没有"
        ).forEach { assertTrue(it, CueClassifier.opensRollCall(it)) }
    }

    @Test
    fun theSameSyllablesInOtherWordsAreNot() {
        listOf(
            "这一章的重点名词要背下来", "这个地点名称容易写错", "这是今年的热点名单", "这个问题先回答到这里",
            "考勤和课堂发言都算在平时分里头", "签到记录我会放到群里", "从现实到理想", "线圈感应到了电流", "他考上了勤奋是关键"
        ).forEach { assertFalse(it, CueClassifier.opensRollCall(it)) }
    }

    @Test
    fun builtInKeywordsFollowTheSameRulesAndCustomOnesStaySubstrings() {
        val defaults = listOf("点名", "签到", "考勤", "答到")
        assertTrue(CueClassifier.containsCustomKeyword("现在点名", defaults))
        assertFalse(CueClassifier.containsCustomKeyword("重点名词解释", defaults))
        assertFalse(CueClassifier.containsCustomKeyword("先回答到这里", defaults))
        assertTrue(CueClassifier.containsCustomKeyword("今天小组展示开始", listOf("小组展示")))
    }
}
