/// Reusable infrastructure for ingesting external content into IKE
/// documentation corpus projects.
///
/// Source-specific parsers (FHIR NPM packages, FDA IFU PDFs, ISO
/// standards, etc.) live in each corpus project's own ingest module
/// and consume this library for the cross-cutting concerns:
///
/// - {@link network.ike.docs.ingest.TarballDownloader} — HTTP fetch
///   and TGZ extraction
/// - {@link network.ike.docs.ingest.TopicFragmentWriter} — emit
///   AsciiDoc topic fragments with IKE-INGEST §"External Source
///   Ingestion" provenance attributes and any further `:topic-*:`
///   header attributes (summary, notes, related, …)
/// - {@link network.ike.docs.ingest.RegistryShardWriter} — deprecated:
///   the topic registry is now generated from topic headers, so put
///   registry metadata in {@link network.ike.docs.ingest.TopicFragment}
///   attributes instead
/// - {@link network.ike.docs.ingest.IncludesFileWriter} — emit
///   `_includes.adoc` assembly-composition manifests
/// - {@link network.ike.docs.ingest.IngestUtil} — pure helpers
///   (safe slug, YAML escape, truncate, strip markup)
/// - {@link network.ike.docs.ingest.IngestReport},
///   and {@link network.ike.docs.ingest.Finding} — the deterministic
///   ingest contract: every problem is a finding, written with the report
///   as deterministic YAML by {@link network.ike.docs.ingest.IngestYaml}
/// - {@link network.ike.docs.ingest.DexDetector} — decide from page text
///   whether a source is an FDA 510(k) decision summary, and which layout
///   and template it uses
/// - {@link network.ike.docs.ingest.IngestDetect} — classify a source PDF
///   as a decision summary or not
/// - {@link network.ike.docs.ingest.Manifest} — `ingest.yaml`, the
///   per-document record of what each stage read, wrote and ran, and the
///   rule for skipping a stage that has not changed
/// - {@link network.ike.docs.ingest.ToolRunner},
///   {@link network.ike.docs.ingest.ToolIdentity} and
///   {@link network.ike.docs.ingest.ToolTrustPolicy} — run an external tool
///   from an argument list, identify it by hash, and decide whether it may run
/// - {@link network.ike.docs.ingest.PathJail} and
///   {@link network.ike.docs.ingest.SourceKind} — keep paths inside a root,
///   and tell a PDF from a Word file by its bytes
///
/// - {@link network.ike.docs.ingest.Gate}, {@link network.ike.docs.ingest.GateEngine}
///   and the gates {@link network.ike.docs.ingest.FidelityGate},
///   {@link network.ike.docs.ingest.DuplicatesGate} and
///   {@link network.ike.docs.ingest.CoverageGate} — the checks
///   `idoc:ingest-validate` runs by name, found by `ServiceLoader`; the
///   duplicates gate takes further layers as {@link network.ike.docs.ingest.DuplicateCheck},
///   and its similarity layer is {@link network.ike.docs.ingest.SimilarityCheck},
///   which scores fragment text with the extractive-summary library
///
/// See IKE-Network/ike-issues#550 for the design proposal that
/// factored this module out of `hl7-ig-corpus-example/ingest/`.
module network.ike.docs.ingest {
    exports network.ike.docs.ingest;

    requires org.apache.commons.compress;
    requires org.yaml.snakeyaml;
    requires org.apache.pdfbox;
    requires java.net.http;
    requires network.ike.komet.summary;
    requires org.apache.lucene.core;
    requires org.apache.lucene.analysis.common;

    uses network.ike.docs.ingest.Gate;
    uses network.ike.docs.ingest.DuplicateCheck;

    provides network.ike.docs.ingest.Gate with
            network.ike.docs.ingest.FidelityGate,
            network.ike.docs.ingest.DuplicatesGate,
            network.ike.docs.ingest.CoverageGate;
}
