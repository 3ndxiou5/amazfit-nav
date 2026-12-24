package com.fathahnoor.amazfitnav;

import java.util.Locale;

/**
 * Classifies a Google Maps guidance string into a maneuver, supporting 6 watch styles:
 * A: Basic (plain text, auto ID/EN)
 * B: ASCII 1-line
 * C: Arrow Unicode (original)
 * D: Redmi Watch 3 (Group A arrows + triangle, zero missing glyphs)
 * E: Arrow & Emoji
 * F: Dot-Matrix (multi-line bullet arrows for watches supporting newlines)
 */
public final class Maneuver {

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
                    "tiba", "sampai", "tujuan", "menuju", "tetap di", "ambil jalan", "sedikit")) {
                return true;
            }
            if (contains(s, "turn", "left", "right", "straight", "continue", "u-turn",
                    "roundabout", "arriv", "destination", "toward", "onto", "keep ", "slight", "head ")) {
                return false;
            }
        }
        String lang = Locale.getDefault().getLanguage();
        return "id".equals(lang) || "in".equals(lang);
    }

    public static Kind of(String instruction) {
        if (instruction == null || instruction.isEmpty()) return Kind.STRAIGHT;
        String s = instruction.toLowerCase(Locale.ROOT);

        if (contains(s, "u-turn", "u turn", "uturn", "putar balik", "balik arah")) {
            return Kind.UTURN;
        }
        if (contains(s, "roundabout", "rotary", "bundaran", "take the", "ambil jalan keluar")) {
            return Kind.ROUNDABOUT;
        }
        if (contains(s, "arriv", "destination", "tiba", "sampai di tujuan", "tujuan anda")) {
            return Kind.ARRIVE;
        }
        boolean slight = contains(s, "slight", "sedikit", "bear ", "keep left", "keep right",
                "tetap di");
        boolean left = contains(s, "left", "kiri");
        boolean right = contains(s, "right", "kanan");

        if (slight && left) return Kind.SLIGHT_LEFT;
        if (slight && right) return Kind.SLIGHT_RIGHT;
        if (left) return Kind.LEFT;
        if (right) return Kind.RIGHT;
        return Kind.STRAIGHT;
    }

    private static boolean contains(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }
}
