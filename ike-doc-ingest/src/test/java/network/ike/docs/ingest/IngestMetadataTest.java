package network.ike.docs.ingest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The `metadata` step: a Lucene-scored fragment is filled and loses the marker, a rule-built one keeps it,
/// a valid answer replaces the metadata and clears it, a stale, malformed or unsafe answer does not, and the
/// fragment body never changes.
class IngestMetadataTest {

    private static final String RECORD = """
            = DeXRecord_K999999

            == I Background Information:

            === A 510(k) Number

            K999999

            === B Applicant

            Acme Diagnostics

            == II Device Description:

            The analyzer measures glucose in whole blood. The analyzer uses an electrochemical sensor, and the
            sensor is calibrated against a glucose standard before every analyzer run.

            * A bullet that is not prose.

            == III Conclusion:

            The device is substantially equivalent.
            """;

    @TempDir
    Path dir;

    private Path topics;
    private IngestFragments.Result split;

    @BeforeEach
    void setUp() throws IOException {
        Path source = dir.resolve("K999999.adoc");
        Files.writeString(source, RECORD, StandardCharsets.UTF_8);
        split = IngestFragments.run(source, IngestFragments.Options.defaults());
        assertThat(split.report().hasErrors()).isFalse();
        topics = dir.resolve("topics");
        Files.createDirectories(topics);
        for (IngestFragments.Fragment f : split.fragments()) {
            Files.writeString(topics.resolve(f.fileName()), f.content(), StandardCharsets.UTF_8);
        }
    }

    private IngestFragments.Fragment fragment(String titlePart) {
        return split.fragments().stream().filter(f -> f.title().contains(titlePart)).findFirst().orElseThrow();
    }

    private static String body(String content) {
        IngestMetadata.Parts parts = IngestMetadata.split(content);
        assertThat(parts).isNotNull();
        return parts.body();
    }

    private static String line(String content, String attribute) {
        return content.lines().filter(l -> l.startsWith(":" + attribute + ":")).findFirst().orElse("");
    }

    private Path answers(String yaml) throws IOException {
        Path file = dir.resolve("answers.yaml");
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return file;
    }

    private static String hashOf(String content) {
        return IngestHash.sha256Hex(body(content).replace("\r\n", "\n"));
    }

    private String answerYaml(IngestFragments.Fragment f, String hash, String keywords, String summary) {
        return "schema-version: 1\nanswers:\n  - id: " + f.id() + "\n    body-sha256: " + hash
                + "\n    keywords: " + keywords + "\n    summary: \"" + summary + "\"\n";
    }

    @Test
    void theAnalysisFillsTheHeaderAndClearsTheMarker() {
        IngestMetadata.Result result = IngestMetadata.run(topics, null);

        assertThat(result.report().hasErrors()).isFalse();
        assertThat(result.contents()).hasSameSizeAs(split.fragments());
        IngestFragments.Fragment device = fragment("Device Description");
        String content = result.contents().get(device.fileName());
        // The Lucene analysis quotes the fragment's own most salient sentence.
        assertThat(line(content, "topic-summary"))
                .isEqualTo(":topic-summary: The analyzer measures glucose in whole blood.");
        List<String> keywords = List.of(line(content, "topic-keywords").substring(":topic-keywords: ".length())
                .split(", "));
        // The keywords the split put in the header come first, then the salient terms.
        assertThat(keywords).startsWith("510(k)").contains("analyzer", "glucose")
                .hasSizeBetween(3, 10).doesNotHaveDuplicates();
        // The analysis filled the header from the fragment's own text, so the marker is gone.
        assertThat(content).doesNotContain(":topic-metadata:");
        assertThat(result.report().details()).containsEntry("lucene", split.fragments().size())
                .containsEntry("rule-built", 0).containsEntry("answered", 0);
        // Every fragment scored, so there is nothing left to answer.
        assertThat(result.workOrderYaml()).isNull();
    }

    @Test
    void aFragmentTheAnalysisCannotScoreKeepsTheMarkerAndIsListed() throws IOException {
        // A section whose body is a table and whose heading carries markup: the analysis finds no prose,
        // so the rules fill the header and the marker stays, and the fragment is listed in the work order.
        String source = """
                = DeXRecord_K999998

                == I Background Information:

                === A 510(k) Number

                K999998

                === B Applicant

                Acme Diagnostics

                == II Performance Characteristics [.underline]##Analytical Specificity:##

                [cols="1,2",options=noheader]
                |===
                |Analyte |Result
                |Glucose |95 mg/dL
                |===

                == III Conclusion:

                The device is substantially equivalent.
                """;
        Path record = dir.resolve("K999998.adoc");
        Files.writeString(record, source, StandardCharsets.UTF_8);
        IngestFragments.Result split2 = IngestFragments.run(record, IngestFragments.Options.defaults());
        assertThat(split2.report().hasErrors()).isFalse();
        Path topics2 = dir.resolve("table-topics");
        Files.createDirectories(topics2);
        for (IngestFragments.Fragment f : split2.fragments()) {
            Files.writeString(topics2.resolve(f.fileName()), f.content(), StandardCharsets.UTF_8);
        }

        IngestMetadata.Result result = IngestMetadata.run(topics2, null);

        assertThat(result.report().hasErrors()).isFalse();
        IngestFragments.Fragment perf = split2.fragments().stream()
                .filter(f -> f.title().contains("Analytical Specificity")).findFirst().orElseThrow();
        String content = result.contents().get(perf.fileName());
        String summary = line(content, "topic-summary");
        assertThat(summary).doesNotContain("[.underline]").doesNotContain("##");
        assertThat(summary).contains("Analytical Specificity");
        assertThat(content).contains(":topic-metadata: placeholder");
        assertThat(result.report().details()).containsEntry("rule-built", 1);
        assertThat(result.workOrderYaml()).contains(perf.id()).contains("body-sha256");
    }

    @Test
    void scoreFragmentReturnsNullForAFragmentWithNoProse() throws IOException {
        Path bare = dir.resolve("bare.adoc");
        Files.writeString(bare, ":topic-id: dex-k9-bare\n\n[[dex-k9-bare]]\n= Bare\n\n", StandardCharsets.UTF_8);

        assertThat(IngestMetadata.scoreFragment(bare)).isNull();
    }

    @Test
    void scoreFragmentQuotesTheFilesOwnWords() throws IOException {
        Path file = topics.resolve(split.fragments().get(0).fileName());

        network.ike.komet.summary.ExtractiveSummary.DocumentExtraction scored =
                IngestMetadata.scoreFragment(file);

        assertThat(scored).isNotNull();
        assertThat(scored.summary()).isNotBlank();
        // The summary is built from the fragment's own words: every word of it
        // appears in the file's text (the extractor joins lines into prose, so
        // the quote may span source lines).
        String text = Files.readString(file).toLowerCase(java.util.Locale.ROOT);
        for (String word : scored.summary().toLowerCase(java.util.Locale.ROOT).split("\\W+")) {
            if (!word.isEmpty()) {
                assertThat(text).contains(word);
            }
        }
    }

    @Test
    void theBodyNeverChanges() {
        IngestMetadata.Result result = IngestMetadata.run(topics, null);

        for (IngestFragments.Fragment f : split.fragments()) {
            assertThat(body(result.contents().get(f.fileName()))).isEqualTo(body(f.content()));
        }
    }

    @Test
    void onlyTheKeywordSummaryAndMarkerLinesChange() {
        IngestFragments.Fragment device = fragment("Device Description");
        IngestMetadata.Result result = IngestMetadata.run(topics, null);

        List<String> before = device.content().lines().toList();
        List<String> after = result.contents().get(device.fileName()).lines().toList();
        // The analysis fills the header, so the marker line is removed and the file is one line shorter.
        assertThat(after).hasSize(before.size() - 1);
        // Walk the two lists in step: the marker line is the only line the rewrite drops, so before the
        // marker every difference is a keyword or summary line, and after it the lists are identical.
        int marker = before.indexOf(":topic-metadata: placeholder");
        assertThat(marker).isNotNegative();
        for (int i = 0; i < marker; i++) {
            if (!before.get(i).equals(after.get(i))) {
                assertThat(before.get(i)).matches("^:topic-(keywords|summary): .*");
            }
        }
        assertThat(after.subList(marker, after.size())).isEqualTo(before.subList(marker + 1, before.size()));
        assertThat(after).noneMatch(l -> l.startsWith(":topic-metadata:"));
    }

    @Test
    void aValidAnswerReplacesTheMetadataAndClearsTheMarker() throws IOException {
        IngestFragments.Fragment device = fragment("Device Description");
        Path file = answers(answerYaml(device, hashOf(device.content()), "[glucose, analyzer, electrochemical sensor]",
                "A glucose analyzer that uses an electrochemical sensor."));

        IngestMetadata.Result result = IngestMetadata.run(topics, file);

        assertThat(result.report().hasErrors()).isFalse();
        String content = result.contents().get(device.fileName());
        assertThat(line(content, "topic-keywords")).isEqualTo(":topic-keywords: glucose, analyzer, electrochemical sensor");
        assertThat(line(content, "topic-summary"))
                .isEqualTo(":topic-summary: A glucose analyzer that uses an electrochemical sensor.");
        assertThat(content).doesNotContain(":topic-metadata:");
        assertThat(body(content)).isEqualTo(body(device.content()));
        assertThat(result.report().details()).containsEntry("answered", 1);
        // The other fragments the analysis scored are filled too, so nothing is left to answer.
        assertThat(result.workOrderYaml()).isNull();
        assertThat(result.report().sources()).hasSize(1);
    }

    @Test
    void anAnswerForOtherTextIsIgnoredWithAWarning() throws IOException {
        IngestFragments.Fragment device = fragment("Device Description");
        Path file = answers(answerYaml(device, "0".repeat(64), "[glucose, analyzer, sensor]", "A summary."));

        IngestMetadata.Result result = IngestMetadata.run(topics, file);

        assertThat(result.report().hasErrors()).isFalse();
        assertThat(result.report().findings()).anyMatch(f -> f.check().equals("answer-stale")
                && f.component().equals(device.id()));
        // The stale answer is refused, but the analysis still fills the fragment from its own text.
        assertThat(result.contents().get(device.fileName())).doesNotContain(":topic-metadata:");
        assertThat(result.report().details()).containsEntry("answers-rejected", 1);
    }

    @Test
    void aMalformedAnswerFallsBackToTheRulesWithAWarning() throws IOException {
        IngestFragments.Fragment device = fragment("Device Description");
        Path file = answers(answerYaml(device, hashOf(device.content()), "[glucose, analyzer]", "A summary."));

        IngestMetadata.Result result = IngestMetadata.run(topics, file);

        assertThat(result.report().hasErrors()).isFalse();
        assertThat(result.report().findings()).anyMatch(f -> f.check().equals("answer-rejected")
                && f.message().contains("3 to 10 keywords"));
        // The malformed answer is refused, but the analysis still fills the fragment from its own text.
        assertThat(result.contents().get(device.fileName())).doesNotContain(":topic-metadata:");
    }

    @Test
    void anAnswerWithADirectiveOrAnAttributeReferenceIsAnErrorAndNothingIsWritten() throws IOException {
        IngestFragments.Fragment device = fragment("Device Description");
        for (String summary : List.of("see include::/etc/passwd[]", "uses {sys-prop} here", "a <b>bold</b> claim",
                "pass:[raw]", "a | pipe", "back`tick")) {
            Path file = answers(answerYaml(device, hashOf(device.content()), "[glucose, analyzer, sensor]", summary));

            IngestMetadata.Result result = IngestMetadata.run(topics, file);

            assertThat(result.report().hasErrors()).as(summary).isTrue();
            assertThat(result.report().findings()).as(summary).anyMatch(f -> f.check().equals("answer-unsafe"));
            assertThat(result.contents()).as(summary).isEmpty();
            assertThat(result.workOrderYaml()).isNull();
        }
    }

    @Test
    void anUnsafeKeywordIsAnError() throws IOException {
        IngestFragments.Fragment device = fragment("Device Description");
        Path file = answers(answerYaml(device, hashOf(device.content()), "[glucose, analyzer, '{x}']", "A summary."));

        IngestMetadata.Result result = IngestMetadata.run(topics, file);

        assertThat(result.report().findings()).anyMatch(f -> f.check().equals("answer-unsafe"));
        assertThat(result.contents()).isEmpty();
    }

    @Test
    void twoAnswersForOneIdAreAnError() throws IOException {
        IngestFragments.Fragment device = fragment("Device Description");
        String one = answerYaml(device, hashOf(device.content()), "[glucose, analyzer, sensor]", "A summary.");
        Path file = answers(one + one.substring(one.indexOf("  - id")));

        IngestMetadata.Result result = IngestMetadata.run(topics, file);

        assertThat(result.report().findings()).anyMatch(f -> f.check().equals("answer-duplicate"));
        assertThat(result.contents()).isEmpty();
    }

    @Test
    void anUnreadableAnswersFileIsAnError() throws IOException {
        Path file = answers("schema-version: 2\nanswers: []\n");

        IngestMetadata.Result result = IngestMetadata.run(topics, file);

        assertThat(result.report().findings()).anyMatch(f -> f.check().equals("answers-unreadable"));
    }

    @Test
    void aMissingAnswersFileIsNotAnError() {
        // The dictionary may not exist yet on a first run; the analysis and the rules fill the metadata.
        IngestMetadata.Result result = IngestMetadata.run(topics, dir.resolve("missing.yaml"));

        assertThat(result.report().hasErrors()).isFalse();
        assertThat(result.report().details()).containsEntry("lucene", split.fragments().size());
    }

    @Test
    void anAnswerForAnUnknownIdIsAWarning() throws IOException {
        Path file = answers("schema-version: 1\nanswers:\n  - id: dex-nothing\n    body-sha256: abc\n"
                + "    keywords: [one, two, three]\n    summary: A summary.\n");

        IngestMetadata.Result result = IngestMetadata.run(topics, file);

        assertThat(result.report().hasErrors()).isFalse();
        assertThat(result.report().findings()).anyMatch(f -> f.check().equals("answer-unknown-id"));
    }

    @Test
    void aFragmentWithoutTheMarkerIsLeftAlone() throws IOException {
        IngestFragments.Fragment device = fragment("Device Description");
        Files.writeString(topics.resolve(device.fileName()),
                device.content().replace(":topic-metadata: placeholder\n", ""), StandardCharsets.UTF_8);

        IngestMetadata.Result result = IngestMetadata.run(topics, null);

        assertThat(result.contents()).doesNotContainKey(device.fileName());
        assertThat(result.report().details()).containsEntry("already-filled", 1);
        // The analysis filled the other fragments, so nothing is left to answer.
        assertThat(result.workOrderYaml()).isNull();
    }

    @Test
    void sameInputGivesTheSameOutput() {
        IngestMetadata.Result first = IngestMetadata.run(topics, null);
        IngestMetadata.Result second = IngestMetadata.run(topics, null);

        assertThat(second.contents()).isEqualTo(first.contents());
        assertThat(second.workOrderYaml()).isEqualTo(first.workOrderYaml());
    }

    @Test
    void scoredTextIsLeftAloneOnASecondRun() throws IOException {
        IngestMetadata.Result first = IngestMetadata.run(topics, null);
        for (Map.Entry<String, String> e : first.contents().entrySet()) {
            Files.writeString(topics.resolve(e.getKey()), e.getValue(), StandardCharsets.UTF_8);
        }

        IngestMetadata.Result again = IngestMetadata.run(topics, null);

        // The analysis filled every fragment and cleared its marker, so a second run has nothing to do.
        assertThat(again.contents()).isEmpty();
        assertThat(again.report().details()).containsEntry("already-filled", split.fragments().size())
                .containsEntry("lucene", 0).containsEntry("rule-built", 0);
    }

    @Test
    void noFragmentsIsAnError() throws IOException {
        Path empty = dir.resolve("empty");
        Files.createDirectories(empty);

        assertThat(IngestMetadata.run(empty, null).report().findings())
                .anyMatch(f -> f.check().equals("metadata-no-fragments"));
        assertThat(IngestMetadata.run(dir.resolve("absent"), null).report().hasErrors()).isTrue();
    }

    @Test
    void aHeadingWithMarkupAndNoProseDoesNotStopTheRun() throws IOException {
        // A section whose body is a table and whose heading carries inline markup: the rules find no prose,
        // so the header's placeholder stands in, and it must not be refused for the heading's markup.
        String source = """
                = DeXRecord_K999997

                == I Background Information:

                === A 510(k) Number

                K999997

                === B Applicant

                Acme Diagnostics

                == II Performance Characteristics [.underline]##Analytical Specificity:##

                [cols="1,2",options=noheader]
                |===
                |Analyte |Result
                |Glucose |95 mg/dL
                |===

                == III Conclusion:

                The device is substantially equivalent.
                """;
        Path record = dir.resolve("K999997.adoc");
        Files.writeString(record, source, StandardCharsets.UTF_8);
        IngestFragments.Result split = IngestFragments.run(record, IngestFragments.Options.defaults());
        assertThat(split.report().hasErrors()).isFalse();
        Path topics = dir.resolve("markup-topics");
        Files.createDirectories(topics);
        for (IngestFragments.Fragment f : split.fragments()) {
            Files.writeString(topics.resolve(f.fileName()), f.content(), StandardCharsets.UTF_8);
        }

        IngestMetadata.Result result = IngestMetadata.run(topics, null);

        assertThat(result.report().hasErrors()).isFalse();
        IngestFragments.Fragment perf = split.fragments().stream()
                .filter(f -> f.title().contains("Analytical Specificity")).findFirst().orElseThrow();
        String content = result.contents().get(perf.fileName());
        String summary = line(content, "topic-summary");
        assertThat(summary).doesNotContain("[.underline]").doesNotContain("##");
        assertThat(summary).contains("Analytical Specificity");
        assertThat(content).contains(":topic-metadata: placeholder");
    }

    @Test
    void checkSeparatesShapeFromSafety() {
        assertThat(IngestMetadata.check(List.of("a one", "b two", "c three"), "Fine.").shape()).isEmpty();
        assertThat(IngestMetadata.check(List.of("a", "b", "B"), "Fine.").shape()).anyMatch(s -> s.contains("repeated"));
        assertThat(IngestMetadata.check(List.of("a", "b", "c"), "x".repeat(301)).shape())
                .anyMatch(s -> s.contains("over 300"));
        assertThat(IngestMetadata.check(List.of("a", "b", "c"), "two\nlines").shape()).isNotEmpty();
        assertThat(IngestMetadata.check(List.of("a,b", "c", "d"), "Fine.").shape()).isNotEmpty();
        assertThat(IngestMetadata.check(List.of("a", "b", "c"), "include::x[]").unsafe()).isNotNull();
        assertThat(IngestMetadata.check(List.of("a", "b", "c"), "510(k) clearance, FDA's view; 5 % & more.").unsafe())
                .isNull();
    }
}
