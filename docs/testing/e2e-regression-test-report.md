# P-37d (SCRUM-151) End-to-End Integration and Regression Test Report

Status: **executed, 20 Dec 2026; one follow-up open: clean-up of the synthetic accounts on staging. The true cold-start run is done (first request 8561 ms).** Several results below are tester-reported (screenshots are not required for them) and are labelled that way. The API journey (native and web transport) and the browser journeys (desktop and narrow viewport) ran against the hosted staging build and passed. **Android emulator:** Yanki ran the section 9 checklist by hand on a Medium Phone API 37 emulator (Expo Go, client `main` 2d8be34, staging backend) and **reported that every step passed** (20 Dec, about 13:40 UTC, reported in the thread, no screenshots or per-step notes attached). **iOS:** Yanki reported the same checklist passed with no errors (device and OS version not supplied, no screenshots). **Second API run (labelled cold):** Yanki's run `…43cee2` gave 31 PASS and 2 OBS, **but its first request took 552 ms, so Render was already awake: it is a second warm run, not a cold-start measurement** (its output file was replaced by the true cold run below). **True cold run:** Yanki's run `2026122016375d23` (`docs/evidence/scrum-151/e2e-api-native-cold.md`): first request **8561 ms**, 30 PASS, 0 FAIL, 3 OBS. **Local database suite:** Yanki ran `verify-privilege-separation.ps1 -RunMaven -DataRepository …` on PUTERCAT and reported **no failed tests, all passed** (totals line not supplied). **Smoke script from a local machine:** reported **39 PASS, 2 OBS**, no FAIL (so the S6a TLS failure seen in the cloud container was a proxy artifact). **Still open:** clean-up of the staging test accounts. The demo readiness decision is in section 8.

## 1. Environment matrix
| Item | Value |
|---|---|
| Web build | https://pharmassist-web-staging.vercel.app, production deployment from client `main` **2d8be34** (client `main` has since moved on: PR #30 was merged, so the deployed commit may be newer; check the Vercel dashboard before the demo) ("Fix logout accessibility…", PR #27), per the Vercel dashboard. Deployed with the Vercel CLI (project not Git-connected), so the local working tree behind it is unverified |
| Backend | Render Free, Frankfurt, **a25374d** (per the SCRUM-145 Render Events evidence). Runtime code equals backend `main` (later commits add docs, tests and scripts only) |
| Database | Azure MySQL 8.4, Flyway V1–V9, 20-product demo catalog; catalog records are **not VERIFIED**, so every assessment is `INCOMPLETE` |
| iOS device | iPhone 16 Pro Max, iOS 26.3, as reported by the tester, a physical device |
| Test host | Cloud container (Node 22, Playwright 1.63 with Chromium 1243) behind a TLS-inspecting proxy. Not a physical device |
| API routes used | Native: `https://pharmassist-backend-staging.onrender.com`. Web: the Vercel same-origin `/api` proxy with cookie session and CSRF |
| Accounts | Fresh synthetic accounts `e2e-<run>-<label>@example.test`, random passwords, TCKN values generated at run time from an artificial prefix and never recorded in full |
| Run type | **Warm** for the runs of section 3.1 and 3.2 (first request 317 ms to 552 ms); the tester's first run labelled "cold" was also warm (552 ms). **One true cold run** (20 Dec, run `2026122016375d23`, started 16:37 UTC, i.e. 19:37 local time; run by the tester, output saved as `docs/evidence/scrum-151/e2e-api-native-cold.md`, which replaces the earlier warm run of the same name): first request **8561 ms** (`P00`, "treat as cold start"), then **30 PASS, 0 FAIL, 0 SKIP, 3 OBS** |

## 2. Results by acceptance criterion
| Acceptance criterion | Verdict | Evidence |
|---|---|---|
| AC1 Registration, TCKN, profile reload, Turkish name and ingredient search, details, confirmation, warning, logout | **Met for web (API and browser), on the Android emulator and on iOS (the last two tester-reported, no screenshots)** | API: sections 3.1, 3.2. Browser: section 3.3 |
| AC2 Two-account isolation, no results, retries, stale data | **Met for isolation, no results, stale data (API and browser) and the retries of search, profile save and risk assessment (browser, desktop); the 429 UI is not tested (the tester's checklist step 7 covered the search retry on Android and iOS)** | I01, I01a, I01b, S01, S01a, S01b, S01-UI, N01, R01, R04, R05 |
| AC3 Untested devices and failed cases explicit; critical access failure or missed warning blocks the flow | **No failed case and no missed warning in the cases run.** Untested devices listed in section 6 | J10, J10a, A01–A02, section 6 |

## 3. What was run
### 3.1 API journey, native transport (Render, `scripts/e2e-staging.mjs`)
**31 PASS, 0 FAIL, 0 SKIP, 2 OBS** (run `…16f8`, evidence `docs/evidence/scrum-151/e2e-api-native-warm.md`).

### 3.2 API journey, web transport (Vercel proxy, cookie plus CSRF)
**30 PASS, 0 FAIL, 0 SKIP, 2 OBS** (evidence `e2e-api-web-warm.md`). This exercises the live cookie session, CSRF refresh after login and logout through the released web origin. (P-37c gap G6 asked for that at API level; the browser run below covers the UI.)

| ID | Check | Result |
|---|---|---|
| J01, J01b | Register; duplicate refused (409) | Pass |
| J02, J02a | Login; `tcknRegistered=false` | Pass |
| A01, A01b | No session or made-up token: 401 | Pass |
| A02 | Profile before TCKN: 403 `TCKN_REQUIRED`, no data | Pass |
| J03, J03a | TCKN accepted; `/me` true, number never returned | Pass |
| J06, J06b | Name search "parol" (5 results); "PAROL" and "Parol" give the same count | Pass |
| J07 | Ingredient search "parasetamol" (5 results) | Pass |
| J08 | Details match the search row (id, ingredients) | Pass |
| N01, N02, N03 | No results = 200 and empty list; nine odd inputs give no 5xx; unknown id 404, non-numeric id 400 | Pass |
| J04, J05 | Allergy saved; a second session sees it | Pass |
| J09 | Not confirmed: `NOT_ASSESSED / NOT_CONFIRMED`, nothing checked | Pass |
| J10, J10a | Confirmed: one `ACTIVE_INGREDIENT_ALLERGY` warning with `CURRENT_KUB` source and notice; never a no-match with a warning | Pass |
| J10b | Overall status is `INCOMPLETE` (`PRODUCT_RECORD_NOT_VERIFIED`) | OBS, expected on staging |
| I01, I01a, I01b | Account B: empty allergy list, no warning and no safety claim for the same product, cannot take A's TCKN (409, no owner details) | Pass |
| S01a, S01, S01b | Allergy removed from session 2: session 1's assessment follows the server (no warning); a write with the old list version gets 412 | Pass |
| J12, J12a | Logout 204; the old session is refused (401) | Pass |
| I03 | Logout of one session leaves the other valid | OBS, matches the documented behaviour |

### 3.3 Browser journeys (Playwright, `e2e/web`)
| Spec | Project | Result |
|---|---|---|
| `journey.spec.ts` J01–J12: register through the UI, login, direct `/health-profile` redirects to TCKN, TCKN entered and not shown back, **allergy added through the profile UI (editor, catalog pick, Kaydet; POST 201)** and the page reloaded, search "parol", details, reject sends no request, confirm sends exactly `{medicationId, confirmed:true}` and shows "Kayıtlı etken madde alerjinizle eşleşme bulundu", **J11 search with the "Etken Madde" filter finds products by ingredient**, logout and denied access | desktop 1280×800 | **6 of 6 pass** |
| same | narrow 390×844 | **6 of 6 pass** |
| `isolation-resilience.spec.ts` I01 and S03: A warns, A logs out, B logs in on the same browser: no allergy of A on B's profile and no warning for B | desktop | **Pass** |
| N01 (explicit "Sonuç bulunamadı" empty state, no alert), R01 (search request aborted: "Aramayı tekrar dene" appears and works once restored) | desktop | **Pass** |
| `profile-stale-retry.spec.ts` **S01-UI**: session 1 opens the allergy editor, session 2 (same account) adds another allergy, session 1 saves: server answers 412, the UI shows "Kayıt sunucuda değişmiş olabilir", keeps the draft, and "Güncel listeyi getir (taslağı koru)" shows session 2's allergy | desktop | **Pass** |
| **R04**: the profile save request is aborted: an alert shows and the draft is kept; after the network returns, the same Kaydet succeeds (POST 201) | desktop | **Pass** |
| **R05**: the risk-assessment request is aborted: "Alerji kontrolünü tekrar dene" appears and the warning title is **not** shown (a failed check never looks like "no warning"); retry then shows the warning | desktop | **Pass** |

Screenshots are in `docs/evidence/scrum-151/`, named `desktop-…` or `narrow-…`: registration, TCKN status, reload (saved allergy visible), search, warning, logout (login screen), account B without a warning, no results, failed search. The TCKN number is never shown in them; the synthetic e-mail address is.

### 3.4 Regression baseline
| Suite | Where | Result |
|---|---|---|
| Client: authentication 24, TCKN 11, health profile 28, medication API 12, medication details 10, product verification 28, professional preview 10 | cloud container, client `main` 2d8be34 | **123 pass, 0 fail**; `tsc --noEmit` and `expo lint` clean |
| Backend `./mvnw test`, `main` 167f8f1 | cloud container, no Docker daemon | 1354 run, 0 failures, **180 errors**. All 180 are database-gated classes (`AuthenticationFlowTest`, `TcknAcceptanceHttpTest`, `SchemaCompatibilityTest`, `ActiveAllergyReferenceCasesTest`, …) refused with "Unsafe test database" because no disposable MySQL fixture exists here. **Not a defect, and not a pass in the cloud.** The tester then ran the DB-backed suite on PUTERCAT (`scripts/verify-privilege-separation.ps1 -RunMaven -DataRepository …`) and reported no failures (totals not supplied); SCRUM-149 and SCRUM-150 report 1335 and 1354 tests with 0 failures on 6dd84cc and d4d93b1 |
| Staging smoke `scripts/smoke-staging.mjs` with the Vercel origin | cloud container | 38 PASS, **1 FAIL (S6a, TLS certificate for the hostname)**, 2 OBS. S6a fails because this container's proxy re-signs TLS, so it sees the proxy's certificate. Environment artifact; the tester's rerun on PUTERCAT reported 39 PASS, 2 OBS, no FAIL |

## 4. Timings (informative, warm, n = 10 per sample call, no p95 claim)
| Call (median / max, ms) | Native → Render | Web → Vercel proxy → Render |
|---|---|---|
| Name search | 194 / 205 | 216 / 483 |
| Details | 378 / 420 | 438 / 701 |
| Assessment (confirmed) | 772 / 918 | 762 / 968 |
| Login (n = 3, includes Argon2id) | 1264 / 2392 | 2061 / 2895 |

These come from a cloud container in a different region than the users; they are not NFR evidence. The one cold run (8561 ms for the first request, the rest fast) is described in sections 5 and 6.

## 5. Findings
00. **Cold start is longer than the client timeout.** The true cold run took 8561 ms for the first request. The client gives up after 8000 ms, so the first request from the app after Render has slept will probably fail with the "server unreachable" message and succeed on retry (the same message that appeared on Android during the setup problem in section 11, from a different cause). Suggestions: wake the service before the demo; optionally raise the timeout for the first request, or retry once automatically. Not observed in the UI; the script waits up to 120 s.
No blocking defect was found in the cases run. One accessibility defect and some observations for the team:
0. **D-A11Y-1 (low to medium, web only): the whole Sağlık Profili screen is exposed as `aria-disabled="true"`.** `src/app/(app)/health-profile.tsx` wraps the screen in a `TouchableWithoutFeedback` with `disabled={Platform.OS === 'web'}`; react-native-web renders that as `aria-disabled="true"` on a container that holds every field and button. Mouse users are unaffected, but assistive technology can announce the form as disabled, and Playwright's normal `click()` on "Ekle" waits forever (my tests use `force: true` for that one click). Found while adding the UI allergy save. **Status: fixed in client PR #31 (Emirhan, branch `fix/health-profile-web-aria-disabled`, 4b03cb6), merged into client `main` as e6969e5 on 20 Dec 18:10 UTC. Not yet confirmed on the deployed Vercel site (a redeploy is needed).** I built that branch for web and ran it against staging: no `aria-disabled` ancestor remains, "Ekle" clicks without `force`, and the 12 desktop Playwright tests pass; the client's health-profile tests (34), `tsc` and lint on the changed file are clean. Caveat: PR #31 also replaces the date-of-birth controls on web, iOS and Android (new typed field with calendar and clear icons, and a changed Android picker callback), which its description does not mention. The native screens were not checked, and the iOS and Android runs in this report used the old controls. Now that #31 has merged, retest the date of birth on both phones.
0b. **Registration success text.** My first runs saw "Hesabınız başarıyla oluşturuldu."; a later run saw "Hesabınız oluşturuldu. Şimdi giriş yapabilirsiniz." on the login screen. The test now accepts both. If the web build was redeployed between runs, re-check the Vercel production commit before the final run.
1. **Staging can only show `INCOMPLETE`.** The warning shows (verified in the UI), but a `COMPLETE` result and the no-match message cannot occur on staging because catalog records are unverified. Those paths have unit-test evidence only (client `productVerificationWorkflow`, backend `ActiveAllergyRulesTest`) and must be labelled that way in SCRUM-152.
2. **Vercel was deployed from a laptop** (CLI, no Git link). The commit label is trustworthy only as far as Emirhan's checkout was clean. Redeploys can change the build without a PR.
3. **Synthetic accounts on shared staging.** Each full script run creates 2 accounts (the tester's second run added 2) and every Playwright run creates 2 to 4 more (about 20 across the development runs), each with a TCKN and some with an allergy. Script and Playwright accounts are all `e2e-<yyyymmddhhmm><hex>-<label>@example.test`; the script prints its addresses. **Accounts the tester registered by hand on iOS, Android and the web do not match that pattern** and must be listed separately for the clean-up. Clean-up needs the database owner: delete accounts with `email LIKE 'e2e-%@example.test'` (a TCKN-holding account cannot be deleted before its `patient_tckn` row, by the foreign key). **This clean-up has not been done.**
4. **Interrupted logout.** In an early version of my browser test, navigating to another URL right after clicking "Çıkış Yap", before the logout request finished, left the welcome screen showing "Önceki oturum kapatılamadı. Bağlantıyı kontrol edip çıkış işlemini tekrar deneyin…" with a retry link. That is the client's designed pending-logout state (the request was cancelled by my navigation), not a failure of a normal logout, so it is not logged as a defect. The test now waits for the logout request, asserts HTTP 204, asserts that the old session answers 401, and asserts that the banner is absent. Real users who close the tab mid-logout will see that banner once; the team may want to confirm this is acceptable for the demo.
5. Test-code mistakes found while reviewing this report and fixed: a fresh browser context per test (a first 401), unauthenticated N01/R01 specs, a search that was never submitted, a TCKN screenshot captured while the profile was still loading, a blank logout screenshot, and a `tsconfig` that lacked `@types/node`. None involved the application.

## 6. Not tested (explicit)
| Item | Why | Owner / next step |
|---|---|---|
| ~~iOS (Expo Go or dev build)~~ | **Done by the tester, reported as passed with no errors** on an **iPhone 16 Pro Max, iOS 26.3** (a physical device); screenshots and per-step notes not supplied | Not required: recorded as a tester-reported result |
| ~~Android emulator~~ | **Done by the tester, reported as all steps passed**; no screenshots, per-step results or timings were supplied | Not required: recorded as a tester-reported result |
| Physical Android devices; further iOS devices and OS versions | Out of scope (no full device certification). One physical iPhone (16 Pro Max, iOS 26.3) was covered by the tester | Marked not tested for the demo |
| ~~Cold start (first request after 15 minutes idle)~~ | **Measured once by the tester on 20 Dec**: first request 8561 ms, run 30 PASS, 0 FAIL, 3 OBS (evidence file `e2e-api-native-cold.md`, run `2026122016375d23`). The next calls were slower than warm too (register 2994 ms, login 3401 ms, assessment 807 ms; warm median 130 to 700 ms) while the service finished waking. Not repeated, so no distribution | None |
| R02, R03: timeout UI on a cold start; 429 and `Retry-After` in the UI | Not run | Manual, section 9 |
| Stale risk assessment in the UI (allergy removed in a second session, then confirm in the first) | The profile-list conflict is now covered in the browser (S01-UI); the assessment following the server is proven at API level (S01b) | Optional two-context case |
| S02: late assessment response for a product that was switched away | Covered by client unit tests (`productVerificationWorkflow`), not by a browser run | Optional Playwright case with a delayed route |
| Android/iOS rerun of the SCRUM-145 UI cases | Reuses the SCRUM-145 web evidence only | Optional |
| ~~Full backend suite on this build~~ | **Run on PUTERCAT by the tester: no failures, all passed** (reported, totals not supplied) | Add the totals line to this report if available |
| ~~Smoke TLS check S6a~~ | **Rerun on PUTERCAT by the tester: 39 PASS, 2 OBS, no FAIL** (reported) | None |

## 7. Regression and retest status
| Earlier defect or gap | Source | Status in this run |
|---|---|---|
| Credentialed CORS and `Vary` (staging smoke S9) | SCRUM-148 | Web journeys pass through the Vercel origin; the smoke run still reports S9b as an observation as before |
| S10 `/actuator` paths answer 401 not 404 (script drift) | SCRUM-148 | Smoke shows S10 passing |
| D1 phone-layout logout without a TCKN | SCRUM-149, fix in client PR #27 | **Retested on the Android emulator by the tester, reported passed** (checklist step 2); not separately evidenced. The browser runs did not cover this screen |
| D-A11Y-1 whole profile screen `aria-disabled` on web | Found in this ticket | **Fixed: client PR #31 merged (e6969e5); verified on a local web build of the PR branch against staging. Not yet verified on the deployed site (needs a Vercel redeploy).** Retest there, then drop `force: true` from the "Ekle" click in `e2e/web/tests/support.ts`; the native date-of-birth field needs a manual retest on both phones |
| G6 live web cookie, CSRF, refresh, logout | SCRUM-149 | Covered at API level (3.2) and in the browser (3.3) |
| SCRUM-150 open items: masked display, `/tckn-registration` direct load in the Expo dev server | SCRUM-150 | Not part of this run; the browser run shows the TCKN is never displayed back |

## 8. Demo readiness decision
| Flow | Decision | Reason |
|---|---|---|
| Register, login, TCKN, profile, reload, logout (web) | **Ready** | API and browser, desktop and 390 px |
| Search by name and ingredient, details (web) | **Ready** | API and browser |
| Confirmation and allergy warning (web) | **Ready with caveats** | Warning verified in the UI; result is always "incomplete" on staging, so the demo must not claim a complete check or a no-match. Draft notice text (`approved: false`) |
| Two-account isolation (web) | **Ready** | API and browser |
| Android emulator flows | **Ready with caveats** | Tester-reported pass of the full checklist; emulator only, no physical device |
| iOS flows | **Ready with caveats** | Tester-reported pass of the full checklist on an iPhone 16 Pro Max, iOS 26.3 (a physical device); tester-reported; one device only |
| Cold start | **Ready only with a workaround** | The measured cold first request (8561 ms) is longer than the client's 8000 ms default request timeout (`DEFAULT_TIMEOUT_MS` in `src/services/api.ts`), so the first screen action after Render has slept will probably show "Sunucuya ulaşılamıyor" and work on retry. **Wake Render a few minutes before the demo** (one request to `/api/ping`). The UI message on a real cold start was not observed |

## 9. Manual checklist for iOS and Android (both reported passed on 20 Dec)
For each platform (Expo Go on the staging build, or a dev build) record: client commit, platform and OS version, device or emulator, pass or fail. Screenshots are optional; a tester's pass or fail is accepted as a tester-reported result.
1. Register a new synthetic account, then log in.
2. Open Profile: it must go to the TCKN screen. **D1 retest:** on a phone-size layout a "Çıkış Yap" control must be reachable on that screen.
3. Enter a synthetic TCKN (generate one with the artificial prefix, do not use a real one). Only "Kayıtlı" may be shown afterwards.
4. Add the allergy "parasetamol" to the profile, close the app, reopen: the profile and session are restored.
5. Search "parol" and "PAROL", then "parasetamol" with the ingredient filter; open a result.
6. Reject ("Bu ilaç değil, reddet"): no result is shown. Confirm: the warning "Kayıtlı etken madde alerjinizle eşleşme bulundu" appears with the incomplete-check section.
7. Search "xyzqwe": "Sonuç bulunamadı". Switch airplane mode on and search: the retry button appears and works after switching it off.
8. Log out; log in as a second account on the same device: no data of the first account.
9. After 15 idle minutes, repeat one search and one assessment and note how long the first one takes.

## 10. How to repeat
```sh
# API journey (writes synthetic accounts to staging; clean them up afterwards)
node scripts/e2e-staging.mjs --transport native --client-commit 2d8be34 --backend-commit a25374d --report <file.md>
node scripts/e2e-staging.mjs --transport web --base-url https://pharmassist-web-staging.vercel.app --report <file.md>
# Browser journeys
cd e2e/web && npm install && npx playwright install chromium && npm test
WEB_BASE_URL=https://localhost:8443 WEB_IGNORE_HTTPS_ERRORS=1 npm test   # local auth proxy
```
Behind a proxy that Node does not honour, set `NODE_USE_ENV_PROXY=1` and `NODE_EXTRA_CA_CERTS`. For Playwright set `PW_PROXY` and `PW_CHROMIUM_PATH` if needed.

## 11. Notes from the Android setup (20 Dec)
The first Android attempts showed "Oturum doğrulanamadı…" and then "Sunucuya ulaşılamıyor". The cause was not the app: the terminal that started Expo still had `EXPO_PUBLIC_API_URL=https://localhost:8443` set from the local-proxy guide, which overrides `.env`, so the emulator called its own `localhost`. Removing the shell variable and restarting with `npx expo start -c` fixed it. Worth a line in `docs/local-auth-proxy.md`: unset the variable after use, and note that `.env.example` points at `localhost`, which cannot work from an emulator.
