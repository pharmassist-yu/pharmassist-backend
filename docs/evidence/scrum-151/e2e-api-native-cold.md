# SCRUM-151 e2e journey 202612201343cee2  transport=native  base=https://pharmassist-backend-staging.onrender.com  run=cold
PASS P00   API reachable; first request timed -- warm (552 ms)
PASS J01   Register synthetic patient A -- HTTP 201  (589 ms)
PASS J01b  Duplicate registration is refused -- HTTP 409 REGISTRATION_CONFLICT (400 ms)
PASS J02   Login A -- HTTP 200, tcknRegistered=false (1220 ms)
PASS J02a  Login response says TCKN not registered -- tcknRegistered=false
PASS A01   Profile without a session is refused -- HTTP 401 (75 ms)
PASS A01b  Profile with a made-up token is refused -- HTTP 401 (185 ms)
PASS A02   Profile before TCKN is gated (403 TCKN_REQUIRED, no data) -- HTTP 403 TCKN_REQUIRED (338 ms)
PASS J03   Register TCKN 943******78 -- HTTP 200  (634 ms)
PASS J03a  /me reports tcknRegistered=true and never returns the number -- HTTP 200 (339 ms)
PASS J06   Search by Turkish product name "parol" -- HTTP 200, 5 item(s) (159 ms)
PASS J06b  Search is case-insensitive ("PAROL") -- HTTP 200, 5 vs 5 (127 ms)
PASS J06b  Search is case-insensitive ("Parol") -- HTTP 200, 5 vs 5 (102 ms)
PASS J07   Search by active ingredient "parasetamol" -- HTTP 200, 5 item(s) (128 ms)
PASS J08   Details match the search row (id, ingredients) -- HTTP 200, 1 ingredient(s) (404 ms)
PASS N01   No results: 200 with an empty list -- HTTP 200, total=0 (99 ms)
PASS N02   Odd search inputs never cause a 5xx or a network error -- statuses 400,400,400,400,400,400,400,400,200
PASS N03   Unknown id is 404, non-numeric id is 400 -- HTTP 404/400
PASS J04   Add the product ingredient as an allergy -- HTTP 201  (544 ms)
PASS J05   Reload: a new session sees the saved allergy -- HTTP 200, status=PRESENT (458 ms)
PASS J09   Not confirmed: NOT_ASSESSED / NOT_CONFIRMED, nothing checked -- HTTP 200 (309 ms)
PASS J10   Confirmed: the known allergy produces a warning with notice (BLOCKER if missing) -- HTTP 200, status=INCOMPLETE, warnings=1, sourceStatus=CURRENT_KUB, unavailable=PRODUCT_RECORD_NOT_VERIFIED (717 ms)
PASS J10a  Result is never COMPLETE/no-match while a warning exists -- status=INCOMPLETE
OBS  J10b  Assessment status on staging data -- status=INCOMPLETE (staging records are unverified, so INCOMPLETE is expected)
PASS I01   Account B starts with no allergy data of A -- HTTP 200, status=NOT_RECORDED (437 ms)
PASS I01a  Same product for B: no warning from A's allergy, and no safety claim -- status=INCOMPLETE, warnings=0, reasons=PRODUCT_RECORD_NOT_VERIFIED|ALLERGY_LIST_NOT_RECORDED (634 ms)
PASS I01b  B cannot take A's TCKN (409, no owner details) -- HTTP 409 TCKN_REGISTRATION_CONFLICT (567 ms)
PASS S01a  Session 2 removes the allergy -- HTTP 200  (503 ms)
PASS S01   Session 1 assessment follows the server profile (warning gone, not cached) -- status=INCOMPLETE, warnings=0 (642 ms)
PASS S01b  A write with the old list version is refused (412) -- HTTP 412 PROFILE_VERSION_CONFLICT (488 ms)
PASS J12   Logout A -- HTTP 204 (475 ms)
PASS J12a  The logged-out session is refused (401) -- HTTP 401 (161 ms)
OBS  I03   Logout of one session leaves A's other session valid -- HTTP 200 (documented: logout deletes only the current session) (362 ms)

# SCRUM-151 e2e API journey 202612201343cee2

Transport **native**, base `https://pharmassist-backend-staging.onrender.com`, run type **cold**, started 2026-12-20T13:43:02.482Z.
Client commit: to fill in. Backend commit: to fill in.

PASS 31, FAIL 0, SKIP 0, OBS 2.

| ID | AC | Check | Status | HTTP | ms | Detail |
|---|---|---|---|---|---|---|
| P00 | AC2 | API reachable; first request timed | PASS | 200 | 552 | warm |
| J01 | AC1 | Register synthetic patient A | PASS | 201 | 589 | HTTP 201  |
| J01b | AC1 | Duplicate registration is refused | PASS | 409 | 400 | HTTP 409 REGISTRATION_CONFLICT |
| J02 | AC1 | Login A | PASS | 200 | 1220 | HTTP 200, tcknRegistered=false |
| J02a | AC1 | Login response says TCKN not registered | PASS |  |  | tcknRegistered=false |
| A01 | AC3 | Profile without a session is refused | PASS | 401 | 75 | HTTP 401 |
| A01b | AC3 | Profile with a made-up token is refused | PASS | 401 | 185 | HTTP 401 |
| A02 | AC3 | Profile before TCKN is gated (403 TCKN_REQUIRED, no data) | PASS | 403 | 338 | HTTP 403 TCKN_REQUIRED |
| J03 | AC1 | Register TCKN 943******78 | PASS | 200 | 634 | HTTP 200  |
| J03a | AC1 | /me reports tcknRegistered=true and never returns the number | PASS | 200 | 339 | HTTP 200 |
| J06 | AC1 | Search by Turkish product name "parol" | PASS | 200 | 159 | HTTP 200, 5 item(s) |
| J06b | AC1 | Search is case-insensitive ("PAROL") | PASS | 200 | 127 | HTTP 200, 5 vs 5 |
| J06b | AC1 | Search is case-insensitive ("Parol") | PASS | 200 | 102 | HTTP 200, 5 vs 5 |
| J07 | AC1 | Search by active ingredient "parasetamol" | PASS | 200 | 128 | HTTP 200, 5 item(s) |
| J08 | AC1 | Details match the search row (id, ingredients) | PASS | 200 | 404 | HTTP 200, 1 ingredient(s) |
| N01 | AC2 | No results: 200 with an empty list | PASS | 200 | 99 | HTTP 200, total=0 |
| N02 | AC2 | Odd search inputs never cause a 5xx or a network error | PASS |  |  | statuses 400,400,400,400,400,400,400,400,200 |
| N03 | AC2 | Unknown id is 404, non-numeric id is 400 | PASS |  |  | HTTP 404/400 |
| J04 | AC1 | Add the product ingredient as an allergy | PASS | 201 | 544 | HTTP 201  |
| J05 | AC1 | Reload: a new session sees the saved allergy | PASS | 200 | 458 | HTTP 200, status=PRESENT |
| J09 | AC1 | Not confirmed: NOT_ASSESSED / NOT_CONFIRMED, nothing checked | PASS | 200 | 309 | HTTP 200 |
| J10 | AC1 | Confirmed: the known allergy produces a warning with notice (BLOCKER if missing) | PASS | 200 | 717 | HTTP 200, status=INCOMPLETE, warnings=1, sourceStatus=CURRENT_KUB, unavailable=PRODUCT_RECORD_NOT_VERIFIED |
| J10a | AC1 | Result is never COMPLETE/no-match while a warning exists | PASS |  |  | status=INCOMPLETE |
| J10b | AC1 | Assessment status on staging data | OBS |  |  | status=INCOMPLETE (staging records are unverified, so INCOMPLETE is expected) |
| I01 | AC2 | Account B starts with no allergy data of A | PASS | 200 | 437 | HTTP 200, status=NOT_RECORDED |
| I01a | AC2 | Same product for B: no warning from A's allergy, and no safety claim | PASS | 200 | 634 | status=INCOMPLETE, warnings=0, reasons=PRODUCT_RECORD_NOT_VERIFIED/ALLERGY_LIST_NOT_RECORDED |
| I01b | AC2 | B cannot take A's TCKN (409, no owner details) | PASS | 409 | 567 | HTTP 409 TCKN_REGISTRATION_CONFLICT |
| S01a | AC2 | Session 2 removes the allergy | PASS | 200 | 503 | HTTP 200  |
| S01 | AC2 | Session 1 assessment follows the server profile (warning gone, not cached) | PASS | 200 | 642 | status=INCOMPLETE, warnings=0 |
| S01b | AC2 | A write with the old list version is refused (412) | PASS | 412 | 488 | HTTP 412 PROFILE_VERSION_CONFLICT |
| J12 | AC1 | Logout A | PASS | 204 | 475 | HTTP 204 |
| J12a | AC1 | The logged-out session is refused (401) | PASS | 401 | 161 | HTTP 401 |
| I03 | AC2 | Logout of one session leaves A's other session valid | OBS | 200 | 362 | HTTP 200 (documented: logout deletes only the current session) |

## Timings (ms, informative; cold and warm runs are separate files)

| Call | n | median | max |
|---|---|---|---|
| register | 3 | 589 | 786 |
| login | 3 | 1220 | 1615 |
| tckn | 1 | 634 | 634 |
| search-name | 1 | 159 | 159 |
| search-ingredient | 1 | 128 | 128 |
| details | 1 | 404 | 404 |
| profile-write | 1 | 544 | 544 |
| assess | 1 | 717 | 717 |
| warm-search | 10 | 120 | 148 |
| warm-details | 10 | 294 | 411 |
| warm-assess | 10 | 650 | 764 |
| logout | 1 | 475 | 475 |

## Synthetic accounts created on staging (to be cleaned up; all synthetic)

- e2e-202612201343cee2-a@example.test
- e2e-202612201343cee2-b@example.test