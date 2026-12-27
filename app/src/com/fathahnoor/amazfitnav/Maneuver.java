package com.fathahnoor.amazfitnav;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies a Google Maps guidance string into a maneuver, supporting 6 watch styles.
 * Splits on "then"/";" and strips trailing destination roads before matching turn keywords.
 */
public final class Maneuver {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern THEN_SPLIT = Pattern.compile(
            "(?:,?\\s+(?:and\\s+)?then\\b|;\\s*|,\\s*(?:lalu|kemudian|danach|puis|luego|poi|daarna|depois)\\b)");
    private static final Pattern ROAD_SUFFIX_SPLIT = Pattern.compile(
            "\\s+(?:onto|into|toward|towards|ke|menuju|auf|sur|vers|hacia|naar|para|verso)\\s+");
    private static final Pattern STREET_PREFIX_ONLY = Pattern.compile(
            "^(?:jl\\.?|jalan|gg\\.?|gang|toward|towards|onto|ke|menuju)\\s+");

    private static final String NOT_ROAD_SUFFIX =
            "(?!\\s+(?:st|street|rd|road|ave|avenue|blvd|boulevard|ln|lane|dr|drive|way|ct|court|pl|place|pkwy|parkway|cir|circle|ter|terrace|bank)\\b)";

    private static final Pattern PAT_UTURN = Pattern.compile(
            "\\b(u[-\\s]?turn|uturn|putar\\s+balik|balik\\s+arah)\\b");
    private static final Pattern PAT_ROUNDABOUT = Pattern.compile(
            "\\b(roundabout|rotary|traffic\\s+circle|bundaran)\\b|\\btake\\s+the\\s+\\d+(?:st|nd|rd|th)\\s+exit\\b");
    private static final Pattern PAT_ARRIVE = Pattern.compile(
            "\\b(arriv\\w*|destination|tiba|sampai\\s+di\\s+tujuan|tujuan\\s+anda)\\b");
    private static final Pattern PAT_SLIGHT = Pattern.compile(
            "\\b(slight\\w*|sedikit|serong|agak|condong|bear\\s+(?:left|right)|keep\\s+(?:left|right)|stay\\s+(?:left|right)|tetap\\s+di\\s+(?:kiri|kanan)|(?:jalur|lajur)\\s+(?:kiri|kanan))\\b");
    private static final Pattern PAT_LEFT = Pattern.compile("\\b(left|kiri)\\b" + NOT_ROAD_SUFFIX);
    private static final Pattern PAT_RIGHT = Pattern.compile("\\b(right|kanan)\\b" + NOT_ROAD_SUFFIX);
    private static final Pattern PAT_STRAIGHT = Pattern.compile(
            "\\b(straight|continue|lurus|lanjut\\w*|terus|go\\s+straight|head\\s+(?:north|south|east|west))\\b");

    public enum Kind {
        STRAIGHT(
                R.drawable.ic_nav_straight, "Continue",
                "LURUS", "STRAIGHT",
                "^^^",
                "\u2b06",
                "\u2191",
                "\u2b06\ufe0f",
                "    \u2022\n  \u2022 \u2022 \u2022\n\u2022   \u2022   \u2022\n    \u2022\n    \u2022"
        ),
        SLIGHT_LEFT(
                R.drawable.ic_nav_slight_left, "Keep left",
                "SERONG KIRI", "SLIGHT LEFT",
                "<\\\\",
                "\u2196",
                "\u2191\u2190",
                "\u2196\ufe0f",
                "\u2022 \u2022 \u2022\n\u2022 \u2022\n\u2022   \u2022\n      \u2022\n      \u2022"
        ),
        SLIGHT_RIGHT(
                R.drawable.ic_nav_slight_right, "Keep right",
                "SERONG KANAN", "SLIGHT RIGHT",
                "//>",
                "\u2197",
                "\u2191\u2192",
                "\u2197\ufe0f",
                "  \u2022 \u2022 \u2022\n    \u2022 \u2022\n  \u2022   \u2022\n\u2022\n\u2022"
        ),
        LEFT(
                R.drawable.ic_nav_left, "Turn left",
                "KIRI", "LEFT",
                "<===",
                "\u2b05",
                "\u2190",
                "\u2b05\ufe0f",
                "    \u2022\n  \u2022\n\u2022 \u2022 \u2022 \u2022 \u2022\n  \u2022\n    \u2022"
        ),
        RIGHT(
                R.drawable.ic_nav_right, "Turn right",
                "KANAN", "RIGHT",
                "===>",
                "\u27a1",
                "\u2192",
                "\u27a1\ufe0f",
                "    \u2022\n      \u2022\n\u2022 \u2022 \u2022 \u2022 \u2022\n      \u2022\n    \u2022"
        ),
        UTURN(
                R.drawable.ic_nav_uturn, "U-turn",
                "PUTAR", "U-TURN",
                "<--U",
                "\u2b07",
                "\u2193",
                "\u21a9\ufe0f",
                "  \u2022 \u2022 \u2022\n\u2022       \u2022\n\u2022       \u2022\n\u2022 \u2022     \u2022\n  \u2022     \u2022"
        ),
        ROUNDABOUT(
                R.drawable.ic_nav_roundabout, "Roundabout",
                "BUNDARAN", "ROUNDABOUT",
                "( O )",
                "\u2b06",
                "(O)",
                "\ud83d\udd04",
                "  \u2022 \u2022 \u2022\n\u2022       \u2022\n\u2022   \u2022   \u2022\n\u2022       \u2022\n  \u2022 \u2022 \u2022"
        ),
        ARRIVE(
                R.drawable.ic_nav_arrive, "Arriving",
                "SAMPAI", "ARRIVED",
                "[FINISH]",
                "\u2b06",
                "\u25b2",
                "\ud83c\udfc1",
                "\u2022   \u2022   \u2022\n  \u2022 \u2022 \u2022\n\u2022 \u2022 \u2022 \u2022 \u2022\n  \u2022 \u2022 \u2022\n\u2022   \u2022   \u2022"
        );

        public final int iconRes;
        public final String label;
        public final String basicIdGlyph;
        public final String basicEnGlyph;
        public final String ascii1Glyph;
        public final String glyph;
        public final String redmiGlyph;
        public final String emojiGlyph;
        public final String dotMatrixArt;

        Kind(int iconRes, String label, String basicIdGlyph, String basicEnGlyph,
             String ascii1Glyph, String arrowGlyph, String redmiGlyph, String emojiGlyph,
             String dotMatrixArt) {
            this.iconRes = iconRes;
            this.label = label;
            this.basicIdGlyph = basicIdGlyph;
            this.basicEnGlyph = basicEnGlyph;
            this.ascii1Glyph = ascii1Glyph;
            this.glyph = arrowGlyph;
            this.redmiGlyph = redmiGlyph;
            this.emojiGlyph = emojiGlyph;
            this.dotMatrixArt = dotMatrixArt;
        }

        public String glyphFor(int style) {
            return glyphFor(style, isIndonesian(null));
        }

        public String glyphFor(int style, boolean indonesian) {
            switch (style) {
                case NavState.STYLE_BASIC:      return indonesian ? basicIdGlyph : basicEnGlyph;
                case NavState.STYLE_ASCII_1:    return ascii1Glyph;
                case NavState.STYLE_ARROW:      return glyph;
                case NavState.STYLE_REDMI:      return redmiGlyph;
                case NavState.STYLE_EMOJI:      return emojiGlyph;
                case NavState.STYLE_DOT_MATRIX: return redmiGlyph;
                default:                        return redmiGlyph;
            }
        }
    }

    private Maneuver() {}

    public static boolean isIndonesian(String instruction) {
        if (instruction != null && !instruction.isEmpty()) {
            String s = instruction.toLowerCase(Locale.ROOT);
            if (contains(s, "belok", "kiri", "kanan", "lurus", "putar", "bundaran",
                    "tiba", "sampai", "tujuan", "menuju", "tetap di", "ambil jalan",
                    "sedikit", "serong", "agak")) {
                return true;
            }
            if (contains(s, "turn", "left", "right", "straight", "continue", "u-turn",
                    "roundabout", "arriv", "destination", "toward", "onto", "keep ", "slight",
                    "head ", "bear ", "stay ")) {
                return false;
            }
        }
        String lang = Locale.getDefault().getLanguage();
        return "id".equals(lang) || "in".equals(lang);
    }

    /** Returns null when no explicit maneuver keyword exists (e.g. bare street name). */
    public static Kind ofOrNull(String instruction) {
        if (instruction == null || instruction.isEmpty()) return null;
        String norm = WHITESPACE.matcher(
                instruction.toLowerCase(Locale.ROOT)
                        .replace('\u00a0', ' ')
                        .replace('\u202f', ' ')
        ).replaceAll(" ").trim();
        if (norm.isEmpty()) return null;

        String clause = THEN_SPLIT.split(norm, 2)[0].trim();
        if (clause.isEmpty()) return null;

        if (PAT_ARRIVE.matcher(clause).find()) {
            return Kind.ARRIVE;
        }
        if (STREET_PREFIX_ONLY.matcher(clause).find()) {
            return null;
        }

        String action = ROAD_SUFFIX_SPLIT.split(clause, 2)[0].trim();
        if (action.isEmpty()) return null;

        if (PAT_UTURN.matcher(action).find()) {
            return Kind.UTURN;
        }
        if (PAT_ROUNDABOUT.matcher(action).find()) {
            return Kind.ROUNDABOUT;
        }

        boolean slight = PAT_SLIGHT.matcher(action).find();
        Matcher leftM = PAT_LEFT.matcher(action);
        Matcher rightM = PAT_RIGHT.matcher(action);
        boolean left = leftM.find();
        boolean right = rightM.find();

        if (left && right) {
            boolean firstLeft = leftM.start() <= rightM.start();
            if (slight) return firstLeft ? Kind.SLIGHT_LEFT : Kind.SLIGHT_RIGHT;
            return firstLeft ? Kind.LEFT : Kind.RIGHT;
        }
        if (slight && left) return Kind.SLIGHT_LEFT;
        if (slight && right) return Kind.SLIGHT_RIGHT;
        if (left) return Kind.LEFT;
        if (right) return Kind.RIGHT;
        if (PAT_STRAIGHT.matcher(action).find()) return Kind.STRAIGHT;
        return null;
    }

    public static Kind of(String instruction) {
        Kind k = ofOrNull(instruction);
        return k != null ? k : Kind.STRAIGHT;
    }

    private static boolean contains(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }
}
