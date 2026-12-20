# SCRUM-151 e2e journey 2026122016375d23  transport=native  base=https://pharmassist-backend-staging.onrender.com  run=cold
OBS  P00   API reachable; first request timed -- slow first request (8561 ms), treat as cold start (8561 ms)
PASS J01   Register synthetic patient A -- HTTP 201  (2994 ms)
PASS J01b  Duplicate registration is refused -- HTTP 409 REGISTRATION_CONFLICT (1498 ms)
PASS J02   Login A -- HTTP 200, tcknRegistered=false (3401 ms)
PASS J02a  Login response says TCKN not registered -- tcknRegistered=false
PASS A01   Profile without a session is refused -- HTTP 401 (98 ms)
PASS A01b  Profile with a made-up token is refused -- HTTP 401 (173 ms)
PASS A02   Profile before TCKN is gated (403 TCKN_REQUIRED, no data) -- HTTP 403 TCKN_REQUIRED (339 ms)
PASS J03   Register TCKN 992******06 -- HTTP 200  (888 ms)
PASS J03a  /me reports tcknRegistered=true and never returns the number -- HTTP 200 (442 ms)
PASS J06   Search by Turkish product name "parol" -- HTTP 200, 5 item(s) (658 ms)
PASS J06b  Search is case-insensitive ("PAROL") -- HTTP 200, 5 vs 5 (230 ms)
PASS J06b  Search is case-insensitive ("Parol") -- HTTP 200, 5 vs 5 (170 ms)
PASS J07   Search by active ingredient "parasetamol" -- HTTP 200, 5 item(s) (196 ms)
PASS J08   Details match the search row (id, ingredients) -- HTTP 200, 1 ingredient(s) (504 ms)
PASS N01   No results: 200 with an empty list -- HTTP 200, total=0 (195 ms)
PASS N02   Odd search inputs never cause a 5xx or a network error -- statuses 400,400,400,400,400,400,400,400,200
PASS N03   Unknown id is 404, non-numeric id is 400 -- HTTP 404/400
PASS J04   Add the product ingredient as an allergy -- HTTP 201  (687 ms)
PASS J05   Reload: a new session sees the saved allergy -- HTTP 200, status=PRESENT (673 ms)
PASS J09   Not confirmed: NOT_ASSESSED / NOT_CONFIRMED, nothing checked -- HTTP 200 (756 ms)
PASS J10   Confirmed: the known allergy produces a warning with notice (BLOCKER if missing) -- HTTP 200, status=INCOMPLETE, warnings=1, sourceStatus=CURRENT_KUB, unavailable=PRODUCT_RECORD_NOT_VERIFIED (807 ms)
PASS J10a  Result is never COMPLETE/no-match while a warning exists -- status=INCOMPLETE
OBS  J10b  Assessment status on staging data -- status=INCOMPLETE (staging records are unverified, so INCOMPLETE is expected)
PASS I01   Account B starts with no allergy data of A -- HTTP 200, status=NOT_RECORDED (477 ms)
PASS I01a  Same product for B: no warning from A's allergy, and no safety claim -- status=INCOMPLETE, warnings=0, reasons=PRODUCT_RECORD_NOT_VERIFIED|ALLERGY_LIST_NOT_RECORDED (651 ms)
PASS I01b  B cannot take A's TCKN (409, no owner details) -- HTTP 409 TCKN_REGISTRATION_CONFLICT (639 ms)
PASS S01a  Session 2 removes the allergy -- HTTP 200  (567 ms)
PASS S01   Session 1 assessment follows the server profile (warning gone, not cached) -- status=INCOMPLETE, warnings=0 (700 ms)
PASS S01b  A write with the old list version is refused (412) -- HTTP 412 PROFILE_VERSION_CONFLICT (482 ms)
PASS J12   Logout A -- HTTP 204 (536 ms)
PASS J12a  The logged-out session is refused (401) -- HTTP 401 (194 ms)
OBS  I03   Logout of one session leaves A's other session valid -- HTTP 200 (documented: logout deletes only the current session) (326 ms)

# SCRUM-151 e2e API journey 2026122016375d23

Transport **native**, base `https://pharmassist-backend-staging.onrender.com`, run type **cold**, started 2026-12-20T16:37:07.334Z.
Client commit: not recorded at run time (native API script). Backend commit: a25374d (deployed staging revision).

First request took 8561 ms, so the service was **cold** when the run started.

PASS 30, FAIL 0, SKIP 0, OBS 3.

| ID | AC | Check | Status | HTTP | ms | Detail |
|---|---|---|---|---|---|---|
| P00 | AC2 | API reachable; first request timed | OBS | 200 | 8561 | slow first request (8561 ms), treat as cold start |
| J01 | AC1 | Register synthetic patient A | PASS | 201 | 2994 | HTTP 201  |
| J01b | AC1 | Duplicate registration is refused | PASS | 409 | 1498 | HTTP 409 REGISTRATION_CONFLICT |
| J02 | AC1 | Login A | PASS | 200 | 3401 | HTTP 200, tcknRegistered=false |
| J02a | AC1 | Login response says TCKN not registered | PASS |  |  | tcknRegistered=false |
| A01 | AC3 | Profile without a session is refused | PASS | 401 | 98 | HTTP 401 |
| A01b | AC3 | Profile with a made-up token is refused | PASS | 401 | 173 | HTTP 401 |
| A02 | AC3 | Profile before TCKN is gated (403 TCKN_REQUIRED, no data) | PASS | 403 | 339 | HTTP 403 TCKN_REQUIRED |
| J03 | AC1 | Register TCKN 992******06 | PASS | 200 | 888 | HTTP 200  |
| J03a | AC1 | /me reports tcknRegistered=true and never returns the number | PASS | 200 | 442 | HTTP 200 |
| J06 | AC1 | Search by Turkish product name "parol" | PASS | 200 | 658 | HTTP 200, 5 item(s) |
| J06b | AC1 | Search is case-insensitive ("PAROL") | PASS | 200 | 230 | HTTP 200, 5 vs 5 |
| J06b | AC1 | Search is case-insensitive ("Parol") | PASS | 200 | 170 | HTTP 200, 5 vs 5 |
| J07 | AC1 | Search by active ingredient "parasetamol" | PASS | 200 | 196 | HTTP 200, 5 item(s) |
| J08 | AC1 | Details match the search row (id, ingredients) | PASS | 200 | 504 | HTTP 200, 1 ingredient(s) |
| N01 | AC2 | No results: 200 with an empty list | PASS | 200 | 195 | HTTP 200, total=0 |
| N02 | AC2 | Odd search inputs never cause a 5xx or a network error | PASS |  |  | statuses 400,400,400,400,400,400,400,400,200 |
| N03 | AC2 | Unknown id is 404, non-numeric id is 400 | PASS |  |  | HTTP 404/400 |
| J04 | AC1 | Add the product ingredient as an allergy | PASS | 201 | 687 | HTTP 201  |
| J05 | AC1 | Reload: a new session sees the saved allergy | PASS | 200 | 673 | HTTP 200, status=PRESENT |
| J09 | AC1 | Not confirmed: NOT_ASSESSED / NOT_CONFIRMED, nothing checked | PASS | 200 | 756 | HTTP 200 |
| J10 | AC1 | Confirmed: the known allergy produces a warning with notice (BLOCKER if missing) | PASS | 200 | 807 | HTTP 200, status=INCOMPLETE, warnings=1, sourceStatus=CURRENT_KUB, unavailable=PRODUCT_RECORD_NOT_VERIFIED |
| J10a | AC1 | Result is never COMPLETE/no-match while a warning exists | PASS |  |  | status=INCOMPLETE |
| J10b | AC1 | Assessment status on staging data | OBS |  |  | status=INCOMPLETE (staging records are unverified, so INCOMPLETE is expected) |
| I01 | AC2 | Account B starts with no allergy data of A | PASS | 200 | 477 | HTTP 200, status=NOT_RECORDED |
| I01a | AC2 | Same product for B: no warning from A's allergy, and no safety claim | PASS | 200 | 651 | status=INCOMPLETE, warnings=0, reasons=PRODUCT_RECORD_NOT_VERIFIED/ALLERGY_LIST_NOT_RECORDED |
| I01b | AC2 | B cannot take A's TCKN (409, no owner details) | PASS | 409 | 639 | HTTP 409 TCKN_REGISTRATION_CONFLICT |
| S01a | AC2 | Session 2 removes the allergy | PASS | 200 | 567 | HTTP 200  |
| S01 | AC2 | Session 1 assessment follows the server profile (warning gone, not cached) | PASS | 200 | 700 | status=INCOMPLETE, warnings=0 |
| S01b | AC2 | A write with the old list version is refused (412) | PASS | 412 | 482 | HTTP 412 PROFILE_VERSION_CONFLICT |
| J12 | AC1 | Logout A | PASS | 204 | 536 | HTTP 204 |
| J12a | AC1 | The logged-out session is refused (401) | PASS | 401 | 194 | HTTP 401 |
| I03 | AC2 | Logout of one session leaves A's other session valid | OBS | 200 | 326 | HTTP 200 (documented: logout deletes only the current session) |

## Timings (ms, informative; cold and warm runs are separate files)

| Call | n | median | max |
|---|---|---|---|
| register | 3 | 1498 | 2994 |
| login | 3 | 1574 | 3401 |
| tckn | 1 | 888 | 888 |
| search-name | 1 | 658 | 658 |
| search-ingredient | 1 | 196 | 196 |
| details | 1 | 504 | 504 |
| profile-write | 1 | 687 | 687 |
| assess | 1 | 807 | 807 |
| warm-search | 10 | 130 | 247 |
| warm-details | 10 | 323 | 576 |
| warm-assess | 10 | 700 | 1200 |
| logout | 1 | 536 | 536 |

## Synthetic accounts created on staging (to be cleaned up; all synthetic)

- e2e-2026122016375d23-a@example.test
- e2e-2026122016375d23-b@example.test
