# P-37c (SCRUM-149) Patient Registration, Login and Logout Test Report (draft 2)

Status: **backend and client automated runs complete on current main; manual Android, staging and rate-limit-message checks open**. Written 19 Dec 2026. Plan: `P-37c-patient-auth-test-plan.md` (project files).

## 0. Result of the full backend run on main (run by the tester on a local Docker fixture)
Backend `main` **6dd84cc** in a detached worktree, `verify-privilege-separation.ps1 -RunMaven -DataRepository …` against disposable MySQL 8.4 (V1–V9, TLS, restricted accounts):
- `mvnw clean verify`: exit 0, **Tests run: 1335, Failures: 0, Errors: 0, Skipped: 0**.
- Fresh surefire reports exist for all 29 auth test classes, including the DB-backed `AuthenticationFlowTest`, `SessionPersistenceTest`, `TcknServiceIntegrationTest`, `TcknRateLimitIntegrationTest`, `TcknSchemaTest`, plus `ProfileSecurityHttpTest` and `ProfileAccessWiringTest`.
- The script's SCRUM-119 import, SCRUM-112 search and SCRUM-113 details acceptance steps also passed on the second try.
- Earlier attempts were environment issues, not defects: missing `mysql-connector-python`; a local branch (`acaca74`) behind main (old details test, no CORS fix); a MySQL start-up timing flake (error 2002).
- Evidence: `C:\Users\yanki\OneDrive\MasaüstÜ\PharmAssist-SCRUM114-Evidence\2026-12-19-privsep-98dad5f686cf\` (`privilege-separation-results.json`, `surefire-reports\`).
- Only the totals and the list of report files were reviewed, not each test's XML. Per-test pass status below is inferred from "0 failures, 0 errors, 0 skipped" across the suite.
Wherever section 2 says "Needs run" below, read **Pass (suite run on main 6dd84cc)**.

## 1. Environment and what was actually run
| Item | Value |
|---|---|
| Backend | `main` a25374d, cloud container, JDK 21, no Docker |
| Client | `main` 7c5e9a3, cloud container, Node |
| Not available here | Docker MySQL (so every `@IsolatedDatabaseTest`), a browser against the HTTPS proxy, Android, iOS, staging (network-blocked) |

| Run | Result |
|---|---|
| Client `npm run test:authentication` (24 tests) | **24 pass, 0 fail** |
| Backend non-DB auth classes: AccountInput, PasswordPolicy, AuthTime, AuthSessionGuard, AuthService, AuthTransport, ClientAddress, RateLimit, AuthRequestBodyLimitFilter, SessionBoundCsrfTokenRepository, AuthControllerHttp, PatientTcknGateHttp (169 tests) | **169 pass, 0 fail, 0 skipped** |
| Backend DB-backed: `AuthenticationFlowTest`, `SessionPersistenceTest`, TCKN integration/schema tests | **Run on PUTERCAT: see section 0 (all passed)** |

Warnings in the backend log (`DataAccessResourceFailureException`, `IllegalStateException`) are the tests deliberately simulating storage failures.

## 2. Traceability (AC → evidence)
"Existing" means a test or an evidence row someone else wrote. Status is *Pass (run)* only where it was run (sections 0 and 1); otherwise *Reported pass* (taken from the SCRUM-135 evidence file, not re-verified) or *Needs run*.

| AC / requirement | Case (plan ID) | Evidence | Status |
|---|---|---|---|
| AC1 FR-1.1 valid registration | R1 | `AuthenticationFlowTest.registrationStoresAnActivePatient…`; client service test "native registration and login"; SCRUM-135 W01, I05 | Needs run (DB); client Pass (run); W01/I05 Reported pass |
| AC1 invalid inputs | R2 | `AccountInputTest` (31), `PasswordPolicyTest` (15), `AuthControllerHttpTest.validationErrorsNameTheField…`; client `authenticationValidation.test.mjs` | **Pass (run)** |
| AC1 duplicate email | R3 | `AuthServiceTest.aDuplicateEmailIsAGenericConflict` (run); `AuthenticationFlowTest.aDuplicateEmailInAnyCase…` ; client "duplicate registration…"; W02 | Service layer Pass (run); HTTP+DB Needs run |
| AC1 self-assigned role | R4 | `AuthenticationFlowTest.aClientSuppliedRoleIsRejectedAndNothingIsStored`; `AuthControllerHttpTest` unknown-field handling | Controller layer Pass (run); "nothing stored" Needs run. Not covered by any client or evidence row (UI can't send it) |
| AC1 other malformed requests | R5 | `AuthRequestBodyLimitFilterTest`, `AuthControllerHttpTest` (415, 413, 400) | **Pass (run)** |
| AC1 FR-1.2 valid login, both transports | L1 | `AuthTransportTest`; `AuthenticationFlowTest.webLogin…`, `nativeLogin…`; client web/native tests; W03, W10, I01 | Transport unit Pass (run); flows Needs run; W/I rows Reported pass |
| AC1 wrong credentials identical | L2 | `AuthServiceTest.unknownEmailWrongPasswordAndInactiveAccountFailIdentically…`; W07 | Service Pass (run) |
| NFR-3.4 login throttling | L4 | `RateLimitTest` (hasher, window), `AuthenticationFlowTest` rate-limit cases, `AuthServiceTest.aBlockedLoginComputesNoHash` | Unit Pass (run); DB limits Needs run. **Client message for 429 not covered anywhere** |
| AC2 expired session rejected | S1 | `AuthSessionGuardTest.idleDeadlineBoundary`, `AuthTimeTest` (29:59 valid, 30:00 expired); `AuthenticationFlowTest.aSessionIdleFor29Minutes59Seconds…`; W12 (31 min) | Guard Pass (run); HTTP Needs run; W12 Reported pass |
| AC2 revoked/inactive session rejected | S4 | `AuthSessionGuardTest.revokedInactiveOrChangedSessionsAreRejected`; `AuthenticationFlowTest.anInactiveAccountLosesItsSessions…` | Guard Pass (run); HTTP Needs run. Not covered: deleting the session row mid-use on the **client** |
| AC2 polling never extends the deadline | S2 | `AuthenticationFlowTest.meCsrfAndPollingDoNotRenewTheDeadlineButActivityDoes`; client activity throttle (`reportActivity`, 60 s) ; W11 | HTTP Needs run. **No client test proves that no timer calls `/activity`** (code review only: `AuthContext.tsx` only throttles; no interval found) |
| AC2 expired session can't be renewed | S5 | `AuthenticationFlowTest.anExpiredSessionCannotBeRenewedByActivity`, `renewalIsAtomic…` | Needs run |
| AC2 protected routes beyond `/me` | S3 | `AuthControllerHttpTest.protectedEndpointsRequireASession`, `PatientTcknGateHttpTest`; health-profile routes (SCRUM-133) not checked for expiry | Auth/TCKN Pass (run); **health-profile routes gap** |
| AC3 logout clears server session + cookie/token | O1 | `AuthenticationFlowTest.webLogoutRequires…`; client "successful logout revokes and clears credentials"; W06, I04 | Client Pass (run); HTTP Needs run |
| AC3 offline logout can't restore the session | O2 | Client tests (5 offline-logout cases); W-section 4 | **Pass (run, client)** |
| AC3 account switching, no stale state | O3 | Client tests on stale responses and SecureStore races; W09, W13 | Client Pass (run); W09/W13 Reported pass. **Android not tested; SCRUM-136's `tcknRegistered` flag and SCRUM-137 persistence not covered** |
| AC3 restore before navigation | O4 | Client "web restored sessions…", "native session restoration…"; W04, I02 | Client Pass (run) |
| Credentials never logged | — | `AuthenticationFlowTest.credentialsAndSessionIdsNeverAppearInTheLog` | Needs run |

## 2b. Android manual run (tester, 19 Dec 2026, Android emulator, Expo Go, staging backend)
Client `main` (about fc8457a), backend staging (Render, `main` with V5–V9). Synthetic accounts only. Results as reported by the tester, no screenshots collected.

| Step | Plan ID | Result |
|---|---|---|
| 1 Register A | R1 | Pass |
| 2 Duplicate email (also in capitals) | R3 | Pass |
| 3 14-char password rejected with Turkish field message | R2 | Pass |
| 4 Login A | L1 | Pass |
| 5 Wrong password and unknown email give the same message | L2 | Pass |
| 6 Six failed logins, message on 6th try | L4 | Pass: a wait-style message "Çok fazla … deneme" was shown (tester, partial wording; full text and `Retry-After` handling not recorded) |
| 7–10 Log in as B, add profile data, log out, back button, restart app, log in as another account: no data carried over | O1, O3, O4 | Pass (run on a **tablet** emulator, which has the sidebar logout button; see D1) |
| 11 Session restored after closing Expo Go while logged in | O4 | Pass |
| 12 Offline logout: warning "Oturum sunucudan kapatılamadı" and button "Çıkış işlemini tekrar dene" shown; after closing and reopening still offline the user stays logged out and the warning remains | O2 | **Pass** (an earlier note of a duplicate-email message came from the register screen being opened by mistake) |

## 3. Gaps found (no defect confirmed yet)
| # | Gap | Requirement | Suggested action |
|---|---|---|---|
| G1 | ~~Android never tested for auth~~ Closed 19 Dec: emulator run in section 2b, one defect (D1) | AC1, AC3 | Retest D1 on a phone-size layout after a fix; real device optional |
| G2 | ~~Client shows a distinct message for HTTP 429~~ Mostly closed 19 Dec: step 6 showed a wait-style message (partial wording). Optional: automated client test. Original gap: client message for HTTP 429 / `RATE_LIMITED` with `Retry-After`? Not tested | NFR-3.4, SCRUM-135 AC "distinct Turkish guidance" | Add a client service test, or manually lock an account on a synthetic email |
| G3 | No client test that `/activity` is never called from a timer | AC2 | Add a fake-timer test in `tests/authenticationServices.test.mjs` style |
| G4 | Expired/revoked sessions not exercised against health-profile routes | AC2 | Add one `AuthenticationFlowTest`-style case per route (needs DB) |
| G5 | `tcknRegistered` and persisted profile data after logout/account switch (client PR #25 still open) | AC3 | Re-test O3 after #25 merges |
| G6 | Staging: auth tables are on Azure (V9) and CORS credentials fix merged, but no auth run has been done there; web staging deploy (SCRUM-140) pending | AC1 | Short native run, web run after SCRUM-140 |

## 4. Defects
Nothing has been filed in JIRA.

**D1 (candidate, found by the tester on the Android emulator, code cross-checked by me on client main fc8457a): no logout control on the phone layout for a patient who has not registered a TCKN.**
- Requirement: AC3 / FR-1.2 (logout), SCRUM-135 ("Logout or expiry clears protected screens").
- Observed: the tester reported that logout was missing on the Android phone layout; the later steps were run on a tablet emulator, where it exists. Code reading (not a phone-layout re-run) shows: on Android (phone width, under 768 dp) there is no logout button on the home screen or the top bar/bottom navigation (`AppShell.tsx`: top bar shows only the brand; bottom nav has Ana Sayfa and Profil).
- Cause from code: the only phone-layout logout button is at the bottom of `health-profile.tsx`. A patient without a TCKN is routed from Profil to `/tckn-registration` (`getProfileNavigationRoute`), and that screen has no logout. A newly registered patient therefore cannot log out from the app on a phone until a TCKN has been registered. The desktop/tablet sidebar (768 dp and wider) does have "Çıkış Yap", so SCRUM-135's web evidence did not catch it.
- Severity suggestion: medium (the session still expires after 30 minutes idle; shared devices are the concern).
- Retest: after a fix, log in with a fresh account on a phone-size emulator and confirm logout is reachable from home and from the TCKN screen.

## 5. What you need to run on PUTERCAT
```powershell
cd C:\Users\yanki\pharmassist\pharmassist-backend
git fetch origin; git pull   # on the branch you use; main is a25374d
# Docker Desktop running; real Base64 values for the three keys in .env
scripts\verify-privilege-separation.ps1 -RunMaven -DataRepository C:\Users\yanki\pharmassist\pharmassist-data
# or, with the fixture already up:
.\mvnw test -Dtest="com.pharmassist.backend.auth.*"
```
Result on `main` 6dd84cc: see section 0 (1335 tests, 0 failures); read "Needs run" in section 2 as passed.

## 6. Retest notes
- Re-pull both repos before each run: backend #22 (SCRUM-148) and client #24/#25 are open.
- Use fresh synthetic emails (`p37c-<n>@example.invalid`); clear `auth_rate_limit` on the local DB between lockout runs.
- To age a session: `UPDATE auth_session_activity SET last_activity_at = UTC_TIMESTAMP(6) - INTERVAL 30 MINUTE WHERE …` (local DB only).
- Evidence must not contain real emails, passwords, cookies, session IDs, TCKNs or IPs.
