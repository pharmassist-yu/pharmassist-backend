# SCRUM-151 e2e API journey 20261220125916f8

Transport **native**, base `https://pharmassist-backend-staging.onrender.com`, run type **warm**, started 2026-12-20T12:59:32.369Z.
Client commit: 2d8be34. Backend commit: a25374d.

PASS 31, FAIL 0, SKIP 0, OBS 2.

| ID | AC | Check | Status | HTTP | ms | Detail |
|---|---|---|---|---|---|---|
| P00 | AC2 | API reachable; first request timed | PASS | 200 | 317 | warm |
| J01 | AC1 | Register synthetic patient A | PASS | 201 | 497 | HTTP 201  |
| J01b | AC1 | Duplicate registration is refused | PASS | 409 | 1860 | HTTP 409 REGISTRATION_CONFLICT |
| J02 | AC1 | Login A | PASS | 200 | 1264 | HTTP 200, tcknRegistered=false |
| J02a | AC1 | Login response says TCKN not registered | PASS |  |  | tcknRegistered=false |
| A01 | AC3 | Profile without a session is refused | PASS | 401 | 142 | HTTP 401 |
| A01b | AC3 | Profile with a made-up token is refused | PASS | 401 | 263 | HTTP 401 |
| A02 | AC3 | Profile before TCKN is gated (403 TCKN_REQUIRED, no data) | PASS | 403 | 416 | HTTP 403 TCKN_REQUIRED |
| J03 | AC1 | Register TCKN 925******02 | PASS | 200 | 682 | HTTP 200  |
| J03a | AC1 | /me reports tcknRegistered=true and never returns the number | PASS | 200 | 456 | HTTP 200 |
| J06 | AC1 | Search by Turkish product name "parol" | PASS | 200 | 195 | HTTP 200, 5 item(s) |
| J06b | AC1 | Search is case-insensitive ("PAROL") | PASS | 200 | 182 | HTTP 200, 5 vs 5 |
| J06b | AC1 | Search is case-insensitive ("Parol") | PASS | 200 | 192 | HTTP 200, 5 vs 5 |
| J07 | AC1 | Search by active ingredient "parasetamol" | PASS | 200 | 482 | HTTP 200, 5 item(s) |
| J08 | AC1 | Details match the search row (id, ingredients) | PASS | 200 | 663 | HTTP 200, 1 ingredient(s) |
| N01 | AC2 | No results: 200 with an empty list | PASS | 200 | 196 | HTTP 200, total=0 |
| N02 | AC2 | Odd search inputs never cause a 5xx or a network error | PASS |  |  | statuses 400,400,400,400,400,400,400,400,200 |
| N03 | AC2 | Unknown id is 404, non-numeric id is 400 | PASS |  |  | HTTP 404/400 |
| J04 | AC1 | Add the product ingredient as an allergy | PASS | 201 | 650 | HTTP 201  |
| J05 | AC1 | Reload: a new session sees the saved allergy | PASS | 200 | 571 | HTTP 200, status=PRESENT |
| J09 | AC1 | Not confirmed: NOT_ASSESSED / NOT_CONFIRMED, nothing checked | PASS | 200 | 399 | HTTP 200 |
| J10 | AC1 | Confirmed: the known allergy produces a warning with notice (BLOCKER if missing) | PASS | 200 | 831 | HTTP 200, status=INCOMPLETE, warnings=1, sourceStatus=CURRENT_KUB, unavailable=PRODUCT_RECORD_NOT_VERIFIED |
| J10a | AC1 | Result is never COMPLETE/no-match while a warning exists | PASS |  |  | status=INCOMPLETE |
| J10b | AC1 | Assessment status on staging data | OBS |  |  | status=INCOMPLETE (staging records are unverified, so INCOMPLETE is expected) |
| I01 | AC2 | Account B starts with no allergy data of A | PASS | 200 | 537 | HTTP 200, status=NOT_RECORDED |
| I01a | AC2 | Same product for B: no warning from A's allergy, and no safety claim | PASS | 200 | 750 | status=INCOMPLETE, warnings=0, reasons=PRODUCT_RECORD_NOT_VERIFIED/ALLERGY_LIST_NOT_RECORDED |
| I01b | AC2 | B cannot take A's TCKN (409, no owner details) | PASS | 409 | 739 | HTTP 409 TCKN_REGISTRATION_CONFLICT |
| S01a | AC2 | Session 2 removes the allergy | PASS | 200 | 635 | HTTP 200  |
| S01 | AC2 | Session 1 assessment follows the server profile (warning gone, not cached) | PASS | 200 | 724 | status=INCOMPLETE, warnings=0 |
| S01b | AC2 | A write with the old list version is refused (412) | PASS | 412 | 597 | HTTP 412 PROFILE_VERSION_CONFLICT |
| J12 | AC1 | Logout A | PASS | 204 | 626 | HTTP 204 |
| J12a | AC1 | The logged-out session is refused (401) | PASS | 401 | 554 | HTTP 401 |
| I03 | AC2 | Logout of one session leaves A's other session valid | OBS | 200 | 438 | HTTP 200 (documented: logout deletes only the current session) |

## Timings (ms, informative; cold and warm runs are separate files)

| Call | n | median | max |
|---|---|---|---|
| register | 3 | 571 | 1860 |
| login | 3 | 1264 | 2392 |
| tckn | 1 | 682 | 682 |
| search-name | 1 | 195 | 195 |
| search-ingredient | 1 | 482 | 482 |
| details | 1 | 663 | 663 |
| profile-write | 1 | 650 | 650 |
| assess | 1 | 831 | 831 |
| warm-search | 10 | 194 | 205 |
| warm-details | 10 | 378 | 420 |
| warm-assess | 10 | 772 | 918 |
| logout | 1 | 626 | 626 |

## Synthetic accounts created on staging (to be cleaned up)

- e2e-20261220***@example.test
- e2e-20261220***@example.test
