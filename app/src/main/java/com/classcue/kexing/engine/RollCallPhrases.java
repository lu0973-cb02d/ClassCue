package com.classcue.kexing.engine;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Spoken ways a teacher starts a roll call or sign-in, or goes looking for someone to answer,
 * without naming anybody.
 *
 * <p>A phrase list cannot cover these: 点名 and 签到 are separable verbs, so teachers say 点个名,
 * 点一下名, 把名点了, 签个到. On sentences written by people who had not seen the rules, the list
 * alone recognized fewer than half of the roll-call openings.</p>
 *
 * <p>Input is normalized text: lower case, no punctuation or spaces.</p>
 */
final class RollCallPhrases {
    /** "一下", "个", "了"… between the two halves of a separable verb. */
    private static final String INFIX = "(?:一下|一个|一遍|一次|一点|下|个|了|完|过|着|上)?";

    // The verbs below are also the last character of many nouns, and a sentence has no spaces: 标签代码,
    // 调查人数, 概念名单. These say what may not stand before them. Checked with every pair of the 4,500
    // most common words of the ICU word list.
    private static final String CHECK = "(?<![调检审普侦排巡核])查";
    private static final String COMPARE = "(?<![绝反相面核针])对";
    private static final String VERIFY = "(?<![审考])核";
    private static final String READ_OUT = "(?<![概理信观纪悬想残留怀])念";

    /** 点 as a verb, not the end of 重点, 地点, 节点, 观点… */
    private static final String POINT = "(?<![重热地观景特优缺难焦站起终网节结顶端拐交论弱疑亮卖痛])点";

    /**
     * 点名 inside other words: 重点名词, 地点名称, 节点名字, 有点名气; and being named: 点名批评, 点名道姓. 要 is no
     * reason to doubt it: "下面要点名了" is the most ordinary announcement there is.
     */
    private static final Pattern ROLL_CALL_WORD = Pattern.compile(
            POINT + INFIX + "(?:你们的?|大家的?|咱们的?)?名(?![词称额气义著校牌片言胜利声堂目望古]|不副|批评|道姓|表扬|通报|次[数第])"
                    + "|(?:这|下|本)节点名(?![称字是叫为])");

    /** 标签到底, 签到底…; the list of who signed in is only talked about, the sheet is passed around. */
    private static final Pattern SIGN_IN_WORD = Pattern.compile("(?<![标书便竹抽])签" + INFIX + "到(?!底|记录|率|数据)");

    private static final Pattern ATTENDANCE_WORD = Pattern.compile("(?<![参思高中])考" + INFIX + "勤(?!奋|劳)");

    /** 回答到这里, 解答到最后… */
    private static final Pattern ANSWER_PRESENT_WORD = Pattern.compile("(?<![回解问作抢应对])答(?:一声)?到(?!点子|位|这|那|底|最|第|一半|哪)");

    /** "我点一下" at the end of a sentence is a roll call, unless the teacher is using a computer. */
    private static final Pattern POINT_AT_THE_END = Pattern.compile(
            "(?:我|现在|开始)(?:就|先|再|来|得|要|还得|还要|还是)?点(?:一下|一哈|一点|一遍|一次|了)(?:啊|吧|哈|哦|呀)*$");
    private static final Pattern CLICKING = Pattern.compile(
            "按钮|按键|菜单|鼠标|光标|图标|链接|运行|保存|确定|确认|左键|右键|窗口|选项|文件|网页|页面|播放|刷新|视频|屏幕|这里|这儿|这个|那个|它");

    /** Statements about how attendance is graded mention the same words without starting anything. */
    private static final Pattern GRADING = Pattern.compile("平时分|平时成绩|总评|期末成绩|百分之");
    private static final Pattern STARTING_NOW = Pattern.compile("现在|开始|今天|先|下面|来了|抽查|[查记做打]考勤|考勤[了啊]");

    /** After 扫码, everything that people do with a code outside of a classroom. */
    private static final String NOT_FOR_SHOPPING = "(?!支付|付|点|登录|关注|购|下单|枪|器|率|的|乘|坐|骑|结|技术|进站|出站|功能|系统|查|取|领|借|租"
            + "|开|后|以后|之后|就[能可]|再[点付取买吃骑坐])";

    private static final Pattern OPENING = Pattern.compile(String.join("|",
            "把名(?:先|都)?点",
            "点(?:个|一下|一个|下|一)到(?![底为这那第处一半])|(?:开始|先)点到(?![底为这那第处一半])|把到点",
            "(?:先别急着.{0,6}|还是)点(?:一下|一遍|一次)(?:啊|吧|哈)*$",
            // Counting heads.
            "(?:(?<![参指点多复总次少倍系函代分整负正对常岁基约件回])数|清点|" + POINT + "|核对|" + VERIFY + "|" + COMPARE + "|统计(?=一|下))"
                    + "(?:一下|一数|一点|一对|一遍|下|个)?(?:一下)?(?:人数|人头)(?!的|是|为|占|多|少|比|超|不)",
            "(?:数一数|数一下|数数).{0,4}人|(?:把|来|的)人数一(?:下|数)(?!子)|人(?!数).{1,8}(?:数一数|数一下)(?!子)",
            "(?:过|数|点)(?:一|了)?(?:遍|下|哈)人头|把人头|检查(?:一下|下)人数|检查人数(?:了|啊|吧|哈)*$",
            "数(?:一下|一数|一哈|数|下)看?.{0,8}(?:到|来|坐)了(?:几|多少|好多)",
            "(?:到底|今天|现在|一共|总共)(?:到|来|坐)了(?:几|多少|好多)(?:个|位)?(?:人(?!物|家|士|才)|同学|$)|到底来了几个",
            "应到.{0,10}(?:实到|到了|来了)|实到(?:了)?(?:多少|几|好多)",
            CHECK + "(?:(?:一下|一次|个)?(?:岗(?![位亭哨])|人数|人头|到课|出勤|缺勤)|(?:一下)?人(?:了|啊|吧|哈|$))",
            "人(?:都)?(?:来|到)?齐(?:了)?(?:没有|没|吗)|到底来了多少|来了多少人|多少人没?来",
            "(?:谁|哪个|哪位|哪些人|哪些同学|哪几个|有几个|几个)(?:今天|又|还|是)?(?:没来(?!得|过)|没到(?![位账期点时达手底齐])|缺席|逃课|旷课|溜了)",
            "(?:都|人|到底|今天)来没来(?!得|过)|(?:缺|(?<![至最减不多])少)了?(?:几个|几位|多少)(?:人|同学|$)",
            "(?:到课|出勤)(?:情况|人数)?.{0,3}(?:登记|记一|查一|统计一)|(?:登记|统计|查)(?:一下|下)?(?:到课|出勤)",
            // Going through the list of names.
            "(?:(?<![通经超不])过|核对|" + COMPARE + "|" + VERIFY + "|" + READ_OUT + "|" + CHECK + ")(?:一下|一对|一遍|下)?名单|花名册|(?:对|看|传)(?:一下|下)?座位表|座位表.{0,3}(?:对|传)",
            "(?:叫|" + READ_OUT + "|喊)(?:一下|下)?(?:你们的?|大家的?)?名字(?!是|叫|的(?:由来|意思))",
            "(?:念|叫|点|喊)到(?:名字?)?的(?:同学)?.{0,3}(?:答|喊|说|举|吱|应|起|站)|(?:念|叫|点)到(?:哪个|谁).{0,6}(?:答|喊|说|举|应)",
            "(?:挨个|逐个|一个一个)(?:儿|地|来)?(?:念|点(?![击开亮选])|叫|喊)(?!书|课文|单词|字)|从头往下(?:念|点|叫)|名单.{0,12}(?:对一对|对一下|对一遍|念一)",
            "马上报数(?![据字值量学组列码目])|(?<![日汇上申周月海填预通晚情时公年季早财电])报(?:一下|个)?(?:数|学号)(?![据字值量学组列码目])|按(?:学号|名单|花名册)(?:顺序)?.{0,4}(?:报|念|点|叫|来啊|来哈)",
            // Sign-in through an app.
            "扫(?:一下|一扫|个|下)?(?:二维)?码.{0,6}(?:签|打卡|考勤)|(?:签到|打卡|考勤|雨课堂|学习通).{0,8}码",
            "(?:大家|同学们|你们|手机|赶紧|快点?|抓紧|来).{0,6}扫(?:一下|一扫|个|下)?(?:二维)?码" + NOT_FOR_SHOPPING,
            "(?:^|现在|开始|请|先|都)扫(?:一下|个)?(?:二维)?码" + NOT_FOR_SHOPPING,
            "扫(?:一下|一扫|下)(?!.{0,8}(?:收款|付款|商家|商品|条形)).{0,8}码(?!支付|付|点|登录|关注)",
            "二维码.{0,6}(?:扫一下|扫一扫|赶紧扫|现在扫|快扫|扫了|投)|二维码(?:出来了|刷新了|在屏幕上|在大屏)",
            "(?:先|现在|赶紧|快点?)打(?:个|一下)?卡(?![点地景拍机墙这那])|都打(?:个|一下)卡",
            "(?:学习通|雨课堂|超星|智慧树|钉钉).{0,10}(?:签|打卡|扫)",
            "代(?:签|点名|答到)的"
    ));

    /** Asking for somebody: usually followed by a name, so it is worth looking up already. */
    private static final Pattern WANTS_SOMEONE = Pattern.compile(String.join("|",
            "(?:找|请|叫|" + POINT + "|抽|挑)(?:一下|随便|随机)?(?:一|两|几)?(?:个|位|名)(?:同学|学生|男生|女生)",
            "(?:(?<![寻查])找|叫|" + POINT + "|抽|挑|(?<![申邀聘])请)(?:一下|随便|随机)?(?:一|两|几)?(?:个|位)人(?![员口物类数信隐所发成主观账的简能])",
            "(?:随便|随机)(?:抽|点|叫|找|挑)(?:一|几)?(?:个|位)(?:同学|人(?![员口物类数])|学号|来|起来|上来|回答|啊|吧|了|$)",
            "(?:上来|(?<![未后本原将从往近以带看])来)(?:一|两|几)?个人(?![员口物类数信隐所发成主观账的简能])",
            "(?:我|那我)(?:可)?(?:就|要)(?:点人|叫人|抽了|点学号|点名)",
            "没(?:有)?人(?:回答|举手|说|自告奋勇).{0,6}(?:点|抽|叫)",
            "(?:最后|第[一二三四五六七八九十]|前|后)(?:一|几|两)?排.{0,10}(?:同学|男生|女生|那个(?=同学|男|女|人|穿|戴|你|$)|那位|你(?!们|看))",
            "(?:靠[窗门墙]|戴眼镜|穿[^，]{1,5}衣服).{0,6}(?:同学|男生|女生|那个|那位|你)",
            "^(?:对|好|来|嗯|你)*就(?:是)?你(?:了|吧|来|说|上|别|啊|$)",
            "派(?:一)?个?代表(?:上来|上台|说|讲|回答|发言|汇报|展示|来|起来)|(?:每组|小组|这组|哪组|一组)派(?:一)?个?代表",
            "学号(?:尾数|最后).{0,8}(?:站|起来|回答|来)",
            "抽签到(?:哪|谁|你|的(?:同学|人|上|来)|.{0,2}[组号位])"
    ));

    private static final String THE_END = "(?:了|吗|呢|啊|吧|呀|哈|$)";
    private static final Pattern WHO_IS_THERE = Pattern.compile(
            "没来(?:上课|" + THE_END + ")|没到" + THE_END + "|来了(?:没|吗)|来没来|到了(?:没|吗)(?:有|$)|到没到" + THE_END
                    + "|在不在(?:这|教室|" + THE_END + ")|(?:怎么|又|还|人)不在" + THE_END + "|人呢$|没人应|哪位是"
                    + "|(?:请假|迟到|早退|旷课|逃课|生病)(?:了|吗|$)|假条"
                    + "|(?:请假|迟到|早退|旷课|没来|没到)的(?:是|有|同学|人|举手|呢|吗|$)");
    /** 迟到 and 生病 can be the subject of the lesson, too; then something else is asked about them. */
    private static final Pattern ASKS_MORE = Pattern.compile("为什么(?!没来|没到|不在)|(?<!为)什么(?!时候来)|如何|算不算|是不是(?!请假|迟到|早退|旷课|没来|没到|生病|又)|哪些|哪种|区别");
    /** Longer sentences say more than that somebody is missing. */
    private static final int WHO_IS_THERE_LENGTH = 14;

    /** Built-in call cues that also occur across other words: 标签到底, 对应到, 其实到底, 存在吗, 下一位数. */
    private static final Map<String, Pattern> CUES_IN_OTHER_WORDS = Map.of(
            "点名", ROLL_CALL_WORD,
            "签到", SIGN_IN_WORD,
            "考勤", ATTENDANCE_WORD,
            "答到", ANSWER_PRESENT_WORD,
            "应到", Pattern.compile("(?<![对响反感相供回适])应到(?!底)"),
            "实到", Pattern.compile("(?<![落现其切真确诚事])实到(?!底|处)"),
            "报到", Pattern.compile("(?<![汇情通播])报到(?!底)"),
            "在吗", Pattern.compile("(?<![存现实内])在吗"),
            "下一位", Pattern.compile("下一位(?!数|二进制|小数|整数)"));

    private RollCallPhrases() {}

    /** Whether [text] contains one of the built-in expressions for calling on somebody. */
    static boolean containsCallCue(String text) {
        for (String cue : ClassroomCueLexicon.CALL_CUES) {
            Pattern word = CUES_IN_OTHER_WORDS.get(cue);
            if (word == null ? text.contains(cue) : word.matcher(text).find()) return true;
        }
        return false;
    }

    /** Small talk of a roll call: "李明华怎么没来", "请假了吗". It asks, but not for an answer in class. */
    static boolean aboutAttendance(String text) {
        return text.length() <= WHO_IS_THERE_LENGTH && WHO_IS_THERE.matcher(text).find()
                && !ASKS_MORE.matcher(text).find();
    }

    /** The teacher is starting a roll call, a sign-in or a head count. */
    static boolean opensRollCall(String text) {
        boolean word = ROLL_CALL_WORD.matcher(text).find()
                || SIGN_IN_WORD.matcher(text).find()
                || ATTENDANCE_WORD.matcher(text).find()
                || ANSWER_PRESENT_WORD.matcher(text).find()
                || OPENING.matcher(text).find()
                || (POINT_AT_THE_END.matcher(text).find() && !CLICKING.matcher(text).find());
        return word && !(GRADING.matcher(text).find() && !STARTING_NOW.matcher(text).find());
    }

    /** The teacher wants some student to answer or come up, without a name. */
    static boolean wantsSomeone(String text) {
        return WANTS_SOMEONE.matcher(text).find();
    }

    /**
     * Whether [text] really contains the strong keyword [keyword]. The built-in words are matched
     * with the patterns above, so 重点名词 or 回答到这里 do not count; anything the student typed
     * themselves is a plain substring.
     */
    static boolean containsKeyword(String text, String keyword) {
        switch (keyword) {
            case "点名":
                return ROLL_CALL_WORD.matcher(text).find();
            case "签到":
                return SIGN_IN_WORD.matcher(text).find();
            case "考勤":
                return ATTENDANCE_WORD.matcher(text).find()
                        && !(GRADING.matcher(text).find() && !STARTING_NOW.matcher(text).find());
            case "答到":
                return ANSWER_PRESENT_WORD.matcher(text).find();
            default:
                return text.contains(keyword);
        }
    }
}
