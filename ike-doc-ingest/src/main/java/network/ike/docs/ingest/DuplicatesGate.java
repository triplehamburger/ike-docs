package network.ike.docs.ingest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

/// The duplicates gate: is any fragment a duplicate of another topic?
///
/// The gate runs layers in order. Built in: ids ({@link IdCheck}) and an empty
/// similarity layer ({@link SimilarityCheck}). Exact-text matching is not
/// built. A module adds a layer by providing a {@link DuplicateCheck}.
///
/// The setting `existingRoots` lists, comma-separated, the folders of topics
/// that already exist; unset, fragments are compared only with each other.
public final class DuplicatesGate implements Gate {

    private final List<DuplicateCheck> layers;

    /// Creates the gate with the built-in layers and any found by {@link ServiceLoader}.
    public DuplicatesGate() {
        List<DuplicateCheck> all = new ArrayList<>(List.of(new IdCheck(), new SimilarityCheck()));
        ServiceLoader.load(DuplicateCheck.class, DuplicatesGate.class.getClassLoader()).forEach(all::add);
        this.layers = all.stream().sorted(Comparator.comparingInt(DuplicateCheck::order)).toList();
    }

    /// Creates the gate with exactly these layers.
    ///
    /// @param layers the layers
    DuplicatesGate(List<DuplicateCheck> layers) {
        this.layers = layers.stream().sorted(Comparator.comparingInt(DuplicateCheck::order)).toList();
    }

    @Override
    public String name() {
        return "duplicates";
    }

    @Override
    public String description() {
        return "no fragment repeats a topic id; similarity layer is a placeholder";
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public GateResult run(GateContext context) throws IOException {
        Path topics = context.fragments().resolve("topics");
        if (!Files.isDirectory(topics)) {
            return GateResult.of(List.of(Finding.error("input-missing", topics.toString(),
                    "there are no fragments to check; run the split stage")), Map.of());
        }
        List<Path> roots = new ArrayList<>();
        String configured = context.parameter("existingRoots");
        if (configured != null) {
            for (String root : configured.split(",")) {
                if (!root.isBlank()) {
                    roots.add(Path.of(root.strip()).toAbsolutePath().normalize());
                }
            }
        }
        DuplicateCheck.Input input = new DuplicateCheck.Input(topics, roots);
        List<Finding> findings = new ArrayList<>();
        for (DuplicateCheck layer : layers) {
            findings.addAll(layer.check(input));
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("layers", layers.stream().map(DuplicateCheck::layer).toList());
        details.put("existing-roots", roots.size());
        return GateResult.of(findings, details);
    }
}
