# SCRUM-152 Acceptance Criteria Progress and Test Evidence Summary

Plan reference S6-26 · Epic SCRUM-129 (first-term demonstration, 25 Dec 2026, 14:30) · Feeds SCRUM-142 (slides)
Prepared 20 Dec 2026 from backend `main` 4cd9cd8, client `main` e6969e5, data `main` 9a3974c and the SCRUM-151 report.
Traceability: SoW §11 (pp.49–52) and §12 (pp.53–54); SE4910 Week 12, p.4.

This summary **adds no new measurements and makes no new acceptance claims**. It links the existing reports, states each SoW target next to what has been shown, and names the test that would close each gap. Where a result comes from a small sample, it is labelled as such and is **not** counted as meeting the SoW threshold.

## 1. How to read this

**Evidence level** (one per row):

| Label | Meaning |
|---|---|
| **Mock** | Automated tests with test doubles or MockMvc; no real database or network |
| **Local** | Automated or manual runs against a disposable local MySQL 8.4 or a local app build |
| **Hosted** | Run against staging: Render backend (Frankfurt) + Azure MySQL (Poland Central) + Vercel web |
| **Feasibility** | Spike or proof of concept on a small or synthetic sample; shows the approach can work, not that the target is met |
| **Tester-reported** | A team member ran it by hand and reported the outcome; no per-step artefacts |
| **Not measured** | No evidence yet |

**Status** (against the SoW threshold, not against the sprint task):

| Status | Meaning |
|---|---|
| **Met in scope** | The SoW check passed for what exists today; the scope limit is stated |
| **Partial** | Some of the required evidence exists; the full sample or condition is missing |
| **Feasibility only** | Only a spike result exists |
| **Not measured** | Nothing yet |
| **Not built** | The feature behind the requirement is not implemented yet (spring term) |

## 2. Slide matrix (condensed, for SCRUM-142)

| Area | SoW target | What we have shown | Gap | Next step |
|---|---|---|---|---|
| Medication data | 6,000 verified products; ≥95% field accuracy on ≥600-record sample; 100% source links (FR-8, NFR-2.1) | 20-product sample on staging audited: 189 records, 0 unexplained differences, 40/40 source links. All 20 still DRAFT (0 verified) | 5,980 products still to add; all 6,000 still to verify (the 20 included); accuracy sample not drawn | Scale import, then ≥600-record audit (SCRUM-87) |
| Risk assessment | ≥100 verified scenarios; precision ≥90%, recall ≥95% (FR-3, NFR-2.4) | 3 independently reviewed cases pass via staging API and local web UI; known warning kept, missing data shown, no safety claim | 97 cases; no precision/recall possible on 3 | Grow reference set to ≥100 (SCRUM-87 / SCRUM-92) |
| OCR | ≥90% on ≥50 images (NFR-2.2) | Feasibility: 10 images, iPhone 11, names: 8/10 correct, 2 ambiguous, 0 wrong; but 1 strength misread (T10: 875 mg read as 175 mg); ~590 ms | 40+ images, Android, in-app integration | ≥50-image acceptance set (SCRUM-87 / SCRUM-91) |
| Voice | ≥80% on ≥50 Turkish queries (NFR-2.3) | Feasibility: 90 synthetic clips; Whisper with hints 92% top-1, Chrome 67% | Real voices, phones | ≥50 real-voice queries (SCRUM-87 / SCRUM-91) |
| Search speed | Text search p95 ≤ 1 s (NFR-1.2) | 10 warm calls: native median 194 ms (max 205), web median 216 ms (max 483) (informative) | No p95, no load | Load/timing test (SCRUM-88) |
| Risk speed | p95 < 2.5 s at 50 concurrent users (NFR-1.1) | 10 warm calls: native median 772 ms (max 918), web median 762 ms (max 968); later warm loop median 700 ms (max 1,200) (informative); cold start 8.6 s | No concurrency test at all | 50-user load test, warm and cold reported separately (SCRUM-88) |
| Authorization and TCKN | 100% access-control tests pass; encrypted/masked TCKN; 30-min timeout (NFR-3.x) | 1,354 backend tests, 0 failures (local MySQL run on `d4d93b1`, SCRUM-150); hosted end-to-end journeys pass; TCKN and health profile AES-256-GCM encrypted, TCKN never shown back | Personnel/admin features not built; "masked display" decision open | Personnel panel tests (spring) |
| Usability | ≥15 participants (≥3 aged 65+), ≥85% completion, SUS ≥70 (NFR-4.1–4.3) | Not measured | Everything | Usability sessions (SCRUM-88) |
| Platforms | Android/iOS min–latest; 2 latest Chrome/Firefox/Safari/Edge; 360–1920 px (NFR-6) | Chromium desktop + 390 px automated (Playwright); Android emulator and one iPhone tester-reported | Firefox, Safari, Edge; physical Android; OS range | Record a platform matrix |

## 3. Full matrix

Columns follow the ticket: requirement ID, threshold, sample size (now / required), environment, observation, evidence, next test, owner.

### 3.1 Data quality

| ID | Threshold | Sample now / required | Env. & level | Observation | Evidence | Status | Next test | Owner |
|---|---|---|---|---|---|---|---|---|
| FR-8.1–8.4 | 6,000 distinct product records with required fields, TİTCK links, document/access/review dates; no automatic refresh | 20 / 6,000 | Hosted, read-only audit | 20 products, 20 KÜB + 20 KT refs, 60 coverage rows, 29 verified ingredient rows, 20 review records; no unexpected duplicates; identical repeat import added nothing (SCRUM-127 import evidence, confirmed by the SCRUM-143 counts). **All 20 products are DRAFT** | [SCRUM-143 audit](https://github.com/pharmassist-yu/pharmassist-data/blob/9a3974c2471b6c56ab84808afcb1a43988d91c78/docs/scrum-143/README.md) | Partial | Scale the import beyond the sample; repeat the count/duplicate audit | TBD |
| NFR-2.1 | ≥95% field accuracy on random sample ≥10% (≥600 for 6,000); 100% source linkage | 189 records compared against the reference files / ≥600 records against TİTCK documents | Hosted | All 189 rows matched after normalising two label differences (S16 form capitalisation, S11 Turkish case). 40/40 source links present. **This compares staging to the import files, not to TİTCK documents.** SCRUM-143 (18 Dec) flagged three KÜB approval dates (S01, S07, S18) as open; SCRUM-144 data PR #14 (19 Dec) verified all three against the official TİTCK KÜB/KT listing and resolved D-01 | [SCRUM-143 §3–4](https://github.com/pharmassist-yu/pharmassist-data/blob/9a3974c2471b6c56ab84808afcb1a43988d91c78/docs/scrum-143/README.md); [SCRUM-144 §6.1](https://github.com/pharmassist-yu/pharmassist-data/blob/9a3974c2471b6c56ab84808afcb1a43988d91c78/fixtures/scrum-144/review-record.md) | Partial | Random ≥600-record sample against TİTCK documents | SCRUM-87 (SCRUM-90): TBD |

### 3.2 Identification

| ID | Threshold | Sample now / required | Env. & level | Observation | Evidence | Status | Next test | Owner |
|---|---|---|---|---|---|---|---|---|
| FR-2.1, 2.4–2.8 (text search, details, confirmation, reject, no-match) | Verified input sets | Search/details contract tests and the 20-product sample | Mock + local + hosted | Search by name and by active ingredient, details, mandatory confirmation (reject sends no request), no-match message all pass, on web and native transport | [Medication API report](medication-api-test-report.md); [E2E report](e2e-regression-test-report.md) §3 (SCRUM-151, merged in backend PR #26; Jira Done) | Met in scope (20 products) | Re-run on the scaled dataset | TBD |
| FR-2.2, NFR-2.2 (image) | ≥90% accuracy on ≥50 images; record lighting, quality, devices; include similar names with different strengths/forms | 10 primary + 4 extra (+ 2 exploratory) / ≥50 | **Feasibility**, physical iPhone 11 (iOS 26.6.1), Expo Text Extractor (Apple Vision) | Target name present 10/10; correct 8/10; ambiguous 2/10; incorrect 0/10 (strength misread in T10: 875 mg → 175 mg). Mean 590 ms, max 798 ms. Tesseract (named in SoW §12) reviewed on paper only. Not integrated in the app | [SCRUM-120 OCR study](https://github.com/pharmassist-yu/pharmassist-client/blob/23a0bc4acae96c518c6e0c83a10532809ac9887f/docs/SCRUM-120-ocr-feasibility.md) | Feasibility only | ≥50-image set with recorded conditions, Android + iOS, similar-name cases | SCRUM-87 (SCRUM-91): TBD |
| FR-2.3, NFR-2.3 (voice) | ≥80% on ≥50 Turkish queries; record noise and devices | 90 synthetic clips (78 name clips) / ≥50 real queries | **Feasibility**, developer laptop, synthetic TTS voices | Groq Whisper (`whisper-large-v3`) with product-name hints: 92% top-1 (97% quiet, 87% noise). Chrome Web Speech: 67%. No-match handling 12/12. Android/iOS/Safari recognizers not measured. Synthetic audio is optimistic | [P-19a study](https://github.com/pharmassist-yu/pharmassist-client/blob/23a0bc4acae96c518c6e0c83a10532809ac9887f/docs/spikes/P-19a-speech-recognition-feasibility.md) | Feasibility only | ≥50 real-voice queries on phones, with noise conditions | SCRUM-87 (SCRUM-91): TBD |

### 3.3 Risk assessment and other functional areas

| ID | Threshold | Sample now / required | Env. & level | Observation | Evidence | Status | Next test | Owner |
|---|---|---|---|---|---|---|---|---|
| FR-3.1–3.9, NFR-2.4 | ≥100 independently verified scenarios; precision ≥90%, recall ≥95%; insufficient-information handling correct in 100% of predefined cases | 3 / ≥100 | Hosted (API) + local (UI, MySQL 8.4) + mock | TC-01 (TRAVAZOL) keeps the allergy warning with its source; TC-02 (AUGMENTİN, allergy list not recorded) returns INCOMPLETE with no safety claim; TC-03 (PAROL) INCOMPLETE under the documented adaptation (logical expectation: `NO_MATCH`). All three UI runs were local Safari/macOS (SCRUM-145); staging API was rerun on `a25374d`. Missing current KÜB keeps the warning and marks it unconfirmed. **Every tested staging assessment is INCOMPLETE** due to unverified products (`PRODUCT_RECORD_NOT_VERIFIED`), missing moiety mappings (`MOIETY_MAPPING_MISSING` in TC-01/TC-03) and unrecorded allergy lists (`ALLERGY_LIST_NOT_RECORDED` in TC-02). Only active-ingredient allergy rules exist; `checkedScope.notChecked` lists excipients, interactions, equivalents, dose and cross-reactivity (pregnancy/lactation and contraindications are neither built nor listed there, SCRUM-145 F-03). Backend test snapshot still pins pre-approval `c37a1ec` (`PENDING_REVIEW`, F-01) | [SCRUM-145 report](https://github.com/pharmassist-yu/pharmassist-data/blob/9a3974c2471b6c56ab84808afcb1a43988d91c78/docs/scrum-145/README.md); [SCRUM-144 fixture review](https://github.com/pharmassist-yu/pharmassist-data/blob/9a3974c2471b6c56ab84808afcb1a43988d91c78/fixtures/scrum-144/review-record.md) | Partial (allergy only) | Grow the reference set to ≥100, report false negatives; update backend snapshot to `d90f94a` | SCRUM-87 (SCRUM-92): TBD |
| FR-4.1–4.8, NFR-2.5 (equivalents) | ≥30 verified cases; ≥95% agreement | 0 / ≥30 | — | Package placeholder only | — | Not built | Spring term | TBD |
| FR-5.1–5.6, NFR-2.6 (simplified information) | ≥50 explanations; ≥95% factual accuracy | 0 / ≥50 | — | No LLM provider selected | — | Not built | Spring term | TBD |
| FR-6.1–6.7, NFR-1.5, NFR-5.6 (reminders) | Notifications within 1 min; offline with app closed | UI preview only | Tester-reported (web 8/8, iPhone 7/7) | Simulated reminder screen; no notifications, no storage | [SCRUM-138 preview](https://github.com/pharmassist-yu/pharmassist-client/blob/23a0bc4acae96c518c6e0c83a10532809ac9887f/docs/SCRUM-138-medication-reminder-preview.md) | Not built (preview) | Spring term | TBD |
| FR-7.1–7.8 (personnel panel) | All roles, direct API requests, same-name patients | Client preview with fixtures | Mock | Read-only preview with masked TCKN from hard-coded data. The `HEALTHCARE_PERSONNEL` and `ADMIN` role values exist in the schema (V5), but no personnel or admin endpoint exists | — | Not built (preview) | Spring term | TBD |

### 3.4 Authorization, security and privacy

| ID | Threshold | Sample now / required | Env. & level | Observation | Evidence | Status | Next test | Owner |
|---|---|---|---|---|---|---|---|---|
| FR-1.1–1.15 (accounts, profile) | Registration, login/logout, profile incl. allergies, medications, demographics; TCKN validity and uniqueness across active/inactive accounts | Full patient flow | Mock + local + hosted + tester-reported | 1,335 tests 0 failures (SCRUM-149, `6dd84cc`); 1,354 tests 0 failures (SCRUM-150, `d4d93b1`); TCKN race over HTTP has one winner; inactive account keeps its TCKN; hosted journeys pass (native warm 31 PASS/2 OBS, web warm 30 PASS/2 OBS, native cold 30 PASS/3 OBS). **Account closure and reactivation by e-mail are not built** | [Patient auth report](patient-auth-test-report.md); [TCKN report](tckn-validation-access-test-report.md); [E2E report](e2e-regression-test-report.md) | Met in scope (patient role) | Closure/reactivation tests once built | TBD |
| NFR-3.1 TLS 1.2+ | All traffic | Smoke S6 checks | Hosted | Render: valid certificate chain and hostname, TLS 1.0/1.1 rejected, HSTS present (smoke S6a–c). Azure MySQL: TLS 1.3 with identity verification | [Smoke retest](staging-smoke-retest-report.md); [SCRUM-143 §2](https://github.com/pharmassist-yu/pharmassist-data/blob/9a3974c2471b6c56ab84808afcb1a43988d91c78/docs/scrum-143/README.md) | Met in scope | Each release | TBD |
| NFR-3.2 at-rest encryption | AES-256 or equivalent for health data | Code + tests; Azure portal setting unverified | Mock + local + hosted (provider) | TCKN is AES-256-GCM encrypted by the app. Health-profile entries are also application-level envelope-encrypted with AES-256-GCM (`PHARMASSIST_PROFILE_KEK` wrapping per-entry DEKs; technical metadata such as list kind, count and version stays unencrypted). Underlying Azure service-managed storage encryption is user-reported only, not independently verified | [TCKN registration doc](../tckn-registration.md); [SCRUM-133 acceptance](../scrum-133-acceptance.md); [SCRUM-133 verification](../scrum-133-verification.md) | Partial | Independently verify Azure storage encryption setting; backup restore drill | TBD |
| NFR-3.3 password hashing | Salted dedicated hash | Code + tests | Local + mock | Argon2id | [Authentication doc](../authentication.md) | Met | — | — |
| NFR-3.4 access control | 100% of authorization tests pass (patients, personnel, admins, direct API) | Patient role only | Mock + local + hosted | All patient-role access tests pass (session, CSRF, TCKN gate, denied access after logout). Personnel and admin role values exist in the schema, but no endpoints use them, so they can't be tested yet | [TCKN report](tckn-validation-access-test-report.md); [E2E report](e2e-regression-test-report.md) | Partial (patient only) | Personnel/admin access tests | TBD |
| NFR-3.5 30-min inactivity | 30 min | Code + tests | Local | 30-minute idle deadline enforced server-side. Client non-timer `/activity` check rests on code review only (SCRUM-149 G3), and per-route expiry/revocation was not tested on every profile list route (G4) | [Authentication doc](../authentication.md); [Patient auth report](patient-auth-test-report.md) | Met in scope | Automated client idle test (optional) | TBD |
| NFR-3.7 synthetic data | Synthetic only | All evidence | All | All accounts, identifiers and profiles are synthetic | All reports above | Met | — | — |
| NFR-3.9 TCKN encrypted and masked | Encrypted; displayed masked only | Storage inspection + UI | Local + hosted | AES-256-GCM encrypted, no plaintext column; the patient sees only "Kayıtlı" (never returned by the API). Whether "never shown" counts as masked is **open with the team** | [TCKN report](tckn-validation-access-test-report.md); [E2E report](e2e-regression-test-report.md) | Met for storage; display decision open | Team decision | TBD |
| NFR-3.6, 3.8 | AI requests anonymised; closure revokes access | — | — | Not built | — | Not built | Spring term | TBD |

### 3.5 Performance

All timings below are **informative**. None is a p95 and none comes from a load test. The cloud container that measured them is in a different region from the users.

| ID | Threshold | Sample now / required | Env. & level | Observation | Evidence | Status | Next test | Owner |
|---|---|---|---|---|---|---|---|---|
| NFR-1.2 text search | p95 ≤ 1 s | 10 warm calls per run / load test with recorded devices, network and hosting | Hosted, informative | Native → Render median 194 ms, max 205 ms; web → Vercel → Render median 216 ms, max 483 ms (post-cold native warm loop: median 130 ms, max 247 ms) | [E2E report](e2e-regression-test-report.md) §4; [cold-run log](../evidence/scrum-151/e2e-api-native-cold.md) | Not measured | Timing test with ≥ a few hundred requests, warm and cold reported separately | SCRUM-88: TBD |
| NFR-1.1 risk assessment | p95 < 2.5 s at 50 concurrent users, excluding OCR/voice | 10 warm sequential calls per run / 50 concurrent users | Hosted, informative | Native → Render median 772 ms, max 918 ms; web → Vercel → Render median 762 ms, max 968 ms (post-cold native warm loop: median 700 ms, max 1,200 ms). **No concurrency at all.** The free hosting tiers are untested under load | [E2E report](e2e-regression-test-report.md) §4; [cold-run log](../evidence/scrum-151/e2e-api-native-cold.md); [README §5 acceptance table](../../README.md) | Not measured | 50-virtual-user load test on staging (load tool TBD) | SCRUM-88: TBD |
| NFR-1.1 cold start (SoW asks to report separately) | — | 1 run | Hosted | First request after idle took **8,561 ms**; the client gives up at 8,000 ms, so the first app request after Render sleeps will likely fail once and succeed on retry | [E2E report](e2e-regression-test-report.md) §5 | Observed | Wake the service before the demo; consider a longer first-request timeout | TBD |
| NFR-1.3 image/voice candidates within 5 s | ≤ 5 s | OCR 10 images; speech clips | Feasibility | OCR max 798 ms on device; speech upload times from a laptop only | OCR and speech studies above | Feasibility only | Measure in-app end to end | TBD |
| NFR-1.4, NFR-1.5 | Explanation ≤ 4 s; reminders ≤ 1 min | — | — | Not built | — | Not built | Spring term | TBD |

### 3.6 Usability, accessibility, compatibility

| ID | Threshold | Sample now / required | Env. & level | Observation | Evidence | Status | Next test | Owner |
|---|---|---|---|---|---|---|---|---|
| NFR-4.1–4.3 usability | ≥15 participants incl. ≥3 aged 65+; ≥85% task completion; SUS ≥70; first search + confirm ≤ 2 min | 0 / 15 | — | — | — | Not measured | Moderated sessions with task list and SUS | SCRUM-88: TBD |
| NFR-4.4–4.7 accessibility | Contrast ≥4.5:1; 200% text; touch targets 44 pt / 48 dp; Turkish UI | — | — | Turkish interface texts are asserted in the E2E journeys; no contrast, text-size or target audit recorded. Web defect **D-A11Y-1** (`health-profile.tsx` exposed the whole screen as `aria-disabled="true"` on web) is **fixed on client `main`** by [client PR #31](https://github.com/pharmassist-yu/pharmassist-client/pull/31) (merged 20 Dec 2026, `e6969e5`; it only stops wrapping the web screen in the disabled `TouchableWithoutFeedback`, and the Android/iOS path is unchanged). **Verified on the redeployed Vercel site** (20 Dec, about 18:21 UTC): no `aria-disabled` ancestor remains, and the 12 desktop Playwright tests pass with a plain click | [E2E report](e2e-regression-test-report.md) §3, §5; [client PR #31](https://github.com/pharmassist-yu/pharmassist-client/pull/31) | Not measured (except Turkish UI observed) | Automated + manual audit per screen | TBD |
| NFR-6.1–6.4 compatibility | Android and iOS min–latest; latest 2 Chrome, Firefox, Safari, Edge; 360–1920 px | Chromium (Playwright "Desktop Chrome" profile) at 1280 px and 390 px; local Safari on macOS (SCRUM-145); Android emulator (API 37); iPhone 16 Pro Max (iOS 26.3) | Hosted + local + tester-reported | Automated web journeys pass at 1280×800 and 390×844; local Safari UI checks passed (SCRUM-145); Android emulator and iPhone checklists reported passed | [E2E report](e2e-regression-test-report.md) §3, §6; [SCRUM-145 §5](https://github.com/pharmassist-yu/pharmassist-data/blob/9a3974c2471b6c56ab84808afcb1a43988d91c78/docs/scrum-145/README.md) | Partial | Branded Chrome, Firefox, Safari (hosted), Edge; 360 and 1920 px; physical Android; minimum OS versions. The Android checklist ran on client `2d8be34`; the iOS run's client commit was not recorded and is assumed to predate these PRs. Since then [client PR #29](https://github.com/pharmassist-yu/pharmassist-client/pull/29) rewrote the date-of-birth field (and changed welcome, login, register and home) and [client PR #30](https://github.com/pharmassist-yu/pharmassist-client/pull/30) changed medication entry and frequency selection, so retest those screens on both phones | TBD |

### 3.7 Reliability and maintainability

| ID | Threshold | Sample now / required | Env. & level | Observation | Evidence | Status | Next test | Owner |
|---|---|---|---|---|---|---|---|---|
| NFR-5.1–5.3 backups, restore, RTO/RPO | Backup every 24 h; 100% restores pass; RTO ≤ 4 h, RPO ≤ 24 h | — | — | Pending measured evidence; retention settings alone are not proof | [README §5 acceptance table](../../README.md) | Not measured | Restore drill into an isolated database | TBD |
| NFR-5.4 availability | ≥95% during evaluation | Smoke checks only | Hosted | Render Free sleeps after 15 min; no uptime monitor | [README §5](../../README.md) | Not measured | Uptime monitor during evaluation | TBD |
| NFR-7.2, 7.3 regression and review | Risk scenarios rerun after each assessment change; ≥1 reviewer per main change | CI on backend | Local (CI) | Backend CI runs `mvnw clean verify` with MySQL 8.4 on every PR and push to `main`, including risk tests; client and data repos have no CI; branch protection not verified | [CI workflow](../../.github/workflows/ci.yml) | Partial | Confirm branch protection; client CI | TBD |
| NFR-7.1 coverage | ≥70% on risk and equivalent modules | — | — | No coverage tool configured | — | Not measured | Add a coverage report | TBD |
| NFR-7.4 API docs | 100% of endpoints machine-readable | Auth + profile OpenAPI | Local (CI validates `profile-api.yaml`) | The CI `openapi` job validates only `docs/openapi/profile-api.yaml`; `authentication-api.yaml` is checked by `AuthenticationOpenApiContractTest` inside Maven CI. `/api/medications` search and details are not in an OpenAPI file | [OpenAPI folder](../openapi/); [CI workflow](../../.github/workflows/ci.yml) | Partial | Add medications spec; validate `authentication-api.yaml` in the `openapi` CI job | TBD |

## 4. Platform and dependency deviations from the SoW (§12)

| SoW §12 says | Today | Effect on evidence |
|---|---|---|
| PostgreSQL; Aiven (SoW §9, §12) | MySQL 8.4 on Azure Database for MySQL (team decision; Aiven was dropped, and its free MySQL tier is retired) | All database results are MySQL; SoW text needs a baseline correction ([README](../../README.md) "Database decision vs. SOW") |
| Render hosting | Render Free (Frankfurt), sleeps after 15 min | Cold start 8.6 s; performance results must state the plan |
| Tesseract/Tess4J OCR | Expo Text Extractor chosen in the spike; Tesseract on paper | OCR numbers are from Apple Vision on one iPhone 11 |
| Turkish speech recognition + fallback service | Provisional: platform recognizers vs Groq Whisper; Android/iOS not measured | Voice numbers are synthetic and laptop-based |
| Physical Android/iOS devices | Physical iPhones tested (iPhone 11 for OCR; iPhone 16 Pro Max for E2E, tester-reported); Android emulator only | No physical Android evidence |
| Load-testing, coverage and accessibility tools | None set up | NFR-1.1/1.2, 7.1, 4.4–4.6 unmeasured |

## 5. Missing tests and owners (AC3)

**Owners are not assigned yet.** AC3 asks for owners, but SCRUM-87, SCRUM-88 and their subtasks are unassigned in Jira (checked 20 Dec 2026). The team must assign them; until then every owner below is TBD, and AC3 is only partly met.

| Missing test | Requirement | Jira | Owner |
|---|---|---|---|
| ≥600-record field-accuracy audit against TİTCK documents | NFR-2.1 | SCRUM-87 (SCRUM-90) | TBD |
| ≥100 verified risk scenarios with precision/recall and false negatives | NFR-2.4 | SCRUM-87 (SCRUM-92) | TBD |
| ≥50-image OCR acceptance set | NFR-2.2 | SCRUM-87 (SCRUM-91) | TBD |
| ≥50 real-voice Turkish queries | NFR-2.3 | SCRUM-87 (SCRUM-91) | TBD |
| Text-search p95 timing test (warm and cold) | NFR-1.2 | SCRUM-88 | TBD |
| Risk-assessment load test at 50 concurrent users | NFR-1.1 | SCRUM-88 | TBD |
| Usability sessions (≥15, ≥3 aged 65+, SUS) | NFR-4.1–4.3 | SCRUM-88 | TBD |
| Accessibility audit (D-A11Y-1 from SCRUM-151 is fixed by [client PR #31](https://github.com/pharmassist-yu/pharmassist-client/pull/31) and verified on the deployed site) | NFR-4.4–4.6 | — | TBD |
| Android and iOS retest of the date-of-birth field ([client PR #29](https://github.com/pharmassist-yu/pharmassist-client/pull/29)) and medication entry ([client PR #30](https://github.com/pharmassist-yu/pharmassist-client/pull/30)) | NFR-6.1–6.2 | — | TBD |
| Browser and OS compatibility matrix | NFR-6.1–6.4 | — | TBD |
| Backup restore drill and uptime monitor | NFR-5.1–5.4 | — | TBD |
| Coverage report and medications OpenAPI | NFR-7.1, 7.4 | — | TBD |

## 6. Likely evaluation questions

1. **Why only 20 products when the SoW says 6,000?** The 20-product sample proves the pipeline end to end: extraction, import, source links, review records and a repeatable import. Scaling to 6,000 is spring-term work, and the 20 products are still DRAFT, so the app correctly reports every assessment as incomplete.
2. **Is the risk engine accurate?** Three independently reviewed cases pass, and the engine keeps known warnings and never claims safety. Three cases can't give precision or recall. The SoW needs ≥100, and that is planned under SCRUM-87.
3. **Is 92% voice accuracy real?** No. It's a synthetic-voice benchmark on a laptop, used to compare engines. Real users will score lower. The acceptance test needs ≥50 real Turkish queries.
4. **OCR got 8/10. Does that meet 90%?** No claim is made. Ten images on one iPhone is a feasibility result. The acceptance set is ≥50 images on both platforms.
5. **Have you measured 50 concurrent users?** No. The only timings are ten sequential warm calls per run (assessment median about 0.7–0.8 s, max 1.2 s). A load test is planned under SCRUM-88, with warm and cold results reported separately as the SoW asks.
6. **What happens on cold start?** The first request after Render has slept took 8.6 s, which is longer than the app's 8 s timeout. We wake the service before the demo, and a longer first-request timeout is a possible fix.
7. **Why does every assessment say "incomplete"?** No product in the sample is marked VERIFIED yet, and in the tested reference cases missing moiety mappings (TC-01/TC-03) and an unrecorded allergy list (TC-02) also prevent a COMPLETE result. That is the designed behaviour.
8. **How is the TCKN protected?** It is checksum-validated on client and server, encrypted with AES-256-GCM, looked up by HMAC hash, unique across active and inactive accounts, never returned by the API and never logged.
9. **Who can see a patient's data?** Only the patient, today. The personnel and administrator roles are defined in the schema, but their features are spring-term work, and the professional screen is a preview with fixture data.
10. **Which results were reported by a tester rather than recorded?** The Android emulator and iPhone checklists, the full local database suite on one developer machine, and the local rerun of the staging smoke script (39 PASS, 2 OBS). They are labelled in the reports.
11. **Why MySQL and Azure instead of PostgreSQL and Aiven?** The team decided on MySQL 8, and the backend is built and tested on it. Azure Database for MySQL replaced the earlier Aiven recommendation, whose free MySQL tier has been retired. The SoW text needs a baseline correction; the requirements are unchanged.
12. **Are you using real patient data?** No. Every account, identifier and profile in testing and in the demo is synthetic (NFR-3.7).
13. **What's tested automatically on every change?** Backend CI runs the full Maven suite against MySQL 8.4 on every pull request and push to `main`. The client and data repositories don't have CI yet.

## 7. Scope note

This document links to the underlying reports and doesn't replace them. Where a report and this summary differ, the report is authoritative. The SCRUM-151 report (`docs/testing/e2e-regression-test-report.md`) is merged on backend `main` (backend PR #26, `4cd9cd8`), and its Jira ticket SCRUM-151 is Done (`Tamam`, checked 20 Dec 2026).
