package network.ike.docs.ingest;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// The built-in gates, each against the files the stages write.
class IngestGatesTest {

    @TempDir
    Path dir;

    private GateContext context(Path source, Map<String, String> parameters) {
        return new GateContext(dir, source, parameters, line -> { });
    }

    private static String checks(GateResult r) {
        return r.findings().stream().map(f -> f.severity() + ":" + f.check()).sorted()
                .collect(Collectors.joining(","));
    }

    // ---- fidelity -------------------------------------------------------

    private void convertReport(Object fidelity, List<Finding> findings) throws IOException {
        Map<String, Object> details = fidelity == null ? Map.of() : Map.of("fidelity", fidelity);
        Files.writeString(dir.resolve("convert.yaml"), IngestYaml.reportToYaml(
                new IngestReport("ingest-convert", List.of(), details, findings, List.of())));
    }

    @Test
    void fidelity_passedIsClean() throws IOException {
        convertReport("passed", List.of());
        GateResult r = new FidelityGate().run(context(null, Map.of()));
        assertThat(r.hasErrors()).isFalse();
        assertThat(r.skipped()).isFalse();
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void fidelity_failedIsAnErrorWithTheConverterMessage() throws IOException {
        convertReport("failed", List.of(Finding.warning("fidelity-failed", "K1.pdf",
                "the fidelity check exited with code 1; last output: 2 tables differ")));
        GateResult r = new FidelityGate().run(context(null, Map.of()));
        assertThat(checks(r)).isEqualTo("ERROR:fidelity-failed");
        assertThat(r.findings().get(0).message()).contains("2 tables differ");
    }

    @Test
    void fidelity_turnedOffInConvertIsSkipped() throws IOException {
        convertReport("skipped", List.of());
        assertThat(new FidelityGate().run(context(null, Map.of())).skipped()).isTrue();
    }

    @Test
    void fidelity_noRecordedResultIsAWarning() throws IOException {
        convertReport("not run", List.of());
        assertThat(checks(new FidelityGate().run(context(null, Map.of())))).isEqualTo("WARNING:fidelity-not-run");
    }

    @Test
    void fidelity_noConvertReportIsAnError() throws IOException {
        assertThat(checks(new FidelityGate().run(context(null, Map.of())))).isEqualTo("ERROR:input-missing");
    }

    @Test
    void fidelity_readsTheReportNextToANamedAdoc() throws IOException {
        Path other = Files.createDirectories(dir.resolve("elsewhere"));
        Files.writeString(other.resolve("convert.yaml"), IngestYaml.reportToYaml(new IngestReport("ingest-convert",
                List.of(), Map.of("fidelity", "passed"), List.of(), List.of())));
        GateResult r = new FidelityGate().run(context(null, Map.of("adoc", other.resolve("K1.adoc").toString())));
        assertThat(r.hasErrors()).isFalse();
    }

    // ---- duplicates -----------------------------------------------------

    private Path fragment(String file, String id) throws IOException {
        Path topics = Files.createDirectories(dir.resolve("fragments/topics/dex"));
        Path f = topics.resolve(file);
        Files.writeString(f, "// " + id + "\n:topic-id: " + id + "\n:topic-type: reference\n\n[[" + id + "]]\n= T\n\nBody.\n",
                StandardCharsets.UTF_8);
        return f;
    }

    private Path existing(String root, String file, String id) throws IOException {
        Path d = Files.createDirectories(dir.resolve(root).resolve("topics/dex"));
        Path f = d.resolve(file);
        Files.writeString(f, ":topic-id: " + id + "\n\n= Old\n", StandardCharsets.UTF_8);
        return f;
    }

    @Test
    void duplicates_distinctIdsPass() throws IOException {
        fragment("a.adoc", "dex-k1-a");
        fragment("b.adoc", "dex-k1-b");
        GateResult r = new DuplicatesGate().run(context(null, Map.of()));
        assertThat(r.hasErrors()).isFalse();
        assertThat(r.details().get("layers")).isEqualTo(List.of("ids", "similarity"));
    }

    @Test
    void duplicates_oneIdInTwoFragmentsIsAnError() throws IOException {
        fragment("a.adoc", "dex-k1-a");
        fragment("b.adoc", "dex-k1-a");
        GateResult r = new DuplicatesGate().run(context(null, Map.of()));
        assertThat(checks(r)).isEqualTo("ERROR:duplicate-id");
        assertThat(r.findings().get(0).message()).contains("dex/a.adoc").contains("dex/b.adoc");
    }

    @Test
    void duplicates_anExistingTopicWithAnotherFileNameIsAnError() throws IOException {
        fragment("a.adoc", "dex-k1-a");
        existing("existing", "other.adoc", "dex-k1-a");
        GateResult r = new DuplicatesGate().run(context(null,
                Map.of("existingRoots", dir.resolve("existing").toString())));
        assertThat(checks(r)).isEqualTo("ERROR:duplicate-id");
        assertThat(r.findings().get(0).message()).contains("other.adoc");
    }

    @Test
    void duplicates_anExistingTopicWithTheSameFileNameIsAReplacement() throws IOException {
        fragment("a.adoc", "dex-k1-a");
        existing("existing", "a.adoc", "dex-k1-a");
        GateResult r = new DuplicatesGate().run(context(null,
                Map.of("existingRoots", dir.resolve("existing").toString())));
        assertThat(checks(r)).isEqualTo("INFO:existing-topics-replaced");
        assertThat(r.hasErrors()).isFalse();
    }

    @Test
    void duplicates_aMissingExistingRootIsOnlyANote() throws IOException {
        fragment("a.adoc", "dex-k1-a");
        GateResult r = new DuplicatesGate().run(context(null, Map.of("existingRoots", dir.resolve("nope").toString())));
        assertThat(checks(r)).isEqualTo("INFO:existing-topics-skipped");
    }

    @Test
    void duplicates_noFragmentsIsAnError() throws IOException {
        assertThat(checks(new DuplicatesGate().run(context(null, Map.of())))).isEqualTo("ERROR:input-missing");
    }

    @Test
    void duplicates_aLayerAddedByAnotherModuleRunsInOrder() throws IOException {
        fragment("a.adoc", "dex-k1-a");
        DuplicateCheck extra = new DuplicateCheck() {
            @Override
            public String layer() {
                return "exact-text";
            }

            @Override
            public int order() {
                return 50;
            }

            @Override
            public List<Finding> check(Input input) {
                return List.of(Finding.error("duplicate-text", "dex/a.adoc", "the same text is in dex/b.adoc"));
            }
        };
        GateResult r = new DuplicatesGate(List.of(new SimilarityCheck(), extra, new IdCheck()))
                .run(context(null, Map.of()));
        assertThat(r.details().get("layers")).isEqualTo(List.of("ids", "exact-text", "similarity"));
        assertThat(checks(r)).isEqualTo("ERROR:duplicate-text");
    }

    @Test
    void similarity_nearIdenticalBodiesAreReported() throws IOException {
        Path topics = Files.createDirectories(dir.resolve("fragments/topics/dex"));
        String body = "The analyzer measures glucose in whole blood using an electrochemical sensor. "
                + "The sensor is calibrated against a glucose standard before every analyzer run. "
                + "Calibration results are recorded for each analyzer run of the device.";
        Files.writeString(topics.resolve("a.adoc"), "[[dex-k1-a]]\n= A\n\n" + body + "\n", StandardCharsets.UTF_8);
        Files.writeString(topics.resolve("b.adoc"), "[[dex-k1-b]]\n= B\n\n" + body + "\n", StandardCharsets.UTF_8);
        List<Finding> findings = new SimilarityCheck()
                .check(new DuplicateCheck.Input(dir.resolve("fragments/topics"), List.of()));
        assertThat(findings).anyMatch(f -> f.check().equals("duplicate-similarity")
                && f.component().equals("b.adoc"));
    }

    @Test
    void similarity_distinctBodiesPass() throws IOException {
        Path topics = Files.createDirectories(dir.resolve("fragments/topics/dex"));
        Files.writeString(topics.resolve("a.adoc"), "[[dex-k1-a]]\n= A\n\n"
                + "The analyzer measures glucose in whole blood using an electrochemical sensor. "
                + "The sensor is calibrated against a glucose standard before every analyzer run.\n",
                StandardCharsets.UTF_8);
        Files.writeString(topics.resolve("b.adoc"), "[[dex-k1-b]]\n= B\n\n"
                + "A court trial is a judicial proceeding before a judge. The court hears evidence "
                + "and reaches a verdict. Litigation in the court follows procedural rules.\n",
                StandardCharsets.UTF_8);
        assertThat(new SimilarityCheck()
                .check(new DuplicateCheck.Input(dir.resolve("fragments/topics"), List.of()))).isEmpty();
    }

    @Test
    void similarity_aShortTopicInsideALongOneIsNotADuplicate() throws IOException {
        Path topics = Files.createDirectories(dir.resolve("fragments/topics/dex"));
        // A short topic whose every word occurs in a long one: under the old
        // smaller-set share it scored 100% and warned; the Jaccard share of
        // all distinct words is far below the threshold.
        String shortBody = "The analyzer measures glucose in whole blood using an electrochemical sensor. "
                + "The sensor is calibrated against a glucose standard before every analyzer run.";
        String longBody = shortBody + " "
                + "Calibration results are recorded for each analyzer run of the device. "
                + "The device is substantially equivalent to the predicate device. "
                + "The applicant is Acme Diagnostics of Cambridge. "
                + "The 510(k) number is K999999 and the decision summary is published.";
        Files.writeString(topics.resolve("a-short.adoc"), "[[dex-k1-a]]\n= A\n\n" + shortBody + "\n",
                StandardCharsets.UTF_8);
        Files.writeString(topics.resolve("b-long.adoc"), "[[dex-k1-b]]\n= B\n\n" + longBody + "\n",
                StandardCharsets.UTF_8);
        assertThat(new SimilarityCheck()
                .check(new DuplicateCheck.Input(dir.resolve("fragments/topics"), List.of()))).isEmpty();
    }

    @Test
    void similarity_aFragmentWithTooLittleTextIsNotCompared() throws IOException {
        Path topics = Files.createDirectories(dir.resolve("fragments/topics/dex"));
        Files.writeString(topics.resolve("a.adoc"), "[[dex-k1-a]]\n= A\n\nShort.\n", StandardCharsets.UTF_8);
        Files.writeString(topics.resolve("b.adoc"), "[[dex-k1-b]]\n= B\n\nShort.\n", StandardCharsets.UTF_8);
        assertThat(new SimilarityCheck()
                .check(new DuplicateCheck.Input(dir.resolve("fragments/topics"), List.of()))).isEmpty();
    }

    @Test
    void similarity_aMissingFolderYieldsNothing() throws IOException {
        assertThat(new SimilarityCheck()
                .check(new DuplicateCheck.Input(dir.resolve("nope"), List.of()))).isEmpty();
    }

    // ---- coverage -------------------------------------------------------

    private void writePdf(Path file, List<String> pages) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : pages) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 9);
                    cs.setLeading(11);
                    cs.newLineAtOffset(30, 770);
                    for (String line : text.split("\n")) {
                        cs.showText(line);
                        cs.newLine();
                    }
                    cs.endText();
                }
            }
            doc.save(file.toFile());
        }
    }

    private static String prose(int page) {
        return IntStream.range(0, 12)
                .mapToObj(line -> "Sentence " + line + " of page " + page + " describes alpha" + page + "x" + line
                        + " and beta" + page + "y" + line + " in the validated assay.")
                .collect(Collectors.joining("\n"));
    }

    @Test
    void coverage_fragmentsThatHoldTheWordsPass() throws IOException {
        Path pdf = dir.resolve("K1.pdf");
        writePdf(pdf, List.of(prose(1), prose(2)));
        Path topics = Files.createDirectories(dir.resolve("fragments/topics/dex"));
        Files.writeString(topics.resolve("a.adoc"), prose(1) + "\n\n" + prose(2));
        GateResult r = new CoverageGate().run(context(pdf, Map.of()));
        assertThat(r.hasErrors()).isFalse();
        assertThat(r.details()).containsKeys("source-words", "missing-share", "max-missing");
    }

    @Test
    void coverage_missingWordsAreAnErrorAndMaxMissingCanAllowThem() throws IOException {
        Path pdf = dir.resolve("K1.pdf");
        writePdf(pdf, List.of(prose(1), prose(2)));
        Path topics = Files.createDirectories(dir.resolve("fragments/topics/dex"));
        Files.writeString(topics.resolve("a.adoc"), prose(1));
        assertThat(new CoverageGate().run(context(pdf, Map.of())).hasErrors()).isTrue();
        assertThat(new CoverageGate().run(context(pdf, Map.of("maxMissing", "0.9"))).hasErrors()).isFalse();
    }

    @Test
    void coverage_inputsThatAreMissingOrInvalidAreErrors() throws IOException {
        assertThat(checks(new CoverageGate().run(context(null, Map.of())))).isEqualTo("ERROR:input-missing");
        Path pdf = dir.resolve("K1.pdf");
        writePdf(pdf, List.of(prose(1)));
        assertThat(checks(new CoverageGate().run(context(pdf, Map.of())))).isEqualTo("ERROR:input-missing");
        Files.createDirectories(dir.resolve("fragments/topics"));
        assertThat(checks(new CoverageGate().run(context(pdf, Map.of("maxMissing", "lots")))))
                .isEqualTo("ERROR:max-missing-invalid");
    }
}
