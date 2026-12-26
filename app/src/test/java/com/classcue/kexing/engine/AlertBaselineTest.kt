package com.classcue.kexing.engine

import com.classcue.kexing.engine.AlertBaseline.Companion.BLANK
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.DetectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Holds the alert rules against what they said before, sentence by sentence.
 *
 * The other tests check what somebody thought of. Before 0.3.3 all of them passed while a stricter pattern
 * had silenced "下面要点名了", the most ordinary announcement there is; only running the old rules next to
 * the new ones showed it. The files in `alert-baseline/` hold that comparison: the results for every
 * sentence that the lists below can form, for sentences reviewers wrote by hand, for the corpora, and for
 * short exchanges.
 *
 * Any difference fails. When it is wanted, `-PupdateAlertBaseline` records it, and the diff of the files
 * shows the reviewer what the change does. CONTRIBUTING.md says how.
 */
class AlertBaselineTest {

    @Test
    fun announcements() = check(
        file = "announcements.tsv",
        head = """
            宣布点名、签到。～ 换成第一行列出的开头。灵敏度是默认的 3。
            "/" 前是默认的强提醒词，后是清空强提醒词，两种一样时只写一个。
        """,
        rows = ANNOUNCEMENTS.flatMap { phrase -> AFTER_ANNOUNCEMENT.map { "$BLANK$phrase$it" } }.distinct(),
        fillers = BEFORE_ANNOUNCEMENT,
        settings = { listOf(STUDENT, STUDENT.copy(customKeywords = emptyList())) },
        levels = listOf(DEFAULT_LEVEL)
    )

    @Test
    fun calls() = check(
        file = "calls.tsv",
        head = """
            叫名字。～ 换成第一行列出的写法；括号里是手机主人的名字，没写的是陈思远。
            结果的 5 个字符对应灵敏度 1～5；"/" 前是没填称呼，后是填了称呼，两种一样时只写一个。
        """,
        rows = BEFORE_NAME.flatMap { before -> AFTER_NAME.map { before to it } }
            // Every beginning and every end, but only the telling ones with each other.
            .filter { (before, after) -> before in TELLING_BEFORE || after in TELLING_AFTER }
            .map { (before, after) -> "$before$BLANK$after" }.distinct(),
        fillers = NAMES,
        settings = ::owners
    )

    /** Like [phrases], with a name in every sentence. */
    @Test
    fun namedPhrases() = check(
        file = "named-phrases.tsv",
        head = """
            手写的句子，都带名字。要加新句子，在末尾添一行，只写句子，名字写成 ～；怎么加见 CONTRIBUTING.md。
            ～ 换成第一行列出的写法；括号里是手机主人的名字，没写的是陈思远。
            结果的 5 个字符对应灵敏度 1～5；"/" 前是没填称呼，后是填了称呼，两种一样时只写一个。
        """,
        rows = recorded("named-phrases.tsv").sentences.toList(),
        fillers = listOf("陈思远", "沉思远", "思远", "思源", "理想(李想)"),
        settings = ::owners,
        all = true
    )

    @Test
    fun keywords() = check(
        file = "keywords.tsv",
        head = """
            默认强提醒词出现在各种句子里。～ 换成第一行列出的强提醒词。
            结果的 5 个字符对应灵敏度 1～5。
        """,
        rows = AROUND_KEYWORD,
        fillers = AppSettings.DEFAULT_STRONG_KEYWORDS,
        settings = { listOf(STUDENT) }
    )

    /** The sentences are in the file itself; one that is only a sentence fails until it has a result. */
    @Test
    fun phrases() = check(
        file = "phrases.tsv",
        head = """
            手写的句子，不论有没有名字。要加新句子，在末尾添一行，只写句子；怎么加见 CONTRIBUTING.md。
            结果的 5 个字符对应灵敏度 1～5；用 "/" 分开的依次是没填称呼、填了称呼、清空强提醒词，都一样时只写一个。
        """,
        rows = recorded("phrases.tsv").sentences.toList(),
        settings = { EVERYBODY },
        all = true
    )

    @Test
    fun corpora() = check(
        file = "corpora.tsv",
        head = """
            cue-corpus 里会提醒的句子；没列出来的都不提醒。叫到本人的句子里，～ 换成第一行列出的写法。
            结果的 5 个字符对应灵敏度 1～5；用 "/" 分开的依次是没填称呼、填了称呼、清空强提醒词，都一样时只写一个。
        """,
        rows = CORPORA.flatMap { corpus ->
            requireNotNull(resource("cue-corpus/$corpus")) { corpus }.lines().filter { it.isNotBlank() && !it.startsWith("#") }
                .map { it.split('\t')[1].replace("陈思远", BLANK) }
        }.distinct(),
        fillers = SPELLINGS,
        settings = { EVERYBODY }
    )

    /** The settings can also limit alerts to roll calls and questions to the student, or to roll calls. */
    @Test
    fun narrowerModes() = check(
        file = "modes.tsv",
        head = """
            两个手写文件里的句子，提醒范围不是“全部”时会提醒的；没列出来的都不提醒。灵敏度是默认的 3。
            带名字的句子里，～ 换成第一行列出的写法。"/" 前是“只提醒点名和明确问我”，后是“只提醒点名”，两种一样时只写一个。
        """,
        rows = (recorded("phrases.tsv").sentences + recorded("named-phrases.tsv").sentences).toList(),
        fillers = listOf("陈思远", "沉思远"),
        settings = { listOf(DetectionMode.NAMED_ONLY, DetectionMode.ROLL_CALL_ONLY).map { STUDENT.copy(detectionMode = it) } },
        levels = listOf(DEFAULT_LEVEL)
    )

    /** What was said before decides, too: repeats stay quiet, and a name after a question means an answer. */
    @Test
    fun conversations() = check(
        file = "conversations.tsv",
        head = """
            连着说的三句话，记的是第三句的结果。～ 换成第一行列出的第一句。灵敏度是默认的 3。
            结果的 3 个字符对应每句间隔 4、12、30 秒。
        """,
        rows = SAID.flatMap { second -> SAID.map { third -> "$BLANK$THEN$second$THEN$third" } },
        fillers = listOf("") + SAID,
        settings = { listOf(STUDENT.copy(aliases = listOf("思远"))) },
        levels = listOf(DEFAULT_LEVEL),
        judge = { sentence, settings ->
            GAPS_MS.map { gap ->
                val engine = CueEngine(sounds.get())
                sentence.split(THEN).filter { it.isNotEmpty() }
                    .mapIndexed { i, line -> engine.onFinal(line, START_MS + i * gap, settings.single()).alert?.result }.last()
            }
        }
    )

    @Test
    fun aLostAlertIsReportedFirst() {
        val fillers = listOf("", "要", "再")
        val old = AlertBaseline(
            fillers,
            mapOf("～点名" to listOf("点点点强", "点点点强", "--点强"), "～" to listOf("---", "班叫叫中强强", "---"), "～念" to listOf("---", "---", "--点强"))
        )
        val read = AlertBaseline.parse(old.toText("一\n二", all = false))
        assertEquals(emptyList<Any>(), old.changesSince(read))
        assertEquals(setOf("～点名", "～", "～念"), read.sentences)

        val new = AlertBaseline(
            fillers,
            mapOf("～点名" to listOf("叫点点强", "点点点强/--点强", "--点强"), "～" to listOf("---", "班叫叫中中强", "---"), "～念" to listOf("---", "--班弱", "--点强"))
        )
        val changes = new.changesSince(read)
        assertEquals(listOf("点名", "要点名", "要", "要念"), changes.map { it.sentence })
        assertEquals(listOf("要点名"), changes.filter { it.lost }.map { it.sentence })
        assertEquals(listOf("要"), changes.filter { it.weaker }.map { it.sentence })
        assertEquals(listOf("要念"), changes.filter { it.gained }.map { it.sentence })
        val report = AlertBaseline.report(changes)
        assertTrue(report, report.trim().startsWith("不再提醒") && "点点点强 → 点点点强/--点强  要点名" in report)
    }

    @Test
    fun aSentenceThatNobodyJudgedIsReported() {
        val old = AlertBaseline.parse("\uFEFF# 说明\r\n～ 换成\t陈思远、理想(李想)\r\n～\t叫强\t-=理想(李想)\r\n～你来\t叫强\r\n好～\t-\r\n～在吗\r\n")
        assertEquals(setOf("～", "～你来", "好～", "～在吗"), old.sentences)
        // "～你来" has left the lists, "好～" too but never alerted, and "～在吗" was added without a result.
        val new = AlertBaseline(listOf("陈思远", "理想(李想)"), mapOf("～" to listOf("叫强", "-"), "～在吗" to listOf("叫强", "-")))
        assertEquals(
            listOf("陈思远在吗 null 叫强", "理想在吗(李想) null -", "陈思远你来 叫强 null", "理想你来(李想) 叫强 null"),
            new.changesSince(old).map { "${it.sentence} ${it.was} ${it.now}" }
        )
    }

    /** Edited by hand or merged wrongly, a file must not pass for the same as before. */
    @Test
    fun aDamagedFileIsNotTakenForTheSame() {
        assertThrows(IllegalArgumentException::class.java) { AlertBaseline.parse("点名\t点强\n点名") }
        for (damaged in listOf("点点点点强", "点点点点点", "点点点点点强中", "点点点点点强/", "点点点点点强/点点点强", "强")) {
            val old = AlertBaseline.parse("点名\t$damaged\n")
            val new = AlertBaseline(listOf(""), mapOf("点名" to listOf("点点点点点强")))
            assertThrows(damaged, IllegalArgumentException::class.java) { new.changesSince(old) }
        }
    }

    /** The phone of the person in brackets, once without and once with forms of address. */
    private fun owners(filler: String): List<AppSettings> {
        val name = filler.substringAfter('(', "陈思远)").dropLast(1)
        return listOf(STUDENT.copy(displayName = name), STUDENT.copy(displayName = name, aliases = ALIASES.getValue(name)))
    }

    private fun check(
        file: String,
        head: String,
        rows: List<String>,
        fillers: List<String> = listOf(""),
        settings: (String) -> List<AppSettings>,
        levels: List<Int> = (1..5).toList(),
        all: Boolean = false,
        judge: (String, List<CueEngine.Settings>) -> List<CueResult?> = { sentence, each ->
            each.map { CueEngine(sounds.get()).onFinal(sentence, START_MS, it).alert?.result }
        }
    ) {
        check(rows.isNotEmpty()) { "$file 里没有句子" }
        val phones = fillers.map { filler ->
            settings(filler).map { student -> levels.map { CueEngine.Settings.from(student.copy(sensitivity = it)) } }
        }
        fun result(sentence: String, filler: Int): String {
            val each = phones[filler].map { AlertBaseline.write(judge(sentence, it)) }
            return if (each.distinct().size == 1) each[0] else each.joinToString("/")
        }
        val results = pool.invokeAll(rows.map { row ->
            Callable {
                if (BLANK in row) fillers.mapIndexed { i, filler -> result(row.replace(BLANK, AlertBaseline.spoken(filler)), i) }
                else result(row, 0).let { same -> fillers.map { same } }
            }
        }).map { it.get() }
        val now = AlertBaseline(fillers, rows.zip(results).toMap(LinkedHashMap()))
        if (updatedFiles != null) {
            File(updatedFiles, file).writeText(now.toText(HEAD.trimIndent().trim() + "\n" + head.trimIndent().trim(), all))
            return
        }
        val changes = now.changesSince(recorded(file))
        val report = File("build/reports/alert-baseline/${file.removeSuffix(".tsv")}.txt")
        report.parentFile?.mkdirs()
        report.writeText(AlertBaseline.report(changes, everything = true).ifEmpty { "和基线相同\n" })
        if (changes.isNotEmpty()) {
            throw AssertionError(
                "提醒结果和基线不同：$file 里有 ${changes.size} 句（共查 ${rows.size * fillers.size} 句）；结果的读法写在这个文件开头\n" +
                    AlertBaseline.report(changes) +
                    "\n全部句子：${report.absolutePath}\n每一类都确认是有意的，才更新基线，办法见 CONTRIBUTING.md「改提醒规则」。"
            )
        }
    }

    private fun recorded(file: String): AlertBaseline {
        val text = resource("alert-baseline/$file")
        check(text != null || updatedFiles != null) { "基线文件 $file 不见了" }
        return AlertBaseline.parse(text.orEmpty())
    }

    /** Where to write the results instead of comparing them; set by `-PupdateAlertBaseline`. */
    private val updatedFiles: String? = System.getProperty("classcue.alertBaselineDir")

    private fun resource(path: String): String? =
        javaClass.getResourceAsStream("/$path")?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }

    companion object {
        /**
         * One sentence is judged with many settings, and most of the time goes into how it sounds, so every
         * question about that is answered once. A proxy cannot forget a method that the interface gets later.
         */
        private val sounds = ThreadLocal.withInitial {
            val matcher = icuNameMatcher()
            val known = HashMap<List<Any?>, Any?>()
            val type = CueClassifier.NameSoundMatcher::class.java
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                if (known.size > 5_000) known.clear()
                known.getOrPut(listOf(method, *args)) { method.invoke(matcher, *args) }
            } as CueClassifier.NameSoundMatcher
        }
        /** Kept for all tests of this class: every thread has to load the pinyin tables first. */
        private val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(2, 8)) { work ->
            Thread(work).apply { isDaemon = true }
        }
        private const val START_MS = 1_000_000L
        private const val DEFAULT_LEVEL = 3
        private val GAPS_MS = listOf(4_000L, 12_000L, 30_000L)
        private const val THEN = " → "

        private const val HEAD = """
            由 AlertBaselineTest 生成，不要手改结果；更新办法见 CONTRIBUTING.md「改提醒规则」。
            每行：句子、多数写法的结果、例外（结果=哪些写法）。点=宣布点名签到，猜=没说到规则认识的话、模型按整句判断像在点名，叫=叫到你，问=向你提问，班=问全班，-=不提醒。
            结果末尾是震动的强弱：强=震三下，中=震两下，弱=轻震两下；各次不一样时按顺序各写一个。
        """

        private val STUDENT = AppSettings(displayName = "陈思远", studentId = "2023110482")
        private val ALIASES = mapOf("陈思远" to listOf("思远", "小陈"), "张伟" to listOf("小张"), "李想" to listOf("想想"), "欧阳思远" to listOf("思远"))
        private val EVERYBODY = listOf(STUDENT, STUDENT.copy(aliases = listOf("思远", "小陈")), STUDENT.copy(customKeywords = emptyList()))

        private fun list(text: String) = text.trimIndent().replace("\n", "").split('、').map { if (it == "（无）") "" else it }

        private val ANNOUNCEMENTS = list(
            """
            点名、点个名、点一下名、点下名、点一次名、点名了、签到、签个到、签一下到、签到了、考勤、考个勤、查考勤、查一下考勤、答到、
            点名册、点名表、签到表、签到码、扫码签到、点名签到、清点人数、数一下人数、点到、报到、报数、点人数、
            念名单、念一下名字、花名册、报学号、扫一下码、打个卡
            """
        )
        private val AFTER_ANNOUNCEMENT = list(
            """
            （无）、了、啊、吧、哈、了啊、一下、传一下、拿来、在这里、呢、的同学、没有、不到算旷课、完再上课、五分钟、抓紧、快点、情况、
            的时候别说话、点到的举手、先坐好、大家安静、扣平时分、占百分之十、计入平时成绩
            """
        )
        /** What stands right before the verb decides, so every one of these ends differently. */
        private val BEFORE_ANNOUNCEMENT = list("（无）、我们、下面、同学们").flatMap { who ->
            list("（无）、要、来、先、就、再、开始、准备、得、会、该、可以、马上、必须").map { who + it }
        } + list("我、现在、今天、下课前、这节课、还、还要、随机、班长、可能要、一会儿")

        private val NAMES = list(
            """
            陈思远、沉思远、陈思源、岑思远、陈陈思远、思远、思源、小陈、小程、王思远、李明华、二零二三一一零四八二、
            张伟(张伟)、章伟(张伟)、李想(李想)、理想(李想)、欧阳思源(欧阳思远)
            """
        )
        private val BEFORE_NAME = list(
            """
            （无）、嗯、好、来、那、下一个、下一位、请、有请、叫一下、后面那个、刚才、是不是、让、问一下、昨天、我看看、接着、然后、这道题、
            这个问题、你说呢、不错、对、就、还有、最后一个、张伟到了好、同学们安静、第三排的、靠窗的
            """
        )
        private val AFTER_NAME = list(
            """
            （无）、啊、同学、来了没有、来了吗、到了没、在吗、在不在、人呢、没来、怎么没来、为什么没来、请假了、你来回答、你来说一下、回答一下、
            上来、起立、站起来、你觉得呢、别睡了、把手机收起来、听见没有、什么意思、的作业呢、你迟到了、生病了吗、讲一下这道题、说说为什么、
            你们组谁来、和李明、你先坐下、同学们安静一下、下课来找我、是哪位、签到了没、点到了没、在哪、现在在吗、你对应到哪个、的思路是什么、
            同学你说、是不是请假了、没到、到前面来、你读一下、这题选什么
            """
        )
        private val TELLING_BEFORE = list("（无）、好、下一个、请、让、这道题、你说呢、第三排的")
        private val TELLING_AFTER = list("（无）、来了没有、为什么没来、你来回答、的作业呢、的思路是什么、这题选什么、同学们安静一下")

        private val AROUND_KEYWORD = list(
            """
            ～、～了、～啊、好～、那～吧、我们～、大家～、现在～、下面～、同学们～、注意～、马上～、一会儿～、～一下、～的同学、还没～的、记得～、先～、别忘了～、
            ～完了、重点～、～到最后、这个～、要～、不～、平时分看～、期末成绩包括～、没～的下课找我、～开始了、～结束了、快点～、今天的～、～呢、～吗、抓紧～、
            赶紧～、老师要～、～情况、～记录、～表、到底～、～到底
            """
        )

        private val CORPORA = listOf("sentences.tsv", "blind-a.tsv", "blind-b.tsv", "blind-c.tsv", "blind-d.tsv", "blind-f.tsv")
        private val SPELLINGS = listOf("陈思远", "沉思远", "陈思源", "沉四元")

        private val SAID = list(
            """
            陈思远、思远、陈思远你来回答一下、思远你说说看、陈思远来了没有、陈思远为什么没来、下面点名、我们先点个名、大家签到、李明华、李明华你来回答、
            李明华怎么没来、到、这道题为什么选C、谁来回答一下、你来说一下为什么、你怎么看、有没有人知道、我们接着往下讲、好、请坐你说得很好、那为什么不选B呢
            """
        )
    }
}
