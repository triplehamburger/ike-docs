package network.ike.docs.ingest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The fidelity gate: did the converted AsciiDoc pass the converter's own
/// fidelity check?
///
/// The check itself runs in the convert stage, as the Python `ike-fidelity`
/// tool. This gate reads the result that stage recorded in `convert.yaml` and
/// turns it into a finding: a failed check is an ERROR, so the run stops
/// unless the gate is relaxed. It does not run the tool again.
public final class FidelityGate implements Gate {

    /// Creates the gate.
    public FidelityGate() {
    }

    @Override
    public String name() {
        return "fidelity";
    }

    @Override
    public String description() {
        return "the fidelity check recorded by the convert stage passed";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public GateResult run(GateContext context) throws IOException {
        Path report = context.convertReport();
        if (!Files.isRegularFile(report)) {
            return GateResult.of(List.of(Finding.error("input-missing", report.toString(),
                    "there is no convert report, so the fidelity result is unknown; run the convert stage "
                            + "or relax this gate")), Map.of());
        }
        IngestReport convert = IngestYaml.reportFromYaml(Files.readString(report, java.nio.charset.StandardCharsets.UTF_8));
        Object recorded = convert.details().get("fidelity");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("recorded", String.valueOf(recorded));
        List<Finding> findings = new ArrayList<>();
        String name = report.getFileName().toString();
        switch (String.valueOf(recorded)) {
            case "passed" -> {
                return GateResult.of(findings, details);
            }
            case "failed" -> {
                String why = convert.findings().stream().filter(f -> f.check().equals("fidelity-failed"))
                        .map(Finding::message).findFirst().orElse("the check exited with an error");
                findings.add(Finding.error("fidelity-failed", name, why));
                return GateResult.of(findings, details);
            }
            case "skipped" -> {
                return GateResult.skipped("the fidelity check was turned off in the convert stage");
            }
            default -> {
                findings.add(Finding.warning("fidelity-not-run", name,
                        "the convert report records no fidelity result (" + recorded
                                + "), for example because the tool could not start"));
                return GateResult.of(findings, details);
            }
        }
    }
}
