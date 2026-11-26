package network.ike.docs.ingest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/// The id layer of the duplicates gate: no topic id may be declared twice.
///
/// It reads the `:topic-id:` line of every `.adoc` file. Two fragments with
/// one id are an ERROR. A fragment whose id an existing topic already declares
/// is an ERROR too, unless the existing topic has the same file name: that is
/// a re-ingest, and the fragment replaces the topic when placed, which is
/// counted as an INFO finding.
public final class IdCheck implements DuplicateCheck {

    private static final Pattern TOPIC_ID = Pattern.compile("(?m)^:topic-id:[ \\t]*(\\S+)[ \\t]*$");

    /// The most `.adoc` files one existing folder may hold before the check fails.
    static final int MAX_EXISTING_FILES = 5000;

    /// Creates the layer.
    public IdCheck() {
    }

    @Override
    public String layer() {
        return "ids";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public List<Finding> check(Input input) throws IOException {
        List<Finding> findings = new ArrayList<>();
        Map<String, List<String>> fragments = scan(input.topicsDir(), MAX_EXISTING_FILES, findings);
        fragments.forEach((id, files) -> {
            if (files.size() > 1) {
                findings.add(Finding.error("duplicate-id", id, "fragments " + String.join(" and ", files)
                        + " declare the same id"));
            }
        });
        int replaced = 0;
        for (Path root : input.existingRoots()) {
            if (!Files.isDirectory(root)) {
                findings.add(Finding.info("existing-topics-skipped", root.toString(),
                        "no such directory, so fragment ids were not checked against it"));
                continue;
            }
            Map<String, List<String>> existing = scan(root, MAX_EXISTING_FILES, findings);
            for (Map.Entry<String, List<String>> fragment : fragments.entrySet()) {
                List<String> declared = existing.get(fragment.getKey());
                if (declared == null) {
                    continue;
                }
                boolean sameFile = declared.stream().anyMatch(d -> fileName(d).equals(fileName(fragment.getValue().get(0))));
                if (sameFile) {
                    replaced++;
                } else {
                    findings.add(Finding.error("duplicate-id", fragment.getKey(),
                            "an existing topic already declares this id: " + root.getFileName() + "/" + declared.get(0)
                                    + "; the fragment " + fragment.getValue().get(0) + " would give two files one id"));
                }
            }
        }
        if (replaced > 0) {
            findings.add(Finding.info("existing-topics-replaced", "fragments", replaced
                    + " fragment(s) have the id and file name of an existing topic and replace it when placed"));
        }
        return findings;
    }

    private static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** The files that declare each id under a folder, by id, with paths relative to the folder. */
    private static Map<String, List<String>> scan(Path root, int maxFiles, List<Finding> findings) throws IOException {
        Map<String, List<String>> byId = new TreeMap<>();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".adoc"))
                    .sorted().toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        if (files.size() > maxFiles) {
            findings.add(Finding.error("existing-topics-too-many", root.toString(),
                    files.size() + " .adoc files is more than the " + maxFiles + " the id check will read"));
            return byId;
        }
        for (Path file : files) {
            Matcher m = TOPIC_ID.matcher(Files.readString(file, StandardCharsets.UTF_8));
            if (m.find()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                byId.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(relative);
            }
        }
        return byId;
    }
}
