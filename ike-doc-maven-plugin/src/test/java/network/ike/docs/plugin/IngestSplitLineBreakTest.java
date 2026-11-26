package network.ike.docs.plugin;

import network.ike.docs.ingest.LineBreakStep;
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
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The `linebreak` step of `idoc:ingest-split`, run with the real line breaker behind
/// `slb:reformat`: prose goes onto semantic lines, listings, tables and the header
/// stay as written, no word or character of text changes, skipping leaves the
/// splitter's output exactly, and two runs give identical files.
class IngestSplitLineBreakTest {

    private static final String RECORD = """
            = DeXRecord_K999999

            == I Background Information:

            === A 510(k) Number

            K999999

            === B Applicant

            Acme Diagnostics makes the device. The device is a test kit; it is used in a laboratory, and it is read
            by a technician. See Fig. 3 for details.

            ----
            Do not break. This line is a listing. Keep it, as written.
            ----

            |===
            |Name |Value
            |Alpha. Beta. |One. Two.
            |===

            == II Conclusion:

            The device is substantially equivalent. It has the same intended use as the predicate.
            """;

    private static final String LISTING = "----\nDo not break. This line is a listing. Keep it, as written.\n----\n";
    private static final String TABLE = "|===\n|Name |Value\n|Alpha. Beta. |One. Two.\n|===\n";

    @TempDir
    Path dir;

    private Path source;

    private static Log silentLog() {
        return (Log) Proxy.newProxyInstance(Log.class.getClassLoader(), new Class<?>[] {Log.class},
                (proxy, method, args) -> method.getReturnType() == boolean.class ? Boolean.FALSE : null);
    }

    @BeforeEach
    void setUp() throws IOException {
        source = dir.resolve("K999999.adoc");
        Files.writeString(source, RECORD, StandardCharsets.UTF_8);
    }

    private IngestSplitMojo mojo(String out, String steps, boolean skip) {
        IngestSplitMojo mojo = new IngestSplitMojo();
        mojo.log = silentLog();
        mojo.source = source.toFile();
        mojo.outputDir = dir.resolve(out).toFile();
        mojo.sizeLimit = 5000;
        mojo.split = true;
        mojo.existingRoots = "";
        mojo.steps = steps;
        mojo.maxMissing = 0.10;
        mojo.linebreakSkip = skip;
        return mojo;
    }

    /** Every fragment and assembly file under an output folder, by relative name. */
    private Map<String, String> files(String out) throws IOException {
        Map<String, String> files = new TreeMap<>();
        Path root = dir.resolve(out);
        for (String sub : List.of("topics/dex", "assembly")) {
            try (Stream<Path> list = Files.list(root.resolve(sub))) {
                for (Path f : list.toList()) {
                    files.put(sub + "/" + f.getFileName(), Files.readString(f));
                }
            }
        }
        return files;
    }

    private String fragmentWith(Map<String, String> files, String text) {
        return files.values().stream().filter(c -> c.contains(text)).findFirst().orElseThrow();
    }

    @Test
    void proseGoesOnSemanticLines() throws Exception {
        mojo("broken", "fragments,linebreak", false).execute();

        String applicant = fragmentWith(files("broken"), "Acme Diagnostics");
        assertThat(applicant).contains("Acme Diagnostics makes the device.\nThe device is a test kit;\n")
                .contains("See Fig. 3 for details.");
        assertThat(dir.resolve("broken/linebreak.yaml")).content().contains("reformatted-files:");
    }

    @Test
    void listingsTablesAndTheHeaderAreUntouched() throws Exception {
        mojo("plain", "fragments", false).execute();
        mojo("broken", "fragments,linebreak", false).execute();

        Map<String, String> plain = files("plain");
        Map<String, String> broken = files("broken");
        assertThat(broken.keySet()).isEqualTo(plain.keySet());
        String applicant = fragmentWith(broken, "Acme Diagnostics");
        assertThat(applicant).contains(LISTING).contains(TABLE);
        for (String name : plain.keySet()) {
            assertThat(headerOf(broken.get(name))).as(name).isEqualTo(headerOf(plain.get(name)));
        }
    }

    /** Everything before the heading of a fragment: the comment header and the topic attributes. */
    private static String headerOf(String fragment) {
        int heading = fragment.indexOf("\n= ");
        return heading < 0 ? fragment : fragment.substring(0, heading);
    }

    @Test
    void noWordAndNoCharacterOfTextChangesInAnyFile() throws Exception {
        mojo("plain", "fragments", false).execute();
        mojo("broken", "fragments,linebreak", false).execute();

        Map<String, String> plain = files("plain");
        Map<String, String> broken = files("broken");
        assertThat(plain.entrySet()).isNotEmpty();
        for (Map.Entry<String, String> e : plain.entrySet()) {
            String after = broken.get(e.getKey());
            assertThat(LineBreakStep.words(after)).as(e.getKey() + " words").isEqualTo(LineBreakStep.words(e.getValue()));
            assertThat(LineBreakStep.normalise(after)).as(e.getKey() + " text").isEqualTo(LineBreakStep.normalise(e.getValue()));
        }
        assertThat(broken).isNotEqualTo(plain);
    }

    @Test
    void skippingLeavesTheFilesExactlyAsTheSplitterWroteThem() throws Exception {
        mojo("plain", "fragments", false).execute();
        mojo("skipped", "fragments,linebreak", true).execute();

        assertThat(files("skipped")).isEqualTo(files("plain"));
        assertThat(dir.resolve("skipped/linebreak.yaml")).doesNotExist();
    }

    @Test
    void aSkippedRunRemovesTheReportOfAnEarlierRunAndRestoresTheSplittersFiles() throws Exception {
        mojo("plain", "fragments", false).execute();
        mojo("again", "fragments,linebreak", false).execute();
        assertThat(dir.resolve("again/linebreak.yaml")).exists();

        mojo("again", "fragments,linebreak", true).execute();

        assertThat(dir.resolve("again/linebreak.yaml")).doesNotExist();
        assertThat(files("again")).isEqualTo(files("plain"));
    }

    @Test
    void twoRunsGiveByteIdenticalFiles() throws Exception {
        mojo("one", "fragments,linebreak", false).execute();
        mojo("two", "fragments,linebreak", false).execute();

        assertThat(files("two")).isEqualTo(files("one"));
        assertThat(dir.resolve("two/linebreak.yaml")).hasSameTextualContentAs(dir.resolve("one/linebreak.yaml"));
    }

    @Test
    void runningTheStepAgainChangesNothing() throws Exception {
        mojo("one", "fragments,linebreak", false).execute();
        Map<String, String> first = files("one");

        mojo("one", "linebreak", false).execute();

        assertThat(files("one")).isEqualTo(first);
        assertThat(dir.resolve("one/linebreak.yaml")).content().contains("reformatted-files: 0");
    }

    @Test
    void theSettingsAreRecordedInTheReport() throws Exception {
        IngestSplitMojo mojo = mojo("broken", "fragments,linebreak", false);
        mojo.linebreakSentencesOnly = true;
        mojo.linebreakMaxLineLength = 80;
        mojo.execute();

        assertThat(dir.resolve("broken/linebreak.yaml")).content()
                .contains("sentencesOnly: 'true'").contains("maxLineLength: '80'");
        String applicant = fragmentWith(files("broken"), "Acme Diagnostics");
        assertThat(applicant).contains("Acme Diagnostics makes the device.\nThe device is a test kit; it is used");
    }

    @Test
    void theStepNeedsTheFragmentsFirst() {
        assertThatThrownBy(() -> mojo("empty", "linebreak", false).execute())
                .isInstanceOf(MojoException.class).hasMessageContaining("no fragments");
    }
}
