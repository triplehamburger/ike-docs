package network.ike.docs.ingest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The coverage gate: do the fragments still hold the source PDF's words?
///
/// It runs {@link IngestCoverage} again over the fragments and assembly under
/// the output folder, so it checks what is on disk now rather than what the
/// split stage reported. The allowed missing share is the setting
/// `maxMissing`.
public final class CoverageGate implements Gate {

    /// Creates the gate.
    public CoverageGate() {
    }

    @Override
    public String name() {
        return "coverage";
    }

    @Override
    public String description() {
        return "the fragments hold the source PDF's words, within the allowed missing share";
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public GateResult run(GateContext context) {
        List<Finding> findings = new ArrayList<>();
        if (context.source() == null || !Files.isRegularFile(context.source())) {
            findings.add(Finding.error("input-missing", String.valueOf(context.source()),
                    "the source PDF is needed to check coverage; set ike.ingest.source"));
            return GateResult.of(findings, Map.of());
        }
        Path topics = context.fragments().resolve("topics");
        if (!Files.isDirectory(topics)) {
            findings.add(Finding.error("input-missing", topics.toString(),
                    "there are no fragments to check; run the split stage"));
            return GateResult.of(findings, Map.of());
        }
        double maxMissing = IngestCoverage.DEFAULT_MAX_MISSING;
        String configured = context.parameter("maxMissing");
        if (configured != null) {
            try {
                maxMissing = Double.parseDouble(configured);
            } catch (NumberFormatException e) {
                findings.add(Finding.error("max-missing-invalid", "options",
                        "the allowed missing share must be a number, not " + configured));
                return GateResult.of(findings, Map.of());
            }
        }
        Path assembly = context.fragments().resolve("assembly");
        IngestReport report = IngestCoverage.run(context.source(), topics,
                Files.isDirectory(assembly) ? assembly : null, maxMissing).report();
        Map<String, Object> details = new LinkedHashMap<>();
        for (String key : List.of("source-words", "missing-words", "missing-share")) {
            if (report.details().containsKey(key)) {
                details.put(key, report.details().get(key));
            }
        }
        details.put("max-missing", maxMissing);
        return GateResult.of(report.findings(), details);
    }
}
