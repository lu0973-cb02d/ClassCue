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
            "考勤和课堂发言都算在平时分里头", "签到记录我会放到群里", "从现实到理想", "线圈感应到了电流", "他考上了勤奋是关键",
            "每个节点名字都不一样", "这里面还是有点名堂的", "这个标签到底有什么用", "这道题解答到最后会得到一个常数", "上节课后来没来得及讲完",
            "现在扫码支付已经非常普遍", "问卷调查人群主要是大学生", "他们去市场调查岗位需求", "一个小组至少几个人", "今天来了几位专家",
            "逐个点击这些链接", "年轻人都打卡这家店", "谁没来得及抄下来", "钱还没到账", "你扫一下商家的收款码", "二维码技术出来以后",
            "他被点名批评了三次", "绝对人数还在增加", "参会人数一下子就上去了", "热点人数统计", "这个概念名字起得不好", "财报数字不好看", "检查人大的提案",
            "这几个要点名词要背", "这节点名字叫什么", "有点名不副实", "看淡一点名利", "健康检查人数逐年增加", "马上报数学建模比赛了", "现在扫码技术非常普及", "顾客到店以后先扫码再点餐",
            "这个标签代码写在头部", "数字签名密码学里讲过", "纪念名单刻在石碑上", "审核人数不够", "我们点一名同学回答"
        ).forEach { assertFalse(it, CueClassifier.opensRollCall(it)) }
    }

    @Test
    fun announcementsInOtherWordsAre() {
        listOf(
            "我要点名了", "下面要点名了", "我们要点名了", "马上要点名了", "下课前要点名", "下面我们要点个名", "这节点名", "今天有点名啊",
            "点名表拿来我看一下", "查考勤快点", "查考勤没来的扣平时分", "这节课记考勤缺勤扣平时分", "签到表传一下", "大家在签到表上写名字", "我看一下签到情况", "签到最后五分钟", "还没签到过的抓紧", "现在扫二维码",
            "请扫二维码", "先扫二维码再上课", "开始扫码了啊快点", "手机拿出来扫一下屏幕上这个码", "二维码出来了扫一下扫一下", "雨课堂那个码扫一下快快快", "来大家扫个码",
            "现在打卡", "大家都打个卡", "我数一下人数", "把人数一下", "先查一下人", "咱们报个数", "人都来没来", "扫码啊", "开始扫码", "请扫码", "现在扫码", "扫码扫码", "检查一下人数", "马上报数", "到底来了几个喊到的吱一声", "抽查人数", "还缺几个人"
        ).forEach { assertTrue(it, CueClassifier.opensRollCall(it)) }
    }

    @Test
    fun lookingForSomebodyIsNotAnyTalkOfPeople() {
        listOf("来个人上黑板", "找个人回答", "请一位同学读一下", "随机抽一个同学", "我随机抽一个啊", "第三排那个穿灰衣服的", "每组派个代表", "对就是你", "就你了", "抽签到你了", "抽签到哪组哪组上来", "抽签到的同学上来", "我们点一名同学回答").forEach {
            assertTrue(it, RollCallPhrases.wantsSomeone(it))
        }
        listOf(
            "未来个人信息保护会越来越重要", "申请个人所得税退税", "从袋子里随机抽一个球", "矩阵第二排那个数是零", "各国都派代表参加了会议",
            "就你的理解来说这是什么", "这些焦点个人没有注意到", "长期以来个人储蓄率很高"
        ).forEach { assertFalse(it, RollCallPhrases.wantsSomeone(it)) }
    }

    @Test
    fun talkAboutWhoIsThereAsksForNoAnswer() {
        listOf(
            "李明华怎么没来", "请假了吗", "陈思远来了没有", "哪位是赵磊", "他人呢", "王浩然怎么不在啊", "李娜在不在", "为什么没来", "又迟到了",
            "李明华是不是请假了", "还有没有请假的", "请假的是谁", "他是不是又迟到了"
        ).forEach { assertTrue(it, CueClassifier.aboutAttendance(it)) }
        listOf(
            "为什么这里选C", "这个问题为什么没来得及讨论清楚呢", "利率为什么一直没到预期的水平", "陈思远细菌为什么让人生病",
            "人为什么会生病", "这个解在不在定义域内", "早退算不算旷课呢"
        ).forEach {
            assertFalse(it, CueClassifier.aboutAttendance(it))
        }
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
