package com.fathahnoor.amazfitnav;

import java.util.Locale;

/**
 * Classifies a Google Maps guidance string into a maneuver, supporting 5 watch styles:
 * A: Basic (plain text)
 * B: ASCII 1-line
 * C: Arrow Unicode (original)
 * D: ASCII 3-line
 * E: Arrow & Emoji
 */
public final class Maneuver {

    public enum Kind {
        STRAIGHT(
                R.drawable.ic_nav_straight, "Continue",
                "LURUS",
                "^^^",
                "\u2b06",
                "  /\\  \n /  \\ \n  ||  ",
                "\u2b06\ufe0f"
        ),
        SLIGHT_LEFT(
                R.drawable.ic_nav_slight_left, "Keep left",
                "SERONG KIRI",
                "<\\\\",
                "\u2196",
                " /-- \n |\\  \n   \\ ",
                "\u2196\ufe0f"
        ),
        SLIGHT_RIGHT(
                R.drawable.ic_nav_slight_right, "Keep right",
                "SERONG KANAN",
                "//>",
                "\u2197",
                " --\\ \n  /| \n /   ",
                "\u2197\ufe0f"
        ),
        LEFT(
                R.drawable.ic_nav_left, "Turn left",
                "KIRI",
                "<===",
                "\u2b05",
                "  /   \n<==== \n  \\   ",
                "\u2b05\ufe0f"
        ),
        RIGHT(
                R.drawable.ic_nav_right, "Turn right",
                "KANAN",
                "===>",
                "\u27a1",
                "   \\  \n ====>\n   /  ",
                "\u27a1\ufe0f"
        ),
        UTURN(
                R.drawable.ic_nav_uturn, "U-turn",
                "PUTAR",
                "<--U",
                "\u2b07",
                " /--\\ \n |  | \n v  | ",
                "\u21a9\ufe0f"
        ),
        ROUNDABOUT(
                R.drawable.ic_nav_roundabout, "Roundabout",
                "BUNDARAN",
                "( O )",
                "\u2b06",
                "  __  \n (  ) \n  --  ",
                "\ud83d\udd04"
        ),
        ARRIVE(
                R.drawable.ic_nav_arrive, "Arriving",
                "SAMPAI",
                "[FINISH]",
                "\u2b06",
                " |### \n |### \n |    ",
                "\ud83c\udfc1"
        );

        public final int iconRes;
        public final String label;
        public final String basicGlyph;
        public final String ascii1Glyph;
        public final String glyph;
        public final String ascii3Glyph;
        public final String emojiGlyph;

        Kind(int iconRes, String label, String basicGlyph, String ascii1Glyph,
             String arrowGlyph, String ascii3Glyph, String emojiGlyph) {
            this.iconRes = iconRes;
            this.label = label;
            this.basicGlyph = basicGlyph;
            this.ascii1Glyph = ascii1Glyph;
            this.glyph = arrowGlyph;
            this.ascii3Glyph = ascii3Glyph;
            this.emojiGlyph = emojiGlyph;
        }

        public String glyphFor(int style) {
            switch (style) {
                case NavState.STYLE_BASIC:   return basicGlyph;
                case NavState.STYLE_ASCII_1: return ascii1Glyph;
                case NavState.STYLE_ARROW:   return glyph;
                case NavState.STYLE_ASCII_3: return ascii3Glyph;
                case NavState.STYLE_EMOJI:   return emojiGlyph;
                default:                     return basicGlyph;
            }
        }
    }

    private Maneuver() {}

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
