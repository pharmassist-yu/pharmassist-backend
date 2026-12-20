# P-37d (SCRUM-151) End-to-End Integration and Regression Test Report

Status: **executed, 20 Dec 2026; two follow-ups open: clean-up of the synthetic accounts on staging, and a phone retest of client PR #29 and #30. The true cold-start run is done (first request 8561 ms).** Several results below are tester-reported (screenshots are not required for them) and are labelled that way. The API journey (native and web transport) and the browser journeys (desktop and narrow viewport) ran against the hosted staging build and passed. **Android emulator:** Yanki ran the section 9 checklist by hand on a Medium Phone API 37 emulator (Expo Go, client `main` 2d8be34, staging backend) and **reported that every step passed** (20 Dec, about 13:40 UTC, reported in the thread, no screenshots or per-step notes attached). **iOS:** Yanki reported the same checklist passed with no errors on an **iPhone 16 Pro Max, iOS 26.3** (physical device, no screenshots). **Second API run (labelled cold):** Yanki's run `…43cee2` gave 31 PASS and 2 OBS, **but its first request took 552 ms, so Render was already awake: it is a second warm run, not a cold-start measurement** (its output file was replaced by the true cold run below). **True cold run:** Yanki's run `2026122016375d23` (`docs/evidence/scrum-151/e2e-api-native-cold.md`): first request **8561 ms**, 30 PASS, 0 FAIL, 3 OBS. **Local database suite:** Ran `verify-privilege-separation.ps1 -RunMaven -DataRepository …` locally and reported **no failed tests, all passed** (totals line not supplied). **Smoke script from a local machine:** reported **39 PASS, 2 OBS**, no FAIL (so the S6a TLS failure seen in the cloud container was a proxy artifact). **Still open:** (1) clean-up of the staging test accounts; (2) a manual retest on both phones of the date of birth field (client PR #29) and medication entry (client PR #30), which merged after the commit the Android run used (section 5, point 2). The demo readiness decision is in section 8.

**PR numbers:** every "client PR" in this report is in `pharmassist-yu/pharmassist-client` (for example #27, #29, #30, #31); "backend PR" means `pharmassist-yu/pharmassist-backend`. The two repos number their PRs separately.

## 1. Environment matrix
| Item | Value |
|---|---|
| Web build | https://pharmassist-web-staging.vercel.app, production deployment initially from client `main` **2d8be34** ("Fix logout accessibility…", client PR #27), per the Vercel dashboard. The site was later redeployed after client PR #31 merged: on 20 Dec at about 18:21 UTC the profile screen no longer had the `aria-disabled` wrapper, so the deployed commit is newer than 2d8be34 (likely `e6969e5`; confirm in the Vercel dashboard). The browser runs of section 3.3 were **not** all made on 2d8be34: the saved screenshots already show client PR #29 (new post-register text on the login screen, new date of birth picker; the J03 account was created at about 15:25 UTC, after PR #29 merged at 14:30 UTC), so the site was redeployed at least twice (2d8be34, then a build containing PR #29 and possibly #30, then the PR #31 build). The exact commit of each run was not recorded Deployed with the Vercel CLI (project not Git-connected), so the local working tree behind it is unverified |
| Backend | Render Free, Frankfurt, **a25374d** (per the SCRUM-145 Render Events evidence). Runtime code equals backend `main` (later commits add docs, tests and scripts only) |
| Database | Azure MySQL 8.4, Flyway V1–V9 (10 migrations, including V2.1), 20-product demo catalog; catalog records are **not VERIFIED**, so every assessment is `INCOMPLETE` |
| iOS device | iPhone 16 Pro Max, iOS 26.3, as reported by the tester, a physical device |
| Test host | Cloud container (Node 22, Playwright 1.63 with Chromium 1243) behind a TLS-inspecting proxy. Not a physical device |
| API routes used | Native: `https://pharmassist-backend-staging.onrender.com`. Web: the Vercel same-origin `/api` proxy with cookie session and CSRF |
| Accounts | Fresh synthetic accounts `e2e-<run>-<label>@example.test`, random passwords, TCKN values generated at run time from an artificial prefix and never recorded in full |
| Run type | **Warm** for the runs of section 3.1 and 3.2 (first request 317 ms native, 528 ms web); the tester's second API run labelled "cold" was also warm (552 ms). **One true cold run** (20 Dec, run `2026122016375d23`, started 16:37 UTC, i.e. 19:37 local time; run by the tester, output saved as `docs/evidence/scrum-151/e2e-api-native-cold.md`, which replaces the earlier warm run of the same name): first request **8561 ms** (`P00`, "treat as cold start"), then **30 PASS, 0 FAIL, 0 SKIP, 3 OBS** |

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
**30 PASS, 0 FAIL, 0 SKIP, 2 OBS** (run `…c402`, evidence `docs/evidence/scrum-151/e2e-api-web-warm.md`). This exercises the live cookie session, CSRF refresh after login and logout through the released web origin. (P-37c gap G6 asked for that at API level; the browser run below covers the UI.)

The table below summarizes both 3.1 (native) and 3.2 (web); `A01b` runs on native transport only (which is why native warm has 31 PASS vs web warm's 30 PASS).

| ID | Check | Result |
|---|---|---|
| J01, J01b | Register; duplicate refused (409) | Pass |
| J02, J02a | Login; `tcknRegistered=false` | Pass |
| A01, A01b | No session: 401 (both); made-up token `A01b`: 401 (native only) | Pass |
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

Rerun on the redeployed site, 20 Dec about 18:24 UTC, without `force: true`: **12 of 12 desktop tests pass** (screenshots in the folder below are from the earlier build that already contained client PR #29, taken before the PR #31 fix).

Screenshots are in `docs/evidence/scrum-151/`:
- `desktop-…` and `narrow-…`: registration (`J01`), TCKN status (`J03`), reload with saved allergy visible (`J05`), name search (`J06`), warning (`J10`), ingredient search (`J11`), and logout/login screen (`J12`).
- `desktop-…` only: account B without a warning (`I01`), no results (`N01`), failed search (`R01`), failed profile save (`R04`), failed risk assessment (`R05`), stale-version conflict (`S01UI-stale-conflict`), and refreshed server list (`S01UI-after-refresh`).

The full TCKN number is never shown in any screenshot; the synthetic e-mail address is.

### 3.4 Regression baseline
| Suite | Where | Result |
|---|---|---|
| Client: authentication 24, TCKN 11, health profile 28, medication API 12, medication details 10, product verification 28, professional preview 10 | cloud container, client `main` 2d8be34 | **123 pass, 0 fail**; `tsc --noEmit` and `expo lint` clean |
| Backend `./mvnw test`, `main` 167f8f1 | cloud container, no Docker daemon | 1354 run, 0 failures, **180 errors**. All 180 are database-gated classes (`AuthenticationFlowTest`, `TcknAcceptanceHttpTest`, `SchemaCompatibilityTest`, `ActiveAllergyReferenceCasesTest`, …) refused with "Unsafe test database" because no disposable MySQL fixture exists here. **Not a defect, and not a pass in the cloud.** The tester then ran the DB-backed suite locally (`scripts/verify-privilege-separation.ps1 -RunMaven -DataRepository …`) and reported no failures (totals not supplied); SCRUM-149 and SCRUM-150 report 1335 and 1354 tests with 0 failures on 6dd84cc and d4d93b1 |
| Staging smoke `scripts/smoke-staging.mjs` with the Vercel origin | cloud container | 38 PASS, **1 FAIL (S6a, TLS certificate for the hostname)**, 2 OBS. S6a fails because this container's proxy re-signs TLS, so it sees the proxy's certificate. Environment artifact; the tester's rerun locally reported 39 PASS, 2 OBS, no FAIL |

## 4. Timings (informative, warm, n = 10 per sample call except where the row says otherwise, no p95 claim)
| Call (median / max, ms) | Native → Render | Web → Vercel proxy → Render |
|---|---|---|
| Name search | 194 / 205 | 216 / 483 |
| Details | 378 / 420 | 438 / 701 |
| Assessment (confirmed, after `S01a` allergy removal; 0 warnings) | 772 / 918 | 762 / 968 |
| Assessment (single `J10` call with warning, n = 1) | 831 / 831 | 892 / 892 |
| Login (n = 3, includes Argon2id) | 1264 / 2392 | 2061 / 2895 |

These come from a cloud container in a different region than the users; they are not NFR evidence. The one cold run (8561 ms for the first request, the rest fast) is described in sections 5 and 6.

## 5. Findings
No blocking defect was found in the cases run. One cold-start timeout risk (mitigated by waking Render before the demo), one accessibility defect (`D-A11Y-1`, now fixed and verified), and observations for the team:
1. **Cold start is longer than the client timeout.** The true cold run took 8561 ms for the first request. The client gives up after 8000 ms, so the first request from the app after Render has slept will probably fail with the "server unreachable" message and succeed on retry (the same message that appeared on Android during the setup problem in section 11, from a different cause). Suggestions: wake the service before the demo; optionally raise the timeout for the first request, or retry once automatically. Not observed in the UI; the script waits up to 120 s.
2. **D-A11Y-1 (low to medium, web only; fixed): the whole Sağlık Profili screen was exposed as `aria-disabled="true"`.** `src/app/(app)/health-profile.tsx` wrapped the screen in a `TouchableWithoutFeedback` with `disabled={Platform.OS === 'web'}`; react-native-web renders that as `aria-disabled="true"` on a container that holds every field and button. Mouse users are unaffected, but assistive technology can announce the form as disabled, and Playwright's normal `click()` on "Ekle" waited forever (tests first used `force: true` for that one click; it was removed after the fix). Found while adding the UI allergy save. **Status: fixed in client PR #31 (Emirhan, branch `fix/health-profile-web-aria-disabled`, 4b03cb6), merged into client `main` as e6969e5 on 20 Dec 18:10 UTC, and confirmed on the deployed Vercel site on 20 Dec at about 18:21 UTC: no `aria-disabled` ancestor on the profile screen and "Ekle" is enabled. I also built the PR branch locally against staging first. Client PR #31 changes only the screen wrapper (25 lines added, 21 removed, one file).** Separate from client PR #31: client PR #29 (merged 20 Dec 14:30 UTC) rewrote the date-of-birth controls on web, iOS and Android (web birth date picker, native manual-input field), and also changed the welcome copy, the post-register login redirect, the login and home screens. Client PR #30 (14:38 UTC) changed medication entry and frequency selection (`ProfileListSection`). Both merged after the commit 2d8be34 that the Android run used (the iOS run's client commit was not recorded; section 9 asks for it, and it should be assumed to predate these PRs unless the tester confirms otherwise), so on the phones retest the date of birth (client PR #29) and adding or editing a medication (client PR #30).
3. **Registration success text.** My first runs saw "Hesabınız başarıyla oluşturuldu."; a later run saw "Hesabınız oluşturuldu. Şimdi giriş yapabilirsiniz." on the login screen. The test now accepts both. The newer text comes from client PR #29 (post-register login redirect, merged 20 Dec 14:30 UTC), so the Vercel site was redeployed between my first and later runs. The saved screenshots (`desktop-J01`, `narrow-J01`) already show the newer text, so they are from a build containing PR #29, not from 2d8be34. Re-check the Vercel production commit before the final run.
4. **Staging can only show `INCOMPLETE`.** The warning shows (verified in the UI), but a `COMPLETE` result and the no-match message cannot occur on staging because catalog records are unverified. Those paths have unit-test evidence only (client `productVerificationWorkflow`, backend `ActiveAllergyRulesTest`) and must be labelled that way in SCRUM-152.
5. **Vercel was deployed from a laptop** (CLI, no Git link). The commit label is trustworthy only as far as Emirhan's checkout was clean. Redeploys can change the build without a PR.
6. **Synthetic accounts on shared staging.** Each full script run creates 2 accounts (the tester's second run added 2) and every full Playwright run creates 8 more (journey on desktop and on narrow, plus iso-a, iso-b, res, stale, saveretry and riskretry on desktop; the 18:24 UTC desktop rerun alone made 7), so the total across the development runs is well above 20, each with a TCKN and some with an allergy. Script and Playwright accounts are all `e2e-<yyyymmddhhmm><hex>-<label>@example.test`; the script prints its addresses. **Accounts the tester registered by hand on iOS, Android and the web do not match that pattern** and must be listed separately for the clean-up. Clean-up needs the database owner: delete accounts with `email LIKE 'e2e-%@example.test'` (a TCKN-holding account cannot be deleted before its `patient_tckn` row, by the foreign key). **This clean-up has not been done.**
7. **Interrupted logout.** In an early version of my browser test, navigating to another URL right after clicking "Çıkış Yap", before the logout request finished, left the welcome screen showing "Önceki oturum kapatılamadı. Bağlantıyı kontrol edip çıkış işlemini tekrar deneyin…" with a retry link. That is the client's designed pending-logout state (the request was cancelled by my navigation), not a failure of a normal logout, so it is not logged as a defect. The test now waits for the logout request, asserts HTTP 204, asserts that the old session answers 401, and asserts that the banner is absent. Real users who close the tab mid-logout will see that banner once; the team may want to confirm this is acceptable for the demo.
8. Test-code mistakes found while reviewing this report and fixed: a fresh browser context per test (a first 401), unauthenticated N01/R01 specs, a search that was never submitted, a TCKN screenshot captured while the profile was still loading, a blank logout screenshot, and a `tsconfig` that lacked `@types/node`. None involved the application.

## 6. Not tested (explicit)
| Item | Why | Owner / next step |
|---|---|---|
| ~~iOS (Expo Go or dev build)~~ | **Done by the tester, reported as passed with no errors** on an **iPhone 16 Pro Max, iOS 26.3** (a physical device); screenshots and per-step notes not supplied | Not required: recorded as a tester-reported result |
| ~~Android emulator~~ | **Done by the tester, reported as all steps passed**; no screenshots, per-step results or timings were supplied | Not required: recorded as a tester-reported result |
| Phone retest of date of birth (client PR #29) and medication entry (client PR #30) | Both merged after the commit the Android run used (2d8be34); not exercised by the browser runs of the earlier build | Tester: on Android and iOS with the current `main`, set and save a date of birth and add and edit a medication (the section 9 checklist does not cover these) |
| Physical Android devices; further iOS devices and OS versions | Out of scope (no full device certification). One physical iPhone (16 Pro Max, iOS 26.3) was covered by the tester | Marked not tested for the demo |
| ~~Cold start (first request after 15 minutes idle)~~ | **Measured once by the tester on 20 Dec**: first request 8561 ms, run 30 PASS, 0 FAIL, 3 OBS (evidence file `docs/evidence/scrum-151/e2e-api-native-cold.md`, run `2026122016375d23`). The next auth calls were slower than warm too (register 2994 ms vs warm median 571 ms; login 3401 ms vs warm median 1264 ms in `e2e-api-native-warm.md`) while the service finished waking, whereas assessment (807 ms) was within warm range (831 ms in `…16f8`, warm medians 762–772 ms). Not repeated, so no distribution | None |
| R02, R03: timeout UI on a cold start; 429 and `Retry-After` in the UI | Not run | Not covered by section 9 (step 9 only times a cold search/assessment and does not assert the timeout UI or test 429); add separate manual steps if required |
| Stale risk assessment in the UI (allergy removed in a second session, then confirm in the first) | The profile-list conflict is now covered in the browser (S01-UI); the assessment following the server is proven at API level (`S01`) | Optional two-context case |
| S02: late assessment response for a product that was switched away | Covered by client unit tests (`productVerificationWorkflow`), not by a browser run | Optional Playwright case with a delayed route |
| Android/iOS rerun of the SCRUM-145 UI cases | Reuses the SCRUM-145 web evidence only | Optional |
| ~~Full backend suite on this build~~ | **Run locally by the tester: no failures, all passed** (reported, totals not supplied) | Add the totals line to this report if available |
| ~~Smoke TLS check S6a~~ | **Rerun locally by the tester: 39 PASS, 2 OBS, no FAIL** (reported) | None |

## 7. Regression and retest status
| Earlier defect or gap | Source | Status in this run |
|---|---|---|
| Credentialed CORS and `Vary` (staging smoke S9) | SCRUM-148 | Web journeys pass through the Vercel origin; the smoke run still reports S9b as an observation as before |
| S10 `/actuator` paths answer 401 not 404 (script drift) | SCRUM-148 | Smoke shows S10 passing |
| D1 phone-layout logout without a TCKN | SCRUM-149, fix in client PR #27 | **Retested on the Android emulator and the iPhone by the tester, reported passed** (checklist step 2); not separately evidenced. The browser runs did not cover this screen |
| D-A11Y-1 whole profile screen `aria-disabled` on web | Found in this ticket | **Fixed and verified: client PR #31 merged (e6969e5); on the deployed site (20 Dec about 18:21 UTC) no `aria-disabled` ancestor remains, and the 12 desktop tests pass there with a plain click (`force: true` removed in the tests).** The native date-of-birth field (client PR #29) and medication entry (client PR #30), neither of which is part of client PR #31, still need a manual retest on both phones |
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
node scripts/e2e-staging.mjs --transport native --client-commit 2d8be34 --backend-commit a25374d --report <file.md>   # add --run-type cold only after 20+ idle minutes
node scripts/e2e-staging.mjs --transport web --base-url https://pharmassist-web-staging.vercel.app --report <file.md>
# Browser journeys
cd e2e/web && npm install && npx playwright install chromium && npm test
WEB_BASE_URL=https://localhost:8443 WEB_IGNORE_HTTPS_ERRORS=1 npm test   # local auth proxy
```
Behind a proxy that Node does not honour, set `NODE_USE_ENV_PROXY=1` and `NODE_EXTRA_CA_CERTS`. For Playwright set `PW_PROXY` and `PW_CHROMIUM_PATH` if needed.

## 11. Notes from the Android setup (20 Dec)
The first Android attempts showed "Oturum doğrulanamadı…" and then "Sunucuya ulaşılamıyor". The cause was not the app: the terminal that started Expo still had `EXPO_PUBLIC_API_URL=https://localhost:8443` set from the local-proxy guide, which overrides `.env`, so the emulator called its own `localhost`. Removing the shell variable and restarting with `npx expo start -c` fixed it. Worth a line in `docs/local-auth-proxy.md`: unset the variable after use, and note that `.env.example` points at `localhost`, which cannot work from an emulator.

## 12. Related issues and links
| Issue / Link | Relationship | Status |
|---|---|---|
| [SCRUM-151](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-151) | This report (`P-37d`, plan S6-25) | In Review (`İNCELEMEDE`) |
| [SCRUM-137](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-137) | Blocks SCRUM-151 (`P-08d` Health Profile integration) | Done (`Tamam`) |
| [SCRUM-140](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-140) | Blocks SCRUM-151 (`P-40e` Web deployment & backend connectivity) | Done (`Tamam`) |
| [SCRUM-145](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-145) | Blocks SCRUM-151 (`P-37b` Drug-allergy assessment tests) | Done (`Tamam`) |
| [SCRUM-148](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-148) | Blocks SCRUM-151 (`P-40f` Staging smoke retest) | Done (`Tamam`) |
| [SCRUM-149](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-149) | Blocks SCRUM-151 (`P-37c` Auth test report; D1, G6) | Done (`Tamam`) |
| [SCRUM-150](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-150) | Blocks SCRUM-151 (TCKN validation & access tests) | Done (`Tamam`) |
| [SCRUM-121](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-121) | Relates to SCRUM-151 (`P-37a` Medication API tests) | Done (`Tamam`) |
| [SCRUM-147](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-147) | Blocked by SCRUM-151 (Demo scenario & walkthrough) | In Progress (`Devam Ediyor`) |
| [SCRUM-152](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-152) | Blocked by SCRUM-151 (Acceptance criteria & evidence summary) | In Review (`İNCELEMEDE`) |
| [SCRUM-86](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-86), [SCRUM-88](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-88), [SCRUM-89](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-89) | Related stories referenced in SCRUM-151 | Project Proposal |
| `D-A11Y-1` | No Jira key recorded; fixed in client PR #31 (`e6969e5`) | Fixed & verified |
