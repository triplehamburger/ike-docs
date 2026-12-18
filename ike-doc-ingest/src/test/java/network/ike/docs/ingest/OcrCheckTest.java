package network.ike.docs.ingest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The OCR check end to end on files: when it runs, what a work order holds, how answers are validated and
/// applied, and what is written.
class OcrCheckTest {

    private static final String TEXT = String.join("\n",
            "= Sample device summary",
            "",
            "The rnodel K230440 was tested in a 5 mL cell.",
            "Testing of sterilizaton was validated for the device. The the unit passed.",
            "",
            "The device passed sterili-",
            "zation testing in the lab.",
            "");

    @TempDir
    Path dir;

    Path out;
    Path adoc;
    Path scanned;

    @BeforeEach
    void setUp() throws IOException {
        out = Files.createDirectories(dir.resolve("out"));
        adoc = out.resolve("K.adoc");
        Files.writeString(adoc, TEXT, StandardCharsets.UTF_8);
        scanned = dir.resolve("scan.pdf");
        DexTexts.writeBlankPdf(scanned, 3);
    }

    private OcrCheck.Outcome run(Path pdf, String converterOutput, Path answers) throws IOException {
        return OcrCheck.run(pdf, adoc, converterOutput, new OcrCheck.Settings(false, answers, null));
    }

    private OcrSuspects.Scan scan() {
        return OcrSuspects.scan(TEXT, WordList.bundled(), OcrSuspects.Mode.WHOLE_DOCUMENT);
    }

    private OcrSuspects.Suspect suspect(String token) {
        return scan().suspects().stream().filter(s -> s.token().equals(token)).findFirst().orElseThrow();
    }

    private Map<String, Object> answer(OcrSuspects.Suspect s, String action, String run, String replacement) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("id", s.id());
        a.put("context-sha256", s.sentenceSha256());
        a.put("action", action);
        if (run != null) {
            a.put("run", run);
        }
        if (replacement != null) {
            a.put("replacement", replacement);
        }
        return a;
    }

    @SafeVarargs
    private Path answers(Map<String, Object>... answers) throws IOException {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema-version", 1);
        root.put("answers", List.of(answers));
        Path file = dir.resolve("answers.yaml");
        Files.writeString(file, IngestYaml.dump(root), StandardCharsets.UTF_8);
        return file;
    }

    private List<String> checks(OcrCheck.Outcome o) {
        return o.report().findings().stream().map(Finding::check).toList();
    }

    // ---- when the step runs ----

    @Test
    void theSignalsDecideWhetherTheStepRuns() {
        assertThat(OcrCheck.decide(true, "tagged", "text").run()).isTrue();
        assertThat(OcrCheck.decide(true, null, "text").mode()).isEqualTo(OcrSuspects.Mode.WHOLE_DOCUMENT);
        assertThat(OcrCheck.decide(false, "docling", "text").signals()).containsExactly("converter-engine=docling");
        OcrCheck.Decision tables = OcrCheck.decide(false, "tagged", "x\n// OCR transcription of a.png (picture)\n");
        assertThat(tables.run()).isTrue();
        assertThat(tables.mode()).isEqualTo(OcrSuspects.Mode.TABLES_ONLY);
        OcrCheck.Decision skip = OcrCheck.decide(false, "layout", "plain text");
        assertThat(skip.run()).isFalse();
        assertThat(skip.reason()).contains("text layer").contains("without OCR");
        assertThat(OcrCheck.decide(null, null, "plain").run()).isFalse();
    }

    @Test
    void theEngineIsReadFromTheConvertersLastLine() {
        assertThat(OcrCheck.engineOf("Wrote K.adoc (1234 characters, docling engine)\n  note")).isEqualTo("docling");
        assertThat(OcrCheck.engineOf("Wrote a (5 characters, tagged engine)\nWrote b (9 characters, layout engine)"))
                .isEqualTo("layout");
        assertThat(OcrCheck.engineOf("nothing useful")).isNull();
        assertThat(OcrCheck.engineOf(null)).isNull();
    }

    @Test
    void aTextLayerPdfSkipsTheStepAndTheReportSaysWhy() throws IOException {
        Path pdf = dir.resolve("text.pdf");
        DexTexts.writePdf(pdf, List.of("The model was tested in a small cell and then it passed the test fully."));

        OcrCheck.Outcome outcome = run(pdf, "Wrote K.adoc (900 characters, tagged engine)", null);

        assertThat(outcome.decision().run()).isFalse();
        assertThat(outcome.report().details()).containsEntry("status", "skipped")
                .containsEntry("signal-no-text-layer", false).containsEntry("signal-converter-engine", "tagged");
        assertThat(String.valueOf(outcome.report().details().get("reason"))).contains("text layer");
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
        assertThat(out.resolve(OcrCheck.REPORT)).exists();
        assertThat(out.resolve(OcrCheck.WORK_ORDER)).doesNotExist();
        assertThat(out.resolve(OcrCheck.DIFF)).doesNotExist();
        assertThat(out.resolve("K.ocr.adoc")).doesNotExist();
    }

    @Test
    void answersGivenToASkippedStepAreNotReadAndAreSaidSo() throws IOException {
        Path pdf = dir.resolve("text.pdf");
        DexTexts.writePdf(pdf, List.of("The model was tested in a small cell and then it passed the test fully."));

        OcrCheck.Outcome outcome = run(pdf, null, answers(answer(suspect("rnodel"), "keep", null, null)));

        assertThat(outcome.decision().run()).isFalse();
        assertThat(checks(outcome)).containsExactly("ocrcheck-answers-unused");
    }

    @Test
    void theSkipSettingSkipsEvenAScan() throws IOException {
        OcrCheck.Outcome outcome = OcrCheck.run(scanned, adoc, null, new OcrCheck.Settings(true, null, null));

        assertThat(outcome.report().details()).containsEntry("status", "skipped");
        assertThat(String.valueOf(outcome.report().details().get("reason"))).contains("ike.convert.ocrcheck.skip");
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
        assertThat(out.resolve(OcrCheck.WORK_ORDER)).doesNotExist();
    }

    // ---- with no answers ----

    @Test
    void withNoAnswersTheStepOnlyListsTheSuspects() throws IOException {
        OcrCheck.Outcome outcome = run(scanned, null, null);

        assertThat(outcome.decision().run()).isTrue();
        assertThat(outcome.applied()).isZero();
        assertThat(outcome.open()).isEqualTo(4);
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
        assertThat(out.resolve("K.ocr.adoc")).doesNotExist();
        assertThat(out.resolve(OcrCheck.DIFF)).doesNotExist();
        String order = Files.readString(out.resolve(OcrCheck.WORK_ORDER));
        assertThat(order).contains("ocrcheck-work-order").contains("id: ocr-0001").contains("token: rnodel")
                .contains("context-sha256: " + suspect("rnodel").sentenceSha256()).contains("hints")
                .contains("widest-run").contains("Never change a token with a digit");
        assertThat(outcome.report().details()).containsEntry("status", "checked").containsEntry("suspects", 4)
                .containsEntry("applied", 0).containsEntry("open", 4);
        assertThat(outcome.report().hasErrors()).isFalse();
    }

    // ---- applying answers ----

    @Test
    void validAnswersAreAppliedAndRecordedInTheDiffAndTheOriginalIsKept() throws IOException {
        Path file = answers(
                answer(suspect("rnodel"), "replace", null, "model"),
                answer(suspect("sterilizaton"), "replace", null, "sterilization"),
                answer(suspect("The the"), "replace", "The the unit", "The unit"),
                answer(suspect("sterili-zation"), "replace", null, "sterilization"));

        OcrCheck.Outcome outcome = run(scanned, null, file);

        assertThat(outcome.applied()).isEqualTo(4);
        assertThat(outcome.open()).isZero();
        assertThat(Files.readString(adoc)).isEqualTo(String.join("\n",
                "= Sample device summary",
                "",
                "The model K230440 was tested in a 5 mL cell.",
                "Testing of sterilization was validated for the device. The unit passed.",
                "",
                "The device passed sterilization testing in the lab.",
                ""));
        assertThat(Files.readString(out.resolve("K.ocr.adoc"))).isEqualTo(TEXT);
        String diff = Files.readString(out.resolve(OcrCheck.DIFF));
        assertThat(diff).contains("4 change(s)")
                .contains("@@ -3,1 +3,1 @@ ocr-0001 ocr-confusion")
                .contains("-The rnodel K230440 was tested in a 5 mL cell.")
                .contains("+The model K230440 was tested in a 5 mL cell.")
                .contains("-Testing of sterilizaton was validated for the device. The the unit passed.")
                .contains("+Testing of sterilization was validated for the device. The the unit passed.");
        assertThat(diff).contains("@@ -6,2 +6,1 @@").contains("-The device passed sterili-").contains("-zation testing in the lab.")
                .contains("+The device passed sterilization testing in the lab.");
        assertThat(out.resolve(OcrCheck.WORK_ORDER)).doesNotExist();
        assertThat(outcome.report().details()).containsEntry("applied", 4).containsEntry("answered", 4)
                .containsEntry("original", "K.ocr.adoc").containsEntry("diff", "ocrcheck.diff");
        assertThat((List<?>) outcome.report().details().get("changes")).hasSize(4);
        assertThat(IngestYaml.dump(outcome.report().details())).contains("before: rnodel").contains("after: model");
    }

    @Test
    void aKeepAnswerClosesTheSuspectAndChangesNothing() throws IOException {
        OcrCheck.Outcome outcome = run(scanned, null, answers(answer(suspect("rnodel"), "keep", null, null)));

        assertThat(outcome.applied()).isZero();
        assertThat(outcome.open()).isEqualTo(3);
        assertThat(outcome.report().details()).containsEntry("kept", 1).containsEntry("answered", 1);
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
        assertThat(Files.readString(out.resolve(OcrCheck.WORK_ORDER))).doesNotContain("token: rnodel");
    }

    @Test
    void aRunWithNeighbourWordsMayBeReplaced() throws IOException {
        OcrCheck.Outcome outcome = run(scanned, null,
                answers(answer(suspect("rnodel"), "replace", "The rnodel K230440", "The model K230440")));

        assertThat(outcome.applied()).isEqualTo(1);
        assertThat(Files.readString(adoc)).contains("The model K230440 was tested");
    }

    @Test
    void aStaleHashIsIgnoredWithAWarningAndTheSuspectStaysOpen() throws IOException {
        Map<String, Object> a = answer(suspect("rnodel"), "replace", null, "model");
        a.put("context-sha256", "0".repeat(64));

        OcrCheck.Outcome outcome = run(scanned, null, answers(a));

        assertThat(checks(outcome)).contains("ocr-answer-stale");
        assertThat(outcome.report().hasErrors()).isFalse();
        assertThat(outcome.applied()).isZero();
        assertThat(outcome.open()).isEqualTo(4);
        assertThat(outcome.report().details()).containsEntry("stale", 1);
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
    }

    @Test
    void anUnknownIdIsIgnoredWithAWarning() throws IOException {
        Map<String, Object> a = answer(suspect("rnodel"), "replace", null, "model");
        a.put("id", "ocr-0999");

        OcrCheck.Outcome outcome = run(scanned, null, answers(a));

        assertThat(checks(outcome)).contains("ocr-answer-unknown-id");
        assertThat(outcome.applied()).isZero();
    }

    @Test
    void anAnswerWithBadShapeStopsTheRunWithNothingChanged() throws IOException {
        Map<String, Object> noHash = new LinkedHashMap<>(answer(suspect("rnodel"), "replace", null, "model"));
        noHash.remove("context-sha256");
        Map<String, Object> badAction = answer(suspect("rnodel"), "delete", null, null);

        for (Map<String, Object> bad : List.of(noHash, badAction)) {
            OcrCheck.Outcome outcome = run(scanned, null, answers(bad));

            assertThat(checks(outcome)).contains("ocr-answers-unreadable");
            assertThat(outcome.report().hasErrors()).isTrue();
            assertThat(Files.readString(adoc)).isEqualTo(TEXT);
            assertThat(out.resolve("K.ocr.adoc")).doesNotExist();
        }
        Path wrongSchema = dir.resolve("old.yaml");
        Files.writeString(wrongSchema, "schema-version: 2\nanswers: []\n");
        assertThat(checks(run(scanned, null, wrongSchema))).contains("ocr-answers-unreadable");
        Path notYaml = dir.resolve("bad.yaml");
        Files.writeString(notYaml, "answers: [unclosed\n");
        assertThat(run(scanned, null, notYaml).report().hasErrors()).isTrue();
    }

    @Test
    void twoAnswersForOneSuspectStopTheRun() throws IOException {
        Map<String, Object> a = answer(suspect("rnodel"), "replace", null, "model");

        OcrCheck.Outcome outcome = run(scanned, null, answers(a, a));

        assertThat(checks(outcome)).contains("ocr-answer-duplicate");
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
    }

    @Test
    void aReplacementWithMarkupIsAnErrorAndNothingIsWritten() throws IOException {
        List<String> forbidden = List.of("mo::del", "mo{del}", "mo<del>", "mo[del]", "mo|del", "mo`del", "mo\\del",
                "mo$del", "include::x[]", "{x}");
        for (String replacement : forbidden) {
            OcrCheck.Outcome outcome = run(scanned, null,
                    answers(answer(suspect("rnodel"), "replace", null, replacement),
                            answer(suspect("sterilizaton"), "replace", null, "sterilization")));

            assertThat(checks(outcome)).as(replacement).contains("ocr-answer-unsafe");
            assertThat(outcome.report().hasErrors()).isTrue();
            assertThat(outcome.applied()).isZero();
            assertThat(Files.readString(adoc)).as(replacement).isEqualTo(TEXT);
            assertThat(out.resolve("K.ocr.adoc")).doesNotExist();
            assertThat(out.resolve(OcrCheck.DIFF)).doesNotExist();
        }
    }

    @Test
    void aProtectedTokenCannotBeChangedOrAdded() throws IOException {
        OcrSuspects.Suspect s = suspect("rnodel");

        OcrCheck.Outcome changed = run(scanned, null,
                answers(answer(s, "replace", "The rnodel K230440", "The model K230441")));
        OcrCheck.Outcome dropped = run(scanned, null,
                answers(answer(s, "replace", "The rnodel K230440", "The model")));
        OcrCheck.Outcome added = run(scanned, null, answers(answer(s, "replace", null, "model2")));
        OcrCheck.Outcome identifier = run(scanned, null, answers(answer(s, "replace", null, "ISO")));

        assertThat(messages(changed)).contains("protected token 'K230440'");
        assertThat(messages(dropped)).contains("protected token 'K230440'");
        assertThat(messages(added)).contains("identifier-like token 'model2'");
        assertThat(messages(identifier)).contains("identifier-like token 'ISO'");
        for (OcrCheck.Outcome o : List.of(changed, dropped, added, identifier)) {
            assertThat(checks(o)).contains("ocr-answer-rejected");
            assertThat(o.applied()).isZero();
        }
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
    }

    private String messages(OcrCheck.Outcome o) {
        return String.join(" | ", o.report().findings().stream().map(Finding::message).toList());
    }

    @Test
    void aChangeOutsideTheSuspectAndItsRunIsRefused() throws IOException {
        OcrSuspects.Suspect s = suspect("rnodel");

        OcrCheck.Outcome farRun = run(scanned, null,
                answers(answer(s, "replace", "The rnodel K230440 was tested in", "The model K230440 was tested in")));
        OcrCheck.Outcome otherRun = run(scanned, null,
                answers(answer(s, "replace", "sterilizaton was validated", "sterilization was validated")));
        OcrCheck.Outcome longer = run(scanned, null,
                answers(answer(s, "replace", null, "model and then a long additional explanation of the whole device")));
        OcrCheck.Outcome same = run(scanned, null, answers(answer(s, "replace", null, "rnodel")));
        OcrCheck.Outcome blank = run(scanned, null, answers(answer(s, "replace", null, " ")));
        OcrCheck.Outcome padded = run(scanned, null, answers(answer(s, "replace", null, "model ")));

        for (OcrCheck.Outcome o : List.of(farRun, otherRun, longer, same, blank, padded)) {
            assertThat(checks(o)).contains("ocr-answer-rejected");
            assertThat(o.applied()).isZero();
            assertThat(o.open()).isEqualTo(4);
        }
        assertThat(messages(farRun)).contains("not the suspect with up to 2 words");
        assertThat(Files.readString(adoc)).isEqualTo(TEXT);
    }

    @Test
    void twoAnswersMayNotOverlap() throws IOException {
        String text = "Use teh devce now.\n";
        Files.writeString(adoc, text);
        OcrSuspects.Scan scan = OcrSuspects.scan(text, WordList.bundled(), OcrSuspects.Mode.WHOLE_DOCUMENT);
        assertThat(scan.suspects()).hasSize(2);

        OcrCheck.Outcome outcome = run(scanned, null, answers(
                answer(scan.suspects().get(0), "replace", "teh devce", "the device"),
                answer(scan.suspects().get(1), "replace", null, "device")));

        assertThat(outcome.applied()).isEqualTo(1);
        assertThat(messages(outcome)).contains("overlaps the run of another answer");
        assertThat(Files.readString(adoc)).isEqualTo("Use the device now.\n");
    }

    // ---- coverage ----

    @Test
    void aFixThatLeavesMorePdfWordsMissingIsRefused() throws IOException {
        Path pdf = dir.resolve("withteh.pdf");
        DexTexts.writePdf(pdf, List.of("The device was tested. The teh unit passed the check, and the teh run also passed."));
        Files.writeString(adoc, "The device was tested. The teh unit passed the check, and the teh run also passed.\n");
        String converter = "Wrote K.adoc (80 characters, docling engine)";
        OcrSuspects.Scan scan = OcrSuspects.scan(Files.readString(adoc), WordList.bundled(),
                OcrSuspects.Mode.WHOLE_DOCUMENT);
        assertThat(scan.suspects()).hasSize(2);

        OcrCheck.Outcome outcome = run(pdf, converter, answers(
                answer(scan.suspects().get(0), "replace", null, "tea")));

        assertThat(messages(outcome)).contains("more of the PDF's words missing");
        assertThat(outcome.applied()).isZero();
        assertThat(outcome.report().details()).containsEntry("signal-no-text-layer", false)
                .containsEntry("mode", "whole-document");
    }

    @Test
    void aFixThatBringsTheOutputNearerThePdfIsApplied() throws IOException {
        Path pdf = dir.resolve("text.pdf");
        DexTexts.writePdf(pdf, List.of("The device was tested. The unit passed the check, and the run also passed well."));
        Files.writeString(adoc, "The device was tested. The teh unit passed the check, and the run also passed well.\n");
        OcrSuspects.Scan scan = OcrSuspects.scan(Files.readString(adoc), WordList.bundled(),
                OcrSuspects.Mode.WHOLE_DOCUMENT);

        OcrCheck.Outcome outcome = run(pdf, "Wrote K.adoc (80 characters, docling engine)", answers(
                answer(scan.suspects().get(0), "replace", "The teh unit", "The unit")));

        assertThat(outcome.applied()).isEqualTo(1);
        assertThat(Files.readString(adoc)).isEqualTo(
                "The device was tested. The unit passed the check, and the run also passed well.\n");
    }

    // ---- the same every time ----

    @Test
    void twoRunsOnTheSameInputWriteTheSameBytes() throws IOException {
        Path file = answers(
                answer(suspect("rnodel"), "replace", null, "model"),
                answer(suspect("sterilizaton"), "keep", null, null));
        run(scanned, null, file);
        Map<String, byte[]> first = snapshot(out);

        Files.writeString(adoc, TEXT);
        Files.delete(out.resolve("K.ocr.adoc"));
        run(scanned, null, file);
        Map<String, byte[]> second = snapshot(out);

        assertThat(first.keySet()).containsExactlyInAnyOrder("K.adoc", "K.ocr.adoc", "ocrcheck.yaml",
                "ocrcheck-work-order.yaml", "ocrcheck.diff");
        assertThat(second.keySet()).isEqualTo(first.keySet());
        first.forEach((name, bytes) -> assertThat(second.get(name)).as(name).isEqualTo(bytes));
    }

    private static Map<String, byte[]> snapshot(Path dir) throws IOException {
        Map<String, byte[]> files = new java.util.TreeMap<>();
        try (var list = Files.list(dir)) {
            for (Path p : list.toList()) {
                files.put(p.getFileName().toString(), Files.readAllBytes(p));
            }
        }
        return files;
    }

    @Test
    void staleOutputsOfAnEarlierRunAreRemoved() throws IOException {
        Files.writeString(out.resolve("ocrcheck-work-order.yaml"), "old");
        Files.writeString(out.resolve("ocrcheck.diff"), "old");
        Files.writeString(out.resolve("K.ocr.adoc"), "old");

        OcrCheck.run(scanned, adoc, null, new OcrCheck.Settings(true, null, null));

        assertThat(out.resolve("ocrcheck-work-order.yaml")).doesNotExist();
        assertThat(out.resolve("ocrcheck.diff")).doesNotExist();
        assertThat(out.resolve("K.ocr.adoc")).doesNotExist();
        assertThat(new ArrayList<>(List.of(out.toFile().list()))).contains("ocrcheck.yaml");
    }

    @Test
    void anExtraWordFileClosesSuspects() throws IOException {
        Path words = Files.writeString(dir.resolve("words.txt"), "# project words\nrnodel\n");

        OcrCheck.Outcome outcome = OcrCheck.run(scanned, adoc, null, new OcrCheck.Settings(false, null, words));

        assertThat(outcome.open()).isEqualTo(3);
        assertThat(String.valueOf(outcome.report().details().get("word-list"))).endsWith("+words.txt");
    }
}
