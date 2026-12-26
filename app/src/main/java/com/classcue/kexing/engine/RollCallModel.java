package com.classcue.kexing.engine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Recognizes from the wording as a whole that a roll call, a sign-in or a head count is starting:
 * "趁还没下课我把人再过一遍", "没扫上的过来我给你勾上".
 *
 * <p>{@link RollCallPhrases} knows the usual expressions, but teachers have endless others. When new
 * authors were asked to avoid 点名, 签到 and 考勤 in half of their announcements, the phrases missed two
 * out of three. So a sentence they do not know is also scored: every run of one to three characters, and
 * every two characters with one or two others between them (把…过), adds its weight from
 * roll-call-model.tsv. The weights come from labelled sentences, see tools/roll-call-model.</p>
 *
 * <p>Input is normalized text: lower case, no punctuation or spaces.</p>
 */
final class RollCallModel {
    private static final String FILE = "roll-call-model.tsv";
    private static final int LONGEST_RUN = 3;
    private static final int WIDEST_PAIR = 3;
    /** A long utterance is scored in overlapping pieces, or the lesson around it would hide the announcement. */
    private static final int PIECE = 30;
    private static final int STEP = 10;
    /** A few characters prove little, so up to this many need a higher score. */
    private static final int SHORT = 8;

    private final Map<String, Float> weights = new HashMap<>();
    private float bias;
    /** Until they are loaded nothing is a roll call. */
    private float threshold = Float.POSITIVE_INFINITY;
    private float thresholdShort = Float.POSITIVE_INFINITY;

    private static final class Loaded {
        static final RollCallModel MODEL = new RollCallModel();
    }

    private RollCallModel() {
        try (InputStream file = RollCallModel.class.getResourceAsStream(FILE)) {
            if (file == null) return;
            BufferedReader lines = new BufferedReader(new InputStreamReader(file, StandardCharsets.UTF_8));
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                int tab = line.indexOf('\t');
                if (tab < 0 || line.startsWith("#")) continue;
                float value = Float.parseFloat(line.substring(tab + 1));
                switch (line.substring(0, tab)) {
                    case "bias": bias = value; break;
                    case "threshold": threshold = value; break;
                    case "threshold-short": thresholdShort = value; break;
                    default: weights.put(line.substring(0, tab), value);
                }
            }
        } catch (IOException | NumberFormatException e) {
            // Without the model the phrases still work.
            threshold = Float.POSITIVE_INFINITY;
            thresholdShort = Float.POSITIVE_INFINITY;
        }
    }

    static boolean opensRollCall(String text) {
        return score(text) >= (text.length() <= SHORT ? Loaded.MODEL.thresholdShort : Loaded.MODEL.threshold);
    }

    /** The higher, the more it sounds like a roll call; for a long text, that of its most suspicious piece. */
    static float score(String text) {
        String marked = "^" + text + "$";
        float best = Loaded.MODEL.scorePiece(marked.substring(0, Math.min(PIECE, marked.length())));
        for (int from = STEP; from + PIECE - STEP < marked.length(); from += STEP) {
            best = Math.max(best, Loaded.MODEL.scorePiece(marked.substring(from, Math.min(from + PIECE, marked.length()))));
        }
        return best;
    }

    private float scorePiece(String piece) {
        Set<String> parts = new HashSet<>();
        for (int length = 1; length <= LONGEST_RUN; length++) {
            for (int at = 0; at + length <= piece.length(); at++) parts.add(piece.substring(at, at + length));
        }
        for (int apart = 2; apart <= WIDEST_PAIR; apart++) {
            for (int at = 0; at + apart < piece.length(); at++) parts.add(piece.charAt(at) + "…" + piece.charAt(at + apart));
        }
        float sum = 0f;
        for (String part : parts) {
            Float weight = weights.get(part);
            if (weight != null) sum += weight;
        }
        return (float) (sum / Math.sqrt(parts.size() + 1)) + bias;
    }
}
