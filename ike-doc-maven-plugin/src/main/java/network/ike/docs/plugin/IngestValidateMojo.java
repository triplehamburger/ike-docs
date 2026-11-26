package network.ike.docs.plugin;

import network.ike.docs.ingest.Finding;
import network.ike.docs.ingest.GateContext;
import network.ike.docs.ingest.GateEngine;
import network.ike.docs.ingest.IngestHash;
import network.ike.docs.ingest.IngestReport;
import network.ike.docs.ingest.IngestYaml;
import org.apache.maven.api.plugin.MojoException;
import org.apache.maven.api.plugin.annotations.Mojo;
import org.apache.maven.api.plugin.annotations.Parameter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Check an ingested document with the gates, and write one report.
 *
 * <p>A gate is a named check that reads what the earlier stages wrote under
 * {@code ike.ingest.outputDir} and stops the run on an ERROR:
 *
 * <pre>
 *   fidelity    the fidelity result recorded in convert.yaml is "passed"
 *   duplicates  no fragment repeats a topic id (exact-text layer not built; similarity layer a placeholder)
 *   coverage    the fragments hold the source PDF's words, within ike.ingest.maxMissing
 *   registry    the DeX project's topic registry check passes (needs ike.ingest.project)
 * </pre>
 *
 * <p>With no {@code ike.validate.gates} all of them run, the full re-check.
 * {@code -Dike.validate.gates=coverage} runs one gate alone. The gates check the
 * files as they are now, not what the stages reported when they ran.
 *
 * <p>{@code -Dike.validate.relax=fidelity,coverage} turns the named gates down:
 * their errors are reported as warnings and the goal does not stop for them.
 * The report lists every relaxed gate, so a relaxed run is never mistaken for
 * a clean one.
 *
 * <p>The report is {@code validate.yaml} in the output directory: the outcome
 * of each gate ({@code PASSED}, {@code FAILED}, {@code RELAXED} or
 * {@code SKIPPED}), the gate details and every finding. The goal fails when any
 * gate failed.
 *
 * <p>The lint and log goals ({@code idoc:lint-site}, {@code idoc:lint-packages},
 * {@code idoc:scan-logs}) are not run by this goal; they need a rendered site
 * or a Maven build log.
 *
 * <pre>
 *   mvn idoc:ingest-validate -N -Dike.ingest.source=K230440.pdf
 * </pre>
 *
 * @since 145
 */
@Mojo(name = "ingest-validate")
public class IngestValidateMojo implements org.apache.maven.api.plugin.Mojo {

    @org.apache.maven.api.di.Inject
    org.apache.maven.api.plugin.Log log;

    /** The source PDF; the coverage gate needs it. */
    @Parameter(property = "ike.ingest.source")
    File source;

    /** The AsciiDoc file the convert stage wrote; the fidelity gate reads the {@code convert.yaml} next to it. Unset, {@code convert.yaml} in the output directory. */
    @Parameter(property = "ike.ingest.adoc")
    File adoc;

    /** Where the earlier stages wrote, and where {@code validate.yaml} is written. */
    @Parameter(property = "ike.ingest.outputDir", defaultValue = "${project.build.directory}/ingest")
    File outputDir;

    /** The gates to run, comma-separated; unset, all of them. */
    @Parameter(property = "ike.validate.gates")
    String gates;

    /** The gates to relax, comma-separated: their errors become warnings and do not stop the goal. */
    @Parameter(property = "ike.validate.relax")
    String relax;

    /** The share of the PDF's words the fragments may lack, from 0 to 1. */
    @Parameter(property = "ike.ingest.maxMissing", defaultValue = "0.10")
    double maxMissing;

    /** Directories of existing topics, comma-separated, that fragment ids are checked against; unset, fragments are compared only with each other. */
    @Parameter(property = "ike.fragments.existingRoots")
    String existingRoots;

    /** The DeX project; the registry gate runs only when it is set. */
    @Parameter(property = "ike.ingest.project")
    File project;

    /** Make a topic that still has placeholder keywords and summary an error in the registry gate. */
    @Parameter(property = "ike.ingest.requireMetadata", defaultValue = "false")
    boolean requireMetadata;

    /** The Maven command for the registry gate's child run; unset, the running Maven's launcher. */
    @Parameter(property = "ike.build.mavenCommand")
    String mavenCommand;

    /** Extra arguments for the registry gate's child Maven run. */
    @Parameter(property = "ike.build.mavenArgs")
    String mavenArgs;

    /** The plugin whose {@code topic-registry} goal the registry gate runs. */
    @Parameter(property = "ike.build.plugin", defaultValue = "network.ike.docs:ike-doc-maven-plugin")
    String plugin;

    /** The minutes the registry gate's child Maven may run before it is killed. */
    @Parameter(property = "ike.ingest.timeoutMinutes", defaultValue = "30")
    int timeoutMinutes;

    /** The report this goal writes, in the output directory. */
    static final String REPORT = "validate.yaml";

    /** Creates this goal instance. */
    public IngestValidateMojo() {}

    @Override
    public void execute() throws MojoException {
        Path out = outputDir.getAbsoluteFile().toPath();
        Path pdf = source == null ? null : source.getAbsoluteFile().toPath();
        Path reportFile = out.resolve(REPORT);

        Map<String, String> parameters = new LinkedHashMap<>();
        put(parameters, "adoc", adoc == null ? null : adoc.getAbsolutePath());
        put(parameters, "maxMissing", maxMissing);
        put(parameters, "existingRoots", existingRoots);
        put(parameters, "project", project == null ? null : project.getAbsolutePath());
        put(parameters, "requireMetadata", requireMetadata);
        put(parameters, "mavenCommand", mavenCommand);
        put(parameters, "mavenArgs", mavenArgs);
        put(parameters, "plugin", plugin);
        put(parameters, "timeoutMinutes", timeoutMinutes);

        GateEngine.Validation result;
        try {
            result = GateEngine.discover().with(new RegistryGate(log)).run(names(gates), names(relax),
                    new GateContext(out, pdf, parameters, line -> log.info("  " + line)));
        } catch (IllegalArgumentException e) {
            throw new MojoException("idoc:ingest-validate: " + e.getMessage(), e);
        }

        List<IngestReport.Source> sources = new ArrayList<>();
        try {
            if (pdf != null && Files.isRegularFile(pdf)) {
                sources.add(new IngestReport.Source(pdf.getFileName().toString(), IngestHash.sha256Hex(pdf)));
            }
            IngestYaml.writeAtomic(reportFile, IngestYaml.reportToYaml(result.toReport(sources)));
        } catch (IOException e) {
            throw new MojoException("idoc:ingest-validate could not write " + reportFile + ": " + e.getMessage(), e);
        }

        for (GateEngine.GateOutcome gate : result.gates()) {
            log.info("idoc:ingest-validate: " + gate.gate() + " " + gate.outcome());
            for (Finding f : gate.findings()) {
                String line = "[" + f.check() + "] " + f.component() + ": " + f.message();
                switch (f.severity()) {
                    case ERROR -> log.error(line);
                    case WARNING -> log.warn(line);
                    case INFO -> log.info(line);
                }
            }
        }
        if (!result.relaxed().isEmpty()) {
            log.warn("idoc:ingest-validate: relaxed gates: " + String.join(", ", result.relaxed()));
        }
        if (result.failed()) {
            throw new MojoException("idoc:ingest-validate: " + result.failedGates().size() + " gate(s) failed: "
                    + String.join(", ", result.failedGates()) + "; see " + reportFile);
        }
        log.info("idoc:ingest-validate: " + result.gates().size() + " gate(s) checked; report " + reportFile);
    }

    /**
     * The names in a comma-separated list, lower-cased.
     *
     * @param list the list, or null or blank for none
     * @return the names, empty for none
     */
    static List<String> names(String list) {
        List<String> names = new ArrayList<>();
        if (list != null) {
            for (String part : list.split(",")) {
                if (!part.isBlank()) {
                    names.add(part.strip().toLowerCase(Locale.ROOT));
                }
            }
        }
        return names;
    }

    private static void put(Map<String, String> parameters, String name, Object value) {
        if (value != null) {
            parameters.put(name, String.valueOf(value));
        }
    }
}
