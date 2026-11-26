package network.ike.docs.plugin;

import network.ike.tools.linebreak.SemanticLineBreaker;

import java.util.Map;
import java.util.TreeMap;

/// The settings of the `linebreak` step of `idoc:ingest-split`.
///
/// They are the settings of `slb:reformat`, with the same names and the same
/// defaults, so the step breaks lines as that goal does when run by hand. The
/// step is on unless `skip` is set.
///
/// @param skip                 leave the fragments as the splitter wrote them
/// @param sentencesOnly        break only at sentence boundaries
/// @param clauseBreak          also break at simple commas
/// @param clauseBreakThreshold the line length before a simple comma breaks
/// @param maxLineLength        the soft-wrap limit; used unless `noWrap` is set
/// @param minRemainder         the characters a soft wrap must leave
/// @param minLineLength        lines shorter than this join the next line
/// @param noWrap               do not soft-wrap long lines
record LineBreakSettings(boolean skip, boolean sentencesOnly, boolean clauseBreak, int clauseBreakThreshold,
                         int maxLineLength, int minRemainder, int minLineLength, boolean noWrap) {

    /// The settings of `slb:reformat` as shipped, and the step is on.
    static LineBreakSettings defaults() {
        return new LineBreakSettings(false, false, true, 0, 64, 15, 10, false);
    }

    /// A line breaker with these settings.
    SemanticLineBreaker breaker() {
        SemanticLineBreaker breaker = new SemanticLineBreaker();
        breaker.setSentencesOnly(sentencesOnly);
        breaker.setClauseBreak(clauseBreak);
        breaker.setClauseBreakThreshold(clauseBreakThreshold);
        breaker.setMaxLineLength(noWrap ? Integer.MAX_VALUE : maxLineLength);
        breaker.setMinRemainder(minRemainder);
        breaker.setMinLineLength(minLineLength);
        return breaker;
    }

    /// The settings as text, for the report and the manifest.
    Map<String, String> asMap() {
        Map<String, String> m = new TreeMap<>();
        m.put("skip", String.valueOf(skip));
        m.put("sentencesOnly", String.valueOf(sentencesOnly));
        m.put("clauseBreak", String.valueOf(clauseBreak));
        m.put("clauseBreakThreshold", String.valueOf(clauseBreakThreshold));
        m.put("maxLineLength", String.valueOf(noWrap ? "none" : maxLineLength));
        m.put("minRemainder", String.valueOf(minRemainder));
        m.put("minLineLength", String.valueOf(minLineLength));
        return m;
    }
}
