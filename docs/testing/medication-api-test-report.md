# P-37a (SCRUM-121) Medication API and integration test report

Status: **complete.** Backend contract, sample-data acceptance, client-service and manual web and iPhone runs are done; no defects found.

## Scope and test layers

| Layer | Class | Needs DB | Default `mvnw verify` |
|---|---|---|---|
| HTTP contract, search | `search/MedicationSearchHttpContractTest` (new) | no | yes |
| HTTP contract, details | `informationpresentation/MedicationDetailsHttpContractTest` (new) | no | yes |
| Pure unit rules | `MedicationSearchUnitTest`, `MedicationDetailsUnitTest` (SCRUM-112/113) | no | yes |
| Sample-data acceptance (20 SCRUM-119 products) | `MedicationSearchAcceptance`, `MedicationDetailsAcceptance`, `Scrum119TraceabilityAcceptance` (SCRUM-111/112/113) | yes, isolated fixture | no, run by name via `scripts/verify-privilege-separation.ps1 -RunMaven -DataRepository <pharmassist-data>` |
| Client services against a stub backend (client repo, `npm run test:medication-api`) | `tests/medicationApiIntegration.test.mjs` | no | n/a (client repo) |
| Client search-to-details on web and mobile (UI) | manual checklist | local backend + samples | web and iPhone done 2026-12-13 |

## Scenarios added in this ticket (HTTP contract, service mocked)

| ID | Endpoint | Input | Expected |
|---|---|---|---|
| S-01 | search | `query=parol` | 200, JSON envelope `items,totalCount,query,filter,sortBy`, item fields as documented |
| S-02 | search | no match | 200, `items=[]`, `totalCount=0` |
| S-03 | search | `query=%C4%B0buprofen` (UTF-8), `filter=activeIngredient`, `sortBy=nameAsc` | decoded to `İbuprofen` before reaching the service; Turkish letters in the response are valid UTF-8; absent strength is omitted |
| S-04 | search | empty, blank, 1 letter, digits only, `;`, `<`, `'`, `"`, `\` | 400 `INVALID_QUERY`, service never called |
| S-05 | search | 101 characters | 400 reason `too-long` |
| S-06 | search | query missing | 400 `INVALID_QUERY` / `empty` (not 500) |
| S-07 | search | error body | exactly `code,message,parameter,reason`; message in Turkish |
| S-08 | search | extra or repeated parameter, bad `filter`, bad `sortBy` | 400 `INVALID_PARAMETER`, `INVALID_FILTER`, `INVALID_SORT_BY` |
| S-09 | search | POST / DELETE | 405 |
| S-10 | search | CORS | Expo web origin allowed (preflight and GET); unknown origin 403 |
| S-11 | search | `Accept: text/html` | 406 |
| D-01 | details | existing ID (combination product) | 200, two ingredients with own strengths and statuses, field verification, TİTCK source, clinical gaps as explicit `null` |
| D-02 | details | Turkish characters | valid UTF-8 on the wire |
| D-03 | details | unknown ID | 404 `MEDICATION_NOT_FOUND`, four-key body |
| D-04 | details | `0, -1, +5, 1.5, 1e3, abc, 007, 20-digit, %20, 0x10, undefined, null, Devanagari digit` | 400 `INVALID_MEDICATION_ID`, service never called |
| D-05 | details | `1 OR 1=1` | 400 |
| D-06 | details | POST / PUT / DELETE | 405 |
| D-07 | details | CORS | allowed origin accepted; unknown origin 403 |

Scenarios already covered by SCRUM-112/113 acceptance tests (not repeated): full and partial name search,
ingredient search, Turkish dotted/dotless I and accents, same-name strength/form variants, combination
products without duplicates, LIKE wildcard escaping, sort and relevance order, review-based verification
statuses, missing and unverified data, search-ID-to-details round trip, hidden records returning 404.

## Results (local run, 2026-12-12)

`./mvnw test -Dtest='MedicationSearchHttpContractTest,MedicationDetailsHttpContractTest,MedicationSearchUnitTest,MedicationDetailsUnitTest,PingControllerTest,CorsConfigTest'`

| Class | Tests | Result |
|---|---|---|
| MedicationSearchHttpContractTest | 19 | pass |
| MedicationDetailsHttpContractTest | 20 | pass |
| MedicationSearchUnitTest | 91 | pass |
| MedicationDetailsUnitTest | 40 | pass |
| CorsConfigTest, PingControllerTest | 5 | pass |

### Sample-data acceptance run (2026-12-12, Windows, Docker MySQL 8.4 fixture)

Command: `scripts/verify-privilege-separation.ps1 -Image pharmassist-backend:scrum111-privsep -RunMaven -DataRepository <pharmassist-data>`.
Backend at `main` (c1b6abf) plus the new test files, run on JDK 27 (the Docker image uses JDK 21).

| Tests | Run | Failures | Errors | Skipped |
|---|---|---|---|---|
| Full Maven run (includes the HTTP contract tests) | 482 | 0 | 0 | 0 |
| Scrum119TraceabilityAcceptance | 1 | 0 | 0 | 0 |
| MedicationSearchAcceptance | 30 | 0 | 0 | 0 |
| MedicationDetailsAcceptance | 22 | 0 | 0 | 0 |

The script's own checks (83) also passed. Evidence directory: `PharmAssist-SCRUM114-Evidence\2026-12-12-privsep-9dab1e084311`.

**Caveat on the data input.** On pharmassist-data `main` (35e0ae7) the script stops at the coverage backfill step
(`import_samples.py: error: unrecognized arguments: --backfill-coverage`), because data PR 9 (SCRUM-111) was merged into
`feature/SCRUM-110-sample-medication-import` after PR 7 had already merged that branch into `main`. The passing run used
`main`'s 20 samples with PR 9's importer in a temporary folder. The script needs a rerun after that branch reaches `main`
(first run, failed: `...-privsep-6cf40dbe87c7`).

Running plain `mvnw verify` without the fixture gives 43 expected errors (`Unsafe test database [REQUIRED_INPUT]`): the isolation gate blocks database tests by design.

### Client service integration (client repo, 2026-12-13)

SCRUM-116/118 are merged (client `main` 7fd93ce). `npm run test:medication-api` runs the real `searchMedications`,
`getMedicationDetails` and `apiRequest` code over HTTP against a local stub that answers in the backend's wire format.
12 tests, 12 pass (10 s of that is the 10 s request-timeout test). Covered: UTF-8 query encoding, filter/sort parameters,
response parsing, empty results, search-ID-to-details round trip, client-side rejection of bad queries and IDs
(no request sent), backend `INVALID_QUERY`/400/404/503/500 mapped to Turkish messages, malformed or duplicate-ID
responses (`INVALID_RESPONSE`), abort, timeout and backend-down (`NETWORK_ERROR`).

### Manual search-to-details run against a live backend (2026-12-13)

Environment: local backend (`spring-boot:run`, `main` c1b6abf) on MySQL 8.0 in Docker, the 20 SCRUM-119 samples imported with
the SCRUM-111 importer (data PR 9), coverage backfilled and the documented reviews applied; client `main` with
SCRUM-116/118 (7fd93ce), `EXPO_PUBLIC_API_URL` pointing at the local backend.

Checklist (tester: crypt): name search, active-ingredient search, Turkish case variants (`ibuprofen` / `İBUPROFEN`),
no-result search, invalid input (`a`, `123`, `ab;`), result to details, unverified/missing fields shown as such,
backend stopped (Turkish unreachable message and retry), backend restarted (recovers without restarting the app),
browser console free of CORS errors (web). **Result: all items behaved as expected** on both platforms:
- Web (Expo web, desktop browser).
- iPhone 16 Pro Max, iOS 27.3 RC, over local Wi-Fi to the PC's LAN IP on port 8080. Setup note: Windows Firewall needed an
  inbound rule for TCP 8080 before the phone could reach the backend.

## Limitations

- Phone run covered one device only (iPhone, iOS 27.3 release candidate); Android was not tested.
- Staging smoke testing of these endpoints belongs to SCRUM-123 (P-40b).
- The acceptance run used data PR 9's importer from a feature branch; rerun the fixture script after that branch reaches data `main`.
- No defects found. No JIRA issues were filed for this ticket.
