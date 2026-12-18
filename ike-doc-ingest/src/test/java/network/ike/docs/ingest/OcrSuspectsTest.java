package network.ike.docs.ingest;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The deterministic half of the OCR check: which words are listed and which are left alone.
class OcrSuspectsTest {

    private static final WordList WORDS = WordList.bundled();

    private static OcrSuspects.Scan scan(String text) {
        return OcrSuspects.scan(text, WORDS, OcrSuspects.Mode.WHOLE_DOCUMENT);
    }

    private static List<String> tokens(OcrSuspects.Scan scan) {
        return scan.suspects().stream().map(OcrSuspects.Suspect::token).toList();
    }

    @Test
    void theBundledListKnowsEnglishAndDeviceWords() {
        assertThat(WORDS.size()).isGreaterThan(100_000);
        assertThat(WORDS.knows("device")).isTrue();
        assertThat(WORDS.knows("Devices")).isTrue();
        assertThat(WORDS.knows("sterilization")).isTrue();
        assertThat(WORDS.knows("biocompatibility")).isTrue();
        assertThat(WORDS.knows("doesn\u2019t")).isTrue();
        assertThat(WORDS.knows("device's")).isTrue();
        assertThat(WORDS.knows("sterilizaton")).isFalse();
    }

    @Test
    void realWordsAreNotListed() {
        OcrSuspects.Scan scan = scan("The device is intended for use in hemodialysis.\n\nIt is sterile and single use.\n");

        assertThat(scan.suspects()).isEmpty();
        assertThat(scan.counts().get("checked")).isGreaterThan(8);
    }

    @Test
    void aMisspellingIsListedWithItsSentenceAndHash() {
        OcrSuspects.Scan scan = scan("Intro line.\n\nThe sterilizaton method was validated. It passed.\n");

        assertThat(scan.suspects()).hasSize(1);
        OcrSuspects.Suspect s = scan.suspects().get(0);
        assertThat(s.id()).isEqualTo("ocr-0001");
        assertThat(s.kind()).isEqualTo(OcrSuspects.Kind.UNKNOWN_WORD);
        assertThat(s.token()).isEqualTo("sterilizaton");
        assertThat(s.line()).isEqualTo(3);
        assertThat(s.sentence()).isEqualTo("The sterilizaton method was validated.");
        assertThat(s.sentenceSha256()).isEqualTo(IngestHash.sha256Hex("The sterilizaton method was validated."));
    }

    @Test
    void ocrConfusionsAreListedWithTheWordTheyMayBe() {
        OcrSuspects.Scan scan = scan("The rnodel was tested.\n\nIabel text is shown. The dOse was low.\n");

        assertThat(tokens(scan)).containsExactly("rnodel", "Iabel", "dOse");
        assertThat(scan.suspects()).allSatisfy(s -> assertThat(s.kind()).isEqualTo(OcrSuspects.Kind.OCR_CONFUSION));
        assertThat(scan.suspects().get(0).hints()).contains("model");
        assertThat(scan.suspects().get(1).hints()).contains("label");
        assertThat(scan.suspects().get(2).hints()).contains("dose");
    }

    @Test
    void aWordCutAtTheEndOfALineIsOneSuspect() {
        OcrSuspects.Scan scan = scan("The device passed sterili-\nzation testing in the lab.\n");

        assertThat(scan.suspects()).hasSize(1);
        OcrSuspects.Suspect s = scan.suspects().get(0);
        assertThat(s.kind()).isEqualTo(OcrSuspects.Kind.BROKEN_HYPHENATION);
        assertThat(s.token()).isEqualTo("sterili-zation");
        assertThat(s.hints()).containsExactly("sterilization");
        assertThat(s.sentence()).isEqualTo("The device passed sterili- zation testing in the lab.");
    }

    @Test
    void aRepeatedWordIsListedButAllowedRepeatsAreNot() {
        OcrSuspects.Scan scan = scan("Use the the device carefully. He said that that was fine.\n");

        assertThat(tokens(scan)).containsExactly("the the");
        assertThat(scan.suspects().get(0).kind()).isEqualTo(OcrSuspects.Kind.REPEATED_WORD);
        assertThat(scan.suspects().get(0).hints()).containsExactly("the");
    }

    @Test
    void protectedTokensAreNeverListed() {
        String text = "Submitter K230440 reported lot 8821AB and a 5 mL dose.\n\n"
                + "The iPhone app and the NuvaRing device met ISO standards at 50 kHz.\n\n"
                + "We ordered Zyflexor from Fresenius. Zyflexor stays. Qwxyz is a name.\n\n"
                + "Contact help@example.com or see https://example.org/x for the c0ntrol and he1p files.\n";

        OcrSuspects.Scan scan = scan(text);

        assertThat(scan.suspects()).isEmpty();
        assertThat(scan.counts().get("protected")).isGreaterThan(8);
        assertThat(scan.digitWords()).contains("c0ntrol@7", "he1p@7");
    }

    @Test
    void aWordTheDocumentUsesOftenIsItsOwnVocabulary() {
        OcrSuspects.Scan scan = scan("The zorblat works. A zorblat helps. Each zorblat is safe.\n\nThe qwxrty works.\n");

        assertThat(tokens(scan)).containsExactly("qwxrty");
    }

    @Test
    void onlyProseIsChecked() {
        String text = ":author: Qwxyzzy Mnbvcx\n// a commnet line\n////\nblock commnet\n////\n"
                + "[source]\n----\nlistng commnet code\n----\nimage::pic.png[Alt textt]\n"
                + "See `inlne code` and {attrib-nam} and <<anchr-id,Sectionn>> and https://x.org/pge.\n\n"
                + "A real paragraf here.\n";

        OcrSuspects.Scan scan = scan(text);

        assertThat(tokens(scan)).containsExactly("paragraf");
    }

    @Test
    void tablesOnlyModeIgnoresProseOutsideTables() {
        String text = "A paragraf outside.\n\n|===\n|Item |valuee\n|alpha |betta\n|===\n";

        OcrSuspects.Scan all = scan(text);
        OcrSuspects.Scan tables = OcrSuspects.scan(text, WORDS, OcrSuspects.Mode.TABLES_ONLY);

        assertThat(tokens(all)).containsExactly("paragraf", "valuee", "betta");
        assertThat(tokens(tables)).containsExactly("valuee", "betta");
        assertThat(tables.suspects().get(1).sentence()).isEqualTo("betta");
    }

    @Test
    void theScanIsTheSameEveryTime() {
        String text = "The rnodel passed sterili-\nzation. Use the the case.\n\nA paragraf.\n";

        OcrSuspects.Scan a = scan(text);
        OcrSuspects.Scan b = scan(text);

        assertThat(a.suspects()).isEqualTo(b.suspects());
        assertThat(a.counts()).isEqualTo(b.counts());
        assertThat(a.suspects()).extracting(OcrSuspects.Suspect::id).containsExactly("ocr-0001", "ocr-0002",
                "ocr-0003", "ocr-0004");
    }

    @Test
    void runsAreTheSuspectWithTwoWordsEitherSideInOneParagraph() {
        OcrSuspects.Scan scan = scan("One two three paragraf five six seven.\n\nNext block.\n");
        OcrSuspects.Suspect s = scan.suspects().get(0);

        List<int[]> runs = OcrSuspects.runs(scan, s);

        assertThat(runs.get(0)).containsExactly(s.firstWord(), s.lastWord());
        assertThat(runs).hasSize(9);
        assertThat(runs).allSatisfy(r -> assertThat(r[1] - r[0]).isLessThanOrEqualTo(4));
    }
}
