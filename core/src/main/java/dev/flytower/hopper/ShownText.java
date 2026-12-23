package dev.flytower.hopper;

/** Names people chose on the website, made fit to show in chat. */
final class ShownText {
    private static final int MAX = 64;

    private ShownText() {}

    /**
     * Without colours, line breaks or hidden characters that would make a message read as something
     * else, and not too long. Null when nothing is left.
     */
    static String clean(String name) {
        String plain = name.replaceAll("§.?", "")
                .replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "")
                .strip();
        if (plain.codePointCount(0, plain.length()) > MAX) {
            plain = plain.substring(0, plain.offsetByCodePoints(0, MAX)) + "…";
        }
        return plain.isEmpty() ? null : plain;
    }
}
