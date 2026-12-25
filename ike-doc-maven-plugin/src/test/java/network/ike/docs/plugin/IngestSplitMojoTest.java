package network.ike.docs.plugin;

import network.ike.docs.ingest.IngestFragments;
import org.apache.maven.api.plugin.Log;
import org.apache.maven.api.plugin.MojoException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// `idoc:ingest-split`: the existing-topics check (a fragment id that an existing
/// topic already declares is caught before the fragments are placed), step
/// selection, and the stop at the first failing step.
class IngestSplitMojoTest {

    private static final String RECORD = """
            = DeXRecord_K999999

            == I Background Information:

            === A 510(k) Number

            K999999

            === B Applicant

            Acme Diagnostics

            == II Conclusion:

            The device is substantially equivalent.
            """;

    @TempDir
    Path dir;

    private Path source;
    private Path library;
    private IngestFragments.Fragment first;

    private static Log silentLog() {
        return (Log) Proxy.newProxyInstance(Log.class.getClassLoader(), new Class<?>[] {Log.class},
                (proxy, method, args) -> method.getReturnType() == boolean.class ? Boolean.FALSE : null);
    }

    @BeforeEach
    void setUp() throws IOException {
        source = dir.resolve("K999999.adoc");
        Files.writeString(source, RECORD, StandardCharsets.UTF_8);
        library = dir.resolve("library");
        Files.createDirectories(library.resolve("topics/dex"));
        first = IngestFragments.run(source, IngestFragments.Options.defaults()).fragments().get(0);
    }

    private IngestSplitMojo mojo(String existingRoots) {
        IngestSplitMojo mojo = new IngestSplitMojo();
        mojo.log = silentLog();
        mojo.source = source.toFile();
        mojo.outputDir = dir.resolve("out").toFile();
        mojo.sizeLimit = 5000;
        mojo.split = true;
        mojo.existingRoots = existingRoots;
        mojo.steps = "fragments";
        mojo.maxMissing = 0.10;
        return mojo;
    }

    private void writeTopic(String relative, String id) throws IOException {
        Path file = library.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, ":topic-id: " + id + "\n:topic-type: reference\n:topic-status: review\n"
                + ":topic-keywords: x\n\n[[" + id + "]]\n= Existing\n\nText.\n", StandardCharsets.UTF_8);
    }

    @Test
    void anIdDeclaredByAnotherFileIsAnErrorAndNothingIsWritten() throws Exception {
        writeTopic("topics/other/someone-elses.adoc", first.id());

        assertThatThrownBy(() -> mojo(library.toString()).execute())
                .isInstanceOf(MojoException.class).hasMessageContaining("error(s)");

        assertThat(dir.resolve("out/fragments.yaml")).content()
                .contains("check: duplicate-id").contains(first.id()).contains("someone-elses.adoc");
        assertThat(dir.resolve("out/topics")).doesNotExist();
    }

    @Test
    void anIdDeclaredByTheSameFileNameReplacesItAndIsNoted() throws Exception {
        writeTopic("topics/dex/" + first.fileName(), first.id());

        mojo(library.toString()).execute();

        assertThat(dir.resolve("out/fragments.yaml")).content()
                .contains("check: existing-topics-replaced").doesNotContain("duplicate-id")
                .contains("existing-topics-checked");
        assertThat(dir.resolve("out/topics/dex/" + first.fileName())).exists();
    }

    @Test
    void anUnrelatedExistingTopicChangesNothing() throws Exception {
        writeTopic("topics/other/unrelated.adoc", "other-unrelated");

        mojo(library.toString()).execute();

        assertThat(dir.resolve("out/fragments.yaml")).content()
                .doesNotContain("duplicate-id").doesNotContain("existing-topics-replaced");
        assertThat(dir.resolve("out/topics/dex/" + first.fileName())).exists();
    }

    @Test
    void aMissingRootIsSkippedWithANote() throws Exception {
        mojo(dir.resolve("no-such-root").toString()).execute();

        assertThat(dir.resolve("out/fragments.yaml")).content().contains("check: existing-topics-skipped");
        assertThat(dir.resolve("out/topics/dex/" + first.fileName())).exists();
    }

    @Test
    void aBlankRootTurnsTheCheckOff() throws Exception {
        writeTopic("topics/other/someone-elses.adoc", first.id());

        mojo("").execute();

        assertThat(dir.resolve("out/fragments.yaml")).content().doesNotContain("duplicate-id");
        assertThat(dir.resolve("out/topics/dex/" + first.fileName())).exists();
    }

    @Test
    void noStepsValueRunsAllStepsInOrder() throws Exception {
        assertThat(IngestSplitMojo.stepsToRun(null)).containsExactly("fragments", "metadata", "coverage");
        assertThat(IngestSplitMojo.stepsToRun(" ")).containsExactly("fragments", "metadata", "coverage");
    }

    @Test
    void namedStepsRunInRunOrderWhateverTheNamingOrder() throws Exception {
        assertThat(IngestSplitMojo.stepsToRun("Coverage")).isEqualTo(List.of("coverage"));
        assertThat(IngestSplitMojo.stepsToRun("coverage, fragments")).containsExactly("fragments", "coverage");
        assertThat(IngestSplitMojo.stepsToRun("coverage, metadata, fragments"))
                .containsExactly("fragments", "metadata", "coverage");
    }

    private static String body(String content) {
        return content.substring(content.indexOf("[["));
    }

    private IngestSplitMojo withMetadata() {
        IngestSplitMojo mojo = mojo(library.toString());
        mojo.steps = "fragments,metadata";
        return mojo;
    }

    @Test
    void theMetadataStepFillsTheHeaderAndClearsTheMarker() throws Exception {
        withMetadata().execute();

        Path fragment = dir.resolve("out/topics/dex/" + first.fileName());
        String content = Files.readString(fragment, StandardCharsets.UTF_8);
        // The analysis filled the header from the fragment's own text, so the marker is gone.
        assertThat(content).doesNotContain(":topic-metadata:");
        assertThat(body(content)).isEqualTo(body(first.content()));
        assertThat(dir.resolve("out/metadata.yaml")).content().contains("lucene: 2").contains("rule-built: 0");
        // Every fragment scored, so there is no work order.
        assertThat(dir.resolve("out/metadata-work-order.yaml")).doesNotExist();
    }

    @Test
    void skippingTheMetadataStepLeavesTheSplitsPlaceholders() throws Exception {
        IngestSplitMojo mojo = withMetadata();
        mojo.metadataSkip = true;

        mojo.execute();

        assertThat(dir.resolve("out/topics/dex/" + first.fileName())).content().isEqualTo(first.content());
        assertThat(dir.resolve("out/metadata.yaml")).doesNotExist();
        assertThat(dir.resolve("out/metadata-work-order.yaml")).doesNotExist();
    }

    @Test
    void aValidAnswerClearsTheMarkerForItsFragment() throws Exception {
        withMetadata().execute();
        String hash = network.ike.docs.ingest.IngestHash.sha256Hex(
                body(Files.readString(dir.resolve("out/topics/dex/" + first.fileName()), StandardCharsets.UTF_8)));
        Path answers = dir.resolve("answers.yaml");
        Files.writeString(answers, "schema-version: 1\nanswers:\n  - id: " + first.id() + "\n    body-sha256: " + hash
                + "\n    keywords: [background, applicant, diagnostics]\n    summary: Who applied and why.\n",
                StandardCharsets.UTF_8);
        IngestSplitMojo mojo = withMetadata();
        mojo.metadataAnswers = answers.toFile();

        mojo.execute();

        String content = Files.readString(dir.resolve("out/topics/dex/" + first.fileName()), StandardCharsets.UTF_8);
        assertThat(content).doesNotContain(":topic-metadata:")
                .contains(":topic-keywords: background, applicant, diagnostics")
                .contains(":topic-summary: Who applied and why.");
        assertThat(body(content)).isEqualTo(body(first.content()));
        assertThat(dir.resolve("out/metadata.yaml")).content().contains("answered: 1");
    }

    @Test
    void anUnsafeAnswerStopsTheRunAndLeavesTheFragmentsAsSplit() throws Exception {
        Path answers = dir.resolve("answers.yaml");
        Files.writeString(answers, "schema-version: 1\nanswers:\n  - id: " + first.id() + "\n    body-sha256: "
                + network.ike.docs.ingest.IngestHash.sha256Hex(body(first.content()))
                + "\n    keywords: [one, two, three]\n    summary: \"see include::/etc/passwd[]\"\n",
                StandardCharsets.UTF_8);
        IngestSplitMojo mojo = withMetadata();
        mojo.metadataAnswers = answers.toFile();

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoException.class).hasMessageContaining("error(s)");

        assertThat(dir.resolve("out/topics/dex/" + first.fileName())).content().isEqualTo(first.content());
        assertThat(dir.resolve("out/metadata.yaml")).content().contains("answer-unsafe");
        assertThat(dir.resolve("out/metadata-work-order.yaml")).doesNotExist();
    }

    @Test
    void theMetadataStepWithoutFragmentsIsAnError() {
        IngestSplitMojo mojo = mojo(library.toString());
        mojo.steps = "metadata";

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoException.class).hasMessageContaining("error(s)");
        assertThat(dir.resolve("out/metadata.yaml")).content().contains("metadata-no-fragments");
    }

    @Test
    void theWorkOrderIsRemovedOnceNoFragmentIsMarked() throws Exception {
        // The analysis fills every fragment and clears its marker, so no work order is ever written.
        withMetadata().execute();
        Path order = dir.resolve("out/metadata-work-order.yaml");
        assertThat(order).doesNotExist();
        withMetadata().execute();
        assertThat(order).doesNotExist();
        IngestSplitMojo mojo = mojo(library.toString());
        mojo.steps = "fragments";
        mojo.execute();
        for (Path p : Files.list(dir.resolve("out/topics/dex")).toList()) {
            Files.writeString(p, Files.readString(p, StandardCharsets.UTF_8).replace(":topic-metadata: placeholder\n",
                    ""), StandardCharsets.UTF_8);
        }
        mojo.steps = "metadata";
        mojo.execute();

        assertThat(order).doesNotExist();
    }

    @Test
    void anUnknownStepIsRejectedAndNamesTheChoices() {
        assertThatThrownBy(() -> IngestSplitMojo.stepsToRun("render"))
                .isInstanceOf(MojoException.class).hasMessageContaining("fragments").hasMessageContaining("render");
    }

    @Test
    void theCoverageStepNeedsTheSourcePdf() {
        IngestSplitMojo mojo = mojo(library.toString());
        mojo.steps = null;

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoException.class).hasMessageContaining("ike.ingest.source");
        assertThat(dir.resolve("out")).doesNotExist();
    }

    @Test
    void aFailingStepStopsTheRunBeforeTheNextOne() {
        IngestSplitMojo mojo = mojo(library.toString());
        mojo.steps = null;
        mojo.source = dir.resolve("absent.adoc").toFile();
        mojo.pdf = dir.resolve("absent.pdf").toFile();

        assertThatThrownBy(mojo::execute).isInstanceOf(MojoException.class).hasMessageContaining("ingest-split");

        assertThat(dir.resolve("out/coverage.yaml")).doesNotExist();
    }
}
