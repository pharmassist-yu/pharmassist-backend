# P-37c (SCRUM-149) Patient Registration, Login and Logout Test Report (draft 3)

Status: **backend and client automated runs and the Android manual run are complete; one defect (D1) was found and its fix is merged but not yet retested on a phone-size layout; the web run on the deployed staging web build is not done.** Updated 20 Dec 2026. Plan: `P-37c-patient-auth-test-plan.md` (project files).

## 0. Result of the full backend run on main (run by the tester on a local Docker fixture)
Backend `main` **6dd84cc** in a detached worktree, `scripts/verify-privilege-separation.ps1 -RunMaven -DataRepository <data repo>` against a disposable MySQL 8.4 (V1–V9, TLS, restricted accounts):
- `mvnw clean verify`: exit 0, **Tests run: 1335, Failures: 0, Errors: 0, Skipped: 0**.
- Fresh surefire reports exist for all **28 authentication test classes** in `src/test/java/com/pharmassist/backend/auth/` (the 29th file there, `AuthSecurityTestSupport`, is a support class with no tests). They include the database-backed `AuthenticationFlowTest`, `SessionPersistenceTest`, `TcknServiceIntegrationTest`, `TcknRateLimitIntegrationTest` and `TcknSchemaTest`, plus `ProfileSecurityHttpTest` and `ProfileAccessWiringTest`.
- The script's SCRUM-119 import, SCRUM-112 search and SCRUM-113 details acceptance steps also passed.
- Earlier attempts failed for environment reasons, not defects: missing `mysql-connector-python`; a local branch behind `main`; a MySQL start-up timing flake (error 2002).
- Evidence (kept outside the repository): `privilege-separation-results.json` and the copied `surefire-reports/` folder of the run.
- Only the totals and the list of report files were reviewed, not each test's XML. Per-test pass status below is inferred from "0 failures, 0 errors, 0 skipped" across the suite.

## 1. Other runs
| Run | Where | Result |
|---|---|---|
| Client `npm run test:authentication` (24 tests), client `main` 7c5e9a3 | cloud container, Node | **24 pass, 0 fail** |
| Backend authentication tests that need no database (169 tests in 12 classes), backend `main` a25374d | cloud container, JDK 21, no Docker | **169 pass, 0 fail, 0 skipped** |
| Android manual run (section 2b), client `main` fc8457a, staging backend | Android emulator, Expo Go | Pass except D1 |

Warnings in the backend log (`DataAccessResourceFailureException`, `IllegalStateException`) come from tests that deliberately simulate storage failures.

## 2. Traceability (AC → evidence)
Status wording: **Pass (suite)** = covered by the full backend run in section 0 (inferred from the suite totals); **Pass (run)** = run on its own (section 1); **Pass (Android)** = section 2b; **Reported pass** = taken from the SCRUM-135 evidence file (`docs/SCRUM-135-integration-evidence.md` in the client repo), not re-run here.

| AC / requirement | Case | Evidence | Status |
|---|---|---|---|
| AC1 FR-1.1 valid registration | R1 | `AuthenticationFlowTest.registrationStoresAnActivePatient…`; client test "native registration and login"; SCRUM-135 W01, I05; Android step 1 | Pass (suite); Pass (run, client); Pass (Android); W01/I05 Reported pass |
| AC1 invalid inputs | R2 | `AccountInputTest` (31), `PasswordPolicyTest` (15), `AuthControllerHttpTest.validationErrorsNameTheField…`; client `authenticationValidation.test.mjs`; Android step 3 | Pass (run); Pass (Android) |
| AC1 duplicate email | R3 | `AuthServiceTest.aDuplicateEmailIsAGenericConflict`; `AuthenticationFlowTest.aDuplicateEmailInAnyCase…`; client "duplicate registration…"; W02; Android step 2 | Pass (suite); Pass (run); Pass (Android); W02 Reported pass |
| AC1 self-assigned role | R4 | `AuthenticationFlowTest.aClientSuppliedRoleIsRejectedAndNothingIsStored`; `AuthControllerHttpTest` unknown-field handling | Pass (suite). The UI cannot send a role, so there is no client or manual row |
| AC1 other malformed requests | R5 | `AuthRequestBodyLimitFilterTest`, `AuthControllerHttpTest` (415, 413, 400) | Pass (run) |
| AC1 FR-1.2 valid login, both transports | L1 | `AuthTransportTest`; `AuthenticationFlowTest.webLogin…`, `nativeLogin…`; client web and native tests; W03, W10, I01; Android step 4 | Pass (suite); Pass (run); Pass (Android); W/I rows Reported pass |
| AC1 wrong credentials identical | L2 | `AuthServiceTest.unknownEmailWrongPasswordAndInactiveAccountFailIdentically…`; W07; Android step 5 | Pass (run); Pass (Android) |
| NFR-3.4 login throttling | L4 | `RateLimitTest`, `AuthenticationFlowTest` rate-limit cases, `AuthServiceTest.aBlockedLoginComputesNoHash`; Android step 6 | Pass (suite); Pass (run); Android: after repeated failed logins the app showed a "Çok fazla … deneme" (too many attempts) message (partial wording recorded) |
| AC2 expired session rejected | S1 | `AuthSessionGuardTest.idleDeadlineBoundary`, `AuthTimeTest` (29:59 valid, 30:00 expired); `AuthenticationFlowTest.aSessionIdleFor29Minutes59Seconds…`; W12 (31 min) | Pass (suite); Pass (run); W12 Reported pass |
| AC2 revoked/inactive session rejected | S4 | `AuthSessionGuardTest.revokedInactiveOrChangedSessionsAreRejected`; `AuthenticationFlowTest.anInactiveAccountLosesItsSessions…` | Pass (suite); Pass (run). Deleting the session row while the client is in use was not tested |
| AC2 polling never extends the deadline | S2 | `AuthenticationFlowTest.meCsrfAndPollingDoNotRenewTheDeadlineButActivityDoes`; client activity throttle (`reportActivity`, 60 s); W11 | Pass (suite); W11 Reported pass. **No automated client test shows that no timer calls `/activity`** (code reading only: `AuthContext.tsx` has a throttle and no interval) |
| AC2 expired session can't be renewed | S5 | `AuthenticationFlowTest.anExpiredSessionCannotBeRenewedByActivity`, `renewalIsAtomic…` | Pass (suite) |
| AC2 protected routes beyond `/me` | S3 | `AuthControllerHttpTest.protectedEndpointsRequireASession`, `PatientTcknGateHttpTest`, `ProfileSecurityHttpTest`, `ProfileAccessWiringTest` | Pass (suite). Whether an expired session is rejected on each health-profile route was not reviewed case by case (G4) |
| AC3 logout clears server session + cookie/token | O1 | `AuthenticationFlowTest.webLogoutRequires…`; client "successful logout revokes and clears credentials"; W06, I04; Android steps 7–10 | Pass (suite); Pass (run, client); Pass (Android, tablet layout, see D1) |
| AC3 offline logout can't restore the session | O2 | Client tests (5 offline-logout cases); SCRUM-135 evidence section 4; Android step 12 | Pass (run, client); Pass (Android) |
| AC3 account switching, no stale state | O3 | Client tests on stale responses and SecureStore races; W09, W13; Android steps 7–10 (client main fc8457a, after PRs #23 and #25 merged) | Pass (run, client); Pass (Android): after logout and login as another account, none of the previous account's profile data was visible. The `tcknRegistered` flag carry-over was not observed separately. W09/W13 Reported pass |
| AC3 restore before navigation | O4 | Client "web restored sessions…", "native session restoration…"; W04, I02; Android steps 9 and 11 | Pass (run, client); Pass (Android) |
| Credentials never logged | — | `AuthenticationFlowTest.credentialsAndSessionIdsNeverAppearInTheLog` | Pass (suite) |

## 2b. Android manual run (tester, 19 Dec 2026, Android emulator, Expo Go, staging backend)
Client `main` fc8457a, backend staging (Render, `main` with V5–V9). Synthetic accounts only. Results as reported by the tester; no screenshots collected.

| Step | Plan ID | Result |
|---|---|---|
| 1 Register A | R1 | Pass |
| 2 Duplicate email (also in capitals) | R3 | Pass |
| 3 14-character password rejected with a Turkish field message | R2 | Pass |
| 4 Login A | L1 | Pass |
| 5 Wrong password and unknown email give the same message | L2 | Pass |
| 6 Six failed logins, message on the last try | L4 | Pass: a "Çok fazla … deneme" message was shown (partial wording; `Retry-After` handling not recorded) |
| 7–10 Log in as B, add profile data, log out, back button, restart app, log in as another account: no data carried over | O1, O3, O4 | Pass (run on a **tablet** emulator, which has the sidebar logout button; see D1) |
| 11 Session restored after closing Expo Go while logged in | O4 | Pass |
| 12 Offline logout: warning "Oturum sunucudan kapatılamadı" and button "Çıkış işlemini tekrar dene" shown; after closing and reopening while still offline the user stays logged out and the warning remains | O2 | Pass (an earlier duplicate-email message came from the register screen being opened by mistake) |

## 3. Gaps
| # | Gap | Requirement | Status / suggested action |
|---|---|---|---|
| G1 | Android never tested for authentication | AC1, AC3 | **Closed**: section 2b (phone-size layout still to be retested for D1) |
| G2 | Client message for HTTP 429 / `RATE_LIMITED` | NFR-3.4, SCRUM-135 AC "distinct Turkish guidance" | **Closed manually**: Android step 6. An automated client test is optional |
| G3 | No client test that `/activity` is never called from a timer | AC2 | Open: add a fake-timer test in the style of `tests/authenticationServices.test.mjs` |
| G4 | Expired/revoked sessions not reviewed against each health-profile route | AC2 | Open: `ProfileSecurityHttpTest` passed, but check whether it covers expired sessions per route |
| G5 | Persisted profile data and `tcknRegistered` after logout/account switch (client PR #25) | AC3 | **Closed**: PR #25 merged on 19 Dec; the Android run used a build that includes it (O3 above) |
| G6 | Web run on the deployed staging web build (`https://pharmassist-web-staging.vercel.app`): cookie flags, CSRF header, refresh after login, logout | AC1–AC3 | **Open**: not run; SCRUM-140 (web deploy) is Done in JIRA. The web side is covered only by SCRUM-135's local web evidence and the backend tests |

## 4. Defects
**D1 (found by the tester on the Android emulator, cause confirmed by reading client `main` fc8457a): no logout control on the phone layout for a patient who has not registered a TCKN.** No JIRA issue key is recorded for it in this report.
- Requirement: AC3 / FR-1.2 (logout); SCRUM-135 ("Logout or expiry clears protected screens").
- Observed: the tester reported that logout was missing on the Android phone layout; the later steps were run on a tablet emulator, where it exists. Code reading shows that on phone width (under 768 dp) there was no logout button on the home screen or in the top bar/bottom navigation (`AppShell.tsx`: top bar showed only the brand; bottom nav had Ana Sayfa and Profil).
- Cause: the only phone-layout logout button was at the bottom of `health-profile.tsx`. A patient without a TCKN is routed from Profil to `/tckn-registration` (`getProfileNavigationRoute`), and that screen has no logout.
- Severity suggestion: medium (the session still expires after 30 minutes idle; shared devices are the concern).
- **Fix:** client PR [#27](https://github.com/pharmassist-yu/pharmassist-client/pull/27) "Fix logout accessibility across mobile and responsive web layouts" (İpek Sunal), merged 19 Dec 2026. It adds a logout button to the mobile top bar, independent of TCKN registration. The PR itself lists "Android device verification" as not done.
- **Retest (open):** on a phone-size emulator with a client build that includes PR #27 and a fresh account without a TCKN, confirm logout is visible on home and on the TCKN screen, logging out returns to the welcome screen, and the old session is rejected afterwards.

## 5. How to reproduce the backend run
```powershell
# In a checkout of backend main, with Docker Desktop running and real Base64 values
# for the three keys in .env (see .env.example):
docker build -t pharmassist-backend:scrum114-privsep .
scripts\verify-privilege-separation.ps1 -RunMaven -DataRepository <path to the data repo>
# or, with the fixture already up:
.\mvnw test -Dtest="com.pharmassist.backend.auth.*"
```
The data repo script step needs Python with `mysql-connector-python` (`source/sample_import/requirements.txt`).

## 6. Retest notes
- Re-pull both repositories before a run; the client has moved since the run (PRs #25 and #27 are merged).
- Use fresh synthetic emails (`p37c-<n>@example.invalid`); clear `auth_rate_limit` on the local database between lockout runs.
- To age a session: `UPDATE auth_session_activity SET last_activity_at = UTC_TIMESTAMP(6) - INTERVAL 30 MINUTE WHERE …` (local database only).
- Evidence must not contain real emails, passwords, cookies, session IDs, TCKNs or IP addresses.
