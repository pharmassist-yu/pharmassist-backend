# PharmAssist - TCKN Registration (SCRUM-130)

## 1. Scope and traceability

- Jira: [SCRUM-130](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-130)
- Sprint 6: S6-03.
- SoW: FR-1.12 through FR-1.14, NFR-3.7, NFR-3.9.
- Related work: SCRUM-55, SCRUM-132, SCRUM-133.
- Frontend: SCRUM-136.
- Independent verification: SCRUM-150.

TCKN structure and checksums are validated locally.
Registration is unique, protected and immutable.
Profile access requires a registered identifier.

Checksum validation does not verify government identity
or ownership of an identifier.

Government verification, account reactivation, identifier
replacement, personnel search and profile CRUD are excluded.

Only artificial test fixtures may be used. A checksum-valid
fixture is not guaranteed to be unassigned in reality.

## 2. API contract

See [OpenAPI](openapi/authentication-api.yaml).

    PUT /api/v1/profile/tckn
    Content-Type: application/json

Request shape (placeholder only):

    {"tckn":"<11 ASCII digits>"}

Successful response: HTTP 200.

    {"tcknRegistered":true}

Only authenticated active PATIENT accounts may register.
The account ID is derived from the validated server session.

Exactly one string property named tckn is accepted.
Unknown or duplicate properties, trailing JSON values and
non-string values are rejected.

The identifier must contain eleven ASCII digits, start with
a non-zero digit and satisfy both checksum rules.

No trimming, normalization or numeric coercion is performed.
The request body limit is 4096 bytes.

Web clients use the current HTTPS session cookie and
X-CSRF-TOKEN. Refresh CSRF after login.

Native clients use X-Auth-Token without a CSRF token.
Do not combine native credentials with web cookies.

Login and GET /api/v1/auth/me return the persisted
tcknRegistered boolean for patients only.
Other roles omit this property.

Registration does not renew the session idle deadline.
Storage failure never produces a fabricated false status.

## 3. Error responses

| Status | Code |
|---|---|
| 400 | INVALID_REQUEST |
| 400 | INVALID_TCKN |
| 400 | MIXED_AUTH_TRANSPORT |
| 401 | UNAUTHENTICATED or SESSION_EXPIRED |
| 403 | FORBIDDEN or CSRF_INVALID |
| 403 | TCKN_REQUIRED on protected profile paths |
| 409 | TCKN_REGISTRATION_CONFLICT |
| 413 | PAYLOAD_TOO_LARGE |
| 415 | Framework unsupported media type |
| 429 | RATE_LIMITED with Retry-After |
| 500 | INTERNAL_ERROR |
| 503 | AUTH_UNAVAILABLE |

Conflicts reveal no owner, owner status or identifier.
Responses must not expose protected data or credentials.

## 4. Implementation components

| Component | Responsibility |
|---|---|
| TcknValidator | Structure and checksum validation |
| TcknCrypto | AES-256-GCM and HMAC-SHA256 |
| TcknKeyPolicy | Key validation and separation |
| TcknCryptoConfiguration | Runtime key configuration |
| TcknRepository | Transactional persistence |
| TcknRateLimitRepository | Persistent attempt accounting |
| TcknRateLimiter | Account-level rate limiting |
| TcknService | Atomic immutable registration |
| TcknController | Strict parsing and HTTP responses |
| PatientTcknGate | Profile registration prerequisite |

## 5. Database migration

V6__create_patient_tckn_schema.sql

Verified V6 checksum: -605039843.

V6 creates two InnoDB tables.

### patient_tckn

- account_id: primary key and foreign key to user_account.
- tckn_encrypted: 27-byte authenticated ciphertext.
- tckn_lookup_hash: unique 32-byte HMAC-SHA256 digest.
- encryption_nonce: 12-byte nonce.
- key_version: positive encryption key version.
- registered_at: registration timestamp.

No plaintext identifier column exists.

### tckn_rate_limit

- account_id: primary key and foreign key.
- window_started_at: rate limit window.
- attempt_count: admitted attempts.
- blocked_until: temporary block deadline.
- updated_at: last update timestamp.

V1 through V5 remain unchanged.
V7 is reserved for SCRUM-133 profile storage.

## 6. Cryptographic design

AES-256-GCM uses a random 96-bit nonce and a 128-bit
authentication tag. Eleven plaintext bytes produce
27 ciphertext bytes including the authentication tag.

Associated data binds ciphertext to the encryption context,
account ID and key version.

HMAC-SHA256 uses an independent secret and domain context.
A database unique index enforces atomic equality uniqueness.

The lookup digest is pseudonymized sensitive data,
not anonymous data.

No identifier retrieval or decryption API is exposed.

## 7. Runtime secrets

Required application variables:

- PHARMASSIST_TCKN_ENCRYPTION_KEY
- PHARMASSIST_TCKN_LOOKUP_HMAC_KEY
- PHARMASSIST_RATE_LIMIT_HMAC_KEY

Each TCKN key must be standard Base64 encoding of exactly
32 independently generated cryptographically random bytes.

Keys must be separate from each other and from the rate-limit
key. Generate independent keys for each environment.

Missing, invalid and reused keys fail startup.
The migration-only process does not require these keys.

Never commit or log secret values.

Keep the lookup key stable for all existing records.
Changing it without coordinated migration can invalidate
the uniqueness guarantee.

Key rotation and re-encryption are not implemented.
The key_version column alone does not implement rotation.

Any future rotation needs a reviewed migration that maintains
uniqueness and decryptability. Protect backed-up keys
separately from database backups.

## 8. Transactions

Rate limit accounting commits independently before validation
and registration. Failure does not refund an attempt.

The registration transaction locks the active patient
account, checks existing ownership and inserts protected data.

- Same account and identifier: idempotent success.
- Same account with different identifier: conflict.
- Different account with same identifier: conflict.
- Inactive owner: identifier remains reserved.

Concurrent uniqueness violations produce sanitized conflicts.

## 9. Rate limiting

Five structurally valid submissions per account are admitted
within fifteen minutes. The fifth starts a fifteen-minute block.

Further attempts receive 429 with Retry-After.

Successful registrations, invalid identifiers, conflicts and
idempotent repeats count toward the limit.

Malformed requests rejected before the service do not count.
The limit survives sessions, restarts and multiple instances.
Successful login does not reset the TCKN limit.

Residual risk: multiple accounts can distribute attempts.
Existing authentication IP limits provide partial protection,
but no separate TCKN-specific IP or global limit exists.

Generic conflicts do not eliminate enumeration risk.
Additional abuse controls must be evaluated before real-data
or public clinical deployment.

## 10. SCRUM-133 profile integration

PatientTcknGate runs after session validation and CSRF.

It protects /api/v1/profile and descendant paths.
The registration path and OPTIONS are excluded from this
prerequisite, not from normal authorization.

Unregistered patients receive 403 TCKN_REQUIRED.
Storage failures deny access.

Registered patients proceed to ordinary authorization.
The gate does not itself grant endpoint access.

SCRUM-133 must preserve the gate, explicitly authorize
implemented methods and paths, derive ownership from the
server session and enforce record-level ownership.

Test actual profile access before and after registration.

SCRUM-130 does not enable profile CRUD endpoints.
Personnel and administrator authorization remains separate.

## 11. Frontend integration

SCRUM-136 must:

- Route patients using persisted tcknRegistered.
- Submit TCKN as a string.
- Never persist identifiers in browser storage or AsyncStorage.
- Clear sensitive temporary form state after submission/logout.
- Handle invalid input, conflict and TCKN_REQUIRED.
- Respect Retry-After without automatic retry during a block.
- Refresh /me when current registration status is needed.
- Clear expired credentials according to the auth contract.

Frontend routing is not a security boundary.

## 12. Verification evidence

Local Docker verification on 2026-12-16:

- 861 Maven tests passed.
- Zero failures, errors or skipped tests.
- 83 privilege separation checks passed.
- Nine new real-database TCKN flow tests passed.
- MySQL 8.4 with verified TLS 1.3.
- Seven migration history entries through V6.
- 21 application tables plus Flyway history.
- 84 runtime DML privileges plus history SELECT.

Evidence: e2e-20261216-013614.

The subsequent OpenAPI update passed 164 targeted tests,
including all eleven contract tests.

The subsequent direct V5-to-V6 upgrade and full regression
verification passed on 2026-12-16:

- 863 Maven tests passed, with zero failures, errors or skips.
- 94 privilege and migration checks passed.
- All eleven direct V5-to-V6 checks passed.
- Existing accounts, password hashes, sessions, attributes,
  activity, rate limits and earlier migration rows were preserved.
- The existing authenticated session remained usable.
- V6 created empty TCKN tables.
- The migrator was locked again after migration.

Evidence: v5-to-v6-20261216-014956.

The upgrade fixture reproduces the populated V5 schema locally.
It does not execute the historical V5 application binary.

Evidence remains outside Git.

### Independent staging verification

The independent local Docker staging verification completed
on 2026-12-16 with all 32 checks passing.

- MySQL 8.4.13 with verified TLS 1.3.
- Seven Flyway migrations validated through V6.
- Cloud and local runtime images verified.
- Wrong hostname and untrusted CA rejected.
- Disabled TLS and conflicting TLS properties rejected.
- Non-root runtime and read-only application files verified.
- No generated secret found in inspected image metadata,
  application JAR or application logs.

The initial staging attempt failed during Linux shell
preparation. Windows CRLF normalization was added to the
verification script, and the retry passed.

Evidence: staging-retry-20261216-015716.

No cloud connection was made.

### Final post-review verification

The final source review identified a sub-millisecond rounding
issue in the shared Retry-After calculation. The calculation
now rounds the full Duration upward to whole seconds.

Boundary assertions and the targeted regression suite passed.

The final cloud and local Docker images were rebuilt and
verified on 2026-12-16 at 02:10 TRT (UTC+03:00).

| Verification | Result |
|---|---|
| Complete Maven clean verify | 863/863 |
| Failures, errors, skipped | 0 / 0 / 0 |
| Privilege and migration checks | 94/94 |
| Independent staging checks | 32/32 |
| OpenAPI contract tests | 11/11 |
| Direct V5-to-V6 checks | 11/11 |
| Database | MySQL 8.4.13 |
| Verified transport | TLS 1.3 |
| V6 checksum | -605039843 |

Base commit:
5e2d6e6443c844460050eb5d358e3b251ce81bda

Cloud image:
pharmassist-backend:scrum130-final-20261216-020457

Cloud image ID:
sha256:8f5ba36fae3780f12060e446771f532715a19db93726a45c18c66687cb964ad3

Local image:
pharmassist-backend:scrum130-final-local-20261216-020457

Local image ID:
sha256:d0188bf5fefba89d58ec03f980f86d90edd4ec145f43364298404c513387eea3

Evidence directory: final-20261216-020457.

The evidence directory and raw runtime logs remain outside Git.

These results establish local synthetic-data verification only.
Peer review, integrated profile acceptance and separately
authorized cloud deployment remain outstanding.

## 13. Outstanding acceptance

- Integrated SCRUM-133 profile authorization tests.
- Peer acceptance of the residual risks documented in section 14.
- Peer review and approved merge.

No SCRUM-130 Azure migration or Render deployment
has been performed.

Local tests do not establish legal compliance, clinical
readiness or official identity verification.


## 14. Residual security risks and release boundaries

### R1: Distributed registration abuse

The persistent per-account limit reduces repeated submissions
from one account. Existing authentication IP limits provide
additional but incomplete protection.

Multiple accounts can distribute TCKN attempts.
Generic conflicts still expose registration availability.

Before real-data deployment, introduce and test appropriate
cross-account abuse controls, including trusted-source IP
limits, monitoring and distributed abuse detection.

Do not trust arbitrary forwarded IP headers.

### R2: Lookup key continuity

Startup validates key format and separation, not compatibility
with every previously stored lookup digest.

Replacing the lookup key with a different valid key can
invalidate equality checks and uniqueness guarantees.

Before real-data deployment, implement a fail-closed
key-continuity mechanism and a reviewed rotation procedure.

Do not regenerate keys on restart or redeployment.
Preserve keys securely for the lifetime of their associated data.

### R3: Identity ownership

Checksum validation does not prove that an identifier belongs
to the authenticated person.

A valid identifier can be submitted by someone other than
its actual owner.

The academic demonstration must use artificial fixtures.
Real identity verification requires a separate authorized
verification mechanism and product decision.

### R4: Logging and sensitive data

Do not enable request-body logging, JDBC bind-value logging,
HTTP payload tracing or analytics that capture identifiers.

Review application, proxy, error-reporting and infrastructure
logging before any real-data deployment.

Encrypted records, lookup digests and backups remain sensitive.

### R5: Integrated profile authorization

SCRUM-130 verifies the registration prerequisite and
deny-by-default behavior.

SCRUM-133 must independently enforce authenticated ownership,
explicit endpoint authorization and actual profile access tests.

Passing the TCKN gate alone does not grant profile access.

### Release boundary

Local synthetic-data verification is not approval for clinical
deployment or processing real personal identifiers.

The residual risks require peer review. Real-data deployment
remains blocked pending appropriate identity verification,
abuse protection, key lifecycle controls and integrated
authorization verification.

No Azure migration or Render deployment is authorized by
this document.
