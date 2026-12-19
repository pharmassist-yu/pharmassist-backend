# SCRUM-148 / P-40f: staging smoke retest, before and after

Paste into `docs/testing/staging-smoke-retest-report.md` (or link from it). Evidence stays outside the repo in `evidence/scrum-148`.

## Summary
The medication API failure from SCRUM-123 is resolved on the released build. Retest on 19 Dec 2026 against `https://pharmassist-backend-staging.onrender.com`, Render revision `fc5a60f`, 10 Flyway migrations validated: **39 PASS, 0 FAIL, 1 OBS** in both runs (12:02:53 and 12:03:06 UTC). Allowed origin tested: `https://pharmassist-web-staging.vercel.app`. No unresolved blocker.
Limitations: both runs were warm (first healthy response 0.8 s and 0.4 s). No cold-start retest was done, so the cold start stays at the 13 Dec figure of 107.3 s. The manual Expo Go check (C1) and the Render startup-log check were not done.

## Before / after (rolled up per check id)
| ID | 13 Dec | 19 Dec | Change |
|---|---|---|---|
| S1 reachability / cold start | PASS (107.3 s cold) | PASS (0.4-0.8 s warm) | cold start not re-measured |
| S2 ping, S3 health, S4 DB connectivity | PASS | PASS | same |
| S5 HTTP refused or redirected, S6a/b TLS | PASS | PASS | same |
| S6c HSTS | OBS (absent) | OBS (`max-age=31536000; includeSubDomains`) | now present |
| S7 CORS allowed origin | PASS (`pharmassist.invalid`) | PASS (Vercel staging origin) | origin changed |
| S8 CORS denied | PASS (evil.example, localhost:8081) | PASS (+ `pharmassist.invalid` now rejected) | extra origin |
| S9 no wildcard | PASS | PASS | same |
| S10 actuator not exposed | PASS (404) | PASS (401) | Spring Security denyAll since SCRUM-132; script updated |
| S11 error bodies, S12 secret scan | PASS | PASS | same |
| M1 no query | FAIL (404) | PASS | fixed |
| M2 too-short / digits-only / invalid chars | FAIL | PASS | fixed |
| M3 bad filter / sortBy / repeated query | FAIL | PASS | fixed |
| M4 no match returns empty | FAIL | PASS | fixed |
| M5 invalid details id | FAIL | PASS | fixed |
| M6 unknown id returns 404 | FAIL | PASS | fixed |
| M7 real search hit (`parol`) | FAIL | PASS (first hit id 5; Aycan saw id 1 first, only ordering) | fixed |
| M8 details for the returned id | FAIL | PASS (id 5, `unverified` sources, clinical fields null) | fixed |
| M9 CORS on medication route | FAIL | PASS | fixed |

## Failures, owners and retest outcome
| Item | Owner | Outcome |
|---|---|---|
| Medication endpoints not deployed (SCRUM-128) | AycanKurt | Released as `fc5a60f`; M1-M9 pass |
| V3/V4 migrations on Azure (SCRUM-126) | AycanKurt | Applied (Azure now V9, 10 migrations validated) |
| No medication data on staging (SCRUM-127) | Ayfernaz Baygın | Seeded; `parol` returns hits (5 on 18 Dec per Aycan) |
| First retest attempt: S7 and M9 failed | Yanki | Cause: `--origin` left as the literal placeholder; passed once the real Vercel origin was used. Not a staging defect |
| HSTS absent (observation) | none | Present now |

Unresolved blockers: none. Open: cold-start retest, Expo Go check C1.
