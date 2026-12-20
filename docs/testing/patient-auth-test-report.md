# P-37c (SCRUM-149) Patient Registration, Login and Logout Test Report

Status: **backend and client automated runs and the Android manual run are complete. One defect (D1) was found; its fix (client PR #27) is merged and was verified on an Android 15 phone emulator by the PR reviewer. Cookie, CSRF, refresh, logout and denied-access checks for the live web build come from the SCRUM-140 smoke summary (commit 2d8be34), not from a separate P-37c web run.** Updated 20 Dec 2026.

## Summary by acceptance criterion
| Acceptance criterion | Verdict | Open items |
|---|---|---|
| AC1: valid users can sign in; invalid inputs, duplicates and self-assigned roles are rejected | **Met** on the backend (full suite on `main` 6dd84cc), the client (24 service tests) and an Android emulator run against staging | None. The role case has no UI path and is proven by backend tests only |
| AC2: expired or revoked sessions cannot reach protected routes; polling never extends the idle deadline | **Met on the backend**; client behaviour rests on code review | G3 (no automated client check that no timer calls `/activity`); G4 (expiry and revocation proven on `GET /api/v1/profile` and `PUT /api/v1/profile/tckn`, not per route on the other profile routes) |
| AC3: logout clears sensitive client state; account switching cannot expose a previous profile | **Met** (web evidence from SCRUM-135 and SCRUM-140, Android run, client tests). D1 (no phone-layout logout for a patient without a TCKN) was found and fixed by client PR #27 | The cookie, CSRF, refresh and logout results for the live web build are reported by their authors and were not re-run for P-37c (G6) |

## 0. Result of the full backend run on main (run by the tester on a local Docker fixture)
Backend `main` **6dd84cc** (`main` has since moved to 30b74c6, which only adds a PDF under `docs/`; no code change) in a detached worktree, `scripts/verify-privilege-separation.ps1 -RunMaven -DataRepository <data repo>` against a disposable MySQL 8.4 (V1–V9, TLS, restricted accounts):
- `mvnw clean verify`: exit 0, **Tests run: 1335, Failures: 0, Errors: 0, Skipped: 0**.
- Fresh surefire reports exist for all **28 authentication test classes** in `src/test/java/com/pharmassist/backend/auth/` (the 29th file there, `AuthSecurityTestSupport`, is a support class with no tests). They include the database-backed `AuthenticationFlowTest`, `SessionPersistenceTest`, `TcknServiceIntegrationTest`, `TcknRateLimitIntegrationTest` and `TcknSchemaTest`, plus `ProfileSecurityHttpTest` and `ProfileAccessWiringTest`.
- The script's SCRUM-119 import, SCRUM-112 search and SCRUM-113 details acceptance steps also passed.
- Earlier attempts failed for environment reasons, not defects: missing `mysql-connector-python`; a local branch behind `main`; a MySQL start-up timing flake (error 2002).
- Evidence (kept outside the repository): `privilege-separation-results.json` and the copied `surefire-reports/` folder of the run.
- Only the totals and the list of report files were reviewed, not each test's XML. Per-test pass status below is inferred from "0 failures, 0 errors, 0 skipped" across the suite.

## 1. Other runs
| Run | Where | Result |
|---|---|---|
| Client `npm run test:authentication` (24 tests), run on client `main` 7c5e9a3 and again on `main` 2d8be34 (which contains PRs #25, #27 and #28) | cloud container, Node | **24 pass, 0 fail** both times |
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
| AC2 polling never extends the deadline | S2 | `AuthenticationFlowTest.meCsrfAndPollingDoNotRenewTheDeadlineButActivityDoes`; client activity throttle (`reportActivity`, 60 s); W11 | Backend: Pass (suite): that test shows that polling does not extend the idle deadline and `POST /activity` does. Client: the conclusion that it sends `/activity` only from user input (at most once per 60 s) and not from a timer rests on **code review** of `AuthContext.tsx` (a throttle and no interval), not on an automated test or a network capture. W11 Reported pass |
| AC2 expired session can't be renewed | S5 | `AuthenticationFlowTest.anExpiredSessionCannotBeRenewedByActivity`, `renewalIsAtomic…` | Pass (suite) |
| AC2 protected routes beyond `/me` | S3 | `AuthControllerHttpTest.protectedEndpointsRequireASession`, `PatientTcknGateHttpTest`, `ProfileSecurityHttpTest`, `ProfileAccessWiringTest` | Pass (suite) for these routes: `PatientTcknGateHttpTest.expiredSessionIsRejectedBeforeTcknLookup` (`GET /api/v1/profile`, session idle 1801 s → 401 `SESSION_EXPIRED`, session invalidated), `PatientTcknGateHttpTest.inactiveAccountIsRejectedBeforeTcknLookup` (`GET /api/v1/profile` → 401), `TcknControllerHttpTest.expiredSessionCannotRegister` and `inactiveAccountCannotRegister` (`PUT /api/v1/profile/tckn`). `AuthSessionGuardTest.revokedInactiveOrChangedSessionsAreRejected` covers the revoked/inactive/changed-role cases at guard level. The session guard is a global filter (`SecurityConfiguration`), but there is **no per-route expiry or revocation test for the other profile routes** (lists such as conditions, allergies and medications); see G4 |
| AC3 logout clears server session + cookie/token | O1 | `AuthenticationFlowTest.webLogoutRequires…`; client "successful logout revokes and clears credentials"; W06, I04; Android steps 7–10 | Pass (suite); Pass (run, client); Pass (Android, tablet layout, see D1) |
| AC3 offline logout can't restore the session | O2 | Client tests (5 offline-logout cases); SCRUM-135 evidence section 4; Android step 12 | Pass (run, client); Pass (Android) |
| AC3 account switching, no stale state | O3 | Client tests on stale responses and SecureStore races; W09, W13; Android steps 7–10 (client main fc8457a, after PRs #23 and #25 merged) | Pass (run, client); Pass (Android): after logout and login as another account, none of the previous account's profile data was visible. The `tcknRegistered` flag carry-over was not observed separately. W09/W13 Reported pass |
| AC3 restore before navigation | O4 | Client "web restored sessions…", "native session restoration…"; W04, I02; Android steps 9 and 11 | Pass (run, client); Pass (Android) |
| Credentials never logged | — | `AuthenticationFlowTest.credentialsAndSessionIdsNeverAppearInTheLog` | Pass (suite) |

## 2b. Android manual run (tester, 19 Dec 2026, Android emulator, Expo Go, staging backend)
Client `main` fc8457a, backend staging (Render, `main` with V5–V9; the exact deployed backend revision at the time was not recorded, the staging README lists a25374d as the last verified release). Device: emulator, Expo Go (version not recorded). Synthetic accounts only. Results as reported by the tester; no screenshots collected.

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

## 2c. Web build on staging (evidence from SCRUM-140, not re-run for P-37c)
Sources:
- **Live Vercel smoke summary (SCRUM-140, 20 Dec 2026).** Deployed build `https://pharmassist-web-staging.vercel.app`, commit `2d8be34c0f002d246581e10327dd3c025d0241b6` (the merge of client PR #27 on `main`, which also contains PR #28). Reported results, from a live incognito run:
  - Missing static JS path returns a real `404` (not HTML); `/medication-search` returns 200 with `X-Frame-Options: DENY` and `X-Content-Type-Options: nosniff`; `/api/ping` returns 200 with `no-store` caching.
  - Register, TCKN and login: pass. Session cookie `__Host-pharmassist_session` is `HttpOnly; Secure; SameSite=Strict`; no token in `localStorage` or `sessionStorage`.
  - Saving a synthetic profile and a browser refresh (F5): pass. The `me` → `csrf` → `profile` sequence kept the session, and mutating requests after the refresh returned 200 with `X-CSRF-TOKEN`.
  - Direct-route refresh (`/health-profile`, `/medications/5?q=Parol`): pass, no 404.
  - Logout and denied access: `POST /api/v1/auth/logout` returned 204, then `me` returned 401, and protected routes redirected to the login screen.
  - Product confirmation and allergy assessment (SCRUM-139): pass.
  - **Where it is recorded:** the summary was supplied to the report author as text. The SCRUM-140 comment that records the live run is [SCRUM-140, comment 10077](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-140?focusedCommentId=10077). It states screen-size and API checks (`/api/ping` 200, unauthenticated `/auth/me` 401, Render health 200); the cookie, CSRF, refresh and logout results above are as reported in the summary text and in client PR #28. The browser used is not stated in it.
- **SCRUM-140 comment, 20 Dec (AycanKurt):** live check of `/medication-search` and a details page at 360 px and 1440 px, and an API re-check: `GET /api/ping` → 200, **unauthenticated `GET /api/v1/auth/me` → 401 `UNAUTHENTICATED`**, Render health → 200 `UP`.
- **Client PR #28 description:** manual incognito QA of the exported web build through a local same-origin proxy to the staging backend, with the same cookie, CSRF, refresh, logout and denied-access checks.

These web results are reported by their authors. They were not re-run in the P-37c session, and the cookie and CSRF details were not captured as screenshots or network logs in this report.

## 3. Gaps
| # | Gap | Requirement | Status / suggested action |
|---|---|---|---|
| G1 | Android never tested for authentication | AC1, AC3 | **Closed**: section 2b. D1, the one defect it found, was verified fixed on an Android 15 phone emulator (commit `3328fc4`, local backend) in the approving review of client PR #27; see section 4 |
| G2 | Client message for HTTP 429 / `RATE_LIMITED` | NFR-3.4, SCRUM-135 AC "distinct Turkish guidance" | **Closed manually**: Android step 6. An automated client test is optional |
| G3 | No automated client test or network capture showing that `/activity` is never sent from a timer | AC2 | Open (evidence is code review only). Optional: a fake-timer test, or a network log over a few idle minutes |
| G4 | No per-route test that an expired or revoked session is rejected on the other protected profile routes | AC2 | **Partly open.** Covered: `GET /api/v1/profile` and `PUT /api/v1/profile/tckn` (section 2, S3). Not covered per route: the profile list routes. The global session guard applies to them, but no test proves it. Left open |
| G5 | Persisted profile data and `tcknRegistered` after logout/account switch (client PR #25) | AC3 | **Closed**: PR #25 merged on 19 Dec; the Android run used a build that includes it (O3 above) |
| G6 | Web build on the staging Vercel site: cookie flags, CSRF header, session after refresh, logout, denied access to a protected route | AC1–AC3 | **Covered by the SCRUM-140 live smoke summary (commit `2d8be34`, section 2c); not re-run for P-37c.** Live record: [SCRUM-140 comment](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-140?focusedCommentId=10077). |

## 3b. Not covered or not claimed
- Plan cases without evidence in this report: Turkish-character round trip in names and passwords (R6, beyond what `AccountInputTest` asserts), a web login without CSRF retried by the client (L3, covered only by client service tests), mixed-transport requests from the client (L5), deleting a session row while the client is in use (S4, client side), the 15-minute lock expiring on the client.
- Platforms: no physical Android device and no Safari; iOS and the local web run are taken from SCRUM-135's evidence (physical iPhone via Expo Go, web in a browser) and were not re-run.
- Load, penetration and account-closure tests are out of scope for P-37c.

## 4. Defects
**D1 (found by the tester on the Android emulator, cause confirmed by reading client `main` fc8457a): no logout control on the phone layout for a patient who has not registered a TCKN.** No JIRA issue key is recorded for it in this report.
- Requirement: AC3 / FR-1.2 (logout); SCRUM-135 ("Logout or expiry clears protected screens").
- Observed: the tester reported that logout was missing on the Android phone layout; the later steps were run on a tablet emulator, where it exists. Code reading shows that on phone width (under 768 dp) there was no logout button on the home screen or in the top bar/bottom navigation (`AppShell.tsx`: top bar showed only the brand; bottom nav had Ana Sayfa and Profil).
- Cause: the only phone-layout logout button was at the bottom of `health-profile.tsx`. A patient without a TCKN is routed from Profil to `/tckn-registration` (`getProfileNavigationRoute`), and that screen has no logout.
- Severity suggestion: medium (the session still expires after 30 minutes idle; shared devices are the concern).
- **Fix:** client PR [#27](https://github.com/pharmassist-yu/pharmassist-client/pull/27) "Fix logout accessibility across mobile and responsive web layouts" (İpek Sunal), merged 19 Dec 2026. It adds a logout button to the mobile top bar, independent of TCKN registration. The PR itself lists "Android device verification" as not done.
- **Retest (done by the PR reviewer):** the approving review on PR #27 ([review](https://github.com/pharmassist-yu/pharmassist-client/pull/27#pullrequestreview-6426398467), Aycan Kurt, 19 Dec) records testing commit `3328fc4` on a Medium Phone emulator (Android 15, API 35) with Expo Go and synthetic patient accounts against a local backend. Before TCKN registration the reviewer opened Profile, left the TCKN field empty and signed out from the top navigation button; the app returned to the welcome screen and stayed signed out after a force-stop and relaunch. After TCKN registration the Health Profile showed a single sign-out button in the top navigation. **Not verified in that test:** that the old session token is rejected by the server after logout (the backend tests cover that separately). The report author did not re-run this check.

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
- Re-pull both repositories before a run; the client has moved since the Android run (PR #27 is merged since then).
- Use fresh synthetic emails (`p37c-<n>@example.invalid`); clear `auth_rate_limit` on the local database between lockout runs.
- To age a session: `UPDATE auth_session_activity SET last_activity_at = UTC_TIMESTAMP(6) - INTERVAL 30 MINUTE WHERE …` (local database only).
- Evidence must not contain real emails, passwords, cookies, session IDs, TCKNs or IP addresses.
- The manual runs created synthetic accounts (`p37c-…@example.invalid`) in the staging database. There is no account-deletion endpoint (account closure is out of scope), so they remain; note the prefix if staging is ever cleaned up.
