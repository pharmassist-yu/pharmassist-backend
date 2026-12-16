# PharmAssist — Authentication API (SCRUM-132)

**Issue:** SCRUM-132 (patient registration, login and logout API) · **Design:** [authentication.md](authentication.md) (SCRUM-105)
**Status:** Implemented on the feature branch and verified against disposable local MySQL 8.4 only. Not deployed.

This is the client contract for authentication and TCKN registration. Example values are synthetic.
The machine-readable OpenAPI 3.1 specification is [openapi/authentication-api.yaml](openapi/authentication-api.yaml).

## 1. Endpoints

Authentication base path: `/api/v1/auth`. TCKN registration: `/api/v1/profile/tckn`. JSON over HTTPS. Request bodies must be `Content-Type: application/json`. The
session credential is never returned in a JSON body.

Every authentication `POST` and TCKN registration `PUT` body is limited to 4096 bytes. A larger body, or a larger declared `Content-Length`, answers
`413 PAYLOAD_TOO_LARGE` before any session, CSRF check, rate limit or JSON parsing; it is not counted
against any limit. The largest valid registration, even fully JSON-escaped, is about 3 KB.

`POST /register`, `POST /login` and TCKN registration answer `415 Unsupported Media Type` when `Content-Type` is missing or
not `application/json` (a `charset` parameter is allowed). Spring MVC raises it after the transport,
body-size and CSRF checks and before the controller, so nothing is counted, created or stored; a web
request without a valid CSRF token gets `403 CSRF_INVALID` first. The response carries
`Accept: application/json` and Spring Boot's default error body
`{"timestamp": "...", "status": 415, "error": "Unsupported Media Type", "path": "..."}`, not the `code`
shape below. `POST /logout` and `POST /activity` take no body and ignore `Content-Type`.

| Method / path | Request | Success | Access |
|---|---|---|---|
| `POST /register` | `fullName`, `email`, `password`; no other field | `201` `{"message": "..."}`; no session is created | Public, rate limited |
| `POST /login` | `email`, `password`; no other field | `200` `{"userId", "fullName", "role", "tcknRegistered"}` and the credential (see §2) | Public, rate limited |
| `POST /logout` | No body | `204`; the current session is deleted and the credential expired | Authenticated |
| `GET /me` | — | `200` `{"userId", "fullName", "email", "role", "tcknRegistered"}` | Authenticated; does **not** renew the idle deadline |
| `POST /activity` | No body | `204`; the idle deadline restarts from server time | Authenticated |
| `GET /csrf` | — | `200` `{"headerName": "X-CSRF-TOKEN", "token": "..."}` | Public (web only; native gets `400 CSRF_NOT_APPLICABLE`); creating an anonymous session is rate limited; does **not** renew the idle deadline |

- `userId` is the account ID as a decimal string, as in the medication APIs.
- `role` is `PATIENT`, `HEALTHCARE_PERSONNEL` or `ADMIN`. Public registration always creates `PATIENT`;
  a request with a `role` field (or any other unknown field) is rejected with `400 INVALID_REQUEST`.
- `tcknRegistered` is present for patients only. It reflects the persisted TCKN registration state of the authenticated account.
- Every response carries `Cache-Control: no-store`.
- Unlisted paths remain denied by default. Existing medication endpoints, `/api/ping` and `/actuator/health` remain public. Patient profile paths additionally require TCKN registration.

## 2. Credential transports

A request uses exactly one transport. A request that mixes them is rejected with
`400 MIXED_AUTH_TRANSPORT` before any session is read.

### Native (React Native / Expo)

| Step | Request | Response |
|---|---|---|
| Login | `POST /login` with `X-Auth-Transport: native` | Session ID in the `X-Auth-Token` response header |
| Register | `POST /register` with `X-Auth-Transport: native` | No credential |
| Authenticated calls | `X-Auth-Token: <session ID>` | — |
| Logout or expiry | — | `X-Auth-Token` is returned empty; delete the stored token |

- Store the token only in Expo SecureStore; never in AsyncStorage, logs or URLs. Clear it on logout and
  on every `401`.
- Native requests need no CSRF token: they carry no cookie, and a browser can only add these headers to a
  cross-origin request after a CORS preflight that only the configured origins pass.
- Do not call `GET /csrf`: a native request to it answers `400 CSRF_NOT_APPLICABLE`, and no session is
  read, created or returned.
- Rejected with `400 MIXED_AUTH_TRANSPORT`: a native header together with the session cookie, a blank or
  repeated `X-Auth-Token`, or an `X-Auth-Transport` value other than `native` (case-sensitive).

### Web (browser)

The session cookie is `__Host-pharmassist_session`: `HttpOnly; Secure; SameSite=Strict; Path=/`, with no
`Domain` and no `Max-Age` (a browser-session cookie). JavaScript can never read the session ID.

1. `GET /csrf` → keep `token`. Without a session this creates an anonymous session cookie, counted
   against the anonymous-session limit (§5); with a session cookie the existing session is reused and
   nothing is counted. Call it once per page load and reuse the cookie; do not call it before every
   request.
2. `POST /register` or `POST /login` with header `X-CSRF-TOKEN: <token>`.
3. Login always starts a **new** session: the anonymous session, its cookie value and its CSRF token are
   deleted. Call `GET /csrf` again before the next state-changing request.
4. `POST /activity`, `POST /logout` and TCKN registration need the current token.
5. After logout the cookie is expired (`Max-Age=0`); call `GET /csrf` again before logging in.

A missing or stale token answers `403 CSRF_INVALID`; fetch a new token and retry once. A rejected
request without a session cookie creates no session. Web
authentication requires a single public HTTPS origin, or same-site subdomains, as described in
[authentication.md](authentication.md) §2 (OD-02); separate `onrender.com` hosts are cross-site.

## 3. Sessions and the idle deadline

- **Idle deadline:** 30 minutes after the last server-accepted qualifying activity, measured with server
  UTC time. A session idle for 29:59 is valid; at 30:00 it is deleted and the request answers
  `401 SESSION_EXPIRED`.
- **Qualifying activity:** only login and `POST /activity`. `GET /me`, `GET /csrf` and any polling or
  background request never renew the deadline.
- **Client rule:** send `POST /activity` on user input in a visible foreground app, immediately for the
  first event and then at most once per 60 seconds; never on a timer.
- **Renewal:** one atomic database statement renews only a session that is still inside its deadline
  and belongs to an active account; it never moves the deadline backwards. An expired session cannot be
  renewed.
- **Every authenticated request** re-reads the session's account: the session must still exist, the
  account must be active and its role unchanged. Otherwise the session is deleted and the request
  answers `401` (public endpoints continue anonymously).
- **Logout** deletes only the current session. Logging in on another device creates an additional
  session; account-wide revocation follows with account closure.

## 4. Passwords and errors

- 15–128 Unicode code points after NFC normalization, spaces and Turkish letters allowed, no composition
  rules. Passwords are never trimmed or truncated.
- A bundled blocklist ([password-blocklist.txt](../src/main/resources/auth/password-blocklist.txt)) is
  compared case-insensitively. A single repeated character and the account's own email are also
  rejected. Plaintext passwords are never sent to any external service.
- The email is trimmed, NFC-normalized and lowercased; ASCII addresses up to 254 characters.
- Login checks presence only (`400 INVALID_REQUEST` for a blank email or an empty password; a
  whitespace-only password is accepted). An email that is not a valid address or a password over 128
  code points answers `401 INVALID_CREDENTIALS` and is counted against the login limits.
- Argon2id (`Argon2PasswordEncoder`, Bouncy Castle): 19,456 KiB, 2 iterations, parallelism 1, 16-byte
  random salt, 32-byte hash. Only the encoded hash is stored.

Errors have the shape `{"code": "...", "message": "<Turkish>", "field": "<name or null>"}`.

| Status | Codes |
|---|---|
| 400 | `INVALID_REQUEST`, `INVALID_TCKN`, `INVALID_FULL_NAME`, `INVALID_EMAIL`, `PASSWORD_LENGTH`, `PASSWORD_TOO_COMMON`, `MIXED_AUTH_TRANSPORT`, `CSRF_NOT_APPLICABLE` (native `GET /csrf`) |
| 401 | `INVALID_CREDENTIALS` (identical for unknown email, wrong password and inactive account), `UNAUTHENTICATED`, `SESSION_EXPIRED` |
| 403 | `FORBIDDEN`, `CSRF_INVALID`, `TCKN_REQUIRED` |
| 409 | `REGISTRATION_CONFLICT`, `TCKN_REGISTRATION_CONFLICT` (no account details) |
| 413 | `PAYLOAD_TOO_LARGE` (body over 4096 bytes on authentication POSTs and TCKN registration PUT) |
| 415 | No code: Spring Boot's default error body (non-JSON `Content-Type` on `/register`, `/login` or TCKN registration, see §1) |
| 429 | `RATE_LIMITED`, with `Retry-After` in seconds |
| 500 / 503 | `INTERNAL_ERROR` / `AUTH_UNAVAILABLE`; no stack trace, SQL or secret |

## 5. Rate limits

Limits are stored in `auth_rate_limit` and survive restarts and multiple instances. They are checked
before any Argon2id work. Subjects are HMAC-SHA256 values keyed by `PHARMASSIST_RATE_LIMIT_HMAC_KEY`; no
raw email or IP address is stored. Each attempt is counted under a row lock, so concurrent requests
cannot pass a limit together.

| Scope | Counts | Limit | Effect |
|---|---|---|---|
| Account (normalized email) | Login attempts; a successful login deletes the count | 5 per 15 minutes | 15-minute block, also for the correct password |
| Client IP | Login attempts across all accounts; a successful login gives back its own attempt | 20 per 15 minutes | 15-minute block for that IP |
| Client IP | Registration attempts, successful or not | 10 per 15 minutes | 15-minute block for that IP |
| Client IP | New anonymous web sessions (`GET /csrf` without a session) | 30 per 15 minutes | 15-minute block for that IP; requests that already have a session are not affected |

- Login attempts are counted when they reach the limit check, before the password is verified, so
  only unsuccessful and still-running attempts accumulate. Unknown emails, and emails that are not a
  valid address, are limited exactly like existing accounts. There is no permanent lockout.
- A block starts when a failure uses up the window. Attempts during a block answer `429` and are not
  counted. Requests refused before the relevant rate-limit check are not counted. TCKN has a separate limiter.
- Sessions are created only by a successful login and by `GET /csrf` without a session. A request
  refused by the anonymous-session limit writes no session row. Web POSTs without a session cookie,
  including ones rejected with `403 CSRF_INVALID`, never create a session.
- IPv6 clients are limited per /64 prefix.
- `Retry-After` gives the whole seconds until the block ends.

### Client IP behind Render

Render does not document how it forwards client addresses. Community evidence (a Render staff
comment, a public header test and a third-party write-up) shows:

- Render's edge (Cloudflare) **appends** to a client-supplied `X-Forwarded-For`, so its entries can be
  forged. The backend never reads `X-Forwarded-For` or `Forwarded`, and they cannot be configured.
- The edge **overwrites** `True-Client-IP` with the real client address. A request with a forged
  `CF-Connecting-IP` is rejected by Cloudflare (error 1000).

The client IP comes from `PHARMASSIST_CLIENT_IP_HEADER`:

- **Empty (the default):** the TCP peer address is used. On Render that is the internal proxy, so the IP
  limits act as one shared bucket for everyone. This is stricter, never weaker, but then 30 new web
  sessions per 15 minutes are shared by all browsers, so public web use needs the header below.
- **`True-Client-IP` (recommended for Render):** set it only after the check below has passed on the
  deployed service.
- **`CF-Connecting-IP`:** the only other accepted value.

A header value is used only if it appears exactly once and is a single IP literal. Otherwise the peer
address is used.

**Check before enabling (deployment-time):**

1. Send login requests with forged `True-Client-IP`, `CF-Connecting-IP` and `X-Forwarded-For` values.
2. Confirm that the value reaching the service is the real client address.
3. Confirm that the service is not reachable except through Render's edge.

## 6. Approved implementation decisions

| Decision | Choice |
|---|---|
| Native pre-login marker | `X-Auth-Transport: native` on login/register; `X-Auth-Token` afterwards |
| Web session cookie | `__Host-pharmassist_session` |
| IP limits | 20 failed logins, 10 registrations and 30 new anonymous web sessions per IP per 15 minutes |
| `tcknRegistered` | Current persisted registration state; omitted for non-patient roles |
| Storage outage | `503 AUTH_UNAVAILABLE`, as in the medication APIs |
| Client IP | TCP peer by default; `True-Client-IP` on Render after the check in §5 |

## 7. Configuration

| Variable | Purpose |
|---|---|
| `PHARMASSIST_RATE_LIMIT_HMAC_KEY` | Required by the backend in every profile, local included: standard Base64 of at least 32 random bytes, unique per environment. The `.env.example` placeholder is rejected. The migration job does not use it |
| `PHARMASSIST_CLIENT_IP_HEADER` | Optional; see §5 |

Session settings (`spring.session.*`) are fixed in `application.properties`; Spring Session's own
30-minute timeout is only a cleanup backstop for the idle deadline.


## 8. TCKN registration (SCRUM-130)

PUT /api/v1/profile/tckn accepts exactly one string property,
tckn, and returns HTTP 200 with tcknRegistered true.

Web requires current CSRF protection.
Native requires X-Auth-Token.

Five admitted submissions per account are allowed in
fifteen minutes. The fifth starts a fifteen-minute block.

See [TCKN registration](tckn-registration.md) for the
complete security, configuration and integration contract.

Required additional runtime secrets:

- PHARMASSIST_TCKN_ENCRYPTION_KEY
- PHARMASSIST_TCKN_LOOKUP_HMAC_KEY
