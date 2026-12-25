package com.classcue.kexing.engine;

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
    private static final String INFIX = "(?:一下|一个|一遍|一次|一点|一|下|个|了|完|过|着|上)?";

    /** 点名 inside other words: 重点名词, 地点名称, 热点名单, 点名额… */
    private static final Pattern ROLL_CALL_WORD = Pattern.compile(
            "(?<![重热地观景特优缺难要焦站起终网])点" + INFIX + "(?:你们的?|大家的?|咱们的?)?名(?![词称额气义著校牌片言胜利次声])");

    private static final Pattern SIGN_IN_WORD = Pattern.compile("签" + INFIX + "到(?!记录|表|率|情况|数据|过)");

    private static final Pattern ATTENDANCE_WORD = Pattern.compile("考" + INFIX + "勤(?!奋|劳|快)");

    /** "回答到这里" is not 答到. */
    private static final Pattern ANSWER_PRESENT_WORD = Pattern.compile("(?<!回)答(?:一声)?到(?!点子|位|这|那)");

    /** "我点一下" at the end of a sentence is a roll call, unless the teacher is using a computer. */
    private static final Pattern POINT_AT_THE_END = Pattern.compile(
            "(?:我|现在|开始)(?:就|先|再|来|得|要|还得|还要|还是)?点(?:一下|一哈|一点|一遍|一次|了)(?:啊|吧|哈|哦|呀)*$");
    private static final Pattern CLICKING = Pattern.compile(
            "按钮|按键|菜单|鼠标|光标|图标|链接|运行|保存|确定|确认|左键|右键|窗口|选项|文件|网页|页面|播放|刷新|视频|屏幕|这里|这儿|这个|那个|它");

    /** Statements about how attendance is graded mention the same words without starting anything. */
    private static final Pattern GRADING = Pattern.compile("平时分|平时成绩|总评|期末成绩|百分之");
    private static final Pattern STARTING_NOW = Pattern.compile("现在|开始|今天|先|下面|来了|抽查");

    private static final Pattern OPENING = Pattern.compile(String.join("|",
            "把名(?:先|都)?点",
            "点(?:个|一下|一个|下|一)到(?![底为这那第处一半])|(?:开始|先)点到(?![底为这那第处一半])|把到点",
            "(?:先别急着.{0,6}|还是)点(?:一下|一遍|一次)(?:啊|吧|哈)*$",
            // Counting heads.
            "(?:数|清点|点|核对|核|对|统计)(?:一下|一数|一点|一对|一遍|下|个)?(?:一下)?(?:人数|人头)",
            "(?:数一数|数一下|数数).{0,4}人|人.{0,8}(?:数一数|数一下)|(?:过|数|点)(?:一|了)?(?:遍|下|哈)人头|把人头",
            "数(?:一下|一数|一哈|数|下)看?.{0,8}(?:到|来|坐)了(?:几|多少|好多)|(?:到底|今天|现在|一共|总共)(?:到|来|坐)了(?:几|多少|好多)(?:个|位|人)",
            "应到.{0,10}(?:实到|到了|来了)|实到(?:了)?(?:多少|几|好多)",
            "(?:查|再查)(?:一下|一次|个)?(?:岗|人数?(?![类民口才家物体生格权均力员工])|到课|出勤|缺勤)",
            "人(?:都)?(?:来|到)?齐(?:了)?(?:没有|没|吗)|到底来了多少|来了多少人|多少人没?来",
            "(?:谁|哪个|哪位|哪些人|哪些同学|哪几个|有几个|几个)(?:今天|又|还|是)?(?:没来|没到|缺席|逃课|旷课|溜了)|来没来|(?:缺|少)了?(?:几个|几位|多少)(?:人|同学|$)",
            "(?:到课|出勤)(?:情况|人数)?.{0,3}(?:登记|记一|查一|统计一)|(?:登记|统计|查)(?:一下|下)?(?:到课|出勤)",
            // Going through the list of names.
            "(?:过|对|核对|核|念|查)(?:一下|一对|一遍|下)?名单|花名册|(?:对|看|传)(?:一下|下)?座位表|座位表.{0,3}(?:对|传)",
            "(?:叫|念|喊)(?:一下|下)?(?:你们的?|大家的?)?名字(?!是|叫|的(?:由来|意思))",
            "(?:念|叫|点|喊)到(?:名字?)?的(?:同学)?.{0,3}(?:答|喊|说|举|吱|应|起|站)|(?:念|叫|点)到(?:哪个|谁).{0,6}(?:答|喊|说|举|应)",
            "(?:挨个|逐个|一个一个)(?:儿|地|来)?(?:念|点|叫|喊)(?!书|课文|单词|字)|从头往下(?:念|点|叫)|名单.{0,12}(?:对一对|对一下|对一遍|念一)",
            "报(?:一下|个)?(?:数|学号)(?!据|字|值|量|学|组|列)|按(?:学号|名单|花名册)(?:顺序)?.{0,4}(?:报|念|点|叫|来啊|来哈)",
            // Sign-in through an app.
            "扫(?:一下|一扫|个|下)?(?:二维)?码.{0,6}签|扫码|扫(?:一下|一扫|下).{0,8}码|二维码.{0,8}(?:扫|出来|屏幕)|签到码",
            "(?:先|现在|赶紧|快点?|都)打(?:个|一下)?卡(?![点地景拍机墙])",
            "(?:学习通|雨课堂|超星|智慧树|钉钉).{0,10}(?:签|打卡|扫)",
            "代(?:签|点名|答到)的"
    ));

    /** Asking for somebody: usually followed by a name, so it is worth looking up already. */
    private static final Pattern WANTS_SOMEONE = Pattern.compile(String.join("|",
            "(?:找|请|叫|点|抽|挑)(?:一下|随便|随机)?(?:一|两|几)?(?:个|位)(?:同学|人|男生|女生)",
            "(?:随便|随机)(?:抽|点|叫|找|挑)(?:一|几)?(?:个|位)",
            "(?:上来|来)(?:一|两|几)?个人",
            "(?:我|那我)(?:可)?(?:就|要)(?:点人|叫人|抽了|点学号|点名)",
            "没(?:有)?人(?:回答|举手|说|自告奋勇).{0,6}(?:点|抽|叫)",
            "(?:最后|第[一二三四五六七八九十]|前|后)(?:一|几|两)?排.{0,10}(?:同学|男生|女生|那个|那位|你)",
            "(?:靠[窗门墙]|戴眼镜|穿[^，]{1,5}衣服).{0,6}(?:同学|男生|女生|那个|那位|你)",
            "^(?:对|好|来|嗯)*(?:就(?:是)?你|你对就(?:是)?你)|就你吧",
            "派(?:一)?个?代表",
            "学号(?:尾数|最后).{0,8}(?:站|起来|回答|来)"
    ));

    private RollCallPhrases() {}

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
