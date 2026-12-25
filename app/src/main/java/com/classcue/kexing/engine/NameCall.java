package com.classcue.kexing.engine;

/**
 * Tells a name that is being called from one that is only mentioned, by the words next to it.
 *
 * <p>In a roll call the whole sentence is just the name, and speech recognition often writes it
 * with other characters (陈思远 → 沉思远). Such a sentence has no question or call phrase to raise
 * its score, so without this the most ordinary way of being called stayed silent. The words
 * around the name keep look-alikes in lectures quiet: 理想状态下 does not call 李想.</p>
 */
final class NameCall {
    enum Kind {
        /** The name occurs, but nothing shows it is being called: "陈思远上次作业写得很好". */
        MENTIONED,
        /** Someone is speaking to the named person: "陈思远你别睡了", "有请陈思远". */
        ADDRESSED,
        /** Apart from fillers the sentence is nothing but the name: "嗯 下一个 陈思远 来了没有". */
        ALONE
    }

    /** What may stand before a called name. Longer entries first, so they win over their prefixes. */
    private static final String[] LEADING_FILLERS = longestFirst(
            "嗯", "呃", "啊", "哎", "诶", "唉", "喂", "哦", "好", "来", "那", "那个", "这个", "行", "对", "然后", "接着",
            "下面", "接下来", "下一个", "下一位", "再下一个", "再来", "有请", "请", "叫", "我叫", "喊", "点", "我点", "我点一个",
            "点一个", "抽到", "轮到", "轮到了", "该", "到", "就", "是", "那就", "还是", "还是叫一个吧", "叫一个吧", "我们的", "咱们的",
            "我们班的", "你们班的", "我看看", "看看", "看一下", "名单", "名单上", "怎么没人应", "没人应", "学号", "同学",
            "最后一个", "最后一位", "最后", "好的", "还有", "还有一个"
    );

    private static final String[] TRAILING_FILLERS = longestFirst(
            "同学", "啊", "呀", "呢", "吧", "哎", "诶", "嗯", "哦", "嘛", "吗", "来了", "来", "来了没", "来了没有", "来了吗", "来没来",
            "在", "在不在", "在吗", "在没在", "到", "到了", "到了没", "到了没有", "到了吗", "到没到", "没", "没有", "没来", "没到", "不在",
            "人呢", "人", "有", "是吧", "又没来", "今天", "好", "你", "对", "说你呢", "叫你呢", "喊你呢",
            "签了没", "签了没有", "签了吗", "签到了没", "签到了吗", "签到", "喊到", "答到", "答应一声", "应一声", "答一声", "举手", "举个手",
            "是哪个", "是哪一个", "是哪位", "在哪", "在哪里", "听到没", "听到没有", "听见没", "听见没有", "哈"
    );

    /** Said right after the name to that person. Chosen so that they do not follow ordinary nouns. */
    private static final String[] ADDRESS_AFTER = {
            "你", "同学", "人呢", "别光", "别睡", "别说", "别讲", "别玩", "别低", "别跟", "别看", "别走", "别笑", "别聊",
            "上来", "起来", "站起来", "过来", "坐下", "坐好", "醒", "手机", "把手机", "回答", "说一", "说说", "说下", "讲一", "讲讲", "讲下",
            "谈谈", "谈一", "读一", "读下", "念一", "背一", "背下", "算一", "写一", "画一", "做一", "翻译", "解释一", "分析一", "总结一", "证明一", "来说", "来讲", "来回答", "来答", "来做", "来写", "来画", "来念", "来读", "来试", "来算", "来分析", "来解释",
            "来把", "来一下", "来找", "来上", "觉得", "认为", "怎么看", "请假", "今天请假", "今天没来", "又没来", "没来", "没到", "到没到",
            "到了没", "到了吗", "来没来", "来了没", "来了吗", "在不在", "在吗", "下课以后", "下课来", "下课到", "上次问", "上次说", "上次讲",
            "把这", "帮我", "帮忙", "接着说", "接着讲", "接着念", "这道题", "这个问题", "这一步", "这题", "你们",
            "喊到", "答到", "答应", "应一声", "答一声", "把你", "帮老师", "帮他", "帮同学", "接着往下", "接着读", "接着来", "待会儿来", "待会来",
            "等会儿来", "一会儿来", "留一下", "签了没", "签了吗", "签到了", "听到没", "听到了没", "听到了吗", "听见没", "是哪个", "是哪一个",
            "是哪位", "举手", "举个手", "别刷", "别发呆", "别闹", "别吵", "别趴", "别抄", "别躲", "别回头", "别打瞌睡", "上回", "上次没", "上节课没",
            "昨天没", "今天没", "怎么没来", "怎么又", "到我这", "到我办公室", "到讲台", "到前面", "到黑板", "坐前", "坐过来", "坐到", "往前坐", "往前面坐"
    };

    /** Said right before a called name. */
    private static final String[] ADDRESS_BEFORE = {
            "有请", "下一个", "下一位", "轮到", "轮到了", "点一个", "叫一下", "喊一下", "问一下", "问问", "后面那个", "后排那个", "前面那个",
            "名单", "名单啊", "叫一个吧", "叫一个吧嗯", "怎么没人应", "怎么没人应啊", "那就", "请", "后头那个", "后面那个是不是", "后头那个是不是",
            "后排那个是不是", "前面那个是不是"
    };

    /** "让陈思远讲讲他的思路". Only for a full name: "让班长发到群里" and "让理想照进现实" call nobody. */
    private static final String[] INTRODUCING = {"让", "听听", "听一下", "听一听", "由"};

    /** Said to the student who just answered; a name that ends the sentence is the next on the list. */
    private static final String[] PREVIOUS_ANSWERED = {
            "到了", "到了好", "到了好的", "来了好", "没来好", "没到好", "坐下", "请坐", "过了", "晓得了", "知道了", "然后", "好的",
            "后面是", "接着是", "叫一遍", "念一遍"
    };

    /** A clause ends with one of these, so a name right after it calls somebody: "你说呢 陈思远". */
    private static final String CLAUSE_END = "啊呢吧吗嘛哦哈呀";

    private static final String[] ONES_OWN_GROUP = {"你们组", "你们小组", "你们寝室", "你们宿舍", "你们班", "你们几个", "你们俩", "你们两"};

    private NameCall() {}

    /**
     * @param certain the characters can hardly be anything but the name, so weaker signs will do.
     * @param asks the sentence contains a question.
     */
    static Kind of(String text, int start, int end, boolean certain, boolean asks) {
        // "陈思远 陈思远 叫你呢": a repeated name is still just the name.
        String self = text.substring(start, end);
        String before = text.substring(0, start).replace(self, "");
        String after = text.substring(end).replace(self, "");
        String lead = stripFromEnd(before, LEADING_FILLERS);
        boolean last = stripFromStart(after, TRAILING_FILLERS).isEmpty();
        if (lead.isEmpty() && last) return Kind.ALONE;
        if (last && (endsWithAny(before, PREVIOUS_ANSWERED) || CLAUSE_END.indexOf(before.charAt(before.length() - 1)) >= 0)) {
            return Kind.ADDRESSED;
        }
        // "陈思远啊你昨天…": a particle or 同学 may stand between the name and what follows.
        String next = stripFromStart(after, PARTICLES);
        // "理想 你们觉得…", "夏天 同学们…": to everybody, unless it is somebody's group.
        if (!certain && (after.startsWith("同学们")
                || (next.startsWith("你们") && !startsWithAny(next, ONES_OWN_GROUP)))) return Kind.MENTIONED;
        if (after.startsWith("同学") || startsWithAny(next, ADDRESS_AFTER)) return Kind.ADDRESSED;
        if (endsWithAny(before, ADDRESS_BEFORE)) return Kind.ADDRESSED;
        // "来 思远 这个积分你接着算": called first, then spoken to.
        if (certain && lead.isEmpty() && CueClassifier.addressesOne(after)) return Kind.ADDRESSED;
        // "这步为什么能换序 陈思远": a question handed to someone. "什么是理想" ends with a noun instead.
        if (asks && next.isEmpty() && !before.isEmpty() && NOUN_BEFORE.indexOf(before.charAt(before.length() - 1)) < 0) {
            return Kind.ADDRESSED;
        }
        return Kind.MENTIONED;
    }

    /** Whether the teacher announces what the person named from [start] is to do. */
    static boolean introduced(String text, int start) {
        return endsWithAny(text.substring(0, start), INTRODUCING);
    }

    /**
     * Whether nothing but fillers stands before [start], or a clause has just ended there. Otherwise the
     * character before a given name may be somebody else's surname: 王思远 is not 陈思远.
     */
    static boolean startsClause(String text, int start) {
        String before = text.substring(0, start);
        return stripFromEnd(before, LEADING_FILLERS).isEmpty()
                || CLAUSE_END.indexOf(before.charAt(before.length() - 1)) >= 0;
    }

    /** After one of these a noun follows, not a call. */
    private static final String NOUN_BEFORE = "的是个种这那有到在为和与对把被比讲叫做成了从向";

    private static final String[] PARTICLES = {"啊", "呀", "哎", "诶", "呢", "哦", "嗯"};

    private static String stripFromStart(String text, String[] tokens) {
        String rest = text;
        boolean found = true;
        while (found && !rest.isEmpty()) {
            found = false;
            for (String token : tokens) {
                if (rest.startsWith(token)) {
                    rest = rest.substring(token.length());
                    found = true;
                    break;
                }
            }
        }
        return rest;
    }

    /** Also drops digits, so "学号零七" or "三号" before a name does not hide a roll call. */
    private static String stripFromEnd(String text, String[] tokens) {
        String rest = text;
        boolean found = true;
        while (found && !rest.isEmpty()) {
            found = false;
            for (String token : tokens) {
                if (rest.endsWith(token)) {
                    rest = rest.substring(0, rest.length() - token.length());
                    found = true;
                    break;
                }
            }
            if (!found && "0123456789零〇一二两三四五六七八九十百幺号".indexOf(rest.charAt(rest.length() - 1)) >= 0) {
                rest = rest.substring(0, rest.length() - 1);
                found = true;
            }
        }
        return rest;
    }

    private static boolean startsWithAny(String text, String[] tokens) {
        for (String token : tokens) {
            if (text.startsWith(token)) return true;
        }
        return false;
    }

    private static boolean endsWithAny(String text, String[] tokens) {
        for (String token : tokens) {
            if (text.endsWith(token)) return true;
        }
        return false;
    }

    private static String[] longestFirst(String... tokens) {
        String[] sorted = tokens.clone();
        java.util.Arrays.sort(sorted, (a, b) -> Integer.compare(b.length(), a.length()));
        return sorted;
    }
}
