package network.ike.docs.ingest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The `linebreak` step of the split stage: put the prose of each fragment on
/// semantic lines, and prove that nothing but line breaks changed.
///
/// The breaking itself is not done here. A {@link Reformatter} does it; the
/// plugin supplies the one that calls `SemanticLineBreaker`, the class behind
/// `slb:reformat`, so this library needs neither AsciidoctorJ nor JRuby and the
/// step is testable with a plain function.
///
/// Every file is checked after it is reformatted:
///
/// - its words, counted as in the split's own check (runs of letters and
///   digits, lower case, in order), are exactly those of the original; and
/// - its text with every run of whitespace read as one space is exactly that
///   of the original. This is the form the duplicates check hashes, so the
///   result is the same with the step on and off.
///
/// When any file fails either check, nothing is written: every file stays as
/// the splitter wrote it and the report holds an error for each file that
/// differed. Files are only written when all of them pass, and only those whose
/// text changed.
public final class LineBreakStep {

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private LineBreakStep() {
    }

    /// Reformats the text of one AsciiDoc file.
    @FunctionalInterface
    public interface Reformatter {
        /// Reformat one file's text.
        ///
        /// @param adoc the file's text
        /// @return the text with its paragraphs on semantic lines
        /// @throws IOException if the text cannot be processed
        String reformat(String adoc) throws IOException;
    }

    /// The outcome of the step.
    ///
    /// @param report  the report to write as `linebreak.yaml`; an error means no file was written
    /// @param changed the files whose lines changed and were written, with their new text
    public record Result(IngestReport report, Map<Path, String> changed) {
    }

    /// Reformat each file, verify it, and write the changed files when all pass.
    ///
    /// @param files       the fragment and assembly files, in any order
    /// @param reformatter does the breaking
    /// @param settings    the settings the run used, recorded in the report's details
    /// @return the report and the files written
    /// @throws IOException if a file cannot be read or written
    public static Result run(List<Path> files, Reformatter reformatter, Map<String, String> settings)
            throws IOException {
        List<Path> ordered = files.stream().sorted().toList();
        Map<Path, String> changed = new TreeMap<>();
        List<Finding> findings = new ArrayList<>();
        List<IngestReport.Source> sources = new ArrayList<>();
        long totalWords = 0;
        for (Path file : ordered) {
            String original = Files.readString(file);
            String name = file.getFileName().toString();
            sources.add(new IngestReport.Source(name, IngestHash.sha256Hex(original)));
            List<String> before = words(original);
            totalWords += before.size();
            String after;
            try {
                after = reformatter.reformat(original);
            } catch (IOException | RuntimeException e) {
                findings.add(Finding.error("linebreak-failed", name, "the line breaker failed: " + e.getMessage()));
                continue;
            }
            List<String> reformattedWords = words(after);
            if (!before.equals(reformattedWords)) {
                findings.add(Finding.error("linebreak-words-changed", name, "the line breaker changed the words: "
                        + before.size() + " before, " + reformattedWords.size() + " after; the file is kept as the "
                        + "splitter wrote it and no file was reformatted"));
                continue;
            }
            if (!normalise(original).equals(normalise(after))) {
                findings.add(Finding.error("linebreak-text-changed", name, "the line breaker changed more than line "
                        + "breaks (the text differs once whitespace is ignored); the file is kept as the splitter "
                        + "wrote it and no file was reformatted"));
                continue;
            }
            if (!after.equals(original)) {
                changed.put(file, after);
            }
        }
        boolean failed = findings.stream().anyMatch(Finding::isError);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("files", ordered.size());
        details.put("words", totalWords);
        details.put("settings", new TreeMap<>(settings));
        if (failed) {
            details.put("reformatted-files", 0);
            return new Result(new IngestReport("ingest-split", sources, details, findings, List.of()), Map.of());
        }
        for (Map.Entry<Path, String> e : changed.entrySet()) {
            IngestYaml.writeAtomic(e.getKey(), e.getValue());
        }
        details.put("reformatted-files", changed.size());
        return new Result(new IngestReport("ingest-split", sources, details, findings, List.of()), changed);
    }

    /// The words of a text as the split's word check counts them: runs of
    /// letters and digits, lower case, in order.
    ///
    /// @param text the text
    /// @return the words
    public static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            words.add(m.group());
        }
        return words;
    }

    /// A text with every run of whitespace read as one space and the ends
    /// trimmed: the form in which text that differs only in line breaks is equal.
    ///
    /// @param text the text
    /// @return the normalised text
    public static String normalise(String text) {
        return WHITESPACE.matcher(text).replaceAll(" ").strip();
    }
}
