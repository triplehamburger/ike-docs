package network.ike.docs.plugin;

import network.ike.docs.ingest.IngestReport;
import network.ike.docs.ingest.IngestYaml;
import org.apache.maven.api.plugin.Log;
import org.apache.maven.api.plugin.MojoException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The `idoc:ingest-validate` goal: which gates run, what a failed or relaxed
/// gate does to the goal, and the report it writes.
class IngestValidateMojoTest {

    private static final String FAKE_MAVEN = """
            import java.nio.file.*;

            public class FakeMvn {
                public static void main(String[] a) throws Exception {
                    String line = System.getProperty("user.dir") + " >";
                    for (int i = 1; i < a.length; i++) {
                        line += " " + a[i];
                    }
                    Files.writeString(Path.of(a[0]), line + "\\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    if (line.contains("BREAK")) {
                        System.out.println("topic dex-k1-one has no keywords");
                        System.exit(1);
                    }
                }
            }
            """;

    private static final String BODY = "Sentence one describes alpha and beta in the validated assay with gamma delta.";

    @TempDir
    Path dir;

    private Path pdf;
    private final List<String> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private Log recordingLog() {
        return (Log) Proxy.newProxyInstance(Log.class.getClassLoader(), new Class<?>[] {Log.class},
                (proxy, method, args) -> {
                    if (args != null && args.length > 0 && args[0] instanceof CharSequence text) {
                        if (method.getName().equals("error")) {
                            errors.add(text.toString());
                        } else if (method.getName().equals("warn")) {
                            warnings.add(text.toString());
                        }
                    }
                    return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                });
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static void writePdf(Path file, String text) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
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
            doc.save(file.toFile());
        }
    }

    private void convertReport(String fidelity) throws IOException {
        write(dir.resolve("out/convert.yaml"), IngestYaml.reportToYaml(new IngestReport("ingest-convert", List.of(),
                Map.of("fidelity", fidelity), List.of(), List.of())));
    }

    @BeforeEach
    void setUp() throws IOException {
        // The child Maven records its real working directory, which on macOS
        // resolves /var to /private/var; the temp dir is resolved the same way
        // so the recorded line and the expected one agree.
        dir = dir.toRealPath();
        pdf = dir.resolve("K1.pdf");
        writePdf(pdf, BODY + "\n" + BODY.replace("one", "two"));
        write(dir.resolve("out/fragments/topics/dex/k1-one.adoc"),
                ":topic-id: dex-k1-one\n:topic-type: reference\n\n[[dex-k1-one]]\n= T\n\n" + BODY + "\n"
                        + BODY.replace("one", "two") + "\n");
        convertReport("passed");
    }

    private IngestValidateMojo mojo() {
        IngestValidateMojo mojo = new IngestValidateMojo();
        mojo.log = recordingLog();
        mojo.source = pdf.toFile();
        mojo.outputDir = dir.resolve("out").toFile();
        mojo.maxMissing = 0.10;
        mojo.plugin = "network.ike.docs:ike-doc-maven-plugin";
        mojo.timeoutMinutes = 5;
        return mojo;
    }

    private IngestReport report() throws IOException {
        return IngestYaml.reportFromYaml(Files.readString(dir.resolve("out/validate.yaml")));
    }

    private String reportText() throws IOException {
        return Files.readString(dir.resolve("out/validate.yaml"));
    }

    @Test
    void aGoodRunPassesEveryGateAndSkipsTheRegistryGateWithoutAProject() throws Exception {
        mojo().execute();

        String yaml = reportText();
        assertThat(yaml).contains("goal: ingest-validate").contains("passed: true");
        assertThat(yaml).containsSubsequence("gate: fidelity", "outcome: PASSED", "gate: duplicates",
                "outcome: PASSED", "gate: coverage", "outcome: PASSED", "gate: registry", "outcome: SKIPPED");
        assertThat(report().hasErrors()).isFalse();
        assertThat(report().sources()).extracting(IngestReport.Source::path).containsExactly("K1.pdf");
    }

    @Test
    void aFailedFidelityResultStopsTheGoalAndIsInTheReport() throws Exception {
        convertReport("failed");

        assertThatThrownBy(mojo()::execute).isInstanceOf(MojoException.class)
                .hasMessageContaining("1 gate(s) failed: fidelity").hasMessageContaining("validate.yaml");

        assertThat(reportText()).contains("outcome: FAILED").contains("passed: false");
        assertThat(report().hasErrors()).isTrue();
        assertThat(errors).anyMatch(l -> l.contains("[fidelity-failed]"));
    }

    @Test
    void relaxingAGateLetsTheGoalPassAndTheReportSaysSo() throws Exception {
        convertReport("failed");
        IngestValidateMojo mojo = mojo();
        mojo.relax = "Fidelity";

        mojo.execute();

        String yaml = reportText();
        assertThat(yaml).contains("outcome: RELAXED").contains("relaxed-gates:").contains("- fidelity")
                .contains("passed: true");
        assertThat(report().hasErrors()).isFalse();
        assertThat(report().findings()).anyMatch(f -> f.check().equals("fidelity-failed")
                && f.severity() == network.ike.docs.ingest.Finding.Severity.WARNING);
        assertThat(warnings).anyMatch(l -> l.contains("relaxed gates: fidelity"));
    }

    @Test
    void gatesRunsOneGateAlone() throws Exception {
        convertReport("failed");
        IngestValidateMojo mojo = mojo();
        mojo.gates = "coverage";

        mojo.execute();

        String yaml = reportText();
        assertThat(yaml).contains("gate: coverage").doesNotContain("gate: fidelity").doesNotContain("gate: registry");
    }

    @Test
    void coverageThatLacksTheSourceWordsFailsTheGate() throws Exception {
        write(dir.resolve("out/fragments/topics/dex/k1-one.adoc"),
                ":topic-id: dex-k1-one\n\n= T\n\nSomething else entirely.\n");

        assertThatThrownBy(mojo()::execute).isInstanceOf(MojoException.class)
                .hasMessageContaining("coverage");
    }

    @Test
    void aRepeatedTopicIdFailsTheDuplicatesGate() throws Exception {
        write(dir.resolve("out/fragments/topics/dex/k1-two.adoc"),
                ":topic-id: dex-k1-one\n\n= T\n\n" + BODY + "\n");

        assertThatThrownBy(mojo()::execute).isInstanceOf(MojoException.class)
                .hasMessageContaining("duplicates");
        assertThat(reportText()).contains("check: duplicate-id");
    }

    @Test
    void anUnknownGateOrRelaxedGateIsRejectedBeforeAnythingRuns() {
        IngestValidateMojo unknown = mojo();
        unknown.gates = "nope";
        assertThatThrownBy(unknown::execute).isInstanceOf(MojoException.class)
                .hasMessageContaining("unknown gate 'nope'").hasMessageContaining("registry");
        IngestValidateMojo relaxed = mojo();
        relaxed.relax = "nope";
        assertThatThrownBy(relaxed::execute).isInstanceOf(MojoException.class)
                .hasMessageContaining("unknown relaxed gate 'nope'");
        assertThat(dir.resolve("out/validate.yaml")).doesNotExist();
    }

    @Test
    void theRegistryGateRunsTheProjectsRegistryCheckAsAChildMaven() throws Exception {
        Path project = Files.createDirectories(dir.resolve("project"));
        Path mvn = dir.resolve("FakeMvn.java");
        write(mvn, FAKE_MAVEN);
        Path calls = dir.resolve("calls.txt");
        String java = "\"" + Path.of(System.getProperty("java.home"), "bin", "java") + "\"";
        IngestValidateMojo mojo = mojo();
        mojo.gates = "registry";
        mojo.project = project.toFile();
        mojo.mavenCommand = java + " \"" + mvn + "\" \"" + calls + "\"";
        mojo.mavenArgs = "-o";
        mojo.requireMetadata = true;

        mojo.execute();

        List<String> lines = Files.readAllLines(calls);
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0)).startsWith(project + " >").contains(":topic-registry -pl topics").endsWith("-o")
                .contains("-Dike.ingest.requireMetadata=true");
        assertThat(reportText()).contains("gate: registry").contains("outcome: PASSED");
    }

    @Test
    void aFailingRegistryRunFailsTheGateWithTheChildsLastOutput() throws Exception {
        Path project = Files.createDirectories(dir.resolve("project"));
        Path mvn = dir.resolve("FakeMvn.java");
        write(mvn, FAKE_MAVEN);
        String java = "\"" + Path.of(System.getProperty("java.home"), "bin", "java") + "\"";
        IngestValidateMojo mojo = mojo();
        mojo.gates = "registry";
        mojo.project = project.toFile();
        mojo.mavenCommand = java + " \"" + mvn + "\" \"" + dir.resolve("calls.txt") + "\"";
        mojo.mavenArgs = "BREAK";

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoException.class)
                .hasMessageContaining("registry");

        assertThat(report().findings()).anyMatch(f -> f.check().equals("registry-failed")
                && f.message().contains("has no keywords"));
        assertThat(dir.resolve("out/build-registry.log")).exists();
    }

    @Test
    void theReportIsTheSameOnEveryRun() throws Exception {
        mojo().execute();
        String first = reportText();
        mojo().execute();
        assertThat(reportText()).isEqualTo(first);
    }

    @Test
    void namesAreSplitTrimmedAndLowerCased() {
        assertThat(IngestValidateMojo.names(" Fidelity , coverage,,")).containsExactly("fidelity", "coverage");
        assertThat(IngestValidateMojo.names(null)).isEmpty();
        assertThat(IngestValidateMojo.names("  ")).isEmpty();
    }
}
