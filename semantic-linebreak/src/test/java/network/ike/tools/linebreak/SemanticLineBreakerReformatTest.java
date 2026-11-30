package network.ike.tools.linebreak;

import org.asciidoctor.Asciidoctor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/// The in-process entry point of the line breaker, used by the ingest pipeline:
/// it returns the reformatted text without touching a file, changes only
/// paragraphs, and never resolves an include.
class SemanticLineBreakerReformatTest {

    private static Asciidoctor asciidoctor;

    @BeforeAll
    static void start() {
        asciidoctor = Asciidoctor.Factory.create();
    }

    @AfterAll
    static void stop() {
        asciidoctor.close();
    }

    private static final String SOURCE = """
            = Title

            First sentence. Second sentence; and a third, which is longer.

            ----
            Keep this. As it is.
            ----

            Last paragraph. Done.
            """;

    @Test
    void breaksParagraphsAndKeepsOtherBlocks() {
        SemanticLineBreaker.Reformatted result = new SemanticLineBreaker().reformat(asciidoctor, SOURCE);

        assertThat(result.text()).contains("First sentence.\nSecond sentence;\n")
                .contains("----\nKeep this. As it is.\n----\n").contains("Last paragraph.\nDone.\n");
        assertThat(result.paragraphs()).isEqualTo(2);
        assertThat(result.changes()).isEqualTo(2);
        assertThat(result.text()).endsWith("\n");
    }

    @Test
    void theSameSettingsAndSourceGiveTheSameText() {
        SemanticLineBreaker breaker = new SemanticLineBreaker();

        String once = breaker.reformat(asciidoctor, SOURCE).text();

        assertThat(breaker.reformat(asciidoctor, SOURCE).text()).isEqualTo(once);
        assertThat(breaker.reformat(asciidoctor, once).text()).isEqualTo(once);
        assertThat(breaker.reformat(asciidoctor, once).changes()).isZero();
    }

    @Test
    void settingsAreUsed() {
        SemanticLineBreaker breaker = new SemanticLineBreaker();
        breaker.setSentencesOnly(true);
        breaker.setClauseBreak(false);

        String text = breaker.reformat(asciidoctor, SOURCE).text();

        assertThat(text).contains("First sentence.\nSecond sentence; and a third, which is longer.");
    }

    @Test
    void anIncludeLineIsLeftAloneAndNeverResolved() {
        String source = "= Title\n\ninclude::/etc/hostname[]\n\nFirst long sentence. Second long sentence.\n";

        String text = new SemanticLineBreaker().reformat(asciidoctor, source).text();

        assertThat(text).isEqualTo(
                "= Title\n\ninclude::/etc/hostname[]\n\nFirst long sentence.\nSecond long sentence.\n");
    }

    @Test
    void aSourceWithoutATrailingNewlineKeepsThat() {
        String text = new SemanticLineBreaker().reformat(asciidoctor, "First long sentence. Second long sentence.").text();

        assertThat(text).isEqualTo("First long sentence.\nSecond long sentence.");
    }
}
