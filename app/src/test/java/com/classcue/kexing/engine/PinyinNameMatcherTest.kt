package com.classcue.kexing.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinNameMatcherTest {
    private val matcher = icuNameMatcher()

    private fun config(name: String, aliases: List<String> = emptyList()) =
        ClassifierConfig(name, "", aliases, emptyList(), 3, true, true, true)

    @Test
    fun homophoneCharactersMatch() {
        assertTrue(matcher.soundsLike("张薇你来回答一下这个问题", "张伟"))
        assertTrue(matcher.soundsLike("章伟回答一下", "张伟"))
    }

    /** Real outputs of the medium streaming model on synthesized name calls. */
    @Test
    fun matchesNamesMisrecognizedByTheStreamingModel() {
        assertTrue(matcher.soundsLike("张维也来回答一下这个问题", "张伟"))
        assertTrue(matcher.soundsLike("李斯与你玩鬼仔以下这个问题", "李思雨"))
        assertTrue(matcher.soundsLike("黄子轩一来回答一下这个问题", "黄梓萱"))
        // Different initials are not merged: these must stay unmatched.
        assertFalse(matcher.soundsLike("钟子萱也来回答以下这个问题", "周子轩"))
        assertFalse(matcher.soundsLike("迪斯云逆来回答一下这个问题", "李思雨"))
    }

    @Test
    fun commonAccentMergesAreTolerated() {
        // n/l and ing/in: "牛林" (niu lin) for "刘宁" (liu ning).
        assertTrue(matcher.soundsLike("牛林你来说一下", "刘宁"))
        // zh/z and sh/s.
        assertTrue(matcher.soundsLike("赞三同学", "张山"))
    }

    @Test
    fun surnameReadingIsAccepted() {
        // 单 reads "dan" in words but "shan" as a surname.
        assertTrue(matcher.soundsLike("善丽同学请回答", "单丽"))
        assertTrue(matcher.soundsLike("单丽同学请回答", "单丽"))
    }

    @Test
    fun unrelatedWordsDoNotMatch() {
        assertFalse(matcher.soundsLike("说明一下这个结论", "李明"))
        assertFalse(matcher.soundsLike("今天讲需求弹性", "张伟"))
        assertFalse(matcher.soundsLike("abc", "张伟"))
        assertFalse(matcher.soundsLike("张伟", "Tom"))
    }

    @Test
    fun fuzzyRulesAreNarrow() {
        assertEquals("zan", PinyinNameMatcher.fuzzy("zhang"))
        assertEquals("lin", PinyinNameMatcher.fuzzy("ning"))
        assertEquals("zong", PinyinNameMatcher.fuzzy("zhong"))
        assertEquals("ng", PinyinNameMatcher.fuzzy("ng"))
    }

    @Test
    fun classifierUsesSoundAlikeNamesOnlyWithClassroomContext() {
        val direct = CueClassifier.classify("张薇你来回答一下这个问题", config("张伟"), matcher)
        assertEquals(CueType.DIRECT_QUESTION, direct.type)
        assertTrue(direct.reason.contains("读音"))

        // Characters that are no word of their own count like the name itself.
        assertTrue(CueClassifier.classify("张薇上次作业写得很好", config("张伟"), matcher).shouldAlert())
        assertTrue(CueClassifier.classify("张伟上次作业写得很好", config("张伟"), matcher).shouldAlert())
        // An ordinary word with the same sound does not, unless somebody is being called.
        assertFalse(CueClassifier.classify("理想气体的性质我们下节课讲", config("李想"), matcher).shouldAlert())
        assertTrue(CueClassifier.classify("下一个理想", config("李想"), matcher).shouldAlert())
    }

    /** What the small model wrote for names read out one by one by a synthetic voice. */
    @Test
    fun namesReadOutInARollCallAreRecognized() {
        // Told that they were called, not merely that the teacher asked the class something.
        fun called(name: String, heard: String) =
            CueClassifier.classify(heard, config(name), matcher).let { it.shouldAlert() && it.personal }
        mapOf(
            "陈思远" to "沉思远", "杨欣怡" to "养心一", "赵子涵" to "罩子汗", "吴佳琪" to "五佳琪", "郭宇航" to "过宇航",
            "林晓彤" to "您晓彤", "何嘉欣" to "和加薪",
            // Another reading of the character: 还 is huan, 薄 is bo, 没 is mo.
            "黄雨桐" to "还与同", "罗文博" to "螺纹薄", "高子墨" to "高职没",
            // The surname was misheard.
            "周梓轩" to "张子萱", "马思琪" to "那思琪",
            // Read out slowly: one syllable twice. Or without the surname.
            "孙文杰" to "孙文文杰", "周雅婷" to "州衙雅婷", "朱梓睿" to "珠子子睿", "黄志强" to "纸强"
        ).forEach { (name, heard) -> assertTrue("$name / $heard", called(name, heard)) }
        assertTrue(called("周梓轩", "嗯下一个张子萱来了没有"))
        // Other people, and lecture words that only end like the name.
        listOf("陈思远" to "王浩然", "孙一鸣" to "第一名", "孙一鸣" to "三一名", "周梓轩" to "李子轩", "马思琪" to "王思琪").forEach { (name, heard) ->
            assertFalse("$name / $heard", called(name, heard))
        }
        assertFalse(called("周梓轩", "张子萱上次作业写得很好"))
        // The given name alone is a call without having been entered as a form of address, too.
        assertTrue(called("陈思远", "思远你觉得呢"))
        assertTrue(called("陈思远", "来思远这个积分你接着往下算"))
        assertTrue(called("陈思远", "你说呢思远"))
        listOf("王思远", "王思远你来回答一下", "下一个李思远", "请王思远同学上来").forEach {
            assertFalse("another student: $it", called("陈思远", it))
        }
        assertTrue(called("张春晓", "春晓你来说一下"))
        assertFalse(called("张春晓", "春晓这首诗表达了什么样的感情"))
        // Characters that are common in speech, but not a word together.
        assertTrue(called("王可欣", "可心你来回答"))
        assertTrue(called("王子涵", "梓涵过来一下"))
        // Everyday words with the sound of a given name.
        listOf(
            "王佳琪" to "假期你们打算干什么", "王佳琪" to "假期同学们注意安全", "孙一鸣" to "就是移民", "黄志强" to "然后是自强",
            "陈思远" to "那就是寺院", "刘佳琪" to "好加起来", "王嘉怡" to "然后加一", "王嘉怡" to "二加一你就得到三", "王佳豪" to "加号", "陈思远" to "四元"
        ).forEach { (name, heard) -> assertFalse("$name / $heard", called(name, heard)) }
        assertFalse("to everybody", called("李想", "理想你们觉得重要吗"))
        assertTrue("one group", called("李想", "理想你们组准备好了吗"))
        assertFalse(called("陈思远", "思远昨天给我发了邮件"))
    }

    @Test
    fun wordsAreToldFromNames() {
        fun reads(text: String, name: String) = matcher.indexOf(text, name, 0).let { at ->
            assertTrue("$text / $name", at >= 0)
            matcher.readsAsName(text, name, at)
        }
        listOf("陈思原有没有问题" to "陈思远", "沉思远" to "陈思远", "最后一个沉四元" to "陈思远", "程斯源" to "陈思远", "章伟你来" to "张伟", "沉晨签了没" to "陈晨").forEach { (text, name) ->
            assertTrue(text, reads(text, name))
        }
        listOf(
            "理想状态" to "李想", "城市远郊的房价" to "陈思远", "网经常断" to "王静", "往经度大的方向" to "王静", "内角和为一百八十度" to "何伟"
        ).forEach { (text, name) -> assertFalse(text, reads(text, name)) }
    }

    @Test
    fun soundAlikeNameArmsFollowUpOnlyWhenTeacherIsCalling() {
        assertFalse(CueClassifier.mentionsIdentity("黎明前的黑暗最难熬", config("李明"), matcher))
        assertTrue(CueClassifier.mentionsIdentity("黎明同学在不在", config("李明"), matcher))
        assertTrue(CueClassifier.mentionsIdentity("李明前面那道题", config("李明"), matcher))
    }

    @Test
    fun soundAlikeAliasNeedsTwoCharacters() {
        val result = CueClassifier.classify("小莉你来回答一下", config("", aliases = listOf("小李")), matcher)
        assertEquals(CueType.DIRECT_QUESTION, result.type)
        assertFalse(CueClassifier.mentionsIdentity("你来回答", config("", aliases = listOf("李")), matcher))
    }
}
