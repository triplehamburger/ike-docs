package network.ike.docs.ingest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The deterministic first half of the OCR check: find the words of an OCR'd AsciiDoc file that may be wrong.
///
/// Nothing here calls a model. The check reads the prose of the file (not attribute lines, comments, listing
/// or literal blocks, macros, anchors or table settings), splits it into words and sentences, and lists a
/// {@link Suspect} for each of:
///
/// - `unknown-word`: a word of three or more letters that is not in the word list and is not repeated three
///   or more times in the document itself;
/// - `ocr-confusion`: such a word that turns into a known word when one common OCR confusion is undone
///   (`rn` for `m`, `vv` for `w`, `cl` for `d`, a capital `I` or `O` for `l` or `o`, and the reverse); the
///   known words are given as hints;
/// - `broken-hyphenation`: a word cut at the end of a line (`sterili-` then `zation`) whose joined form is a
///   word, or whose parts are not;
/// - `repeated-word`: the same word twice in a row (`the the`).
///
/// Some tokens are **protected** and are never listed, and an answer may not change them: any token with a
/// digit (K-numbers, lot numbers, sizes), a token with a capital after its first letter or two capitals
/// (acronyms, units such as `mL`, `kHz`, product names such as `iPhone`), a capitalised word inside a
/// sentence (a name), an unknown capitalised word at the start of a sentence (it may be a name), a unit, a
/// token next to `@`, `/`, `\` or `=`, a token followed by a trademark sign, and everything inside inline
/// code, passthrough, macros, attribute references, cross references and URLs. Tokens that mix letters and
/// digits (`he1p`, `c0ntrol`) are reported, never listed as suspects, because a token with a digit is never
/// changed.
///
/// The scan is a pure function of the text, the word list and the mode: the same input gives the same
/// suspects, with the same ids, in the same order.
public final class OcrSuspects {

    /// The kinds of suspect.
    public enum Kind {
        /// Not in the word list.
        UNKNOWN_WORD("unknown-word"),
        /// Not in the word list, but one confusion away from a word that is.
        OCR_CONFUSION("ocr-confusion"),
        /// A word cut at the end of a line.
        BROKEN_HYPHENATION("broken-hyphenation"),
        /// The same word twice in a row.
        REPEATED_WORD("repeated-word");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        /// The name used in the report and the work order.
        ///
        /// @return the label
        public String label() {
            return label;
        }
    }

    /// Which parts of the file are scanned.
    public enum Mode {
        /// All prose.
        WHOLE_DOCUMENT("whole-document"),
        /// Only the text inside tables, where a text-layer PDF's OCR'd picture tables are.
        TABLES_ONLY("tables-only");

        private final String label;

        Mode(String label) {
            this.label = label;
        }

        /// The name used in the report.
        ///
        /// @return the label
        public String label() {
            return label;
        }
    }

    /// One word of the checked text.
    ///
    /// @param index     the position in the list of words
    /// @param start     the offset of its first character in the file text
    /// @param end       the offset after its last character
    /// @param text      the word as written
    /// @param isProtected whether it is protected: never listed and never changed
    /// @param identifier whether it looks like an identifier (digit, capital after the first letter, unit)
    /// @param block     the number of the block (paragraph, list item, heading or table cell) it is in
    /// @param line      its 1-based line in the file
    public record Word(int index, int start, int end, String text, boolean isProtected, boolean identifier,
                       int block, int line) {
    }

    /// A word that may be wrong.
    ///
    /// @param id             `ocr-0001`, `ocr-0002`, in the order of the text
    /// @param kind           why it is listed
    /// @param token          the suspect text (two words for a repeat or a broken hyphenation)
    /// @param firstWord      the index of its first word
    /// @param lastWord       the index of its last word
    /// @param line           its 1-based line
    /// @param sentence       the sentence it is in, whitespace collapsed
    /// @param sentenceSha256 the SHA-256 of that sentence
    /// @param hints          known words it may have been, for the reader; may be empty
    public record Suspect(String id, Kind kind, String token, int firstWord, int lastWord, int line,
                          String sentence, String sentenceSha256, List<String> hints) {
    }

    /// What a scan found.
    ///
    /// @param text      the scanned text
    /// @param words     every checked word, in order
    /// @param masked    the ranges of the text that are not prose (macros, code, URLs), as start-end pairs
    /// @param suspects  the suspects, in the order of the text
    /// @param counts    how many words were checked, protected and so on, by name
    /// @param digitWords the tokens that mix letters and digits, as `token@line`, in order
    public record Scan(String text, List<Word> words, List<int[]> masked, List<Suspect> suspects,
                       Map<String, Integer> counts, List<String> digitWords) {
    }

    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+(?:['\u2019][\\p{L}\\p{N}]+)*");
    private static final Pattern MASK = Pattern.compile("`[^`\\r\\n]*`|\\+\\+\\+.*?\\+\\+\\+|\\{[A-Za-z0-9_!-]+}"
            + "|<<[^>\\r\\n]*>>|\\[\\[[^\\]\\r\\n]*]]|(?:https?|ftp|mailto|link|xref|image|kbd|btn|menu|footnote)"
            + ":[^\\s\\[]*(?:\\[[^\\]\\r\\n]*])?|\\S+@\\S+\\.\\S+|\\\\\\|");
    private static final Pattern ATTRIBUTE = Pattern.compile("^:[!\\w-]+!?:.*");
    private static final Pattern BLOCK_MACRO = Pattern.compile("^[a-z]+::\\S*\\[.*]\\s*$");
    private static final Pattern BLOCK_ATTRIBUTE = Pattern.compile("^\\[.*]\\s*$");
    private static final Pattern LIST_MARKER = Pattern.compile("^\\s*(?:\\*+|-|\\.+|\\d+\\.|[a-z]\\.)\\s+");
    private static final Pattern HEADING = Pattern.compile("^=+\\s+");
    private static final Pattern CELL_SPEC = Pattern.compile("(?:^|\\s)((?:\\d+(?:\\.\\d+)?[+*])?(?:\\.?[<^>])*[adehlmsv]?)$");
    private static final Pattern HYPHEN_GAP = Pattern.compile("-[ \\t]*\\r?\\n[ \\t]*");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?][)\"'\u201d\\]]*\\s+(?=[\\p{Lu}\\p{N}\"(\u201c])");
    private static final Set<String> ABBREVIATIONS = Set.of("fig", "figs", "no", "nos", "vs", "etc", "inc", "ltd",
            "co", "dr", "mr", "ms", "mrs", "approx", "al", "eg", "ie", "cf", "vol", "ca", "st", "sec");
    private static final Set<String> UNITS = Set.of("mg", "ml", "kg", "cm", "mm", "km", "hz", "khz", "mhz", "ghz",
            "psi", "kpa", "mpa", "pa", "mmhg", "iu", "ng", "ug", "mcg", "dl", "db", "mol", "mmol", "umol", "rpm",
            "bpm", "lbs", "oz", "min", "sec", "hrs", "cc", "fr", "gy", "msec", "usec", "nm", "um", "mw", "kw",
            "kv", "mv", "ma", "ua", "mah", "wh", "vac", "vdc", "ppm", "cfu", "eu", "kda");
    private static final Set<String> MAY_REPEAT = Set.of("that", "had", "is", "bye", "no", "very", "so", "ha");
    /// The single confusions tried on a word that is not known, as from, to.
    private static final String[][] CONFUSIONS = {{"rn", "m"}, {"m", "rn"}, {"vv", "w"}, {"w", "vv"}, {"cl", "d"},
            {"d", "cl"}, {"I", "l"}, {"l", "I"}, {"I", "i"}, {"O", "o"}, {"o", "O"}, {"ii", "u"}, {"li", "h"},
            {"h", "li"}, {"c", "e"}, {"e", "c"}};
    /// How many times a word must occur in the document itself to count as known.
    static final int DOCUMENT_KNOWN = 3;
    /// The most words either side of a suspect in an answer's run.
    public static final int RUN_WORDS = 2;

    private OcrSuspects() {
    }

    /// Scan a text for suspects.
    ///
    /// @param text  the AsciiDoc text of the file
    /// @param words the word list
    /// @param mode  which parts to scan
    /// @return the scan
    public static Scan scan(String text, WordList words, Mode mode) {
        Layout layout = layout(text, mode);
        List<Word> list = new ArrayList<>();
        Map<Integer, Integer> sentenceOf = new HashMap<>();
        List<String> sentenceTexts = new ArrayList<>();
        Map<Integer, Boolean> sentenceStart = new HashMap<>();
        int blockNo = 0;
        List<String> digitWords = new ArrayList<>();
        Map<String, Integer> counts = new TreeMap<>();
        // First pass: words, with their blocks and sentences.
        List<int[]> wordSentence = new ArrayList<>();
        for (Block block : layout.blocks) {
            String joined = block.joined;
            List<int[]> bounds = sentenceBounds(joined);
            Matcher m = TOKEN.matcher(joined);
            while (m.find()) {
                int s = m.start();
                int e = m.end();
                int fs = block.map[s];
                int fe = block.map[e - 1] + 1;
                int sentence = 0;
                for (int i = 0; i < bounds.size(); i++) {
                    if (s >= bounds.get(i)[0] && s < bounds.get(i)[1]) {
                        sentence = i;
                        break;
                    }
                }
                int sentenceId = sentenceTexts.size() + sentence;
                boolean first = firstTokenStart(joined, bounds.get(sentence)[0]) == s;
                String token = text.substring(fs, fe);
                String chunk = chunk(joined, s, e);
                boolean protectedByChunk = chunk.matches(".*[@/\\\\=].*") || followedByTrademark(joined, e);
                int line = lineOf(layout.lineStarts, fs);
                list.add(new Word(list.size(), fs, fe, token, protectedByChunk, false, blockNo, line));
                wordSentence.add(new int[]{sentenceId, first ? 1 : 0});
            }
            for (int[] b : bounds) {
                sentenceTexts.add(collapse(sentenceText(text, block, b)));
            }
            blockNo++;
        }
        // Document vocabulary: letters-only words that occur often enough to be the document's own.
        Map<String, Integer> seen = new HashMap<>();
        for (Word w : list) {
            if (w.text().chars().allMatch(Character::isLetter)) {
                seen.merge(WordList.normalise(w.text()), 1, Integer::sum);
            }
        }
        List<Word> classified = new ArrayList<>();
        List<Suspect> suspects = new ArrayList<>();
        Set<Integer> consumed = new LinkedHashSet<>();
        int checked = 0;
        int protectedCount = 0;
        int unknownNames = 0;
        // Broken hyphenation first, so that its two halves are not listed on their own.
        Map<Integer, Candidate> candidates = new TreeMap<>();
        for (int i = 0; i + 1 < list.size(); i++) {
            Word a = list.get(i);
            Word b = list.get(i + 1);
            if (a.block() != b.block() || !isLowerLetters(a.text()) || !isLowerLetters(b.text())
                    || a.text().length() < 2 || b.text().length() < 2) {
                continue;
            }
            Matcher gap = HYPHEN_GAP.matcher(text.substring(a.end(), b.start()));
            if (!gap.matches() || a.isProtected() || b.isProtected()) {
                continue;
            }
            String joinedWord = a.text() + b.text();
            boolean joinedKnown = words.knows(joinedWord);
            if (joinedKnown || !words.knows(a.text()) || !words.knows(b.text())) {
                List<String> hints = new ArrayList<>();
                if (joinedKnown) {
                    hints.add(joinedWord);
                }
                if (words.knows(a.text()) && words.knows(b.text())) {
                    hints.add(a.text() + "-" + b.text());
                }
                candidates.put(i, new Candidate(Kind.BROKEN_HYPHENATION, i, i + 1, a.text() + "-" + b.text(), hints));
                consumed.add(i);
                consumed.add(i + 1);
            }
        }
        for (Word w : list) {
            String t = w.text();
            boolean digits = t.chars().anyMatch(Character::isDigit);
            boolean letters = t.chars().anyMatch(Character::isLetter);
            boolean identifier = digits || upperCount(t) >= 2 || upperCount(t) == 1 && Character.isLowerCase(t.charAt(0))
                    && t.length() > 1 || UNITS.contains(WordList.normalise(t));
            boolean prot = w.isProtected() || identifier;
            int sentenceId = wordSentence.get(w.index())[0];
            boolean startsSentence = wordSentence.get(w.index())[1] == 1;
            boolean capitalised = Character.isUpperCase(t.codePointAt(0)) && upperCount(t) == 1;
            boolean letterOnly = t.chars().allMatch(Character::isLetter) && t.length() >= 3;
            List<String> hints = letterOnly && !words.knows(t) ? confusionHints(t, words) : List.of();
            boolean capitalConfusion = false;
            if (letterOnly && upperCount(t) == 1 && Character.isLowerCase(t.charAt(0)) && words.knows(t)) {
                // a lower-case word with one capital I or O inside, such as dOse, whose lower case is a word
                int at = indexOfUpper(t);
                if (t.charAt(at) == 'I' || t.charAt(at) == 'O') {
                    hints = List.of(t.toLowerCase(Locale.ROOT));
                    capitalConfusion = true;
                }
            }
            if (!hints.isEmpty() && !digits && !w.isProtected() && !UNITS.contains(WordList.normalise(t))
                    && upperCount(t) < t.length()) {
                prot = false; // an OCR confusion in a word that looks like an identifier only through its capitals
            } else if (capitalised && !startsSentence) {
                prot = true;
            }
            Word fixed = new Word(w.index(), w.start(), w.end(), t, prot, identifier, w.block(), w.line());
            classified.add(fixed);
            if (digits && letters && Pattern.compile("\\p{L}\\p{N}+\\p{L}").matcher(t).find()
                    && t.chars().filter(Character::isLetter).count() >= 3) {
                digitWords.add(t + "@" + w.line());
            }
            if (prot) {
                protectedCount++;
                continue;
            }
            checked++;
            if (consumed.contains(w.index())) {
                continue;
            }
            if (!letterOnly) {
                continue;
            }
            String lower = WordList.normalise(t);
            boolean known = !capitalConfusion
                    && (words.knows(t) || seen.getOrDefault(lower, 0) >= DOCUMENT_KNOWN);
            if (!known) {
                if (hints.isEmpty() && capitalised) {
                    unknownNames++;
                    continue;
                }
                candidates.put(w.index(), new Candidate(hints.isEmpty() ? Kind.UNKNOWN_WORD : Kind.OCR_CONFUSION,
                        w.index(), w.index(), t, hints));
                continue;
            }
            if (w.index() + 1 < list.size()) {
                Word next = list.get(w.index() + 1);
                if (next.block() == w.block() && next.text().equalsIgnoreCase(t) && !MAY_REPEAT.contains(lower)
                        && t.length() >= 2 && wordSentence.get(next.index())[0] == sentenceId
                        && text.substring(w.end(), next.start()).isBlank()
                        && !consumed.contains(next.index())) {
                    candidates.put(w.index(), new Candidate(Kind.REPEATED_WORD, w.index(), next.index(),
                            t + " " + next.text(), List.of(t)));
                    consumed.add(next.index());
                }
            }
        }
        int n = 0;
        for (Candidate c : candidates.values()) {
            Word first = classified.get(c.first());
            int sentenceId = wordSentence.get(c.first())[0];
            String sentence = sentenceTexts.get(sentenceId);
            n++;
            suspects.add(new Suspect(String.format(Locale.ROOT, "ocr-%04d", n), c.kind(), c.token(), c.first(),
                    c.last(), first.line(), sentence, IngestHash.sha256Hex(sentence),
                    List.copyOf(new TreeSet<>(c.hints()))));
        }
        counts.put("words", classified.size());
        counts.put("checked", checked);
        counts.put("protected", protectedCount);
        counts.put("unknown-names-left-alone", unknownNames);
        counts.put("blocks", layout.blocks.size());
        return new Scan(text, List.copyOf(classified), layout.masked, List.copyOf(suspects), counts,
                List.copyOf(digitWords));
    }

    private record Candidate(Kind kind, int first, int last, String token, List<String> hints) {
    }

    /// A paragraph, list item, heading or table cell: the text to check as one piece.
    private static final class Block {
        String joined;
        int[] map;
        int startLine;
    }

    private static final class Layout {
        final List<Block> blocks = new ArrayList<>();
        final List<int[]> masked = new ArrayList<>();
        int[] lineStarts;
    }

    private static Layout layout(String text, Mode mode) {
        Layout layout = new Layout();
        List<int[]> lines = new ArrayList<>();
        int pos = 0;
        while (pos <= text.length()) {
            int nl = text.indexOf('\n', pos);
            int end = nl < 0 ? text.length() : nl;
            int contentEnd = end > pos && text.charAt(end - 1) == '\r' ? end - 1 : end;
            lines.add(new int[]{pos, contentEnd});
            if (nl < 0) {
                break;
            }
            pos = nl + 1;
        }
        layout.lineStarts = lines.stream().mapToInt(l -> l[0]).toArray();
        List<int[]> paragraph = new ArrayList<>();
        boolean blockComment = false;
        String fence = null;
        boolean table = false;
        for (int[] ln : lines) {
            String line = text.substring(ln[0], ln[1]);
            String trimmed = line.strip();
            if (blockComment) {
                blockComment = !trimmed.equals("////");
                continue;
            }
            if (fence != null) {
                if (trimmed.equals(fence)) {
                    fence = null;
                }
                continue;
            }
            if (trimmed.equals("////")) {
                flush(layout, text, paragraph);
                blockComment = true;
                continue;
            }
            if (trimmed.matches("-{4,}|\\.{4,}|\\+{4,}")) {
                flush(layout, text, paragraph);
                fence = trimmed;
                continue;
            }
            if (trimmed.matches("[|,:!]={3,}")) {
                flush(layout, text, paragraph);
                table = !table;
                continue;
            }
            if (trimmed.isEmpty() || trimmed.equals("+") || trimmed.equals("--") || trimmed.matches("={4,}|\\*{4,}|_{4,}")
                    || trimmed.startsWith("//") || ATTRIBUTE.matcher(trimmed).matches()
                    || BLOCK_MACRO.matcher(trimmed).matches() || BLOCK_ATTRIBUTE.matcher(trimmed).matches()) {
                flush(layout, text, paragraph);
                continue;
            }
            if (table) {
                flush(layout, text, paragraph);
                cells(layout, text, ln[0], ln[1]);
                continue;
            }
            if (mode == Mode.TABLES_ONLY) {
                flush(layout, text, paragraph);
                continue;
            }
            int from = ln[0];
            Matcher heading = HEADING.matcher(line);
            Matcher marker = LIST_MARKER.matcher(line);
            if (heading.find()) {
                flush(layout, text, paragraph);
                paragraph.add(new int[]{ln[0] + heading.end(), ln[1]});
                flush(layout, text, paragraph);
                continue;
            }
            if (marker.find()) {
                flush(layout, text, paragraph);
                from = ln[0] + marker.end();
            } else if (line.startsWith(".") && line.length() > 1 && Character.isLetterOrDigit(line.charAt(1))) {
                flush(layout, text, paragraph);
                paragraph.add(new int[]{ln[0] + 1, ln[1]});
                flush(layout, text, paragraph);
                continue;
            }
            paragraph.add(new int[]{from, ln[1]});
        }
        flush(layout, text, paragraph);
        return layout;
    }

    /// Split a table line into its cells and add each as a block.
    private static void cells(Layout layout, String text, int from, int to) {
        String line = text.substring(from, to);
        List<Integer> bars = new ArrayList<>();
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '|' && (i == 0 || line.charAt(i - 1) != '\\')) {
                bars.add(i);
            }
        }
        if (bars.isEmpty()) {
            List<int[]> one = new ArrayList<>(List.of(new int[]{from, to}));
            flush(layout, text, one);
            return;
        }
        for (int k = 0; k < bars.size(); k++) {
            int s = bars.get(k) + 1;
            int e = k + 1 < bars.size() ? bars.get(k + 1) : line.length();
            String cell = line.substring(s, e);
            Matcher spec = CELL_SPEC.matcher(cell);
            if (k + 1 < bars.size() && spec.find() && !spec.group(1).isEmpty()) {
                e = s + spec.start(1);
            }
            if (k == 0 && bars.get(0) > 0) {
                // text before the first bar belongs to the previous cell of the table
                List<int[]> lead = new ArrayList<>(List.of(new int[]{from, from + bars.get(0)}));
                flush(layout, text, lead);
            }
            List<int[]> one = new ArrayList<>(List.of(new int[]{from + s, from + e}));
            flush(layout, text, one);
        }
    }

    private static void flush(Layout layout, String text, List<int[]> paragraph) {
        if (paragraph.isEmpty()) {
            return;
        }
        StringBuilder joined = new StringBuilder();
        List<Integer> map = new ArrayList<>();
        for (int k = 0; k < paragraph.size(); k++) {
            int[] seg = paragraph.get(k);
            if (k > 0) {
                joined.append('\n');
                map.add(paragraph.get(k - 1)[1]);
            }
            StringBuilder masked = new StringBuilder(text.substring(seg[0], seg[1]));
            Matcher m = MASK.matcher(masked);
            while (m.find()) {
                for (int i = m.start(); i < m.end(); i++) {
                    masked.setCharAt(i, ' ');
                }
                layout.masked.add(new int[]{seg[0] + m.start(), seg[0] + m.end()});
            }
            joined.append(masked);
            for (int i = seg[0]; i < seg[1]; i++) {
                map.add(i);
            }
        }
        Block block = new Block();
        block.joined = joined.toString();
        block.map = map.stream().mapToInt(Integer::intValue).toArray();
        layout.blocks.add(block);
        paragraph.clear();
    }

    private static List<int[]> sentenceBounds(String joined) {
        List<int[]> bounds = new ArrayList<>();
        int start = 0;
        Matcher m = SENTENCE_END.matcher(joined);
        while (m.find()) {
            int dot = m.start();
            int wordStart = dot;
            while (wordStart > 0 && Character.isLetter(joined.charAt(wordStart - 1))) {
                wordStart--;
            }
            String before = joined.substring(wordStart, dot).toLowerCase(Locale.ROOT);
            if (before.length() <= 1 && !before.isEmpty() || ABBREVIATIONS.contains(before)) {
                continue;
            }
            bounds.add(new int[]{start, m.end()});
            start = m.end();
        }
        bounds.add(new int[]{start, joined.length()});
        return bounds;
    }

    private static int firstTokenStart(String joined, int from) {
        Matcher m = TOKEN.matcher(joined);
        return m.find(from) ? m.start() : -1;
    }

    private static String sentenceText(String text, Block block, int[] bound) {
        int from = Math.min(bound[0], block.map.length - 1);
        int to = Math.min(bound[1], block.map.length);
        if (block.map.length == 0 || to <= from) {
            return "";
        }
        int fs = block.map[from];
        int fe = block.map[to - 1] + 1;
        return text.substring(fs, fe);
    }

    private static String chunk(String joined, int s, int e) {
        int a = s;
        while (a > 0 && !Character.isWhitespace(joined.charAt(a - 1))) {
            a--;
        }
        int b = e;
        while (b < joined.length() && !Character.isWhitespace(joined.charAt(b))) {
            b++;
        }
        return joined.substring(a, b);
    }

    private static boolean followedByTrademark(String joined, int e) {
        return e < joined.length() && "\u00AE\u2122\u00A9".indexOf(joined.charAt(e)) >= 0;
    }

    private static int lineOf(int[] lineStarts, int offset) {
        int idx = Arrays.binarySearch(lineStarts, offset);
        return (idx >= 0 ? idx : -idx - 2) + 1;
    }

    private static boolean isLowerLetters(String s) {
        return s.chars().allMatch(c -> Character.isLetter(c) && Character.isLowerCase(c));
    }

    private static int indexOfUpper(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isUpperCase(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    static int upperCount(String s) {
        return (int) s.chars().filter(Character::isUpperCase).count();
    }

    static String collapse(String s) {
        return s.replaceAll("\\s+", " ").strip();
    }

    /// Known words a word becomes when one common OCR confusion is undone.
    ///
    /// @param token the word, which is not known
    /// @param words the word list
    /// @return up to three known words, in order
    static List<String> confusionHints(String token, WordList words) {
        Set<String> out = new LinkedHashSet<>();
        String plain = token.toLowerCase(Locale.ROOT);
        if (!plain.equals(token) && upperCount(token) > 1 && words.knows(plain)) {
            out.add(plain);
        }
        for (String[] c : CONFUSIONS) {
            int at = token.indexOf(c[0]);
            while (at >= 0) {
                String variant = token.substring(0, at) + c[1] + token.substring(at + c[0].length());
                if (!variant.equals(token) && words.knows(variant)) {
                    out.add(variant);
                }
                at = token.indexOf(c[0], at + 1);
            }
            if (out.size() >= 3) {
                break;
            }
        }
        List<String> sorted = new ArrayList<>(out);
        return sorted.size() > 3 ? sorted.subList(0, 3) : sorted;
    }

    /// Whether a text holds a character an answer may not add.
    ///
    /// @param text the text
    /// @return the first such character or `::`, or null
    public static String forbidden(String text) {
        Matcher m = FORBIDDEN.matcher(text);
        return m.find() ? m.group() : null;
    }

    private static final Pattern FORBIDDEN = Pattern.compile("::|[{}<>\\[\\]|`\\\\$]");

    /// The words of an answer's run: a range of words around a suspect.
    ///
    /// @param scan    the scan
    /// @param suspect the suspect
    /// @return the allowed runs as inclusive word-index pairs, the shortest (the suspect alone) first
    public static List<int[]> runs(Scan scan, Suspect suspect) {
        List<int[]> runs = new ArrayList<>();
        int block = scan.words().get(suspect.firstWord()).block();
        for (int total = 0; total <= 2 * RUN_WORDS; total++) {
            for (int left = 0; left <= Math.min(total, RUN_WORDS); left++) {
                int right = total - left;
                if (right > RUN_WORDS) {
                    continue;
                }
                int a = suspect.firstWord() - left;
                int b = suspect.lastWord() + right;
                if (a < 0 || b >= scan.words().size() || scan.words().get(a).block() != block
                        || scan.words().get(b).block() != block) {
                    continue;
                }
                int start = scan.words().get(a).start();
                int end = scan.words().get(b).end();
                String raw = scan.text().substring(start, end);
                if (forbidden(raw) != null || overlapsMask(scan, start, end)) {
                    continue;
                }
                runs.add(new int[]{a, b});
            }
        }
        return runs;
    }

    private static boolean overlapsMask(Scan scan, int start, int end) {
        for (int[] m : scan.masked()) {
            if (m[0] < end && m[1] > start) {
                return true;
            }
        }
        return false;
    }

    /// The words of a text as plain tokens, for comparing a run with its replacement.
    ///
    /// @param text the text
    /// @return the tokens, in order
    public static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /// Whether a token looks like an identifier: it has a digit, a capital after its first letter or two
    /// capitals, or it is a unit.
    ///
    /// @param token the token
    /// @return true if an answer may not introduce or drop it
    public static boolean identifierLike(String token) {
        return token.chars().anyMatch(Character::isDigit) || upperCount(token) >= 2
                || upperCount(token) == 1 && Character.isLowerCase(token.charAt(0)) && token.length() > 1
                || UNITS.contains(WordList.normalise(token));
    }

    /// The suspects by kind, as counts in a stable order.
    ///
    /// @param suspects the suspects
    /// @return the count of each kind present
    public static Map<String, Integer> countByKind(List<Suspect> suspects) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Kind k : Kind.values()) {
            long n = suspects.stream().filter(s -> s.kind() == k).count();
            if (n > 0) {
                out.put(k.label(), (int) n);
            }
        }
        return out;
    }
}
