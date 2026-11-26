package network.ike.docs.ingest;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/// What a {@link Gate} is given: the ingest output folder, the source PDF and
/// the settings.
///
/// The folder layout is the one the stages write: `convert.yaml` and the
/// converted `.adoc`, and `fragments/` with `topics/` and `assembly/` inside.
///
/// @param outputDir  the ingest output folder
/// @param source     the source PDF, or null when none was given
/// @param parameters settings by name, such as `maxMissing`, `existingRoots` or `project`
/// @param log        where a gate reports progress, one line at a time
public record GateContext(Path outputDir, Path source, Map<String, String> parameters, Consumer<String> log) {

    /// Validate the context and copy its settings.
    ///
    /// @throws NullPointerException when the output folder, the settings or the log is null
    public GateContext {
        Objects.requireNonNull(outputDir, "outputDir");
        parameters = Map.copyOf(Objects.requireNonNull(parameters, "parameters"));
        Objects.requireNonNull(log, "log");
    }

    /// A setting.
    ///
    /// @param name the setting name
    /// @return its value, or null when it is not set or is blank
    public String parameter(String name) {
        String value = parameters.get(name);
        return value == null || value.isBlank() ? null : value.strip();
    }

    /// The folder the split stage wrote its fragments to.
    ///
    /// @return `fragments` in the output folder
    public Path fragments() {
        return outputDir.resolve("fragments");
    }

    /// The convert stage's report: next to the converted file when the setting
    /// `adoc` names one, otherwise `convert.yaml` in the output folder.
    ///
    /// @return the path of `convert.yaml`
    public Path convertReport() {
        String adoc = parameter("adoc");
        return adoc == null ? outputDir.resolve("convert.yaml") : Path.of(adoc).toAbsolutePath().resolveSibling("convert.yaml");
    }
}
