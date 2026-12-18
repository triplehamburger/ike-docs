# Third-Party Notices — IKE ike-docs

This file is a discoverability stub for the legal-style filename
that license scanners look for at the repo root. The canonical,
rendered, friendly-named version is at:

- **Current release:** https://ike.network/ike-docs/built-with.html
- **Versioned:** https://ike.network/ike-docs/&lt;version&gt;/built-with.html
- **Latest:** https://ike.network/ike-docs/latest/built-with.html

Three layers of attribution ship with each release:

1. **Software Bill of Materials (CycloneDX, machine-readable):**
   - https://ike.network/ike-docs/bom.json
   - https://ike.network/ike-docs/bom.xml
   - Full transitive dependency graph, SPDX-normalized licenses, artifact hashes.
   - Also reachable as a Maven artifact with `<classifier>cyclonedx</classifier>`.

2. **Licenses (SPDX, HTML):**
   - https://ike.network/ike-docs/licenses.html
   - SPDX-grouped, deduplicated view of declared dependencies, rendered from `bom.json`.

3. **Built With** (this stub's canonical home):
   - Curated companion covering components mechanical reports can't see —
     Maven Site skin, external services, fonts inside artifacts, frontend
     assets in rendered HTML.
   - Source content lives at [`src/main/built-with/supplement.yaml`](src/main/built-with/supplement.yaml)
     at the reactor root. The rendered HTML is generated per-module by
     `ike:built-with` (ike-issues#336).

Issues or omissions: file at https://github.com/IKE-Network/ike-issues.

## Bundled data

- **SCOWL `en_US` Hunspell dictionary** (`ike-doc-ingest`, `network/ike/docs/ingest/wordlist/en_US.dic` and `.aff`):
  the offline word list of the OCR spelling check. Copyright 2000-2018 Kevin Atkinson. Permission to use, copy,
  modify, distribute and sell these word lists, the associated scripts, the output created from the scripts, and
  its documentation for any purpose is granted without fee, provided the copyright notice and this permission
  notice appear in all copies and in supporting documentation; the lists are provided "as is" without warranty.
  The full text, with the Ispell (BSD), Moby (public domain), 12Dicts (public domain) and WordNet (Princeton)
  notices, is in `README_en_US.txt` beside the data. Source: https://github.com/LibreOffice/dictionaries (`en/`).
