package network.ike.docs.plugin;

import network.ike.docs.ingest.Finding;
import network.ike.docs.ingest.IngestCoverage;
import network.ike.docs.ingest.IngestFragments;
import network.ike.docs.ingest.IngestMetadata;
import network.ike.docs.ingest.IngestReport;
import network.ike.docs.ingest.IngestYaml;
import network.ike.docs.ingest.LineBreakStep;
import network.ike.docs.plugin.registry.TopicHeader;
import network.ike.docs.plugin.registry.TopicRegistry;
import org.apache.maven.api.plugin.MojoException;
import org.apache.maven.api.plugin.annotations.Mojo;
import org.apache.maven.api.plugin.annotations.Parameter;
import org.asciidoctor.Asciidoctor;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Split the single AsciiDoc file of a 510(k) decision summary, IFU or GUDID
 * record into fragments, and build the record as an assembly that includes
 * them in order. Writes {@code topics/dex/*.adoc}, the assembly under
 * {@code assembly/} and {@code fragments.yaml}.
 *
 * <p>Each fragment is verbatim source text with a generated header block and
 * the id {@code dex-{document}-{slug}}, where the document is the 510(k)
 * number, the GUDID primary DI number, {@code ike.fragments.documentId} or the
 * title. A section over {@code ike.fragments.sizeLimit} is split at its
 * lettered subsections, and a subsection still over the limit at its
 * top-level numbered studies. The goal fails, and writes no fragment, when no
 * document id or sections can be found, when a heading sits above the split
 * level, or when the split would change any word.
 *
 * <p>The goal also checks every fragment id against the topics already under
 * {@code ike.fragments.existingRoots} (by default the module's
 * {@code src/docs/asciidoc}), so a duplicate id is caught before the
 * fragments are placed there and not only by a later
 * {@code idoc:topic-registry}. A fragment whose id and file name match an
 * existing topic replaces it and is noted; a fragment whose id is declared by
 * a differently named file is an error and nothing is written.
 *
 * <p>The {@code metadata} step then fills the keywords and the summary in each
 * fragment's header and never touches a body. With no answers it rebuilds
 * them from the fragment's own text by rules, and the fragment keeps
 * {@code :topic-metadata: placeholder}. It also writes
 * {@code metadata-work-order.yaml}, which lists each fragment still marked
 * with its text; a validated answers file
 * ({@code ike.ingest.metadata.answers}) replaces the keywords and summary of
 * the fragments it covers and removes their marker. An answer that is stale
 * or the wrong shape falls back to the rules with a warning; one that holds
 * markup that could pull in a file or an attribute is an error.
 * {@code ike.ingest.metadata.skip=true} leaves the split's placeholders as
 * they were.
 *
 * <p>A second step, {@code linebreak}, puts the prose of each fragment and of
 * the assembly on semantic lines (one sentence or clause per line), calling the
 * line breaker behind {@code slb:reformat} in process with that goal's settings.
 * It changes only where paragraph lines break. The words and the text with its
 * whitespace read as one space are compared before and after for every file; if
 * any file differs, no file is changed and the goal fails. The step is on by
 * default and {@code ike.ingest.linebreak.skip=true} leaves the files as the
 * splitter wrote them. Writes {@code linebreak.yaml}.
 *
 * <p>A last step, {@code coverage}, then checks the fragments against the
 * source PDF ({@code ike.ingest.source}): every word and number of the PDF text
 * is counted and the words the fragments lack are reported page by page, so a
 * dropped section shows as a run of weak pages. The goal fails when the
 * fragments lack more of the PDF's words than {@code ike.ingest.maxMissing}
 * allows, when a decision-summary section title is absent from the fragments
 * and the assembly, or when the PDF is scanned (there is no text to compare;
 * scanned PDFs are not supported yet) or unreadable. Writes
 * {@code coverage.yaml} beside {@code fragments.yaml}.
 *
 * <p>Typical use:
 *
 * <pre>
 *   mvn idoc:ingest-split -Dike.fragments.source=K230440.adoc -Dike.ingest.source=K230440.pdf
 *   mvn idoc:ingest-split -Dike.fragments.source=K230440.adoc -Dike.ingest.steps=fragments,linebreak
 *   mvn idoc:ingest-split -Dike.fragments.source=K230440.adoc -Dike.ingest.steps=fragments
 * </pre>
 *
 * @since 136
 */
@Mojo(name = "ingest-split")
public class IngestSplitMojo implements org.apache.maven.api.plugin.Mojo {

    @org.apache.maven.api.di.Inject
    org.apache.maven.api.plugin.Log log;

    /** The single AsciiDoc file produced from the decision summary PDF. */
    @Parameter(property = "ike.fragments.source", required = true)
    File source;

    /** Where the fragments, the assembly and {@code fragments.yaml} are written. */
    @Parameter(property = "ike.fragments.outputDir", defaultValue = "${project.build.directory}/fragments")
    File outputDir;

    /** The citation URL to record. When unset it is derived from the K-number and flagged as unchecked. */
    @Parameter(property = "ike.fragments.sourceUrl")
    String sourceUrl;

    /** The heading level that starts a fragment, from 1 to 5; 0 chooses the lowest level with two or more headings. */
    @Parameter(property = "ike.fragments.sectionLevel", defaultValue = "0")
    int sectionLevel;

    /** The id prefix for a document with no 510(k) number or device identifier; unset, it is built from the title. */
    @Parameter(property = "ike.fragments.documentId")
    String documentId;

    /** The character count above which a section is split at its subsections, then at its numbered studies. */
    @Parameter(property = "ike.fragments.sizeLimit", defaultValue = "5000")
    int sizeLimit;

    /** Whether to split an oversize section; false keeps one fragment per top-level section. */
    @Parameter(property = "ike.fragments.split", defaultValue = "true")
    boolean split;

    /**
     * Directories of existing topics, comma-separated, that fragment ids are
     * checked against. A directory that does not exist is skipped with a note;
     * a blank value turns the check off.
     */
    @Parameter(property = "ike.fragments.existingRoots",
               defaultValue = "${project.basedir}/src/docs/asciidoc")
    String existingRoots;

    /** The source PDF the fragments were written from; the coverage step compares its words with them. */
    @Parameter(property = "ike.ingest.source")
    File pdf;

    /** The steps to run, comma-separated, from {@code fragments}, {@code metadata}, {@code linebreak} and {@code coverage}; unset, all run in that order. */
    @Parameter(property = "ike.ingest.steps")
    String steps;

    /** Skip the metadata step: the fragments keep the placeholder keywords and summary the split wrote. */
    @Parameter(property = "ike.ingest.metadata.skip", defaultValue = "false")
    boolean metadataSkip;

    /** An answers file for the metadata step's work order; unset, only the rules fill the metadata. */
    @Parameter(property = "ike.ingest.metadata.answers")
    File metadataAnswers;

    /** The share of the PDF's words the fragments may lack, from 0 to 1. */
    @Parameter(property = "ike.ingest.maxMissing", defaultValue = "0.10")
    double maxMissing;

    /** Leave the fragments as the splitter wrote them: do not run the linebreak step. */
    @Parameter(property = "ike.ingest.linebreak.skip", defaultValue = "false")
    boolean linebreakSkip;

    /** Linebreak: break only at sentence boundaries ({@code . ? !}). */
    @Parameter(property = "ike.ingest.linebreak.sentencesOnly", defaultValue = "false")
    boolean linebreakSentencesOnly;

    /** Linebreak: also break at simple commas. */
    @Parameter(property = "ike.ingest.linebreak.clauseBreak", defaultValue = "true")
    boolean linebreakClauseBreak = true;

    /** Linebreak: the line length before a simple comma breaks. */
    @Parameter(property = "ike.ingest.linebreak.clauseBreakThreshold", defaultValue = "0")
    int linebreakClauseBreakThreshold;

    /** Linebreak: the soft-wrap limit for long lines. */
    @Parameter(property = "ike.ingest.linebreak.maxLineLength", defaultValue = "64")
    int linebreakMaxLineLength = 64;

    /** Linebreak: the characters a soft wrap must leave on the next line. */
    @Parameter(property = "ike.ingest.linebreak.minRemainder", defaultValue = "15")
    int linebreakMinRemainder = 15;

    /** Linebreak: lines shorter than this join the next line. */
    @Parameter(property = "ike.ingest.linebreak.minLineLength", defaultValue = "10")
    int linebreakMinLineLength = 10;

    /** Linebreak: do not soft-wrap long lines. */
    @Parameter(property = "ike.ingest.linebreak.noWrap", defaultValue = "false")
    boolean linebreakNoWrap;

    /** The steps of this goal, in run order. */
    static final List<String> STEPS = List.of("fragments", "metadata", "linebreak", "coverage");

    /** The most {@code .adoc} files one existing root may hold before the check fails. */
    private static final int MAX_EXISTING_FILES = 5000;

    /** Creates this goal instance. */
    public IngestSplitMojo() {}

    @Override
    public void execute() throws MojoException {
        List<String> toRun = stepsToRun(steps);
        if (toRun.contains("coverage") && pdf == null) {
            throw new MojoException("idoc:ingest-split needs ike.ingest.source, the source PDF, to run the "
                    + "coverage step; pass -Dike.ingest.steps=fragments to run only the split");
        }
        for (String step : toRun) {
            log.info("idoc:ingest-split: step " + step);
            switch (step) {
                case "fragments" -> fragments();
                case "metadata" -> metadata();
                case "linebreak" -> linebreak();
                case "coverage" -> coverage();
                default -> throw new MojoException("idoc:ingest-split: unknown step " + step);
            }
        }
    }

    /**
     * The steps to run for a {@code steps} value, in run order whatever order
     * they were named in.
     *
     * @param steps the requested steps, comma-separated, or null or blank for all
     * @return the steps in run order
     * @throws MojoException when a name is not a step
     */
    static List<String> stepsToRun(String steps) throws MojoException {
        if (steps == null || steps.isBlank()) {
            return STEPS;
        }
        List<String> named = new java.util.ArrayList<>();
        for (String part : steps.split(",")) {
            String step = part.strip().toLowerCase(Locale.ROOT);
            if (!STEPS.contains(step)) {
                throw new MojoException("idoc:ingest-split: ike.ingest.steps must name steps from " + STEPS
                        + ", not '" + part.strip() + "'");
            }
            named.add(step);
        }
        return STEPS.stream().filter(named::contains).toList();
    }

    private void fragments() throws MojoException {
        Path out = outputDir.getAbsoluteFile().toPath();
        Path report = out.resolve("fragments.yaml");
        IngestFragments.Result result = IngestFragments.run(source.getAbsoluteFile().toPath(),
                new IngestFragments.Options(sectionLevel, sourceUrl, sizeLimit, split, documentId));
        IngestReport finalReport = checkExistingTopics(result);
        result = new IngestFragments.Result(finalReport, result.fragments(), result.assemblyName(),
                result.assembly());
        try {
            if (!result.report().hasErrors()) {
                for (IngestFragments.Fragment f : result.fragments()) {
                    IngestYaml.writeAtomic(out.resolve("topics").resolve("dex").resolve(f.fileName()), f.content());
                }
                IngestYaml.writeAtomic(out.resolve("assembly").resolve(result.assemblyName()), result.assembly());
            }
            IngestYaml.writeAtomic(report, IngestYaml.reportToYaml(result.report()));
        } catch (IOException e) {
            throw new MojoException("idoc:ingest-split could not write its output under " + out + ": "
                    + e.getMessage(), e);
        }
        if (!result.report().hasErrors()) {
            log.info("idoc:ingest-split: " + result.fragments().size() + " fragments and " + result.assemblyName()
                    + " written under " + out);
        }
        for (Finding f : result.report().findings()) {
            String line = "[" + f.check() + "] " + f.component() + ": " + f.message();
            switch (f.severity()) {
                case ERROR -> log.error(line);
                case WARNING -> log.warn(line);
                case INFO -> log.info(line);
            }
        }
        if (result.report().hasErrors()) {
            long errors = result.report().findings().stream().filter(Finding::isError).count();
            throw new MojoException("idoc:ingest-split found " + errors + " error(s); see " + report);
        }
    }

    /**
     * Fill the keywords and summary of the fragments the split wrote; see
     * {@link IngestMetadata}. Writes {@code metadata.yaml} and, while any
     * fragment still carries the placeholder marker,
     * {@code metadata-work-order.yaml}.
     */
    private void metadata() throws MojoException {
        if (metadataSkip) {
            log.info("idoc:ingest-split: metadata step skipped (ike.ingest.metadata.skip); the fragments keep "
                    + "their placeholder keywords and summary");
            return;
        }
        Path out = outputDir.getAbsoluteFile().toPath();
        Path topics = out.resolve("topics").resolve("dex");
        Path report = out.resolve("metadata.yaml");
        Path workOrder = out.resolve("metadata-work-order.yaml");
        IngestMetadata.Result result = IngestMetadata.run(topics,
                metadataAnswers == null ? null : metadataAnswers.getAbsoluteFile().toPath());
        try {
            for (Map.Entry<String, String> e : result.contents().entrySet()) {
                IngestYaml.writeAtomic(topics.resolve(e.getKey()), e.getValue());
            }
            IngestYaml.writeAtomic(report, IngestYaml.reportToYaml(result.report()));
            if (result.workOrderYaml() != null) {
                IngestYaml.writeAtomic(workOrder, result.workOrderYaml());
            } else if (!result.report().hasErrors()) {
                Files.deleteIfExists(workOrder);
            }
        } catch (IOException e) {
            throw new MojoException("idoc:ingest-split could not write its metadata output under " + out + ": "
                    + e.getMessage(), e);
        }
        var details = result.report().details();
        if (details.containsKey("answered")) {
            log.info("idoc:ingest-split: metadata: " + details.get("answered") + " fragment(s) answered, "
                    + details.get("rule-built") + " rule-built and still marked placeholder"
                    + (result.workOrderYaml() != null ? "; work order in " + workOrder : ""));
        }
        for (Finding f : result.report().findings()) {
            String line = "[" + f.check() + "] " + f.component() + ": " + f.message();
            switch (f.severity()) {
                case ERROR -> log.error(line);
                case WARNING -> log.warn(line);
                case INFO -> log.info(line);
            }
        }
        if (result.report().hasErrors()) {
            long errors = result.report().findings().stream().filter(Finding::isError).count();
            throw new MojoException("idoc:ingest-split found " + errors + " error(s); see " + report);
        }
    }

    /** The linebreak settings as set on this goal. */
    LineBreakSettings lineBreakSettings() {
        return new LineBreakSettings(linebreakSkip, linebreakSentencesOnly, linebreakClauseBreak,
                linebreakClauseBreakThreshold, linebreakMaxLineLength, linebreakMinRemainder,
                linebreakMinLineLength, linebreakNoWrap);
    }

    private void linebreak() throws MojoException {
        LineBreakSettings settings = lineBreakSettings();
        Path out = outputDir.getAbsoluteFile().toPath();
        Path report = out.resolve("linebreak.yaml");
        if (settings.skip()) {
            try {
                Files.deleteIfExists(report);
            } catch (IOException e) {
                throw new MojoException("idoc:ingest-split could not remove the old " + report + ": "
                        + e.getMessage(), e);
            }
            log.info("idoc:ingest-split: linebreak skipped (ike.ingest.linebreak.skip): the fragments stay as the "
                    + "splitter wrote them");
            return;
        }
        List<Path> files = new ArrayList<>();
        try {
            for (String dir : List.of("topics/dex", "assembly")) {
                Path d = out.resolve(dir);
                if (Files.isDirectory(d)) {
                    try (Stream<Path> list = Files.list(d)) {
                        list.filter(f -> f.getFileName().toString().endsWith(".adoc")).forEach(files::add);
                    }
                }
            }
        } catch (IOException e) {
            throw new MojoException("idoc:ingest-split could not list the fragments under " + out + ": "
                    + e.getMessage(), e);
        }
        if (files.isEmpty()) {
            throw new MojoException("idoc:ingest-split: the linebreak step found no fragments under " + out
                    + "; run the fragments step first");
        }
        LineBreakStep.Result result;
        try (Asciidoctor asciidoctor = Asciidoctor.Factory.create()) {
            var breaker = settings.breaker();
            result = LineBreakStep.run(files, adoc -> breaker.reformat(asciidoctor, adoc).text(), settings.asMap());
            IngestYaml.writeAtomic(report, IngestYaml.reportToYaml(result.report()));
        } catch (IOException e) {
            throw new MojoException("idoc:ingest-split could not run the linebreak step: " + e.getMessage(), e);
        }
        if (result.report().hasErrors()) {
            for (Finding f : result.report().findings()) {
                log.error("[" + f.check() + "] " + f.component() + ": " + f.message());
            }
            long errors = result.report().findings().stream().filter(Finding::isError).count();
            throw new MojoException("idoc:ingest-split found " + errors + " error(s) in the linebreak step; see "
                    + report);
        }
        log.info("idoc:ingest-split: linebreak changed " + result.changed().size() + " of " + files.size()
                + " file(s); words and text unchanged");
    }

    private void coverage() throws MojoException {
        Path out = outputDir.getAbsoluteFile().toPath();
        Path report = out.resolve("coverage.yaml");
        IngestCoverage.Result result = IngestCoverage.run(pdf.getAbsoluteFile().toPath(), out.resolve("topics"),
                out.resolve("assembly"), maxMissing);
        try {
            IngestYaml.writeAtomic(report, IngestYaml.reportToYaml(result.report()));
        } catch (IOException e) {
            throw new MojoException("idoc:ingest-split could not write " + report + ": " + e.getMessage(), e);
        }
        var details = result.report().details();
        if (details.containsKey("source-words")) {
            log.info("idoc:ingest-split: " + details.get("missing-words") + " of " + details.get("source-words")
                    + " words missing (" + details.get("missing-share") + "), "
                    + ((List<?>) details.get("weak-pages")).size() + " weak page(s)");
        }
        for (Finding f : result.report().findings()) {
            String line = "[" + f.check() + "] " + f.component() + ": " + f.message();
            switch (f.severity()) {
                case ERROR -> log.error(line);
                case WARNING -> log.warn(line);
                case INFO -> log.info(line);
            }
        }
        if (result.report().hasErrors()) {
            long errors = result.report().findings().stream().filter(Finding::isError).count();
            throw new MojoException("idoc:ingest-split found " + errors + " error(s); see " + report);
        }
    }

    /**
     * Add the findings of the existing-topics check to the run's report. The
     * check is skipped when the run already failed or no existing root is set.
     */
    private IngestReport checkExistingTopics(IngestFragments.Result result) {
        IngestReport report = result.report();
        if (report.hasErrors() || existingRoots == null || existingRoots.isBlank()) {
            return report;
        }
        List<Finding> extra = new ArrayList<>();
        List<TopicRegistry.Scan> scans = new ArrayList<>();
        for (String r : existingRoots.split(",")) {
            if (r.isBlank()) {
                continue;
            }
            Path root = Path.of(r.strip()).toAbsolutePath().normalize();
            if (!Files.isDirectory(root)) {
                extra.add(Finding.info("existing-topics-skipped", root.toString(),
                        "no such directory, so fragment ids were not checked against existing topics; set "
                                + "-Dike.fragments.existingRoots to the topics to check"));
                continue;
            }
            try {
                scans.add(TopicRegistry.scan(root, MAX_EXISTING_FILES));
            } catch (IOException | IllegalStateException e) {
                extra.add(Finding.error("existing-topics-unreadable", root.toString(),
                        "cannot read the existing topics to check fragment ids against: " + e.getMessage()));
            }
        }
        extra.addAll(duplicateIds(result.fragments(), scans));
        if (extra.isEmpty()) {
            return report;
        }
        List<Finding> findings = new ArrayList<>(report.findings());
        findings.addAll(extra);
        Map<String, Object> details = new LinkedHashMap<>(report.details());
        details.put("existing-topics-checked", scans.stream().mapToInt(s -> s.topics().size()).sum());
        return new IngestReport(report.goal(), report.sources(), details, findings, report.plan());
    }

    /**
     * The findings for fragments whose id an existing topic already declares.
     * A fragment is written as {@code topics/dex/{fileName}}: when the topic
     * that holds the id has the same file name, the fragment replaces it (a
     * re-ingest) and is only counted; when the file name differs, placing the
     * fragment would give two files one id, which is an error.
     *
     * @param fragments the fragments about to be written
     * @param scans     the scans of the existing topic roots
     * @return the findings, empty when no fragment id is already taken
     */
    static List<Finding> duplicateIds(List<IngestFragments.Fragment> fragments, List<TopicRegistry.Scan> scans) {
        Map<String, String> declaredBy = new HashMap<>();
        for (TopicRegistry.Scan scan : scans) {
            for (TopicHeader topic : scan.topics()) {
                declaredBy.putIfAbsent(topic.id(), scan.root().getFileName() + "/" + topic.file());
            }
        }
        List<Finding> findings = new ArrayList<>();
        int replaced = 0;
        for (IngestFragments.Fragment fragment : fragments) {
            String existing = declaredBy.get(fragment.id());
            if (existing == null) {
                continue;
            }
            String existingName = existing.substring(existing.lastIndexOf('/') + 1);
            if (existingName.equals(fragment.fileName())) {
                replaced++;
            } else {
                findings.add(Finding.error("duplicate-id", fragment.id(),
                        "an existing topic already declares this id: " + existing + "; the fragment would be "
                                + "written as topics/dex/" + fragment.fileName() + " and give two files one id"));
            }
        }
        if (replaced > 0) {
            findings.add(Finding.info("existing-topics-replaced", "fragments", replaced
                    + " fragment(s) have the id and file name of an existing topic and replace it when placed"));
        }
        return findings;
    }
}
