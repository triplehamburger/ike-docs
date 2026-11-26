package network.ike.docs.ingest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// Runs {@link Gate}s by name and collects what they found.
///
/// Every gate stops the run on an ERROR. A caller can relax a gate by name: its
/// ERROR findings are then recorded as WARNINGs, the outcome is
/// {@link Outcome#RELAXED}, and the relaxed gate is named in the result, so the
/// report always shows that a gate was turned down.
public final class GateEngine {

    /// How one gate ended.
    public enum Outcome {
        /// No ERROR finding.
        PASSED,
        /// At least one ERROR finding.
        FAILED,
        /// There were ERROR findings, recorded as warnings because the gate was relaxed.
        RELAXED,
        /// The gate had nothing to check.
        SKIPPED
    }

    /// One gate's outcome.
    ///
    /// @param gate     the gate name
    /// @param outcome  how it ended
    /// @param findings what it found, with ERRORs turned into WARNINGs when relaxed
    /// @param details  gate-specific data
    public record GateOutcome(String gate, Outcome outcome, List<Finding> findings, Map<String, Object> details) {
    }

    /// The outcome of a validation.
    ///
    /// @param gates   each gate that ran, in run order
    /// @param relaxed the gates the caller asked to relax, sorted
    public record Validation(List<GateOutcome> gates, List<String> relaxed) {

        /// Whether any gate failed.
        ///
        /// @return true when a gate ended {@link Outcome#FAILED}
        public boolean failed() {
            return gates.stream().anyMatch(g -> g.outcome() == Outcome.FAILED);
        }

        /// The names of the gates that failed.
        ///
        /// @return the names, in run order
        public List<String> failedGates() {
            return gates.stream().filter(g -> g.outcome() == Outcome.FAILED).map(GateOutcome::gate).toList();
        }

        /// Every finding of every gate.
        ///
        /// @return the findings
        public List<Finding> findings() {
            return gates.stream().flatMap(g -> g.findings().stream()).toList();
        }

        /// The validation as an ingest report, `ingest-validate`.
        ///
        /// @param sources the input files to record, possibly none
        /// @return the report
        public IngestReport toReport(List<IngestReport.Source> sources) {
            List<Object> summary = new ArrayList<>();
            Map<String, Object> perGate = new TreeMap<>();
            for (GateOutcome g : gates) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("gate", g.gate());
                entry.put("outcome", g.outcome().name());
                entry.put("errors", g.findings().stream().filter(Finding::isError).count());
                entry.put("warnings", g.findings().stream()
                        .filter(f -> f.severity() == Finding.Severity.WARNING).count());
                summary.add(entry);
                if (!g.details().isEmpty()) {
                    perGate.put(g.gate(), g.details());
                }
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("gates", summary);
            details.put("gate-details", perGate);
            details.put("relaxed-gates", relaxed);
            details.put("passed", !failed());
            return new IngestReport("ingest-validate", sources, details, findings(), List.of());
        }
    }

    private final List<Gate> gates;

    private GateEngine(Collection<Gate> gates) {
        Map<String, Gate> byName = new LinkedHashMap<>();
        for (Gate gate : gates) {
            if (byName.putIfAbsent(gate.name(), gate) != null) {
                throw new IllegalArgumentException("two gates are named '" + gate.name() + "'");
            }
        }
        this.gates = byName.values().stream()
                .sorted(Comparator.comparingInt(Gate::order).thenComparing(Gate::name)).toList();
    }

    /// An engine with exactly these gates.
    ///
    /// @param gates the gates
    /// @return the engine
    /// @throws IllegalArgumentException when two gates share a name
    public static GateEngine of(Collection<Gate> gates) {
        return new GateEngine(gates);
    }

    /// An engine with every gate that {@link ServiceLoader} finds.
    ///
    /// @return the engine
    public static GateEngine discover() {
        List<Gate> found = new ArrayList<>();
        ServiceLoader.load(Gate.class, GateEngine.class.getClassLoader()).forEach(found::add);
        return new GateEngine(found);
    }

    /// A copy with more gates, for a gate that needs classes ServiceLoader cannot offer.
    ///
    /// @param more the gates to add
    /// @return the new engine
    /// @throws IllegalArgumentException when a name is already taken
    public GateEngine with(Gate... more) {
        List<Gate> all = new ArrayList<>(gates);
        all.addAll(List.of(more));
        return new GateEngine(all);
    }

    /// The gate names, in run order.
    ///
    /// @return the names
    public List<String> names() {
        return gates.stream().map(Gate::name).toList();
    }

    /// The gates, in run order.
    ///
    /// @return the gates
    public List<Gate> gates() {
        return gates;
    }

    /// Run gates.
    ///
    /// @param names   the gates to run, or null or empty for all of them
    /// @param relaxed the gates to relax, or null for none
    /// @param context what the gates read
    /// @return the outcome of each gate that ran, always in run order
    /// @throws IllegalArgumentException when a name, in either list, is not a gate
    public Validation run(Collection<String> names, Collection<String> relaxed, GateContext context) {
        Set<String> known = new LinkedHashSet<>(names());
        Set<String> toRun = new LinkedHashSet<>(names == null ? List.<String>of() : names);
        Set<String> toRelax = new TreeSet<>(relaxed == null ? List.<String>of() : relaxed);
        for (String name : toRun) {
            requireGate(name, known, "gate");
        }
        for (String name : toRelax) {
            requireGate(name, known, "relaxed gate");
        }
        List<GateOutcome> outcomes = new ArrayList<>();
        for (Gate gate : gates) {
            if (!toRun.isEmpty() && !toRun.contains(gate.name())) {
                continue;
            }
            outcomes.add(runOne(gate, toRelax.contains(gate.name()), context));
        }
        return new Validation(outcomes, List.copyOf(toRelax));
    }

    private static void requireGate(String name, Set<String> known, String what) {
        if (!known.contains(name)) {
            throw new IllegalArgumentException("unknown " + what + " '" + name + "'; the gates are " + known);
        }
    }

    private static GateOutcome runOne(Gate gate, boolean relax, GateContext context) {
        GateResult result;
        try {
            result = gate.run(context);
        } catch (IOException | RuntimeException e) {
            result = GateResult.of(List.of(Finding.error("gate-crashed", gate.name(),
                    "the " + gate.name() + " gate could not run: " + e.getMessage())), Map.of());
        }
        if (result.skipped()) {
            return new GateOutcome(gate.name(), Outcome.SKIPPED, result.findings(), result.details());
        }
        if (!result.hasErrors()) {
            return new GateOutcome(gate.name(), Outcome.PASSED, result.findings(), result.details());
        }
        if (!relax) {
            return new GateOutcome(gate.name(), Outcome.FAILED, result.findings(), result.details());
        }
        List<Finding> relaxedFindings = result.findings().stream()
                .map(f -> f.isError() ? Finding.warning(f.check(), f.component(),
                        f.message() + " (relaxed: this gate is set not to stop the run)") : f)
                .toList();
        return new GateOutcome(gate.name(), Outcome.RELAXED, relaxedFindings, result.details());
    }
}
