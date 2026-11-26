package network.ike.docs.ingest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// What one {@link Gate} found.
///
/// @param skipped  true when the gate had nothing to check, for a stated reason
/// @param findings every finding; an ERROR fails the gate unless it is relaxed
/// @param details  gate-specific data for the report, such as counts
public record GateResult(boolean skipped, List<Finding> findings, Map<String, Object> details) {

    /// Validate the result and copy its collections.
    ///
    /// @throws NullPointerException when a collection is null
    public GateResult {
        findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        details = Map.copyOf(new LinkedHashMap<>(Objects.requireNonNull(details, "details")));
    }

    /// A result that checked something.
    ///
    /// @param findings the findings, possibly none
    /// @param details  gate-specific data
    /// @return the result
    public static GateResult of(List<Finding> findings, Map<String, Object> details) {
        return new GateResult(false, findings, details);
    }

    /// A result for a gate that had nothing to check.
    ///
    /// @param reason why, stated for the reader
    /// @return a skipped result carrying the reason as an INFO finding
    public static GateResult skipped(String reason) {
        return new GateResult(true, List.of(Finding.info("gate-skipped", "gate", reason)), Map.of());
    }

    /// Whether any finding is an ERROR.
    ///
    /// @return true when the gate failed
    public boolean hasErrors() {
        return findings.stream().anyMatch(Finding::isError);
    }
}
