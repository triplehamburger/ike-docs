package network.ike.docs.ingest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GateEngineTest {

    @TempDir
    Path dir;

    private GateContext context() {
        return new GateContext(dir, null, Map.of(), line -> { });
    }

    /// A gate that returns what it is told to.
    private record Fixed(String name, int order, GateResult result) implements Gate {
        @Override
        public String description() {
            return "fixed";
        }

        @Override
        public GateResult run(GateContext context) {
            return result;
        }
    }

    private static Gate failing(String name, int order) {
        return new Fixed(name, order, GateResult.of(List.of(Finding.error("bad", "x", "it is wrong")), Map.of()));
    }

    private static Gate passing(String name, int order) {
        return new Fixed(name, order, GateResult.of(List.of(Finding.warning("meh", "x", "a note")), Map.of("n", 3)));
    }

    @Test
    void run_runsAllGatesInOrderThenName() {
        GateEngine engine = GateEngine.of(List.of(passing("b", 20), passing("c", 10), passing("a", 20)));
        assertThat(engine.names()).containsExactly("c", "a", "b");
        GateEngine.Validation v = engine.run(null, null, context());
        assertThat(v.gates()).extracting(GateEngine.GateOutcome::gate).containsExactly("c", "a", "b");
        assertThat(v.failed()).isFalse();
    }

    @Test
    void run_namedGatesRunAlone() {
        GateEngine engine = GateEngine.of(List.of(passing("a", 1), failing("b", 2)));
        GateEngine.Validation v = engine.run(List.of("a"), null, context());
        assertThat(v.gates()).extracting(GateEngine.GateOutcome::gate).containsExactly("a");
        assertThat(v.failed()).isFalse();
    }

    @Test
    void anErrorFailsTheGate() {
        GateEngine.Validation v = GateEngine.of(List.of(passing("a", 1), failing("b", 2))).run(null, null, context());
        assertThat(v.failed()).isTrue();
        assertThat(v.failedGates()).containsExactly("b");
        assertThat(v.gates().get(1).outcome()).isEqualTo(GateEngine.Outcome.FAILED);
        assertThat(v.gates().get(1).findings().get(0).isError()).isTrue();
    }

    @Test
    void relaxingAGateTurnsErrorsIntoWarningsAndRecordsIt() {
        GateEngine.Validation v = GateEngine.of(List.of(passing("a", 1), failing("b", 2)))
                .run(null, List.of("b"), context());
        assertThat(v.failed()).isFalse();
        assertThat(v.relaxed()).containsExactly("b");
        GateEngine.GateOutcome b = v.gates().get(1);
        assertThat(b.outcome()).isEqualTo(GateEngine.Outcome.RELAXED);
        assertThat(b.findings()).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Finding.Severity.WARNING);
            assertThat(f.check()).isEqualTo("bad");
            assertThat(f.message()).contains("relaxed");
        });
    }

    @Test
    void relaxingAGateThatPassedKeepsItPassedButStillRecordsTheRequest() {
        GateEngine.Validation v = GateEngine.of(List.of(passing("a", 1))).run(null, List.of("a"), context());
        assertThat(v.gates().get(0).outcome()).isEqualTo(GateEngine.Outcome.PASSED);
        assertThat(v.relaxed()).containsExactly("a");
    }

    @Test
    void aSkippedGateIsNotAFailure() {
        GateEngine engine = GateEngine.of(List.of(new Fixed("a", 1, GateResult.skipped("nothing to do"))));
        GateEngine.Validation v = engine.run(null, null, context());
        assertThat(v.gates().get(0).outcome()).isEqualTo(GateEngine.Outcome.SKIPPED);
        assertThat(v.failed()).isFalse();
        assertThat(v.findings()).singleElement().satisfies(f -> assertThat(f.check()).isEqualTo("gate-skipped"));
    }

    @Test
    void aGateThatThrowsFailsWithAFindingInsteadOfEscaping() {
        Gate broken = new Gate() {
            @Override
            public String name() {
                return "broken";
            }

            @Override
            public String description() {
                return "throws";
            }

            @Override
            public GateResult run(GateContext context) throws IOException {
                throw new IOException("disk gone");
            }
        };
        GateEngine.Validation v = GateEngine.of(List.of(broken)).run(null, null, context());
        assertThat(v.failedGates()).containsExactly("broken");
        assertThat(v.findings()).singleElement().satisfies(f -> {
            assertThat(f.check()).isEqualTo("gate-crashed");
            assertThat(f.message()).contains("disk gone");
        });
    }

    @Test
    void anUnknownGateNameIsRejectedWhetherRunOrRelaxed() {
        GateEngine engine = GateEngine.of(List.of(passing("a", 1)));
        assertThatThrownBy(() -> engine.run(List.of("nope"), null, context()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown gate 'nope'")
                .hasMessageContaining("[a]");
        assertThatThrownBy(() -> engine.run(null, List.of("nope"), context()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown relaxed gate 'nope'");
    }

    @Test
    void twoGatesWithOneNameAreRejected() {
        assertThatThrownBy(() -> GateEngine.of(List.of(passing("a", 1), passing("a", 2))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("two gates are named 'a'");
    }

    @Test
    void with_addsAGateWithoutChangingTheOriginal() {
        GateEngine engine = GateEngine.of(List.of(passing("a", 1)));
        GateEngine more = engine.with(passing("z", 50));
        assertThat(engine.names()).containsExactly("a");
        assertThat(more.names()).containsExactly("a", "z");
    }

    @Test
    void discover_findsTheBuiltInGatesInRunOrder() {
        assertThat(GateEngine.discover().names()).containsExactly("fidelity", "duplicates", "coverage");
    }

    @Test
    void report_summarisesEveryGateAndIsDeterministic() throws IOException {
        GateEngine.Validation v = GateEngine.of(List.of(passing("a", 1), failing("b", 2)))
                .run(null, List.of("b"), context());
        IngestReport report = v.toReport(List.of());
        assertThat(report.goal()).isEqualTo("ingest-validate");
        assertThat(report.hasErrors()).isFalse();
        String yaml = IngestYaml.reportToYaml(report);
        assertThat(IngestYaml.reportToYaml(v.toReport(List.of()))).isEqualTo(yaml);
        assertThat(yaml).contains("outcome: RELAXED").contains("outcome: PASSED").contains("relaxed-gates:")
                .contains("passed: true");
        assertThat(IngestYaml.reportFromYaml(yaml).findings()).hasSize(2);
        List<String> seen = new ArrayList<>();
        report.findings().forEach(f -> seen.add(f.check()));
        assertThat(seen).containsExactlyInAnyOrder("bad", "meh");
    }
}
