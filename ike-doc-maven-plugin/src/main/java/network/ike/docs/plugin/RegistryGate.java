package network.ike.docs.plugin;

import network.ike.docs.ingest.Finding;
import network.ike.docs.ingest.Gate;
import network.ike.docs.ingest.GateContext;
import network.ike.docs.ingest.GateResult;
import org.apache.maven.api.plugin.Log;
import org.apache.maven.api.plugin.MojoException;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The registry gate: does the DeX project's topic registry check pass?
 *
 * <p>It runs the build stage's {@code registry} step again, so it checks the
 * project as it is now: {@code idoc:topic-registry} in a child Maven, then the
 * reachability check from {@code index-dex-records.adoc}. A failed child run,
 * or a topic the index does not reach, is an ERROR. With no DeX project set
 * the gate has nothing to check and is skipped.
 *
 * <p>It lives in the plugin because it needs the build stage's Maven launcher.
 * {@code ServiceLoader} does not offer it; {@code idoc:ingest-validate} adds it
 * to the engine directly.
 *
 * <p>Settings read from the context: {@code project}, {@code plugin},
 * {@code mavenCommand}, {@code mavenArgs}, {@code requireMetadata} and
 * {@code timeoutMinutes}.
 */
public final class RegistryGate implements Gate {

    private final Log log;

    /**
     * Creates the gate.
     *
     * @param log where the child Maven's output is reported
     */
    public RegistryGate(Log log) {
        this.log = log;
    }

    @Override
    public String name() {
        return "registry";
    }

    @Override
    public String description() {
        return "the DeX project's topic registry check passes and its index reaches every topic of the record";
    }

    @Override
    public int order() {
        return 40;
    }

    @Override
    public GateResult run(GateContext context) {
        String project = context.parameter("project");
        if (project == null) {
            return GateResult.skipped("no DeX project is set (ike.ingest.project), so the registry check was not run");
        }
        Path projectDir = Path.of(project).toAbsolutePath();
        IngestBuildMojo mojo = new IngestBuildMojo();
        mojo.log = log;
        mojo.steps = "registry";
        mojo.projectDir = projectDir.toFile();
        mojo.fragments = context.fragments().toFile();
        mojo.outputDir = context.outputDir().toFile();
        mojo.plugin = context.parameter("plugin") != null ? context.parameter("plugin")
                : "network.ike.docs:ike-doc-maven-plugin";
        mojo.mavenCommand = context.parameter("mavenCommand");
        mojo.mavenArgs = context.parameter("mavenArgs");
        mojo.requireMetadata = Boolean.parseBoolean(context.parameter("requireMetadata"));
        mojo.timeoutMinutes = timeout(context.parameter("timeoutMinutes"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("project", projectDir.toString());
        details.put("log", context.outputDir().resolve("build-registry.log").toString());
        try {
            mojo.execute();
        } catch (MojoException e) {
            return GateResult.of(List.of(Finding.error("registry-failed", projectDir.toString(),
                    String.valueOf(e.getMessage()))), details);
        }
        return GateResult.of(List.of(), details);
    }

    private static int timeout(String value) {
        try {
            return value == null ? 30 : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
