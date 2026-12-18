# SCRUM-144 reference case package: provenance

`risk-scenarios.v1.json` is an unchanged, byte-for-byte copy of the SCRUM-144 package.
`.gitattributes` marks this folder `-text` so that a checkout never changes the line endings.

| Item | Value |
| --- | --- |
| Repository | `pharmassist-yu/pharmassist-data` |
| Pull request | #11 (`feature/SCRUM-144-verified-risk-scenarios`), merged 2026-12-15 |
| Merge commit | `c37a1ec4b0c263dd0eddac913aedf4dcba556063` |
| Path in source | `fixtures/scrum-144/risk-scenarios.v1.json` |
| Git blob (SHA-1) | `91fc314f8921452078b6d920baafafa9afcf804c` |
| File SHA-256 | `7222d3db8ac474270bd8ee38796e6883c88390c02cfacd5e33f102d7cc1f6509` |
| Fixture version | `1.0.0` |
| Dataset it refers to | `scrum-119` at `d96cc47bb8f34c14de01fee48b8e5a5eed239338` (`samples/scrum-119`) |

## Review status: not a verified reference

The package records `review_status: PENDING_REVIEW`, and every case is `READY_FOR_REVIEW`.

The independent review record (`fixtures/scrum-144/review-record.md`, not copied here) confirms the three expected
outcomes within their stated scope. It keeps finding D-01 (the TC-02 document date) open, and it keeps the final
fixture approval pending. Until the package itself is approved, treat these cases as review candidates, not as
verified clinical references.

## What was checked, and how

Each case's `evidence.dataset_recorded_sha256` was compared with the `sources.KUB.sha256` of its sample in
`samples/scrum-119/S18.json`, `S07.json` and `S01.json` at the dataset commit. Each sample file's Git blob was
matched against GitHub. The three values are pinned in `ActiveAllergyReferenceCasesTest`.

Two kinds of material are not in this repository:

- the sample files and the raw TİTCK documents (PDF), because their redistribution permission has not been
  verified;
- the package's Markdown review files.

## How the backend test uses the package

`ActiveAllergyReferenceCasesTest` reads the product names, active ingredients, statuses and the KÜB source (URL,
date, SHA-256) from this file. It rebuilds them in a rolled-back transaction on the disposable MySQL fixture.

To make a product visible, the test adds a validation record named
`TEST-ONLY SCRUM-144 precondition (not a real review)`. That record is not a TİTCK review or a team review.

## Agreed adaptation and confirmations (18 December 2026)

The package owner (Hatice Kübra Pay) and the independent reviewer (Aycan Kurt) confirmed the following to the
SCRUM-134 developer:

- For TC-03 the fixture's logical expectation stays `NO_MATCH`. With the current data (empty moiety, `DRAFT` record),
  the expected API behaviour is `INCOMPLETE` with no `noMatch`. The independent reviewer approved this adaptation.
- D-01 and the document-date questions followed in SCRUM-143 do not affect the allergy outcome of any of the three
  cases.

No new fixture version was published. The package's own `review_status` is still `PENDING_REVIEW` in the source
repository, and this copy does not change it. When a new fixture version is published, replace this file, update the
pinned hashes and check the adaptation again.
