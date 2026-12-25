package com.classcue.kexing.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CueClassifierTest {
    private fun config(
        name: String = "李明",
        keywords: List<String> = listOf("点名", "请回答"),
        aliases: List<String> = listOf("小李"),
        sensitivity: Int = 3
    ) = ClassifierConfig(
        name,
        "20260001",
        aliases,
        keywords,
        sensitivity,
        true,
        true,
        true
    )

    @Test
    fun directQuestionWithNameAlerts() {
        val result = CueClassifier.classify("李明，请回答为什么需求曲线向下倾斜", config())
        assertEquals(CueType.DIRECT_QUESTION, result.type)
        assertTrue(result.shouldAlert())
    }

    @Test
    fun customStrongKeywordAloneAlerts() {
        val result = CueClassifier.classify("现在开始点名", config())
        assertTrue(result.shouldAlert())
        assertEquals(CueType.ROLL_CALL, result.type)
    }

    @Test
    fun customStrongKeywordInsideLongerSentenceBypassesRollCallThreshold() {
        val result = CueClassifier.classify(
            "老师说现在开始点名，听到特殊口令的同学请准备",
            config(keywords = listOf("特殊口令"), sensitivity = 1)
        )
        assertTrue(result.shouldAlert())
        assertEquals(CueType.ROLL_CALL, result.type)
    }

    @Test
    fun partialLongSentenceContainsConfiguredStrongKeyword() {
        assertTrue(
            CueClassifier.containsCustomKeyword(
                "这是还没有结束的一整句话，其中已经出现特殊口令但仍在继续识别",
                listOf("特殊口令")
            )
        )
    }

    @Test
    fun unrelatedLectureSentenceDoesNotAlert() {
        val result = CueClassifier.classify("今天我们学习宏观经济学第三章", config())
        assertFalse(result.shouldAlert())
    }

    @Test
    fun studentDirectedQuestionAlertsInAllMode() {
        val result = CueClassifier.classify("大家想一想这个公式为什么要除以二", config(keywords = emptyList()))
        assertTrue(result.shouldAlert())
        assertEquals(CueType.GENERAL_QUESTION, result.type)
        assertTrue(CueClassifier.classify("谁能说一下这个公式为什么要除以二", config(keywords = emptyList())).shouldAlert())
    }

    @Test
    fun rhetoricalLectureQuestionNeedsTheMostSensitiveSetting() {
        val lectureLines = listOf(
            "这个公式为什么要除以二",
            "我们来看一下这个公式是怎么推导出来的",
            "那么什么是边际效用呢",
            "为什么这么说呢因为成本是沉没的",
            "有没有发现这两个曲线的形状很像"
        )
        lectureLines.forEach { line ->
            assertFalse(line, CueClassifier.classify(line, config(keywords = emptyList())).shouldAlert())
            assertFalse(line, CueClassifier.classify(line, config(keywords = emptyList(), sensitivity = 4)).shouldAlert())
        }
        val mostSensitive = CueClassifier.classify(lectureLines.first(), config(keywords = emptyList(), sensitivity = 5))
        assertEquals(CueType.GENERAL_QUESTION, mostSensitive.type)
    }

    @Test
    fun singleCharacterAliasNeedsDirectAddress() {
        val single = config(keywords = emptyList(), aliases = listOf("明"))
        // "说明" contains the alias character but nobody is being called on.
        assertFalse(CueClassifier.classify("说明一下为什么需求曲线向下倾斜", single.copyWithName("")).shouldAlert())
        assertFalse(CueClassifier.mentionsIdentity("这说明了什么问题", single.copyWithName(""), null))
        assertTrue(CueClassifier.mentionsIdentity("明同学你来回答", single.copyWithName(""), null))
    }

    @Test
    fun configuredClassroomDescriptionCanIdentifyUser() {
        val result = CueClassifier.classify(
            "最后一排穿黑衣服的同学，你来概括一下这段材料的核心观点",
            config(keywords = emptyList(), aliases = listOf("最后一排穿黑衣服的同学"))
        )
        assertTrue(result.shouldAlert())
        assertEquals(CueType.DIRECT_QUESTION, result.type)
    }

    @Test
    fun uncommonStudentTaskPhraseIsRecognized() {
        val result = CueClassifier.classify(
            "哪位同学愿意到黑板上推导一下这个公式",
            config(keywords = emptyList())
        )
        assertTrue(result.shouldAlert())
        assertEquals(CueType.GENERAL_QUESTION, result.type)
    }

    @Test
    fun broadQuestionWordAloneDoesNotTurnLectureIntoAnAlert() {
        val result = CueClassifier.classify(
            "本节会说明什么是边际收益以及它和总收益的关系",
            config(keywords = emptyList())
        )
        assertFalse(result.shouldAlert())
    }

    @Test
    fun expandedLexiconIsLargeAndSharedWithFollowupDetection() {
        assertTrue(CueClassifier.builtInCueCount() >= 180)
        assertTrue(CueClassifier.looksLikeQuestion("还有其他答案吗"))
        assertTrue(CueClassifier.looksLikeQuestion("请比较一下两种算法的优缺点"))
        assertFalse(CueClassifier.looksLikeQuestion("今天继续学习宏观经济学第三章"))
    }

    /** Each character sounds like the one it is mapped to. */
    private val sounds = object : CueClassifier.NameSoundMatcher {
        private val alike = mapOf('沉' to '陈', '晨' to '陈', '源' to '远', '圆' to '远', '四' to '思', '理' to '李')
        override fun indexOf(text: String, name: String, from: Int): Int =
            text.map { alike[it] ?: it }.joinToString("").indexOf(name, from)
    }
    private val chen = config(name = "陈思远", keywords = emptyList(), aliases = listOf("思远", "班长"))

    @Test
    fun theBareNameIsACallHoweverItIsSpelled() {
        listOf(
            "陈思远", "陈思远同学", "嗯下一个陈思远", "学号零七陈思远", "陈思远来了没有", "陈思远陈思远叫你呢",
            "沉思源", "沉四远同学", "接下来请沉思源同学", "思远", "思远同学", "班长"
        ).forEach { line ->
            val result = CueClassifier.classify(line, chen, sounds)
            assertEquals(line, CueType.ROLL_CALL, result.type)
            assertTrue(line, result.personal)
        }
    }

    @Test
    fun askingWhereTheStudentIsCountsAsBeingCalled() {
        listOf("思远为什么没来", "班长生病了吗", "思远是不是请假了", "下一位思远怎么没来", "沉思源人呢", "陈思远怎么不在啊").forEach {
            val result = CueClassifier.classify(it, chen, sounds)
            assertEquals(it, CueType.ROLL_CALL, result.type)
            assertTrue(it, result.personal)
        }
        assertFalse(CueClassifier.classify("李明华为什么没来", chen, sounds).personal)
    }

    @Test
    fun speakingToTheStudentCounts() {
        listOf(
            "沉思源你别睡了起来清醒一下", "有请我们的沉思源同学", "班长你过来一下", "思远啊你昨天那个程序跑通了没有",
            "来思远这个积分你接着往下算", "刚才那步为什么能换序沉思源"
        ).forEach { assertTrue(it, CueClassifier.classify(it, chen, sounds).personal) }
    }

    /** Also at the least sensitive setting, as before. */
    @Test
    fun wantingToHearTheStudentIsAQuestion() {
        val strict = ClassifierConfig("陈思远", "", emptyList(), emptyList(), 1, true, true, true)
        listOf("这题让陈思远讲讲他的思路", "这个问题我想听听陈思远的看法", "由陈思远来说一下", "陈思远你的思路呢").forEach {
            assertEquals(it, CueType.DIRECT_QUESTION, CueClassifier.classify(it, strict, sounds).type)
        }
        assertFalse(CueClassifier.classify("陈思远上次的方法很好", strict, sounds).shouldAlert())
        val li = ClassifierConfig("李想", "", emptyList(), emptyList(), 3, true, true, true)
        assertFalse(CueClassifier.classify("让理想照进现实", li, sounds).shouldAlert())
    }

    @Test
    fun aWordThatOnlySoundsLikeTheNameStaysQuiet() {
        val li = config(name = "李想", keywords = emptyList(), aliases = emptyList())
        listOf(
            "理想气体的性质我们下节课讲", "什么是理想气体呢", "理想状态下怎么计算这个力", "这就是他一生的理想", "在理想状态下摩擦力可以忽略"
        ).forEach { assertFalse(it, CueClassifier.classify(it, li, sounds).shouldAlert()) }
        assertTrue(CueClassifier.classify("理想你来回答一下", li, sounds).personal)
        // The sentence is still heard as what it is: a question to the class.
        assertEquals(CueType.GENERAL_QUESTION, CueClassifier.classify("大家想一想理想气体为什么没有体积", li, sounds).type)
    }

    @Test
    fun anAliasInPassingStaysQuiet() {
        assertFalse(CueClassifier.classify("课件我会让班长发到群里", chen, sounds).shouldAlert())
        assertFalse(CueClassifier.classify("思源这个词出自饮水思源", chen, sounds).shouldAlert())
        // Told what to do without 你.
        listOf("思源读一下", "思源翻译一下第二句", "思远背一下").forEach { assertTrue(it, CueClassifier.classify(it, chen, sounds).shouldAlert()) }
    }

    /** Not only no roll call: no alert at all. */
    @Test
    fun callWordsInsideOtherWordsRaiseNoAlert() {
        listOf(
            "重点名词大家要记住", "这个问题先回答到这里", "这个标签到底有什么用", "其实到底是什么原因", "这个变量对应到哪个寄存器",
            "政策最后落实到哪些方面", "这个极限为什么存在吗", "下一位数字是多少", "现在扫码技术非常普及", "健康检查人数逐年增加",
            "现在很多人都扫码乘车", "出现故障会马上报数据给服务器", "顾客到店以后先扫码再点餐"
        ).forEach { assertFalse(it, CueClassifier.classify(it, config(keywords = listOf("点名", "签到", "考勤", "答到"))).shouldAlert()) }
        // The words themselves still count.
        listOf("签到了没有", "把签到表传下去每个人写一下", "应到六十二实到多少", "下一位", "新同学来报到", "有人在吗").forEach {
            assertTrue(it, CueClassifier.containsCallCue(it))
        }
    }

    @Test
    fun lectureVocabularyIsNotAQuestion() {
        listOf("请大家注意这个公式的适用条件", "请大家把书翻到第三章看一下定义", "同学们觉得这个结论奇怪吧").forEach {
            assertFalse(it, CueClassifier.classify(it, chen, sounds).shouldAlert())
        }
        assertEquals(CueType.DIRECT_QUESTION, CueClassifier.classify("陈思远你的思路呢", chen, sounds).type)
    }

    private fun ClassifierConfig.copyWithName(name: String) = ClassifierConfig(
        name, "", aliases, customKeywords, sensitivity, detectRollCall, detectQuestions, detectGeneralQuestions
    )
}
