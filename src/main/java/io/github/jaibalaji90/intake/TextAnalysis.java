package io.github.jaibalaji90.intake;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

final class TextAnalysis {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*");

    private TextAnalysis() {}

    static Result analyze(byte[] payload) {
        String text = new String(payload, StandardCharsets.UTF_8);
        return new Result((int) text.lines().count(), (int) WORD.matcher(text).results().count());
    }

    record Result(int lines, int words) {}
}
