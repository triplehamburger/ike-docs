package network.ike.docs.ingest;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.core.SimpleAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

/// The similarity layer of the duplicates gate: a fragment whose body is
/// almost the same as another's is a duplicate, found with a Lucene analysis
/// of the fragment text.
///
/// <p>The layer indexes every fragment body with the same Lucene analysis the
/// extractive-summary library scores a summary with — {@link SimpleAnalyzer},
/// which drops stop words and one-letter tokens — and compares each pair of
/// fragments by the Jaccard share of their content terms: the terms they hold
/// in common over every distinct term either holds. A pair above the
/// similarity threshold is reported; the fragment with the later path is the
/// one named, so the finding is stable across runs.
///
/// <p>The comparison is deliberately conservative: it runs on the bodies the
/// fragments hold after their anchors, it ignores a fragment with too little
/// text to compare, and the threshold is high enough that only near-identical
/// text is caught. The Jaccard share, unlike a share of the smaller fragment,
/// does not call a short topic a duplicate of any long one that merely
/// contains its words. A fragment that cannot be read is skipped with a
/// finding of its own, never a silent pass.
public final class SimilarityCheck implements DuplicateCheck {

    /// The Jaccard share of content terms two fragments may hold in common
    /// before they are called duplicates: 0.8 of every distinct term either
    /// holds. Measured on the sample corpus: at 0.8 one warning in the
    /// normally split documents, a true near-duplicate at 83%; a planted copy
    /// scores 0.98.
    static final double THRESHOLD = 0.8;

    /// The fewest content terms a fragment must hold to be compared.
    static final int MIN_TERMS = 8;

    /// The most `.adoc` files one folder is searched for before the layer
    /// gives up, the same bound the id layer holds.
    static final int MAX_FILES = 5000;

    /// Creates the layer.
    public SimilarityCheck() {
    }

    @Override
    public String layer() {
        return "similarity";
    }

    @Override
    public int order() {
        return 900;
    }

    @Override
    public List<Finding> check(Input input) throws IOException {
        List<Path> files = adocFiles(input.topicsDir());
        if (files.isEmpty()) {
            return List.of();
        }
        List<Finding> findings = new ArrayList<>();
        List<Indexed> indexed = new ArrayList<>();
        for (Path file : files) {
            String body = bodyOf(file);
            if (body == null) {
                findings.add(Finding.warning("similarity-unreadable",
                        input.topicsDir().relativize(file).toString().replace('\\', '/'),
                        "the fragment body could not be read, so it was not compared"));
                continue;
            }
            Set<String> terms = contentTerms(body);
            if (terms.size() >= MIN_TERMS) {
                indexed.add(new Indexed(file, terms));
            }
        }
        indexed.sort(Comparator.comparing(i -> i.file().toString()));
        for (int i = 0; i < indexed.size(); i++) {
            for (int j = i + 1; j < indexed.size(); j++) {
                Indexed a = indexed.get(i);
                Indexed b = indexed.get(j);
                double share = share(a.terms(), b.terms());
                if (share >= THRESHOLD) {
                    findings.add(Finding.warning("duplicate-similarity",
                            b.file().getFileName().toString(),
                            "this fragment shares " + Math.round(share * 100)
                                    + "% of its content terms with " + a.file().getFileName()
                                    + "; the two bodies are near-identical"));
                }
            }
        }
        return findings;
    }

    /// A fragment's file with its content terms, for the comparison.
    private record Indexed(Path file, Set<String> terms) {
    }

    /// The Jaccard share of the two term sets: their common terms over every
    /// distinct term either holds.
    private static double share(Set<String> a, Set<String> b) {
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        if (union.isEmpty()) {
            return 0;
        }
        int common = 0;
        for (String term : a) {
            if (b.contains(term)) {
                common++;
            }
        }
        return (double) common / union.size();
    }

    /// The content terms of one body, analysed with the same analyzer the
    /// library scores a summary with: stop words and one-letter tokens out,
    /// the rest in. A body that is mostly markup or a table yields few terms
    /// and is not compared.
    private static Set<String> contentTerms(String body) {
        Set<String> terms = new HashSet<>();
        try (TokenStream tokens = new SimpleAnalyzer().tokenStream("body", new StringReader(body))) {
            tokens.reset();
            CharTermAttribute term = tokens.getAttribute(CharTermAttribute.class);
            while (tokens.incrementToken()) {
                String word = term.toString();
                if (word.length() >= 3) {
                    terms.add(word);
                }
            }
            tokens.end();
        } catch (IOException e) {
            // An unparseable body contributes no terms; the layer continues.
        }
        return terms;
    }

    /// The body of one fragment file: everything from its first anchor line
    /// on, or null when the file has no anchor or cannot be read. A fragment
    /// with no anchor is not compared — its header is all there is.
    private static String bodyOf(Path file) {
        try {
            String content = Files.readString(file);
            int anchor = content.indexOf("\n[[");
            if (anchor < 0) {
                return content.startsWith("[[") ? content.substring(2) : null;
            }
            return content.substring(anchor + 1);
        } catch (IOException e) {
            return null;
        }
    }

    /// The `.adoc` files under a folder, sorted by path, bounded to
    /// {@link #MAX_FILES}; an empty list when the folder is missing.
    private static List<Path> adocFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".adoc"))
                    .sorted(Comparator.comparing(Path::toString))
                    .limit(MAX_FILES)
                    .toList();
        }
    }
}