package com.classcue.kexing.engine;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight, deterministic first-pass classifier. It deliberately requires
 * contextual evidence for one-character aliases to reduce false alarms.
 *
 * <p>A sentence is judged twice: as something said to this student (their name occurs), and as
 * something said to the class. The first reading wins when it passes the sensitivity threshold.</p>
 */
public final class CueClassifier {
    private CueClassifier() {}

    /** Shown with an alert for a roll call that has started without naming anyone yet. */
    public static final String REASON_ROLL_CALL_OPENING = "老师开始点名或签到";

    /** The same when no known phrase was said and only {@link RollCallModel} recognizes the wording. */
    public static final String REASON_LIKELY_OPENING = REASON_ROLL_CALL_OPENING + "（按整句的说法判断）";

    /** Score of such an opening: it alerts from the default sensitivity on. */
    private static final double LIKELY_OPENING = 0.72;

    /** Optional sound-alike matcher for names that speech recognition spells with other characters. */
    public interface NameSoundMatcher {
        /**
         * Index in [text] from which [name] is spoken, one character per syllable, or -1. Both
         * arguments are already normalized; the search starts at [from].
         */
        int indexOf(String text, String name, int from);

        /**
         * Like {@link #indexOf}, for a full name whose surname was misheard as a similar syllable:
         * 张子萱 for 周梓轩.
         */
        default int indexOfMisheardSurname(String text, String name, int from) {
            return -1;
        }

        /** [text] without characters that only repeat the sound before them: 孙文文杰 for 孙文杰. */
        default String withoutRepeats(String text) {
            return text;
        }

        /**
         * Whether the characters from [start], which sound like [name], can hardly be anything else,
         * so that they count like the name itself: 沉思远 for 陈思远, but not 理想 for 李想.
         */
        default boolean readsAsName(String text, String name, int start) {
            return false;
        }

        default boolean soundsLike(String text, String name) {
            return indexOf(text, name, 0) >= 0;
        }
    }

    /** How the student was recognized, with the score for a mention, being addressed, and the bare name. */
    enum IdentitySource {
        STUDENT_ID(0.76, 0.84, 0.90),
        EXACT_NAME(0.72, 0.84, 0.90),
        /** Other characters with the same sound that mean nothing else: 沉思远 for 陈思远. */
        SPOKEN_NAME(0.70, 0.82, 0.88),
        /** The full name with one slip: 张子萱 for 周梓轩, 孙文文杰 for 孙文杰. Counts only on its own. */
        MISHEARD_NAME(0.0, 0.0, 0.74),
        /** The sound of the name is also an ordinary word: 理想 for 李想. */
        WORDLIKE_NAME(0.62, 0.74, 0.80),
        ALIAS(0.58, 0.74, 0.80),
        SPOKEN_ALIAS(0.56, 0.72, 0.78),
        WORDLIKE_ALIAS(0.50, 0.69, 0.72);

        final double mentioned;
        final double addressed;
        final double alone;

        IdentitySource(double mentioned, double addressed, double alone) {
            this.mentioned = mentioned;
            this.addressed = addressed;
            this.alone = alone;
        }

        /** The words may well not mean the student, so only being called counts. */
        boolean ambiguous() {
            return this == WORDLIKE_NAME || this == WORDLIKE_ALIAS;
        }
    }

    static final class Identity {
        final IdentitySource source;
        final NameCall.Kind call;
        /** False when only the sound matched. */
        final boolean spelled;

        Identity(IdentitySource source, NameCall.Kind call, boolean spelled) {
            this.source = source;
            this.call = call;
            this.spelled = spelled;
        }

        double weight() {
            switch (call) {
                case ALONE: return source.alone;
                case ADDRESSED: return source.addressed;
                default: return source.mentioned;
            }
        }

        boolean called() {
            return call != NameCall.Kind.MENTIONED;
        }
    }

    /**
     * A second look at a sentence that {@link #classify} does not alert for: it may still sound like the start
     * of a roll call as a whole. This can be wrong more often, so it must not take the place of anything else.
     */
    public static CueResult guessOpening(String rawText, ClassifierConfig config) {
        if (!config.detectRollCall || !RollCallModel.opensRollCall(normalize(rawText))) return CueResult.none(0.0, "不像点名");
        return result(CueType.ROLL_CALL, LIKELY_OPENING, false, config.sensitivity, REASON_LIKELY_OPENING, false);
    }

    public static CueResult classify(String rawText, ClassifierConfig config) {
        return classify(rawText, config, null);
    }

    public static CueResult classify(String rawText, ClassifierConfig config, NameSoundMatcher sounds) {
        String text = normalize(rawText);
        if (text.isEmpty()) return CueResult.none(0.0, "没有可分析的文字");

        boolean opening = RollCallPhrases.opensRollCall(text);
        boolean callContext = opening || RollCallPhrases.containsCallCue(text);
        boolean customContext = containsCustomKeyword(text, config.customKeywords);

        Identity identity = matchIdentity(text, config, callContext, sounds);
        CueResult personal = identity == null ? null : personal(text, config, identity, callContext, customContext);
        if (personal != null && personal.shouldAlert()) return personal;
        CueResult general = general(text, config, opening, callContext, customContext);
        return personal != null && !general.shouldAlert() ? personal : general;
    }

    /** The sentence read as something said to this student. */
    private static CueResult personal(
            String text, ClassifierConfig config, Identity identity, boolean callContext, boolean customContext
    ) {
        // "思远为什么没来": the roll call has reached this student, who has nothing to answer but to say so.
        boolean attendance = RollCallPhrases.aboutAttendance(text);
        callContext |= attendance;
        // "我想听听陈思远的看法" wants an answer, "陈思远上次的方法很好" does not.
        boolean asks = !attendance && (asksSomething(text) || ((addressesOne(text) || identity.called())
                && containsAny(text, ClassroomCueLexicon.TOPIC_NOUNS)));
        // "什么是理想气体" is not a question to 李想. Being called makes the difference.
        boolean question = asks && (!identity.source.ambiguous() || identity.called() || callContext);

        double score = identity.weight();
        if (callContext) score += 0.32;
        if (question) score += 0.30;
        if (callContext || question) score += 0.08;
        if (customContext) score = Math.max(score + 0.12, 0.78);
        score = Math.min(score, 0.99);

        CueType type = CueType.NONE;
        if (question && config.detectQuestions) {
            type = CueType.DIRECT_QUESTION;
        } else if (config.detectRollCall && (callContext || !asks)) {
            type = CueType.ROLL_CALL;
        }
        String reason = type == CueType.DIRECT_QUESTION
                ? (identity.spelled ? "检测到称呼和提问语气" : "检测到读音相近的称呼和提问语气")
                : (identity.spelled ? "检测到姓名/学号和点名语境" : "检测到读音相近的姓名和点名语境");
        return result(type, score, customContext, config.sensitivity, reason, true);
    }

    /** The sentence read as something said to the class. */
    private static CueResult general(
            String text, ClassifierConfig config, boolean opening, boolean callContext, boolean customContext
    ) {
        boolean wantsSomeone = RollCallPhrases.wantsSomeone(text);
        boolean asks = wantsSomeone || asksSomething(text);
        boolean studentDirected = wantsSomeone || callContext
                || containsAny(text, ClassroomCueLexicon.AUDIENCE_CUES);

        double score = 0.0;
        if (asks) score = studentDirected ? 0.76 : hasExplicitQuestionSignal(text) ? 0.62 : 0.50;
        if (callContext) score = Math.max(score, 0.38);
        if (opening) score = Math.max(score, 0.80);
        if (customContext) score = Math.max(score, 0.78);

        CueType type = CueType.NONE;
        String reason;
        if (opening && config.detectRollCall) {
            type = CueType.ROLL_CALL;
            reason = REASON_ROLL_CALL_OPENING;
        } else if (asks && config.detectQuestions && config.detectGeneralQuestions) {
            type = CueType.GENERAL_QUESTION;
            reason = customContext ? "命中自定义强提醒词"
                    : studentDirected ? "检测到面向学生的提问" : "检测到课堂提问语气（最灵敏档）";
        } else {
            if (customContext) {
                type = callContext && config.detectRollCall ? CueType.ROLL_CALL : CueType.GENERAL_QUESTION;
            }
            reason = "命中自定义强提醒词";
        }
        return result(type, score, customContext, config.sensitivity, reason, false);
    }

    private static CueResult result(
            CueType type, double score, boolean customContext, int sensitivity, String reason, boolean personal
    ) {
        double threshold = thresholdFor(sensitivity, type);
        // A user-defined strong keyword is an explicit opt-in alert rule. It must
        // not be suppressed when other words in the same utterance make the
        // result look like a roll call (whose sensitivity threshold is higher).
        // The settings UI promises that finding any strong keyword alerts.
        if (type == CueType.NONE || (!customContext && score < threshold)) {
            return CueResult.none(score, score < threshold ? "低于当前灵敏度阈值" : "当前模式不提醒此事件");
        }
        RiskLevel risk = score >= 0.86 ? RiskLevel.HIGH
                : score >= 0.70 ? RiskLevel.MEDIUM : RiskLevel.LOW;
        return new CueResult(type, risk, score, reason, personal);
    }

    /**
     * Whether the utterance names the user, with the same rules the classifier uses. An ordinary
     * word that sounds like the name counts when it is being called or the teacher is calling on
     * someone in the same breath, so "黎明前" does not arm the follow-up window for "李明".
     */
    public static boolean mentionsIdentity(String rawText, ClassifierConfig config, NameSoundMatcher sounds) {
        String text = normalize(rawText);
        if (text.isEmpty()) return false;
        boolean callContext = RollCallPhrases.opensRollCall(text) || RollCallPhrases.containsCallCue(text);
        Identity identity = matchIdentity(text, config, callContext, sounds);
        if (identity == null) return false;
        return !identity.source.ambiguous() || identity.called() || callContext || RollCallPhrases.aboutAttendance(text);
    }

    /** The strongest way this sentence names the student, or null. */
    static Identity matchIdentity(
            String text,
            ClassifierConfig config,
            boolean callContext,
            NameSoundMatcher sounds
    ) {
        Identity best = null;
        boolean asks = asksSomething(text);
        String studentId = normalize(config.studentId);
        if (mentionsStudentId(text, studentId)) {
            int at = digitsOf(text).indexOf(studentId);
            if (at < 0) at = text.indexOf(studentId);
            best = stronger(best, new Identity(IdentitySource.STUDENT_ID, NameCall.of(text, at, at + studentId.length(), true, asks), true));
        }
        String name = normalize(config.displayName);
        best = stronger(best, spelled(text, name, IdentitySource.EXACT_NAME, callContext, asks));
        for (String item : config.aliases) {
            best = stronger(best, spelled(text, normalize(item), IdentitySource.ALIAS, callContext, asks));
        }
        if (sounds != null) {
            best = stronger(best, spoken(text, name, false, sounds, asks));
            best = stronger(best, misheard(text, name, sounds));
            best = stronger(best, givenName(text, name, sounds, asks));
            for (String item : config.aliases) {
                best = stronger(best, spoken(text, normalize(item), true, sounds, asks));
            }
        }
        return best;
    }

    private static Identity stronger(Identity a, Identity b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.weight() > a.weight() ? b : a;
    }

    /** The name or form of address as the student wrote it. */
    private static Identity spelled(
            String text, String token, IdentitySource source, boolean callContext, boolean asks
    ) {
        if (token.isEmpty()) return null;
        if (token.length() == 1) {
            return callContext && addressed(text, token) ? new Identity(source, NameCall.Kind.MENTIONED, true) : null;
        }
        Identity best = null;
        for (int at = text.indexOf(token); at >= 0; at = text.indexOf(token, at + 1)) {
            NameCall.Kind call = NameCall.of(text, at, at + token.length(), true, asks);
            if (source == IdentitySource.EXACT_NAME && NameCall.introduced(text, at) && call == NameCall.Kind.MENTIONED) {
                call = NameCall.Kind.ADDRESSED;
            }
            best = stronger(best, new Identity(source, call, true));
        }
        return best;
    }

    /** Other characters with the same sound. Only for longer names: one syllable matches far too much. */
    private static Identity spoken(
            String text, String token, boolean alias, NameSoundMatcher sounds, boolean asks
    ) {
        if (token.length() < 2) return null;
        Identity best = null;
        for (int at = sounds.indexOf(text, token, 0); at >= 0; at = sounds.indexOf(text, token, at + 1)) {
            int end = at + token.length();
            boolean name = sounds.readsAsName(text, token, at);
            IdentitySource source = alias
                    ? (name ? IdentitySource.SPOKEN_ALIAS : IdentitySource.WORDLIKE_ALIAS)
                    : (name ? IdentitySource.SPOKEN_NAME : IdentitySource.WORDLIKE_NAME);
            best = stronger(best, new Identity(source, NameCall.of(text, at, end, name, asks), false));
        }
        return best;
    }

    /**
     * The surname is one short syllable and is misheard most often, and a name read out slowly gets a
     * syllable twice. When nothing else is said, that is near enough; inside a sentence it could be
     * anybody.
     */
    private static Identity misheard(String text, String name, NameSoundMatcher sounds) {
        String once = sounds.withoutRepeats(text);
        if (name.length() > GIVEN_NAME_LENGTH && !once.equals(text) && sounds.withoutRepeats(name).equals(name)) {
            int at = sounds.indexOf(once, name, 0);
            if (at >= 0 && NameCall.of(once, at, at + name.length(), false, false) == NameCall.Kind.ALONE) {
                return new Identity(IdentitySource.MISHEARD_NAME, NameCall.Kind.ALONE, false);
            }
        }
        for (int at = sounds.indexOfMisheardSurname(text, name, 0); at >= 0;
                at = sounds.indexOfMisheardSurname(text, name, at + 1)) {
            if (NameCall.of(text, at, at + name.length(), false, false) == NameCall.Kind.ALONE) {
                return new Identity(IdentitySource.MISHEARD_NAME, NameCall.Kind.ALONE, false);
            }
        }
        return null;
    }

    /**
     * Teachers call 陈思远 just 思远, and a recognizer sometimes drops the surname. The student need not
     * enter that as a form of address, but it only counts when somebody is being called, 春晓 is a poem
     * as well, and when it is not the end of another student's name. What only sounds the same has to
     * look like a name: neither 假期 nor 加起 in 加起来 is 佳琪.
     */
    private static Identity givenName(String text, String name, NameSoundMatcher sounds, boolean asks) {
        if (name.length() <= GIVEN_NAME_LENGTH || name.length() > GIVEN_NAME_LENGTH + 2) return null;
        String given = name.substring(name.length() - GIVEN_NAME_LENGTH);
        Identity best = null;
        for (int at = sounds.indexOf(text, given, 0); at >= 0; at = sounds.indexOf(text, given, at + 1)) {
            int end = at + given.length();
            boolean certain = sounds.readsAsName(text, given, at);
            boolean spelled = text.startsWith(given, at);
            if (!certain && !spelled) continue;
            NameCall.Kind call = NameCall.of(text, at, end, certain, asks);
            if (call == NameCall.Kind.MENTIONED || !NameCall.startsClause(text, at)) continue;
            IdentitySource source = certain ? IdentitySource.SPOKEN_ALIAS : IdentitySource.WORDLIKE_ALIAS;
            best = stronger(best, new Identity(source, call, spelled));
        }
        return best;
    }

    private static final int GIVEN_NAME_LENGTH = 2;

    /**
     * Speech recognition writes spoken digits as Chinese numerals ("二零二三…"), so a numeric
     * student ID is also looked for after mapping those numerals to digits.
     */
    static boolean mentionsStudentId(String text, String studentId) {
        if (studentId.isEmpty()) return false;
        if (text.contains(studentId)) return true;
        if (!studentId.chars().allMatch(Character::isDigit)) return false;
        return digitsOf(text).contains(studentId);
    }

    /** Same length as [text], with Chinese numerals replaced by digits. */
    private static String digitsOf(String text) {
        StringBuilder digits = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int index = CHINESE_DIGITS.indexOf(c);
            digits.append(index >= 0 ? CHINESE_DIGIT_VALUES.charAt(index) : c);
        }
        return digits.toString();
    }

    private static final String CHINESE_DIGITS = "零〇洞一幺二两三四五六七八九";
    private static final String CHINESE_DIGIT_VALUES = "00011223456789";

    /** Returns whether text contains a built-in roll-call or call-on-student expression. */
    public static boolean containsCallCue(String rawText) {
        return RollCallPhrases.containsCallCue(normalize(rawText));
    }

    private static double thresholdFor(int sensitivity, CueType type) {
        double[] thresholds = {0.88, 0.79, 0.68, 0.58, 0.46};
        int level = Math.max(1, Math.min(5, sensitivity));
        double base = thresholds[level - 1];
        // A whole-class question needs evidence that the teacher is addressing students
        // (score 0.76). A bare interrogative inside the lecture scores 0.62 and only alerts
        // at the most sensitive setting; vague fragments (0.50) never do.
        if (type == CueType.GENERAL_QUESTION) base = Math.max(base, level >= 5 ? 0.60 : 0.68);
        return base;
    }

    public static boolean hasExplicitQuestionSignal(String rawText) {
        String text = normalize(rawText);
        if (text.contains("?") || text.contains("？")) return true;
        String[] signals = {
                "为什么", "怎么", "如何", "是否", "有没有", "能不能",
                "可不可以", "请问", "哪位", "哪个", "哪一个", "请解释", "解释一下",
                "请说明", "说明一下", "请比较", "比较一下", "举例说明", "请回答", "回答一下"
        };
        for (String signal : signals) {
            if (text.contains(signal)) return true;
        }
        return text.endsWith("吗") || text.endsWith("呢");
    }

    /**
     * One-character names and aliases appear inside ordinary words all the time ("说明" contains
     * "明"), so they only count when the teacher is calling on someone and the character is
     * used as a form of address.
     */
    private static boolean addressed(String text, String token) {
        String[] suffixes = {"同学", "你", "来", "回答", "起来", "站起来"};
        String[] prefixes = {"请", "叫", "点到", "轮到"};
        for (String suffix : suffixes) {
            if (text.contains(token + suffix)) return true;
        }
        for (String prefix : prefixes) {
            if (text.contains(prefix + token)) return true;
        }
        return false;
    }

    /** Returns whether text contains a built-in classroom question/task expression. */
    public static boolean looksLikeQuestion(String rawText) {
        return asksSomething(normalize(rawText));
    }

    /** Like {@link #looksLikeQuestion}, but not for "李明华怎么没来": nobody is to answer that. */
    static boolean asksForAnAnswer(String rawText) {
        String text = normalize(rawText);
        return asksSomething(text) && !RollCallPhrases.aboutAttendance(text);
    }

    /** Whether a short sentence only talks about who is there. */
    static boolean aboutAttendance(String rawText) {
        return RollCallPhrases.aboutAttendance(normalize(rawText));
    }

    private static boolean asksSomething(String text) {
        return containsAny(text, ClassroomCueLexicon.QUESTION_CUES)
                || text.contains("?") || text.contains("？");
    }

    /** The teacher speaks to one person: 你, but not 你们. */
    static boolean addressesOne(String text) {
        for (int at = text.indexOf('你'); at >= 0; at = text.indexOf('你', at + 1)) {
            if (at + 1 >= text.length() || text.charAt(at + 1) != '们') return true;
        }
        return false;
    }

    /** Whether the sentence starts a roll call or sign-in without naming anyone. */
    public static boolean opensRollCall(String rawText) {
        return RollCallPhrases.opensRollCall(normalize(rawText));
    }

    /** Returns whether a partial or final transcript contains any configured strong keyword. */
    public static boolean containsCustomKeyword(String rawText, List<String> customKeywords) {
        String text = normalize(rawText);
        for (String keyword : customKeywords) {
            String value = normalize(keyword);
            if (!value.isEmpty() && RollCallPhrases.containsKeyword(text, value)) return true;
        }
        return false;
    }

    /** Number of unique built-in call and question expressions. */
    public static int builtInCueCount() {
        return ClassroomCueLexicon.size();
    }

    private static boolean containsAny(String text, List<String> candidates) {
        for (String candidate : candidates) {
            String value = normalize(candidate);
            if (!value.isEmpty() && text.contains(value)) return true;
        }
        return false;
    }

    static String normalize(String input) {
        if (input == null) return "";
        return Normalizer.normalize(input, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s，。！、；：,.!;:]", "")
                .trim();
    }
}
