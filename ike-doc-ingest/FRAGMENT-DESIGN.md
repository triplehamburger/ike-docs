# Making fragments from a converted document

Design notes for `idoc:ingest-split` (`IngestFragments` in this module, `IngestSplitMojo` in the plugin).

## Where it fits

The ingestion pipeline turns a source PDF into AsciiDoc fragments with as little AI as possible.

1. A converter (the PDF to AsciiDoc utility in `ike-dex-docs`) writes one `.adoc` file. It reads tags or layout, falls back to Docling for scans and Word files, and rebuilds picture tables with an OCR vote. `idoc:ingest-convert` then runs the OCR spelling check on OCR'd text (see below) before the fidelity check.
2. `idoc:ingest-split` turns that file into fragments plus an assembly that includes them. It is a pure function of the file: the same input gives the same output, and every problem is a finding in a report.
3. `idoc:topic-registry` then reads the generated headers.

The goal does not invoke the converter and does not read the converter's own fidelity check. Semantic line breaks, a table render check and a batch confirmation are not part of this goal.

## Standards

The fragments follow `IKE-ASCIIDOC-FRAGMENT.md`: a comment header, a `:topic-*:` attribute block, a literal `[[topic-id]]` anchor, a level-1 heading, and the body. Sizes follow `IKE-TOPIC-DECOMPOSITION.md` (5000 characters). `IKE-DEX-INGEST.md` currently describes a 510(k) as one whole-document record; this goal decomposes it instead, so that standard needs updating (decomposition, the id scheme, three heading levels in a fragment, the study fragment convention, converted tables).

### Departures from `IKE-DEX-INGEST.md` (decided 2026-11-23 and 2026-11-24)

The standard treats a 510(k) as one whole-document record and never includes external topics in an assembly. `idoc:ingest-build` departs from it on purpose, and the standard should be updated to match:

- A record is split into fragments and assembled: the split writes an assembly (`DeXRecord_K`) and the build stage places it as its own module.
- Registration needs no human edit. The build stage generates `topics/dex/_includes-K.adoc` (the record's assembly with its includes made relative, so text only the assembly holds is kept), the topics module's `index-dex-records.adoc` and the `DeXRecords` compendium module, and rewrites them on every run. They are committed with the fragments.
- Ingested topics are listed in `index-dex-records.adoc`, not in the reference index (`index.adoc`), and the ingested records are in the `DeXRecords` compendium, not in `compendium`.
- A cross-topic `xref:` between an ingested topic and a curated topic would not resolve. None exist today.
- Images, whether the assembly or a fragment refers to them, go to `topics/images/dex/K`; the assembly's `:imagesdir:` is `{topics}/images`, as in the compendium, so both resolve alike.

## Behaviour

- **Level.** The heading level to split on is chosen from the headings (the lowest level with two or more) unless `ike.fragments.sectionLevel` is set. A document with a title and no sections is one fragment. When every heading has one level, as Docling writes them, levels are inferred from the printed labels: a Roman numeral keeps the level, a letter goes one deeper, a number two deeper. A lone `I`, `V` or `X` counts as a letter unless a longer Roman numeral is present.
- **Split.** A top-level section is one fragment. A section over the size limit is split at its lettered subsections; a subsection (or a section with none) still over the limit is split at its top-level numbered items, the studies. A study under 500 characters merges into the study before it. A fragment that cannot be split further is kept whole and its `:topic-notes:` says so.
- **Ids.** `dex-{document}-{slug}`. The document part is the 510(k) number (read from `510(k) Number: K######`), the GUDID primary DI number, `ike.fragments.documentId`, or the document title (cut at 32 characters). The slug drops the printed label (Roman numeral, letter or number) and a long parenthetical. A repeated id gets `-2`, `-3` and a warning.
- **Headers.** Type `reference`, status `review`, provenance `external`. A 510(k) is recorded as public domain; any other document carries an unconfirmed license and a warning. `:topic-related:` links the fragments of the same top-level section. The summary and keywords are placeholders built from the heading.
- **Assembly.** The source's title block, then each split heading with the text before its first part, then an `include::` for every fragment. A study fragment keeps its text between `tag::body[]` and `end::body[]`; the assembly includes only that region under a list item that repeats the study title, so the rendered record keeps the source's list.
- **Safety net.** The words of the fragments plus the assembly must equal the words of the source, or the goal fails and writes nothing. A heading above the split level between sections is an error, because its text would belong to no fragment.
- **Existing topics.** The plugin goal (not `IngestFragments`) checks each fragment id against the topics under `ike.fragments.existingRoots` (default `src/docs/asciidoc`). A different file with the same id is a `duplicate-id` error and nothing is written; the same file name replaces the topic and is counted in an `existing-topics-replaced` note. This catches a duplicate before placement, where `idoc:topic-registry` would only warn after it.
- **Line breaks.** The `linebreak` step of `idoc:ingest-split` runs after the fragments are written. It calls `SemanticLineBreaker`, the class behind `slb:reformat`, in process (the plugin depends on the `semantic-linebreak` module; `LineBreakStep` in this library holds the check and has no AsciidoctorJ dependency) with that goal's settings, over the fragments and the assembly. Only line breaks inside paragraphs change. Each file's words and its text with whitespace read as one space must equal the original's, or no file is changed and the step fails. Skippable with `ike.ingest.linebreak.skip=true`. The text-with-whitespace-normalised form is the one the planned duplicates check hashes, so its result is the same with the step on and off.

Metadata step: `ike.ingest.metadata.skip` (default false) and `ike.ingest.metadata.answers` (an answers file); limits are 3 to 10 keywords of up to 40 characters and a one-line summary of up to 300. An answer is checked by shape (warning, rules used) and for characters that could pull in a file or attribute when rendered (error).

Parameters: `ike.fragments.source`, `outputDir`, `sourceUrl`, `sectionLevel` (default 0, chosen from the headings), `documentId`, `sizeLimit` (default 5000), `split` (default true), `existingRoots` (default `src/docs/asciidoc`; blank turns the check off).

## OCR spelling check and the word checks

`idoc:ingest-convert` has a step, `ocrcheck`, between writing the `.adoc` and the fidelity check (`OcrCheck`, `OcrSuspects` and `WordList` in this module). It is a spelling and grammar check of OCR'd text with the same shape as the metadata step: a deterministic scan lists the suspect words with their sentences; with no answers it only writes `ocrcheck.yaml` and `ocrcheck-work-order.yaml`; a person or an AI session told to follow the work order writes an answers file; the next run validates it and applies what passes. Nothing in the build calls a model.

**Decision: the fixes are made in the converted `.adoc`, in the convert stage, before the fidelity check and the split. No check has an exception.**

| Check | What it compares | How a corrected word is treated |
| --- | --- | --- |
| Split word check (`idoc:ingest-split`) | the `.adoc` with the fragments and assembly | Unchanged and needs no exception. It reads the corrected `.adoc`, so it compares the corrected words with the fragments. |
| Line break check | a fragment before and after reformatting | Unchanged. It runs on the fragments, after the correction. |
| Fidelity check (`ike-fidelity`) | the PDF's words with the `.adoc` | Runs on the corrected `.adoc`. A scan has no text layer, so there is nothing to compare and a fix cannot worsen it. A text-layer PDF read with Docling or with OCR'd picture tables has text for most of the document; see the coverage guard below. |
| Coverage check (`IngestCoverage`, the coverage gate) | the PDF's words with the fragments | Compares the PDF with the corrected text. It already refuses a scan (`coverage-needs-text`), so a corrected scan is not compared with anything. For a text-layer PDF it is kept from getting worse by the guard below. |
| Duplicates and id checks | fragments with each other and with the project | Unchanged. |

**Coverage guard.** For a PDF with a text layer, the step counts the words of the PDF and of the output (runs of letters and digits, lower case, as the split's word check counts them). For each answer it works out how many of the PDF's words (a multiset, as the coverage check counts them) would be missing from the output before and after the fix, and rejects the answer if the number rises. A fix that turns a word the PDF does not have into one it does passes; a fix that removes a word the PDF has, or adds one it lacks, is rejected with a warning and the suspect stays open. For a PDF with no text layer the guard has nothing to count and is not applied.

**The record.** The corrected text replaces the `.adoc`. The converter's own output is kept beside it as `NAME.ocr.adoc`, and `ocrcheck.diff` lists every change with the lines before and after and their line numbers in both files. To undo the step, copy `NAME.ocr.adoc` over `NAME.adoc`, or run again with the step skipped (`ike.convert.ocrcheck.skip=true`). Stale `ocrcheck-work-order.yaml`, `ocrcheck.diff` and `NAME.ocr.adoc` from an earlier run are deleted at the start of each run, because a run converts again.

**When it runs.** Only on OCR'd text. `OcrCheck.decide` reads three signals and the report records each: `no-text-layer` (`PdfPages.isScanned`, the classification the detect, coverage and split stages use); `converter-engine=docling` (the converter's last output line, `(N characters, ENGINE engine)`, names the engine; Docling reads scans with OCR); and `ocr-vote-comments` (the converted file holds `// OCR transcription of` comments, the converter's three-engine vote on a picture table). The first two check all prose. The third alone, on a PDF with a text layer, checks only the text inside tables. A PDF with a text layer read without OCR skips the step and `ocrcheck.yaml` says why; so does a PDF whose text layer cannot be read and that has none of the other signals.

**Never changed.** A token with a digit (K-numbers, lot numbers, sizes), an acronym, a capital inside a word (`mL`, `kHz`, `iPhone`), a unit, a capitalised word inside a sentence or an unknown one at the start of a sentence (it may be a device, drug or product name), a token next to `@`, `/`, `\` or `=`, a token followed by a trademark sign, and anything in code, macros, URLs, anchors or attribute references. An answer that changes or drops one, or adds a token with a digit, a capital inside it or a unit, is rejected. Tokens that mix letters and digits (`he1p`) are reported as `ocrcheck-digit-in-word` and never listed, because a token with a digit is never changed.

**Answers.** An answer names a suspect by id and by `context-sha256`, the SHA-256 of its sentence with whitespace collapsed; a stale hash or an unknown id is ignored with a warning. `action: keep` closes the suspect. `action: replace` gives a `replacement` for the suspect or, with `run`, for the suspect with up to two words either side in the same paragraph. The replacement is one line of up to 80 characters and may not differ in length from its run by more than 40 characters or in word count by more than two. A replacement with `::`, a brace, an angle or square bracket, a pipe, a backtick, a backslash or a dollar sign is an error: the run stops and nothing is written. Any other fault rejects that answer with a warning. After the answers are applied, the count of those characters in the whole file must be unchanged.

**Word list.** The `en_US` Hunspell dictionary of SCOWL (Kevin Atkinson; a permissive licence that allows use, copying, modification and distribution, kept in full in `README_en_US.txt` and in `THIRD_PARTY_NOTICES.md`), expanded with its own affix rules at run time, plus `domain-words.txt` written for this project, plus the document's own words that occur three or more times, plus an optional file (`ike.convert.ocrcheck.wordlist`). The check looks for what is not a word, so case is ignored and a word in the wrong case is known.

**Known gaps.** A misspelling that is another real word (`form` for `from`) and grammar beyond a doubled word are not found; the step lists only what a word list and the confusion pairs can see. An answers file is an input of the convert stage, so a new answers file runs the converter again; a faster way (apply to the kept `NAME.ocr.adoc` without converting) is not built.

## Known limits

- The study split only recognises ordered-list markup. A converter that writes numbered labels as bold paragraphs gives sections that cannot be split into studies.
- Scans converted by Docling often give flat, garbled headings and many small fragments.
- Summary and keywords: the split writes placeholders and marks each header `:topic-metadata: placeholder`. The `metadata` step of `idoc:ingest-split` rebuilds them by rules (header only, bodies never change) and writes a work order; only a validated answer from an answers file clears the marker. Index terms in the body are not written. `idoc:topic-registry` reports a marked header as a finding (a warning in the log and the registry), and with `ike.ingest.requireMetadata=true` it fails. `idoc:ingest-build` also checks this record's fragments before it places anything, so with the switch on a marked fragment stops the run with nothing written; `idoc:ingest` and `idoc:ingest-build` pass the switch to their registry runs as the project-wide second check.
- Images referenced by a local file path (`image:file:///...`) are reported with a warning.
- The converter's fidelity check is not enforced by this goal. It can fail the tables of real documents, and it cannot judge a scan.
