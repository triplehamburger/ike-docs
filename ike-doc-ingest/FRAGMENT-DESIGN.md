# Making fragments from a converted document

Design notes for `idoc:ingest-split` (`IngestFragments` in this module, `IngestSplitMojo` in the plugin).

## Where it fits

The ingestion pipeline turns a source PDF into AsciiDoc fragments with as little AI as possible.

1. A converter (the PDF to AsciiDoc utility in `ike-dex-docs`) writes one `.adoc` file. It reads tags or layout, falls back to Docling for scans and Word files, and rebuilds picture tables with an OCR vote. It is not repeatable and is run by hand.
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

- **Level.** The heading level to split on is chosen from the headings (the lowest level with two or more) unless `ike.fragments.sectionLevel` is set. A document with a title and no sections is one fragment. When every heading has one level, as Docling writes them, levels are inferred from the printed labels: a Roman numeral keeps the level, a letter goes one deeper, a number two deeper; with no Roman numerals present a letter keeps the level and a number goes one deeper. A lone `I`, `V` or `X` counts as a letter unless a longer Roman numeral is present.
- **Split.** A top-level section is one fragment. A section over the size limit is split at its lettered subsections; a subsection (or a section with none) still over the limit is split at its top-level numbered items, the studies. A study under 500 characters merges into the study before it. A fragment that cannot be split further is kept whole and its `:topic-notes:` says so. No fragment has an empty body: where three or more headings carry printed labels, an unlabelled heading with nothing under it is a paragraph the converter took for a heading and becomes text of the section before it (warning `heading-is-text`); any other heading or numbered item with nothing under it stays in the assembly and gets no fragment (note `heading-without-text`); a document with headings but no text at all is an error (`no-text`).
- **Ids.** `dex-{document}-{slug}`. The document part is the 510(k) number (read from `510(k) Number: K######`), the GUDID primary DI number, `ike.fragments.documentId`, or the document title (cut at 32 characters). The slug drops the printed label (Roman numeral, letter or number) and a long parenthetical. A repeated id gets `-2`, `-3` and a warning.
- **Headers.** Type `reference`, status `review`, provenance `external`. A 510(k) is recorded as public domain; any other document carries an unconfirmed license and a warning. `:topic-related:` links the fragments of the same top-level section. The summary and keywords are placeholders built from the heading.
- **Assembly.** The source's title block, then each split heading with the text before its first part, then an `include::` for every fragment. A study fragment keeps its text between `tag::body[]` and `end::body[]`; the assembly includes only that region under a list item that repeats the study title, so the rendered record keeps the source's list.
- **Safety net.** The words of the fragments plus the assembly must equal the words of the source, or the goal fails and writes nothing. A heading above the split level between sections is an error, because its text would belong to no fragment.
- **Existing topics.** The plugin goal (not `IngestFragments`) checks each fragment id against the topics under `ike.fragments.existingRoots` (default `src/docs/asciidoc`). A different file with the same id is a `duplicate-id` error and nothing is written; the same file name replaces the topic and is counted in an `existing-topics-replaced` note. This catches a duplicate before placement, where `idoc:topic-registry` would only warn after it.

Metadata step: `ike.ingest.metadata.skip` (default false) and `ike.ingest.metadata.answers` (an answers file); limits are 3 to 10 keywords of up to 40 characters and a one-line summary of up to 300. An answer is checked by shape (warning, rules used) and for characters that could pull in a file or attribute when rendered (error).

Parameters: `ike.fragments.source`, `outputDir`, `sourceUrl`, `sectionLevel` (default 0, chosen from the headings), `documentId`, `sizeLimit` (default 5000), `split` (default true), `existingRoots` (default `src/docs/asciidoc`; blank turns the check off).

## Known limits

- A mislabelled paragraph that has text or a table under it still becomes a topic title, because the fold only turns a heading with nothing under it into text. About 33 topics in the 8 PDFs whose ids changed are of this kind; the run warns with a count.
- The study split only recognises ordered-list markup. A converter that writes numbered labels as bold paragraphs gives sections that cannot be split into studies.
- Scans converted by Docling often give flat, garbled headings and many small fragments.
- Summary and keywords: the split writes placeholders and marks each header `:topic-metadata: placeholder`. The `metadata` step of `idoc:ingest-split` scores each fragment with the extractive-summary library's Lucene analysis first (header only, bodies never change); a fragment the analysis scored counts as filled and its marker is removed, and the fragments the analysis could not score are rebuilt by rules and listed in a work order. A validated answer from an answers file replaces the keywords and summary of the fragments it covers and removes their marker. Index terms in the body are not written. `idoc:topic-registry` reports a marked header as a finding (a warning in the log and the registry), and with `ike.ingest.requireMetadata=true` it fails. `idoc:ingest-build` also checks this record's fragments before it places anything, so with the switch on a marked fragment stops the run with nothing written; `idoc:ingest` and `idoc:ingest-build` pass the switch to their registry runs as the project-wide second check.
- Images referenced by a local file path (`image:file:///...`) are reported with a warning.
- The converter's fidelity check is not enforced by this goal. It can fail the tables of real documents, and it cannot judge a scan.
