package network.ike.docs.ingest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/// An offline English word list for the OCR check.
///
/// The bundled list is the `en_US` Hunspell dictionary of the SCOWL word lists (Kevin Atkinson; a permissive
/// licence, shipped in full as `README_en_US.txt` next to the data and in `THIRD_PARTY_NOTICES.md`), plus a
/// short domain list written for this project (regulatory and device vocabulary). The dictionary is read the
/// way Hunspell reads it: each line of the `.dic` file is a stem with affix flags, and the `.aff` file's prefix
/// and suffix rules turn the stem into its forms. The result is a set of lower-case words; case is not
/// checked (a name in lower case is known), because the check looks for what is not a word at all.
///
/// Nothing is fetched at run time; the data is read from the jar, or from files for a list of the user's own.
public final class WordList {

    private static final String BASE = "/network/ike/docs/ingest/wordlist/";
    private static volatile WordList bundled;

    private final Set<String> words;

    private WordList(Set<String> words) {
        this.words = words;
    }

    /// A list of exactly these words.
    ///
    /// @param words the words, in any case
    /// @return the list
    public static WordList of(Collection<String> words) {
        Set<String> set = new HashSet<>();
        for (String w : words) {
            set.add(normalise(w));
        }
        return new WordList(set);
    }

    /// The bundled list, read once.
    ///
    /// @return the SCOWL `en_US` words and the domain words
    public static WordList bundled() {
        WordList list = bundled;
        if (list == null) {
            synchronized (WordList.class) {
                list = bundled;
                if (list == null) {
                    try {
                        Set<String> set = new HashSet<>();
                        expand(resource("en_US.aff"), resource("en_US.dic"), set);
                        for (String line : resource("domain-words.txt")) {
                            String w = line.strip();
                            if (!w.isEmpty() && !w.startsWith("#")) {
                                set.add(normalise(w));
                            }
                        }
                        bundled = list = new WordList(set);
                    } catch (IOException e) {
                        throw new UncheckedIOException("cannot read the bundled word list", e);
                    }
                }
            }
        }
        return list;
    }

    /// This list with the words of a plain-text file added, one word per line; blank lines and lines that
    /// start with `#` are ignored.
    ///
    /// @param file the file
    /// @return a new list
    /// @throws IOException if the file cannot be read
    public WordList plus(Path file) throws IOException {
        Set<String> set = new HashSet<>(words);
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String w = line.strip();
            if (!w.isEmpty() && !w.startsWith("#")) {
                set.add(normalise(w));
            }
        }
        return new WordList(set);
    }

    /// Whether a word is in the list.
    ///
    /// @param word the word, in any case; a trailing possessive `'s` is ignored
    /// @return true if known
    public boolean knows(String word) {
        String w = normalise(word);
        if (words.contains(w)) {
            return true;
        }
        return w.endsWith("'s") && words.contains(w.substring(0, w.length() - 2));
    }

    /// The number of words in the list.
    ///
    /// @return the count
    public int size() {
        return words.size();
    }

    static String normalise(String word) {
        return word.replace('\u2019', '\'').toLowerCase(Locale.ROOT);
    }

    private static List<String> resource(String name) throws IOException {
        try (InputStream in = WordList.class.getResourceAsStream(BASE + name)) {
            if (in == null) {
                throw new IOException("missing resource " + BASE + name);
            }
            List<String> lines = new ArrayList<>();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    lines.add(line);
                }
            }
            return lines;
        }
    }

    private record Rule(boolean prefix, boolean cross, String strip, String add, Pattern condition) {
        String apply(String stem) {
            if (!condition.matcher(stem).find()) {
                return null;
            }
            if (prefix) {
                return stem.startsWith(strip) ? add + stem.substring(strip.length()) : null;
            }
            return stem.endsWith(strip) ? stem.substring(0, stem.length() - strip.length()) + add : null;
        }
    }

    /// Expand a Hunspell dictionary into its word forms.
    static void expand(List<String> aff, List<String> dic, Set<String> out) {
        Map<Character, List<Rule>> prefixes = new HashMap<>();
        Map<Character, List<Rule>> suffixes = new HashMap<>();
        Set<Character> onlyInCompound = new HashSet<>();
        Map<String, Boolean> cross = new HashMap<>();
        for (String raw : aff) {
            String[] p = raw.strip().split("\\s+");
            if (p.length >= 2 && p[0].equals("ONLYINCOMPOUND")) {
                onlyInCompound.add(p[1].charAt(0));
            } else if (p.length >= 4 && (p[0].equals("PFX") || p[0].equals("SFX"))) {
                boolean prefix = p[0].equals("PFX");
                String key = p[0] + p[1];
                if (p.length == 4 && p[3].matches("\\d+")) {
                    cross.put(key, p[2].equals("Y"));
                    continue;
                }
                if (p.length < 5) {
                    continue;
                }
                String strip = p[2].equals("0") ? "" : p[2];
                String add = p[3].equals("0") ? "" : p[3];
                int slash = add.indexOf('/');
                if (slash >= 0) {
                    add = add.substring(0, slash);
                }
                String cond = p[4];
                Pattern condition = Pattern.compile(cond.equals(".") ? "" : prefix ? "^(?:" + cond + ")"
                        : "(?:" + cond + ")$");
                Rule rule = new Rule(prefix, cross.getOrDefault(key, false), strip, add, condition);
                (prefix ? prefixes : suffixes).computeIfAbsent(p[1].charAt(0), k -> new ArrayList<>()).add(rule);
            }
        }
        boolean first = true;
        for (String line : dic) {
            if (first) {
                first = false;
                if (line.strip().matches("\\d+")) {
                    continue;
                }
            }
            String entry = line.strip();
            if (entry.isEmpty() || entry.startsWith("#")) {
                continue;
            }
            int slash = entry.indexOf('/');
            String stem = slash >= 0 ? entry.substring(0, slash) : entry;
            String flags = slash >= 0 ? entry.substring(slash + 1) : "";
            boolean compoundOnly = flags.chars().anyMatch(c -> onlyInCompound.contains((char) c));
            if (!compoundOnly) {
                out.add(normalise(stem));
            }
            List<String> suffixed = new ArrayList<>();
            for (char flag : flags.toCharArray()) {
                for (Rule rule : suffixes.getOrDefault(flag, List.of())) {
                    String form = rule.apply(stem);
                    if (form != null) {
                        out.add(normalise(form));
                        if (rule.cross()) {
                            suffixed.add(form);
                        }
                    }
                }
            }
            for (char flag : flags.toCharArray()) {
                for (Rule rule : prefixes.getOrDefault(flag, List.of())) {
                    String form = rule.apply(stem);
                    if (form != null) {
                        out.add(normalise(form));
                    }
                    if (rule.cross()) {
                        for (String s : suffixed) {
                            String both = rule.apply(s);
                            if (both != null) {
                                out.add(normalise(both));
                            }
                        }
                    }
                }
            }
        }
    }
}
