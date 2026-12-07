package io.github.jaibalaji90.intake;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TextAnalysisTest {
    @Test
    void countsCombiningMarksAndMixedLineEndings() {
        byte[] payload = "cafe\u0301 42\r\n\rதமிழ்\n".getBytes(UTF_8);
        assertThat(TextAnalysis.analyze(payload)).isEqualTo(new TextAnalysis.Result(3, 3));
    }

    @Test
    void punctuationAndEmojiAreNotWords() {
        assertThat(TextAnalysis.analyze(" — ✨ ".getBytes(UTF_8)))
                .isEqualTo(new TextAnalysis.Result(1, 0));
    }
}
