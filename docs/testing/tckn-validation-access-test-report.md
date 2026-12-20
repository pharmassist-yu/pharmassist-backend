# SCRUM-150 TCKN validation, uniqueness and access restriction test report

Status: automated server cases run and passing on two machines (cloud container and PUTERCAT); manual screen cases partly run (section 5a); staging NOT run. All identifiers are generated synthetic values (checksum-valid, not real). Evidence shows at most the first 3 and last 2 digits.

## 1. Environment
- Backend `main` 30b74c6, Java 21, Spring Boot 4.2.0, disposable Docker MySQL 8.4.13 from `scripts/ci/mysql-test-fixture.sh` (TLS, REQUIRE SSL account, `pharmassist_test_*` schema, V1-V9). No shared, staging or cloud database was touched.
- Client `main` fc8457a, Node 22.

## 1a. Which commit the results belong to
| Item | Value |
|---|---|
| Branch | `SCRUM-150-tckn-validation-access-test` (PR #25) |
| Base of the 1354-test run | merge commit `d4d93b1` (this branch with `origin/main` 30b74c6 merged), plus three files that were **untracked** at the time: `TcknAcceptanceHttpTest.java`, `TcknValidatorReferenceTest.java`, `scripts/tckn-storage-inspection.sql` |
| Current branch tip | `5c7fb32`. It adds this report only. The three files above are **not yet in any commit or in PR #25** |
| Commit that will contain the tested files | `<fill in the SHA after committing the three files>` |

The 1354 result (and the 18 + 1 new tests) is valid for the tree "d4d93b1 plus the three files". Re-run `mvnw clean verify` if anything else changes before the files are committed. Until they are committed, this report refers to files a reviewer cannot see in the PR.

## 2. Results (19 Dec 2026)
| Suite | Tests | Result |
|---|---|---|
| `TcknAcceptanceHttpTest` (new, real DB, real filter chain) | 18 | pass, 3 consecutive runs |
| `TcknValidatorReferenceTest` (new, 20000 random inputs vs independent reference) | 1 | pass |
| Existing: Tckn*, PatientTcknGate*, ProfileSecurity*, ProfileAccessWiring, AuthenticationFlowTest (14 classes incl. the two new ones) | 229 | 0 failures, 0 errors, 0 skipped |
| Client `npm run test:tckn-registration` (11 existing + 3 new parity tests) | 14 | pass |

**Full run (20 Dec 2026, local clone, branch `SCRUM-150-tckn-validation-access-test` with `origin/main` merged):** `scripts/verify-privilege-separation.ps1 -RunMaven`, `mvnw clean verify` against the gated disposable MySQL 8.4 schema: **Tests run: 1354, Failures: 0, Errors: 0, Skipped: 0** (1335 before plus the 19 new tests). 108 checks passed, no synthetic secret in any container log, no cloud connection. This run includes `TcknAcceptanceHttpTest` and `TcknValidatorReferenceTest`.

## 3. Case matrix
| ID | AC / requirement | Case | Expected | Result | Test |
|---|---|---|---|---|---|
| V01-V03 | AC1, FR-1.12 | three generated valid values; repeat same value | 200; repeat 200, `registered_at` unchanged, 1 row | Pass | `validIdentifiersAreAccepted...` |
| X01-X08, C02, C03 | AC1 | empty, 10 and 12 digits, leading 0, letters, spaces, hyphen, Arabic-Indic digits, wrong 11th digit, wrong 10th digit with consistent 11th | 400 `INVALID_TCKN`, field `tckn`, no row | Pass | `invalidValuesAreRejected...` |
| X09-X13 | AC1 | number, null, extra field, duplicate key, truncated JSON, array, bare string, `{}` | 400 `INVALID_*`, value not echoed, no row | Pass | `malformedBodiesAreRejected...` |
| X14 | AC1 | 5000-char value | 413 or 400, no 500 | Pass (exercised in L01 run) | `logsNever...` |
| R01 | AC1 | sixth attempt in window, valid value | 429 with `Retry-After`, no row | Pass | `sixthAttemptInTheWindow...` |
| V-ref | AC1 | 20000 random strings vs reference | identical verdicts | Pass | `TcknValidatorReferenceTest` |
| A01 | AC1, FR-1.13 | anonymous profile read and TCKN write | 401 | Pass | `anonymousRequestsAreUnauthorized` |
| A02 | AC1, NFR-3.9 | patient without TCKN: every profile read path, list path, risk-assessment path and an unknown path, with GET, PUT, POST, DELETE | 403 `TCKN_REQUIRED` | Pass | `everyProfilePathAndMethodIsBlocked...` |
| A03 | AC1 | after registration: catalog opens; unlisted path stays denied | 200; 403 `FORBIDDEN` | Pass | `registrationOpensTheGate...` |
| A04 | AC1 | non-patient role | 403 `FORBIDDEN` before the gate; no row | Pass | `nonPatientRolesAreForbidden...` |
| A07 | AC1 | web write without CSRF | 403 `CSRF_INVALID`, no row | Pass | `webWriteWithoutCsrf...` |
| U01 | AC2, FR-1.14 | second active account submits an owned value | 409 `TCKN_REGISTRATION_CONFLICT`, no value, email or account id in body; stays gated | Pass | `anotherActiveAccount...` |
| U02, U03 | AC2 | owner deactivated, other account submits its value | 409, owner row kept, owner session no longer works | Pass | `aDeactivatedAccountKeepsOwnership...` |
| U04 | AC2 | registered account submits another value | 409, original kept | Pass | `aRegisteredAccountCannotReplace...` |
| K01 | AC2 | 10 accounts race for one value over HTTP | exactly one 200, nine 409, one row | Pass | `tenAccountsRacing...` |
| K02 | AC2 | same account, same value, 4 parallel | all 200, one row | Pass | `oneAccountSubmittingTheSame...` |
| K03 | AC2 | same account, 3 different values in parallel | one 200, two 409, one row | Pass | `oneAccountSubmittingDifferent...` |
| S01 | AC3, NFR-3.7 | stored lengths and key version; no ASCII form of the value in any stored column | 27 / 12 / 32 bytes, version > 0, none | Pass | `storedRecordsHoldNoPlaintext...` |
| S02 | AC3 | no column of `patient_tckn` or `tckn_rate_limit` contains the value | none | Pass | same |
| S03 | AC3 | two accounts have different nonces and ciphertexts | 2 distinct each | Pass | same |
| S-sql | AC3 | `scripts/tckn-storage-inspection.sql` | runs, all "expect 0" checks are 0 | Pass on the empty schema; re-run on a populated one before sign-off | script |
| D03 | AC3 | login, me, profile, success and error bodies never contain the value or the lookup hash | none | Pass | `noApiResponseAfterRegistration...` |
| L01 | AC3, §11.2 | log after success, idempotent, replace, cross-account conflict, invalid, malformed, oversized and 429 | no value, no wrong value, no lookup hash, no password, no insert SQL | Pass | `logsNeverContain...` |
| P01 | AC1 | client verdicts equal the reference on 20000 random strings and X01-X08, C02, C03 | identical | Pass | `tcknValidationParity.test.mjs` |

Note: one earlier L01 failure came from the MockMvc request printout of a different failing test being captured in the same JVM log, not from the application. It disappeared once that test was fixed (non-patient role is set before login).

## 4. Access results summary
| Actor | State | Profile paths | TCKN write |
|---|---|---|---|
| Anonymous | none | 401 | 401 |
| Patient | no TCKN | 403 `TCKN_REQUIRED` on all methods tried | allowed |
| Patient | TCKN registered | gate passes; normal authorization still applies | idempotent 200 for the same value, 409 for another |
| Healthcare personnel | any | 403 `FORBIDDEN` | 403 |
| Patient, account deactivated | owner of a value | unusable session | value still reserved (409 for others) |

## 5. Not run, and limits
- **Manual screen cases (see section 5a for what was run):** A08 (logged-in direct load of `/health-profile`) is **open: still to be run** with a synthetic patient account that has no TCKN, expecting a redirect to `/tckn-registration`. A10 needs an Android phone or emulator retest.
- **Staging:** not tested. Staging would need real writes on a shared DB.
- A07 covers only the missing-token case; invalid-token and mixed transport are in `TcknControllerHttpTest`.
- Dump grep (`mysqldump | grep -c`) not run.
- Out of scope per ticket: real identities, NVI checks, reactivation. Residual risks R1 (distributed abuse) and R2 (key continuity) in `docs/tckn-registration.md` are not tested here.
- **AC3 "masked display": OPEN, decision pending with the team.** Health Profile shows only the registration status ("Kayıtlı"). The patient is never shown the number or a masked form of it, and the API returns no masked value. The professional preview shows a masked form (`123******45`), but only from hard-coded fixture data, not from stored TCKNs. Whether "status only" meets the criterion is not decided here. Until the team decides, the masked-display part of AC3 is left **open**, and the other AC3 parts (encrypted storage, no raw value in logs or error bodies) are covered by S01-S03, D03 and L01. If the team requires a masked value in the UI, that is new feature work outside this ticket.

## 5a. Manual screen run (Yanki, 20 Dec 2026, https://localhost:8443 via the local auth proxy, Chrome)
Reported verbally by the tester, without screenshots, except where noted. Fresh test accounts, synthetic identifier.
| Step | Case | Result |
|---|---|---|
| 1 | Direct load of `/health-profile` | Lands on `/welcome` because the tester was **not logged in** at that moment (confirmed). Not an A08 result. Repeat logged in as an account without a TCKN: expect `/tckn-registration` |
| 2 | Bad input (letters, spaces, 12 and 10 digits, wrong check digit, double tap) | Reported working as intended |
| 3 | Register valid synthetic value | Health Profile shows "TCKN Kayıt Durumu: Kayıtlı", no number shown. Pass |
| 4 | Direct load of `/tckn-registration` | Expo dev server error "Requiring unknown module 868" (server-side rendering in Metro, before app code runs). Dev-tooling observation, not a gate result. Redirect checked in-app instead (Profil goes to Health Profile) |
| 5 | Duplicate on a second account | Reported working as intended (generic failure, gate stays locked); not itemised |
| 6 | Logout button on the TCKN screen at narrow width, unregistered account | **Present** (tester: yes). Candidate D1 from SCRUM-149 not reproduced here. The tester's browser window, not a phone or emulator; D1 was seen on an Android phone layout, so keep it open for an Android retest |
| 7 | Number in Console, Local Storage or Session Storage | **Not present** (tester: no). Pass |

Local setup notes found while running (not defects in SCRUM-150): the backend needs `https://localhost:8443` in `PHARMASSIST_CORS_ALLOWED_ORIGINS` (otherwise registration answers 403 "Invalid CORS request" through the proxy), and `PHARMASSIST_PROFILE_KEK` for the profile screen (otherwise 503 `PROFILE_UNAVAILABLE`). `docs/local-auth-proxy.md` mentions neither.

## 6. Retest
Client: `npm run test:tckn-registration` passed 14/14 on PUTERCAT (20 Dec 2026).

Run after merging `fix/logout-accessibility` and SCRUM-139, then update A10 and add the SCRUM-139 `TCKN_REQUIRED` message to A08:
```sh
# start fixture, then
./mvnw test -Dtest='Tckn*,PatientTcknGate*,ProfileSecurity*,AuthenticationFlowTest,ProfileAccessWiringTest'
npm run test:tckn-registration
```
