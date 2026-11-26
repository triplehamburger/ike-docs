package network.ike.docs.ingest;

import java.util.List;

/// The similarity layer of the duplicates gate: a placeholder that finds nothing.
///
/// It reserves the slot for a later module that compares fragment text by
/// similarity, for example a Lucene vector search. That module adds its own
/// {@link DuplicateCheck}; this one stays empty so the layer list reads the same
/// before and after.
public final class SimilarityCheck implements DuplicateCheck {

    /// Creates the layer.
    public SimilarityCheck() {
    }

    @Override
    public String layer() {
        return "similarity (placeholder)";
    }

    @Override
    public int order() {
        return 900;
    }

    @Override
    public List<Finding> check(Input input) {
        return List.of();
    }
}
