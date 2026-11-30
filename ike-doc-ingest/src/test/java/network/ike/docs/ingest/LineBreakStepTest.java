package network.ike.docs.ingest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The `linebreak` step's checks, with plain functions standing in for the line
/// breaker: only a change of line breaks is accepted, and any other change keeps
/// every file as it was.
class LineBreakStepTest {

    private static final String ONE = "First sentence. Second sentence; third clause.\n";
    private static final String TWO = "Another paragraph, with words.\n";

    @TempDir
    Path dir;

    private Path write(String name, String text) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    /** Break after every period and semicolon: a change of line breaks only. */
    private static String breakAtPunctuation(String text) {
        return text.replace(". ", ".\n").replace("; ", ";\n");
    }

    @Test
    void aChangeOfLineBreaksIsWrittenAndRecorded() throws Exception {
        Path a = write("a.adoc", ONE);
        Path b = write("b.adoc", TWO);

        LineBreakStep.Result result = LineBreakStep.run(List.of(b, a), text -> text, Map.of());
        assertThat(result.changed()).isEmpty();

        result = LineBreakStep.run(List.of(b, a), LineBreakStepTest::breakAtPunctuation, Map.of("maxLineLength", "64"));

        assertThat(result.report().hasErrors()).isFalse();
        assertThat(result.changed()).containsOnlyKeys(a);
        assertThat(Files.readString(a)).isEqualTo("First sentence.\nSecond sentence;\nthird clause.\n");
        assertThat(Files.readString(b)).isEqualTo(TWO);
        assertThat(result.report().details()).containsEntry("files", 2).containsEntry("reformatted-files", 1)
                .containsEntry("words", 10L).containsKey("settings");
    }

    @Test
    void aChangedWordKeepsEveryFileAsItWasAndFails() throws Exception {
        Path a = write("a.adoc", ONE);
        Path b = write("b.adoc", TWO);

        LineBreakStep.Result result = LineBreakStep.run(List.of(a, b),
                text -> text.contains("Another") ? text.replace("words", "word") : breakAtPunctuation(text), Map.of());

        assertThat(result.report().hasErrors()).isTrue();
        assertThat(result.report().findings()).singleElement().satisfies(f -> {
            assertThat(f.check()).isEqualTo("linebreak-words-changed");
            assertThat(f.component()).isEqualTo("b.adoc");
        });
        assertThat(result.changed()).isEmpty();
        assertThat(Files.readString(a)).isEqualTo(ONE);
        assertThat(Files.readString(b)).isEqualTo(TWO);
        assertThat(result.report().details()).containsEntry("reformatted-files", 0);
    }

    @Test
    void aChangeOtherThanLineBreaksIsCaughtEvenWhenTheWordsMatch() throws Exception {
        Path a = write("a.adoc", ONE);

        LineBreakStep.Result result = LineBreakStep.run(List.of(a),
                text -> text.replace("sentence;", "sentence,"), Map.of());

        assertThat(result.report().findings()).singleElement()
                .satisfies(f -> assertThat(f.check()).isEqualTo("linebreak-text-changed"));
        assertThat(Files.readString(a)).isEqualTo(ONE);
    }

    @Test
    void aFailingLineBreakerIsAFindingNotAnException() throws Exception {
        Path a = write("a.adoc", ONE);

        LineBreakStep.Result result = LineBreakStep.run(List.of(a), text -> {
            throw new IllegalStateException("boom");
        }, Map.of());

        assertThat(result.report().findings()).singleElement().satisfies(f -> {
            assertThat(f.check()).isEqualTo("linebreak-failed");
            assertThat(f.message()).contains("boom");
        });
        assertThat(Files.readString(a)).isEqualTo(ONE);
    }

    @Test
    void textThatDiffersOnlyInLineBreaksNormalisesToTheSameForm() {
        String broken = breakAtPunctuation(ONE);

        assertThat(broken).isNotEqualTo(ONE);
        assertThat(LineBreakStep.normalise(broken)).isEqualTo(LineBreakStep.normalise(ONE));
        assertThat(LineBreakStep.normalise("a \n  b\t\tc\n")).isEqualTo("a b c");
        assertThat(IngestHash.sha256Hex(LineBreakStep.normalise(broken)))
                .isEqualTo(IngestHash.sha256Hex(LineBreakStep.normalise(ONE)));
    }

    @Test
    void wordsAreCountedAsTheSplitCountsThem() {
        assertThat(LineBreakStep.words("The 510(k) number, K999999: Fig. 3 -- ok")).containsExactly(
                "the", "510", "k", "number", "k999999", "fig", "3", "ok");
    }

    @Test
    void theSameInputGivesTheSameReportAndFiles() throws Exception {
        Path a = write("a.adoc", ONE);
        LineBreakStep.Result first = LineBreakStep.run(List.of(a), LineBreakStepTest::breakAtPunctuation, Map.of());
        String afterFirst = Files.readString(a);

        LineBreakStep.Result again = LineBreakStep.run(List.of(a), LineBreakStepTest::breakAtPunctuation, Map.of());

        assertThat(Files.readString(a)).isEqualTo(afterFirst);
        assertThat(again.changed()).isEmpty();
        assertThat(IngestYaml.reportToYaml(first.report())).isNotEmpty();
    }
}
