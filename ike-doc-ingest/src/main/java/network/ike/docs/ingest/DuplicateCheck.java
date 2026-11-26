package network.ike.docs.ingest;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/// One layer of the duplicates gate.
///
/// The layers run in {@link #order()}. Built in: {@link IdCheck} (a topic id
/// declared twice) and {@link SimilarityCheck} (an empty placeholder). A module
/// adds a layer, such as a vector search over fragment text, with
/// `provides network.ike.docs.ingest.DuplicateCheck with ...`; the gate finds
/// it through {@link java.util.ServiceLoader}.
public interface DuplicateCheck {

    /// What a layer is asked to compare.
    ///
    /// @param topicsDir     the fragments' topics folder, searched recursively
    /// @param existingRoots folders of topics that already exist, possibly none
    record Input(Path topicsDir, List<Path> existingRoots) {

        /// Copy the folder list.
        public Input {
            existingRoots = List.copyOf(existingRoots);
        }
    }

    /// The kebab-case name of the layer, shown in the gate's details.
    ///
    /// @return the name
    String layer();

    /// Where the layer runs; lower runs first.
    ///
    /// @return the order
    default int order() {
        return 100;
    }

    /// Look for duplicates.
    ///
    /// @param input what to compare
    /// @return the findings, none when there is no duplicate
    /// @throws IOException when a file cannot be read
    List<Finding> check(Input input) throws IOException;
}
