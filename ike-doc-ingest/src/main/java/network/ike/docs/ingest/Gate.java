package network.ike.docs.ingest;

import java.io.IOException;

/// A check that decides whether an ingested document may go on.
///
/// A gate reads what the earlier stages wrote under the ingest output folder
/// and returns findings. It does not stop anything itself: the
/// {@link GateEngine} runs it, turns an ERROR finding into a failed gate, and
/// applies any relaxation the caller asked for.
///
/// Gates are found by {@link java.util.ServiceLoader}: a module adds one with
/// `provides network.ike.docs.ingest.Gate with ...` (or a
/// `META-INF/services` entry on the class path). A gate that needs classes
/// from another module is added to the engine directly instead, see
/// {@link GateEngine#with}.
public interface Gate {

    /// The kebab-case name the gate is run, and relaxed, by.
    ///
    /// @return the name, unique among gates
    String name();

    /// A one-line statement of what the gate checks.
    ///
    /// @return the description
    String description();

    /// Where the gate runs among the others; lower runs first, equal orders run by name.
    ///
    /// @return the order
    default int order() {
        return 100;
    }

    /// Run the check.
    ///
    /// @param context what the earlier stages wrote, and the settings
    /// @return the findings and details; never null
    /// @throws IOException when a file the gate needs cannot be read
    GateResult run(GateContext context) throws IOException;
}
