# PharmAssist – Backend
Spring Boot (Java) REST API for the PharmAssist application.

## Prerequisites

- Git, JDK 21, and Docker with the Docker engine running.
- The repository includes the Maven Wrapper, which downloads Maven on first use.

## Local setup

```sh
git clone https://github.com/pharmassist-yu/pharmassist-backend.git
cd pharmassist-backend
java -version
docker info
```

Confirm that Java reports version 21 and Docker can reach its engine.

## Local database (MySQL 8)

The backend uses a real MySQL 8 database in all environments, including tests.
The SCRUM-114 target is **MySQL 8.4 LTS**, validated locally as described under Tests below.
The existing **MySQL 8.0** development fallback remains supported; do not replace or remove its
containers, networks, volumes or data. For that existing local setup, run MySQL on port **3307**:

```sh
docker run -d --name pharmassist-mysql -e MYSQL_ROOT_PASSWORD='change-root-password' -e MYSQL_DATABASE=pharmassist -e MYSQL_USER=pharmassist -e MYSQL_PASSWORD='change-app-password' -p 127.0.0.1:3307:3306 mysql:8.0
```

Replace both example passwords before running the command. Use the application password again in
`.env` below. If the container already exists, use `docker start pharmassist-mysql` with its existing
credentials. Check `docker logs pharmassist-mysql` and wait until MySQL is ready for connections on
port 3306 before starting the backend.

## Environment variables

| Variable | Local/default profile | Staging profile |
|---|---|---|
| `DB_URL` | `jdbc:mysql://localhost:3307/pharmassist` | Required MySQL JDBC URL; explicit `sslMode=VERIFY_IDENTITY`; no credentials or truststore password in the URL |
| `DB_USERNAME` | `pharmassist` | Cloud backend: exactly `pharmassist_app`; separate cloud migration process: exactly `pharmassist_migrator`. Other direct staging use accepts 1–32 ASCII account characters |
| `DB_PASSWORD` | Required | Required, nonblank password from runtime secrets |
| `PHARMASSIST_CORS_ALLOWED_ORIGINS` | `http://localhost:8081,http://localhost:19006` | Required, comma-separated exact HTTP(S) origins for `/api/**`; wildcards, `null`, paths, userinfo, query strings, fragments and empty entries rejected |
| `DB_TRUSTSTORE_URL` | Not used by local defaults | Required absolute `file:` URL for the mounted truststore, e.g. `file:/run/secrets/mysql-truststore.p12` |
| `DB_TRUSTSTORE_PASSWORD` | Not used by local defaults | Required truststore password from runtime secrets |
| `DB_TRUSTSTORE_TYPE` | Not used by local defaults | `PKCS12` (default and only accepted format) |
| `PHARMASSIST_RATE_LIMIT_HMAC_KEY` | Required to start the backend (the placeholder in `.env.example` is rejected); generate a local key and never commit a real one | Required for the backend (not the migration job): standard Base64 of at least 32 bytes from a secure random source (e.g. `openssl rand -base64 32`), unique per environment, from runtime secrets. Never logged |
| `PHARMASSIST_TCKN_ENCRYPTION_KEY` | Required: independent 32-byte random Base64 key | Required runtime secret, not used by migrator |
| `PHARMASSIST_TCKN_LOOKUP_HMAC_KEY` | Required: independent 32-byte random Base64 key | Required stable runtime secret, not used by migrator |
| `PHARMASSIST_PROFILE_KEK` | Optional: unset keeps every health-profile read and write at 503 `PROFILE_UNAVAILABLE` | Required for the health profile (NFR-3.2): standard Base64 of exactly 32 secure random bytes, independent of the TCKN and rate-limit keys. A set but invalid or reused value stops startup. Keep it stable and backed up: losing it makes stored profiles unreadable. Not used by migrator |
| `PHARMASSIST_ICD_CLIENT_ID` / `PHARMASSIST_ICD_CLIENT_SECRET` | Optional: unset keeps condition search and new condition selections at 503; saved conditions stay readable | WHO ICD-API v2 OAuth2 client credentials (free registration at icd.who.int/icdapi). Both are required together. Condition search text is sent to WHO without account identifiers. ICD-11 content is CC BY-ND 3.0 IGO: show code, title and URI unchanged and credit WHO. Not used by migrator |
| `PHARMASSIST_CLIENT_IP_HEADER` | Empty: IP rate limits use the TCP peer address | Optional: `True-Client-IP` or `CF-Connecting-IP` only, after the spoofing check in [docs/authentication-api.md](docs/authentication-api.md) §5. `X-Forwarded-For` is never trusted |
| `PORT` | Ignored; default port remains `8080` | Hosting platform port, used when `SERVER_PORT` is absent |
| `SERVER_PORT` | Overrides `8080` | Overrides `PORT`; default remains `8080` when both are absent |
| `SPRING_PROFILES_ACTIVE` | Direct Maven: absent means `default`; explicit `local` or `default` accepted. Docker local target defaults to `local` | Required explicitly as exactly `staging` for the default/cloud Docker target |
| `SPRING_FLYWAY_ENABLED` | Default automatic migration is retained for isolated local development/tests | Cloud backend requires exactly `false`; migration is performed by the separate one-shot launcher |

For local development, copy `.env.example` to `.env` and set `DB_PASSWORD`.
Use `cp .env.example .env` on macOS or Linux, or `Copy-Item .env.example .env` in Windows PowerShell.
Set `DB_PASSWORD` to the application user's password from the Docker command.
The local/default profile reads `.env` automatically when started from the project root.
This import is defined once in a conditional document in `application.properties`, activated only
for `default | local`; separate local/default profile files are not needed.
`.env` is git-ignored: never commit real passwords. Real environment variables take precedence over `.env`.
Staging does not import `.env` and requires its variables explicitly at runtime. Missing, blank or
invalid staging configuration fails before a database connection is opened; error messages identify
the setting without printing its value. Keep local test databases separate from staging.

Staging HTTP port precedence is `SERVER_PORT` > `PORT` > `8080`. Local/default uses
`SERVER_PORT` > `8080` and ignores an ambient hosting `PORT`. Use a valid TCP port and publish the
same container port when overriding it. Ordinary Spring command-line/system-property overrides
retain their normal higher priority.

Profile names are exact and case-sensitive. Direct Maven startup permits an absent profile
(local `default`), explicit `local`, explicit `default`, or fully validated `staging`. Unknown,
explicitly blank and combined profiles are rejected. The cloud Docker target permits exactly
`staging`; missing, blank, `default`, `local`, `prod`, `Staging` and combined values fail before a
database connection opens. A local `.env` file cannot silently turn a cloud deployment into local mode.

## Running

```sh
./mvnw spring-boot:run
```

On Windows PowerShell, run `.\mvnw.cmd spring-boot:run`.

Then check:

- `GET http://localhost:8080/api/ping` → `{"status":"ok"}`
- `GET http://localhost:8080/actuator/health` → `{"status":"UP", ...}`

## Docker image

The multi-stage image builds with the Maven Wrapper and Java 21, then runs on a Java 21 JRE as
unprivileged UID `10001` (local GID `10001`; cloud GID `1000` for Render secret-file access).
The runtime JAR and its parent directory belong to root and are
read-only to the application user. The build selects the executable JAR without hard-coding the
project version. The Dockerfile provides separate `cloud` (default) and `local` targets sharing
the same runtime permissions. Neither contains database credentials, provider certificates or
truststores. Supply these at runtime.

Build the default cloud image and the explicit local image from the repository root:

```powershell
docker build -t pharmassist-backend:scrum114-reviewed .
docker build --target local -t pharmassist-backend:scrum114-local-reviewed .
```

The cloud image contains a fixed root-owned marker `/app/.cloud-runtime` with mode `0444` inside
the root-owned `0555` application directory. UID `10001` cannot change or remove it. The startup
guard reads this file directly and requires deployment configuration to provide
`SPRING_PROFILES_ACTIVE=staging` explicitly. Environment variables and JVM properties cannot turn
that guard off. Normal cloud startup also requires `DB_USERNAME=pharmassist_app` and
`SPRING_FLYWAY_ENABLED=false`; admin/migrator identities and absent/enabled automatic migration are
rejected before a connection opens. Only the migration launcher's dedicated non-web context accepts
`pharmassist_migrator`; changing the web type or an environment flag cannot select that context.
The separate local image omits the marker and defaults to the `local` profile.
Use this distinct local target for isolated smoke tests; setting a local profile on the cloud
image does not enable it. The cloud entrypoint prepares an optional Render secret file before
executing the same Java command; the local target starts Java directly. Both retain root-owned,
read-only application files.

This boundary addresses accidental invalid deployment configuration. It does not defend against
malicious changes to application code, image contents, mounted filesystems or the container entrypoint.

For an isolated local Docker smoke test, create a git-ignored `.env.docker` file with the following
values, replacing the password with the local test database password:

```properties
DB_URL=jdbc:mysql://host.docker.internal:3307/pharmassist?sslMode=REQUIRED
DB_USERNAME=pharmassist
DB_PASSWORD=<local-test-password>
PHARMASSIST_CORS_ALLOWED_ORIGINS=http://localhost:8081
```

Docker Desktop on Windows/macOS provides `host.docker.internal` for reaching host-published MySQL.
On native Linux, add `--add-host host.docker.internal:host-gateway`; a MySQL port bound only to host
loopback may still be unreachable from the bridge. Prefer putting both local containers on a
dedicated Docker network and using `jdbc:mysql://<mysql-container-name>:3306/<test-database>?sslMode=REQUIRED`
without publishing MySQL to the host. Do not change or delete existing Docker resources to run a test.

The local MySQL image uses a generated certificate. `sslMode=REQUIRED` encrypts the connection
without authenticating the server and is allowed here only in local/default mode. Staging rejects
it. Use only isolated synthetic local databases for this smoke test.

Run the container:

```powershell
docker run --rm --name pharmassist-backend --publish 127.0.0.1:8080:8080 --env-file .env.docker pharmassist-backend:scrum114-local-reviewed
```

Then verify `http://localhost:8080/api/ping` and `http://localhost:8080/actuator/health`. To use a
non-default local `SERVER_PORT`, set it in `.env.docker` and publish that container port accordingly.
The local image ignores `PORT`.
The image build skips test execution. For full local release verification,
`scripts/verify-privilege-separation.ps1 -RunMaven` supplies the required disposable test fixture
and runs Maven Wrapper `clean verify`. Reuse applicable approved evidence for unchanged behavior
and verify deployment-only changes with focused checks; never run database tests against Azure.

### Staging TLS and runtime truststore

Staging requires `sslMode=VERIFY_IDENTITY` explicitly in `DB_URL`, verifies the certificate chain
and hostname, and restricts TLS to 1.2/1.3. Missing TLS configuration, `DISABLED`, `PREFERRED`,
`REQUIRED`, `VERIFY_CA`, conflicting URL/datasource properties and insecure legacy TLS settings
are rejected before connecting. Do not use a URL containing credentials, a truststore password,
or per-host connection properties. Connect using the hostname covered by the server certificate.
Ordinary JDBC tuning remains available in the URL and Hikari datasource properties, including
`tcpKeepAlive`, `cachePrepStmts` and `prepStmtCacheSize`. The URL must explicitly contain canonical
`sslMode=VERIFY_IDENTITY`; TLS settings must match the secured policy. Credentials, alternate
routing, TLS/provider overrides and property transforms that could bypass that policy are rejected.
Configure trust only with `DB_TRUSTSTORE_*`.
Ordinary JPA batch/fetch, SQL formatting, ordering and statistics settings remain available.
Alternate connection, persistence-provider, datasource and pool configuration families are blocked
so JPA continues to use the shared secured datasource.
The HikariConfig logger is pinned to `INFO` to prevent debug dumps of truststore credentials.

Truststore validation distinguishes missing files, unreadable files, wrong passwords, invalid
PKCS12 format and other load failures using safe rule identifiers. Unexpected errors report only
the validation component and exception type, without raw messages, causes or secret values.

Obtain the provider CA through a trusted channel, verify its fingerprint independently, and import
only that CA into a dedicated PKCS12 truststore **outside the repository and Docker build context**.
The JDK `keytool` prompts for its password when `-storepass` is omitted:

```sh
keytool -importcert -alias mysql-provider-ca -file /secure/provider-ca.pem -keystore /secure/mysql-truststore.p12 -storetype PKCS12
```

For a Linux host, arrange ownership/read permissions for the container user before mounting:

```sh
sudo chown 10001:10001 /secure/mysql-truststore.p12
sudo chmod 0400 /secure/mysql-truststore.p12
```

Parent directories must permit traversal for the Docker daemon. Mount only the truststore, read-only,
at `/run/secrets/mysql-truststore.p12`. On Docker Desktop, host ACLs and bind-mount permissions differ;
verify readability using the image's default UID `10001` before starting the app:

```sh
docker run --rm --entrypoint sh --mount type=bind,src=/secure/mysql-truststore.p12,dst=/run/secrets/mysql-truststore.p12,readonly pharmassist-backend:scrum114-reviewed -c 'test "$(id -u)" = 10001 && test -r /run/secrets/mysql-truststore.p12 && test ! -w /app/app.jar && test ! -w /app'
```

Replace `/secure/...` with the absolute host path (e.g. `C:/secure/...` on Windows). Use runtime
environment injection from a secret manager or a protected environment file outside the repository:

```properties
DB_URL=jdbc:mysql://<certificate-hostname>:<db-port>/<staging-database>?sslMode=VERIFY_IDENTITY
DB_USERNAME=pharmassist_app
DB_PASSWORD=<runtime-secret>
PHARMASSIST_CORS_ALLOWED_ORIGINS=https://<approved-web-origin>
DB_TRUSTSTORE_URL=file:/run/secrets/mysql-truststore.p12
DB_TRUSTSTORE_TYPE=PKCS12
DB_TRUSTSTORE_PASSWORD=<runtime-secret>
PHARMASSIST_RATE_LIMIT_HMAC_KEY=<runtime-secret>
PHARMASSIST_TCKN_ENCRYPTION_KEY=<independent-runtime-secret>
PHARMASSIST_TCKN_LOOKUP_HMAC_KEY=<stable-independent-runtime-secret>
PHARMASSIST_PROFILE_KEK=<stable-independent-runtime-secret>
PHARMASSIST_ICD_CLIENT_ID=<runtime-secret>
PHARMASSIST_ICD_CLIENT_SECRET=<runtime-secret>
SPRING_PROFILES_ACTIVE=staging
SPRING_FLYWAY_ENABLED=false
```

```sh
docker run --rm --name pharmassist-staging --publish 127.0.0.1:8080:8080 --env-file /secure/staging.env --mount type=bind,src=/secure/mysql-truststore.p12,dst=/run/secrets/mysql-truststore.p12,readonly pharmassist-backend:scrum114-reviewed
```

Environment files remain secrets: restrict their host permissions and access to the Docker daemon.
Never print `docker inspect` environment output or paste startup commands containing secret values.
Do not COPY certificates, truststores, passwords or private keys into the image. `.dockerignore`
excludes common certificate/key/truststore formats as a further build-context safeguard.

The historical local validation runs did not connect to or migrate Azure. Phase 3 subsequently
completed the authorized Azure database setup, as recorded below. Cloud runtime only validates the existing
schema; apply reviewed migrations first with the separate one-shot launcher, after explicit database,
user and migration approval. The current Azure decision and earlier read-only TLS evidence are
recorded below. Preserve the authentication design in [docs/authentication.md](docs/authentication.md),
including its same-origin hosting
dependency; staging configuration does not implement authentication.

For an opt-in local check of the built image, run:

```powershell
powershell -NoProfile -File scripts/verify-staging.ps1 -Image pharmassist-backend:scrum114-reviewed -LocalImage pharmassist-backend:scrum114-local-reviewed
```

The script creates uniquely named, isolated MySQL/network/volume resources, synthetic CA and server
certificates, verifies staging endpoints/migrations/TLS and rejects wrong hostname, untrusted CA and
insecure configuration. Linux Docker volumes make UID `10001` truststore permissions testable even
on Windows hosts. It removes only its generated resources in `finally`. This proves local behavior;
it does not verify any cloud service or provider certificate.

Render runtime truststore delivery is now in use on the live staging deployment recorded below;
future CA rotation still needs its own verification. Separate Flyway connection
settings within one process remain prohibited: each process uses its own secured datasource. The
separate one-shot migration process below supports a dedicated migration user. CI/CD, base-image
digest pinning/build-cache policy and JVM memory optimization remain
deferred; the existing `-XX:MaxRAMPercentage=75.0` launch option is unchanged.

## Tests

```sh
./mvnw clean verify
```

On Windows PowerShell, run `.\mvnw.cmd clean verify`.

Database integration tests apply Flyway migrations and write test data, so they run only against a
**disposable local Docker MySQL fixture** and never against the shared cloud database. This is
enforced in code (SCRUM-114 Phase 2.1), not just by convention:

- Every test class that starts a DataSource, Flyway or JPA must be annotated `@IsolatedDatabaseTest`.
  A Spring test context without the annotation that defines one of these beans fails with
  `UNGUARDED_CONTEXT` before any bean is created.
- The annotated contexts pass a fail-closed gate (`TestDatabaseIsolation`) **before** the DataSource,
  Flyway or Hibernate start. The gate requires `PHARMASSIST_TEST_DB_URL` of the exact form
  `jdbc:mysql://127.0.0.1:<port>/pharmassist_test_<suffix>?sslMode=VERIFY_IDENTITY`, `DB_URL` equal to
  it, the `staging` profile, a fixture manifest (`PHARMASSIST_TEST_DB_MANIFEST`) that is at most 24 hours
  old and bound to `PHARMASSIST_TEST_DB_NONCE`, the URL, the truststore and CA hashes, and a truststore
  holding exactly one synthetic CA named `PharmAssist isolated test <nonce>`. Only then does it open one
  read-only probe and compare `@@server_uuid` with `PHARMASSIST_TEST_DB_SERVER_UUID`.
- Hostnames (including `localhost` and cloud names), remote or other loopback IPs, IPv6, multi-host,
  `address=`/load-balance URLs, weaker SSL modes, and overrides through alternative datasource, Hikari,
  Flyway, JNDI, JPA URL or default-schema properties or environment variables are rejected before any
  connection. There is no "allow cloud tests" switch.
- After configuration binding, a test-only datasource guard compares the final connection settings
  with the verified fixture and checks them again before opening a connection. Late dynamic properties
  cannot redirect URL, credentials, TLS or schema/catalog after the initial probe. Refresh lifecycle
  regression tests use `DynamicPropertyRegistrar` and assert zero downstream connection attempts.

The fixture is created by `scripts/verify-privilege-separation.ps1 -RunMaven`, which builds a
disposable MySQL 8.4 container, a test schema and account, a synthetic CA and the manifest, runs
`mvnw clean verify` and removes everything afterwards. Running `mvnw clean verify` without these
inputs fails the database tests by design. Configuration and MVC tests do not need a database.
Add `-DataRepository <pharmassist-data checkout>` to also import the SCRUM-119 samples into the
disposable schema and run the SCRUM-111 acceptance test
([docs/scrum-111-acceptance.md](docs/scrum-111-acceptance.md)).

### SCRUM-114: isolated MySQL 8.4 compatibility validation

On **2026-12-08**, compatibility was checked against official local **MySQL 8.4.13** using image
`mysql:8.4@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378`.
The isolated `pharmassist-mysql84-compat` container, with schema `pharmassist_mysql84_compat`, remains
available on `127.0.0.1:3308`, with its own network and volumes. The existing MySQL 8.0 resources were
preserved. Database tests explicitly targeted this new local database with `sslMode=VERIFY_IDENTITY`;
`.env` defaults were not used to select their target.

| Verification | Observed result |
|---|---|
| Maven Wrapper `clean verify` | **202 passed, 0 failures, 0 errors, 0 skipped**: 33 database-dependent tests (25 new schema tests and 8 existing integration/context/health tests), 164 configuration tests, 5 MVC tests |
| Flyway | V1 and V2 successful and validated; checksums `1238033334` and `270210483`; history/checksums unchanged after database and application restarts |
| Schema | Primary/foreign keys, unique/CHECK constraints, relationships, synthetic combination/ingredient data, numeric values, Turkish Unicode and date/time fields checked on real MySQL 8.4 |
| Storage/collations | All 11 application tables use InnoDB and `utf8mb4_unicode_ci`; `unit.code` retains its migration-defined binary collation. Database default is `utf8mb4_0900_ai_ci` |
| Docker/staging security | **30/30 checks passed**, including TLS identity/CA rejection, profile boundaries, local/staging port behavior and runtime permissions; cloud and local images rebuilt |
| Additional runtime/preservation checks | **12/12 passed**: database restart persistence, application start/restart, health `UP`, ping `ok`, TLS 1.3, unchanged Flyway history, preserved existing 8.0 resource metadata and preserved seven earlier Azure evidence-file hashes after Maven clean |

The five Azure-reported SQL modes, `lower_case_table_names=1`, `utf8mb4` database charset and
`utf8mb4_0900_ai_ci` database collation were matched locally. Migration-defined table/column
collations intentionally override the database default. V1/V2 were not changed. A restart check
initially used an old ephemeral HTTP port; re-reading Docker's reassigned port resolved the test
harness failure without an application/database change.

To repeat the isolated runtime/security suite after building the corresponding backend images:

```powershell
docker build -t pharmassist-backend:scrum114-mysql84 .
docker build --target local -t pharmassist-backend:scrum114-mysql84-local .
powershell -NoProfile -File scripts/verify-staging.ps1 -Image pharmassist-backend:scrum114-mysql84 -LocalImage pharmassist-backend:scrum114-mysql84-local -MySqlImage 'mysql:8.4@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378'
```

The script's default `-MySqlImage mysql:8.0` is retained for backward compatibility; MySQL 8.0 was
not retested in this phase. The retained compatibility environment uses synthetic certificates
valid for three days; the disposable runtime suite generates its own short-lived certificates.
These certificates are not Azure provider CAs. Local 8.4.13 is a different patch/build from the earlier Azure
`8.4.11-azure` observation; these checks cannot reproduce all Azure-managed behavior. Those local
runs performed no cloud writes, migrations, database/user creation or automated cloud tests.
Phase 3 later completed database setup and the backend is now live on Render. Initial staging
deployment evidence and the remaining operational acceptance criteria are recorded below.

### SCRUM-114: database account separation and deployment order

Phase 2.1 introduced separate migration and runtime accounts. The following model includes the
Phase 2.2 privilege and startup safeguards, first validated locally on disposable MySQL 8.4.13
resources and then applied and verified on Azure in Phase 3 on 2026-12-11.

| Account | Purpose | Privileges (on the application schema only) |
|---|---|---|
| Administrator | Creates the database, users and grants; never used by the application | Provider admin account |
| `pharmassist_migrator` | One-shot Flyway migration (V1, V2, V2.1, V3, V4, V5, V6, V7, V8) and history validation | `SELECT, INSERT, CREATE, INDEX, REFERENCES` on the literal application schema; `UPDATE` only on `flyway_schema_history` for Flyway's locking read; no application-table UPDATE, DELETE, ALTER, DROP, global privileges or `GRANT OPTION`; `REQUIRE SSL`; locked (`ACCOUNT LOCK`) between migrations |
| `pharmassist_app` | Backend runtime | `SELECT, INSERT, UPDATE, DELETE` on each of the 26 application tables (11 from V1/V2, `sample_medication_import` from V2.1, `medication_section_coverage` and `validation_record` from V3/V4, the five SCRUM-132 authentication tables from V5, two SCRUM-130 tables from V6, three SCRUM-133 profile tables from V7, and two SCRUM-133 excipient dictionary tables from V8); `SELECT` only on `flyway_schema_history`; no DDL, `DROP`, `GRANT` or user management; `REQUIRE SSL` |
| `pharmassist_test` | Disposable local test fixture only | `SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES, DROP` on its random `pharmassist_test_<suffix>` schema only; never provisioned on Azure |

The application database is created with an explicit `CHARACTER SET utf8mb4 COLLATE
utf8mb4_unicode_ci`, matching the collation the migrations set on their tables. The server default
remains `utf8mb4_0900_ai_ci`, as observed on Azure.

The five schema privileges alone fail with MySQL 1142: the installed Flyway locks history using
`SELECT ... FOR UPDATE`. MySQL requires SELECT plus UPDATE, DELETE or LOCK TABLES for that query.
Grant UPDATE only on the history table. For the initial deployment, pregrant `CREATE, UPDATE` on
that not-yet-existing table (MySQL requires CREATE in such a pregrant); Flyway creates the table,
and the administrator then revokes the redundant table-level CREATE. Schema-wide UPDATE, DELETE
and ALTER are unnecessary. See the [MySQL locking-read](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)
and [GRANT rules](https://dev.mysql.com/doc/refman/8.4/en/grant.html).
Escape `_` and `%` in database-level grant patterns; quoting alone does not make them literal.
The local suite verifies denial on a similarly named schema. Table-level database qualifiers are literal.

**Deployment order.**

1. After authorization, perform read-only Azure preflight: actual version/settings, secured CA/TLS,
   admin grants and existing schema/history. Azure support for the required account operations must
   be checked separately; the local Docker result does not establish it. The administrator then
   creates the schema, both accounts (with `REQUIRE SSL`), the five migrator schema grants and the
   history-table CREATE/UPDATE pregrant described above.
2. The migrator runs as a separate one-shot process from the same image, with no HTTP server and no
   published port:
   `java -Dloader.main=com.pharmassist.migration.MigrationApplication -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher`
   It requires the `staging` profile and the same TLS policy, rejects command-line arguments, keeps
   Flyway `clean` disabled, validates after migrating and prints `MIGRATION_COMPLETE`.
3. The administrator revokes the redundant history-table CREATE, verifies migration exit status,
   V1/V2/V2.1 history/checksums and exact grants,
   grants the runtime privileges above and locks the migrator. Verify the lock and a rejected new
   migrator login before starting runtime. Keep this check outside the app account; do not give the
   application access to MySQL account-management metadata.
4. The backend starts with the `pharmassist_app` credentials and `SPRING_FLYWAY_ENABLED=false`.
   `spring.flyway.user`/`password` overrides remain rejected by the staging policy.

**Ordering safeguard.** With Flyway disabled, the runtime checks the schema before Hibernate and
the web server start (`RuntimeSchemaReadiness`). It fails with `DATABASE_UNAVAILABLE` if no verified
TLS connection can be opened, and with `SCHEMA_NOT_READY` if any packaged migration is pending,
missing, failed, unknown or has a different checksum. In both cases no HTTP port opens. This stops
a runtime deployed before its migration, or against a stale or tampered schema, from serving traffic.

`scripts/verify-privilege-separation.ps1` repeats this end to end on disposable resources:
the runtime refuses an empty schema with `SCHEMA_NOT_READY` after an independently successful
TLS connection; missing, pending, future, failed and checksum-mismatched histories are checked
separately, with no listening HTTP port. `DATABASE_UNAVAILABLE` has its own connection-failure probe.
The migration applies V1/V2/V2.1 with checksums
`1238033334`/`270210483`/`-1481248648`. An upgrade scenario then rolls the fixture back to a
V1/V2-only history (the state of Azure staging), confirms the runtime refuses it with
`SCHEMA_NOT_READY`, and shows that the restricted migrator applies only V2.1 and the runtime
starts once the `sample_medication_import` grant is added. The runtime is healthy and its DML works; DDL, history changes, other
databases, global and user-management statements are denied; TLS and hostname verification are
enforced; a restart runs no migration; a locked migrator cannot log in; tampered history is refused.
With `-RunMaven`, it also runs `mvnw clean verify` through the test gate against a separate disposable
test schema.

Historical Phase 2.1 results on 2026-12-08: **39/39** script checks; Maven **259 passed, 0 failures, 0 errors, 0
skipped**. That is the 202 earlier tests (33 database, 164 configuration, 5 MVC) plus 57 new
isolation-gate tests. Run without fixture inputs, a database test fails with `REQUIRED_INPUT` before
connecting. The historical `verify-staging.ps1` run on MySQL 8.4 passed 30/30. MySQL 8.0 was not retested.

### SCRUM-114 Phase 2.2: local security regression evidence

The completed privilege-separation run and its fresh Maven reports were produced on **2026-12-08**.
Documentation and final staging verification resumed on **2026-12-11**; the dates below refer to
the actual evidence runs, rather than assigning a new date to the earlier results.

| Verification | Observed result on 2026-12-08 |
|---|---|
| Maven Wrapper `clean verify` | **302 passed, 0 failures, 0 errors, 0 skipped**: 33 real-database-dependent tests, 183 configuration tests, 81 isolation tests and 5 MVC tests. All 259 earlier tests were retained; **43 new tests** comprise 24 isolation regressions and 19 cloud-boundary checks |
| Privilege-separation script | **69/69 checks passed** on disposable official MySQL 8.4.13 resources; migration exit status, exact grants/history, TLS requirements and locked-migrator login rejection verified before runtime startup |
| M1: late datasource overrides | All **81 isolation tests** passed, including 24 additions covering refresh-lifecycle overrides through `DynamicPropertyRegistrar`; rejected overrides make zero downstream connection attempts |
| M2: migrator privileges | Five schema privileges alone reproduced MySQL **1142** on the history locking read. Adding UPDATE only on `flyway_schema_history` allowed V1/V2 to complete; redundant history CREATE was revoked. Application-table UPDATE/DELETE/ALTER and similarly named schema access remained denied |
| M3: secret transport | Credential SQL used stdin; **2 actual MySQL process-argument inspections** and generated-log checks found no generated secrets. Generated account passwords exercised quote, backslash and dollar-sign handling |
| L1: readiness failures | **7 negative scenarios** passed: empty/missing history table, an applied but unresolved migration, pending, future, failed and checksum-mismatched history, plus a separate verified-connection failure. Schema cases returned `SCHEMA_NOT_READY`; connection failure returned `DATABASE_UNAVAILABLE`; no HTTP port started in any case |

The intentionally failed five-grant calibration can leave empty V1 tables; the harness explicitly
resets only its disposable fixture. A real cloud migration failure must stop for review of partial
DDL, without automatic retry. The positive runtime and its restart preserved V1/V2 history/checksums.
Successful database connections authenticated both the certificate chain and hostname with
`VERIFY_IDENTITY`.

On **2026-12-11**, the final Docker staging run completed with exit code 0 and **32/32 checks passed**
(`docker-staging-2026-12-11.log`): verified TLS and healthy ping/health endpoints; wrong-hostname
`CertificateException` and untrusted-CA `CertPathValidatorException` rejection; local `PORT` and
`SERVER_PORT` behavior; immutable root-owned cloud marker; and absence of source files and secrets
from the runtime payload. This is separate from the 2026-12-08 privilege/Maven evidence above.

These results establish the tested local preparation. Phase 3 database evidence and the later
live Render deployment are recorded separately below. Actual billing/free-quota eligibility,
remaining Azure credit, spending-limit configuration and measured operational acceptance remain
unverified. The selected Azure 8.4 / Poland Central / Azure for Students baseline and historical
provider comparison below remain unchanged.

### SCRUM-114 Phase 3: completed Azure database setup

On **2026-12-11**, authorized provisioning completed on Azure MySQL **8.4.11-azure** in the
team-reported Poland Central region. Read-only preflight confirmed SQL modes, admin grants,
an initially absent target schema/accounts, `require_secure_transport=ON`, TLS 1.2/1.3 support
and `max_connections=171`. The existing verified PKCS12 v2 was reused; the previous truststore
was preserved. TLS 1.3, its CA chain and the exact server hostname were verified.

`pharmassist_staging` was created with `utf8mb4` / `utf8mb4_unicode_ci`. Both service accounts
require SSL. The reviewed non-web `MigrationApplication` applied V1/V2 **once**, exited 0 and
reported `MIGRATION_COMPLETE`; history checksums are **1238033334 / 270210483**. Verification
confirmed 11 empty application tables, 15 foreign keys and 5 enforced CHECK constraints.
The temporary history-table CREATE grant was revoked; exact minimum grants were verified.
The migrator is locked (new login rejected with **3118**). App login/TLS, production schema
readiness and required DML planning passed; DDL/history-write checks were denied with **1142**
without changing application data.

This initial migration used the explicitly authorized reviewed artifact from
`feature/SCRUM-114-initial-staging-environment`; it was not a deployment from `main`.
Future migrations follow the reviewed `main` release policy below. Do not repeat database/user
bootstrap or V1/V2 during Render deployment. Phase 3 did not deploy an HTTP backend, run cloud
automated tests or establish backup/restore, billing, availability or load acceptance.

## Database migrations (Flyway)

- The schema is managed only by Flyway. Hibernate runs with `ddl-auto=validate` and never changes the schema.
- Migrations live in `src/main/resources/db/migration` and are named `V<version>__<description>.sql`,
  e.g. `V2__create_core_medication_schema.sql`.
- Isolated local/default startup applies pending migrations automatically. Applied migrations are
  recorded in the `flyway_schema_history` table. Cloud runtime requires automatic migration to be
  disabled and the separate one-shot migration process to finish first.
- Never edit a migration that has already been applied; add a new migration instead.
- Staging explicitly enforces Flyway `clean-disabled=true`; do not enable `clean` on shared data.
- Within each staging process, Flyway uses that process's secured datasource. A second Flyway
  connection URL/user/password configuration is rejected so it cannot bypass TLS validation.
- Local test and staging databases must be separate. Apply only reviewed and approved migrations
  from reviewed application code to staging through the controlled migration process.
- A dedicated migration process uses the migrator credentials on its secured datasource; normal
  cloud runtime uses the app credentials on its own secured datasource. Neither process accepts a
  second, independently configured Flyway datasource. This account model was verified locally
  and applied to Azure in Phase 3; subsequent migrations require separate authorization.

### Core medication schema (SCRUM-109)

V2 implements the medication search and details subset of the
[P-12a schema and ERD](https://github.com/pharmassist-yu/pharmassist-data/tree/main/docs/Medication%20Data%20Schema).
It requires MySQL 8.0.16 or later for enforced `CHECK` constraints.

- `medication_product` stores the product name, pharmaceutical form, primary source, dataset version
  and review status. Product names can repeat across variants.
- `medication_active_ingredient` stores one row per product and declared ingredient. Each row keeps
  its strength, units, concentration basis, normalized value and source section.
- `medication_route` supports multiple routes per product. Route and ingredient rows must reference
  a document linked to that product through `medication_source`.
- `source_document` records the KÜB or KT URL, version, access and review dates, and file hash.

Write the lookup, dataset version and document rows first, followed by the product, its document
links, its ingredients and its routes. The import or review workflow should validate the primary KÜB
link, at least one ingredient and route, the combination flag against ingredient count, and the
normalized strength against its units. These checks depend on multiple rows.

V2 creates empty tables. Medication import, API endpoints, optional package and synonym tables,
and the full risk and review schemas are separate work.

### Source traceability and verification (SCRUM-110, SCRUM-111)

- V2.1 adds `sample_medication_import`, which the sample importer in the data repository uses to
  track each imported sample per dataset version.
- V3 adds `medication_section_coverage` (P-12a Section 3.12). Its status separates a section that
  was not processed (`NOT_EXTRACTED`) from a section that was read and states nothing relevant
  (`NONE_DOCUMENTED`).
- V4 adds `validation_record` (P-12a Section 3.13), the documented review history. A composite
  foreign key ties each review to the dataset version of the product it reviews. V4 creates the
  required unique index with `CREATE INDEX` and declares its keys in `CREATE TABLE`, so the
  controlled migrator applies it with its existing `CREATE`, `INDEX` and `REFERENCES` privileges.
  Neither the migrator nor the runtime account needs `ALTER`.
- After V3 and V4, the runtime account needs `SELECT, INSERT, UPDATE, DELETE` on
  `medication_section_coverage` and `validation_record`, like the other application tables.

New products default to `DRAFT` and their fields to `UNVERIFIED`. `MedicationTraceabilityService`
returns a product's source documents, field and section statuses, and review history. A stored
verified status is returned only when the latest matching review is `APPROVED`. See
[docs/scrum-111-acceptance.md](docs/scrum-111-acceptance.md) for the review keys and the
SCRUM-119 acceptance test.

V4 was revised on the SCRUM-111 branch before it reached `main` or any shared database: it now
includes the composite key that an earlier branch-only V5 added with `ALTER TABLE`. A local
development database that applied the earlier V4/V5 fails Flyway validation and must be recreated.

### Patient authentication (SCRUM-132)

V5 (`V5__create_patient_authentication_schema.sql`) creates the storage for the design in
[docs/authentication.md](docs/authentication.md). Like V4, it declares every key, index and foreign
key in `CREATE TABLE`, so the controlled migrator needs no `ALTER`, `UPDATE` or `DELETE`.

- `user_account`: one row per account. The email is unique and compared case-insensitively. Only
  encoded Argon2id hashes are accepted. The role is assigned by the server, and an inactive
  account must have `deactivated_at`. The TCKN is not stored here.
- `spring_session` and `spring_session_attributes`: the Spring Session 4.2.0 JDBC schema with
  lowercase names. Spring Session appends an uppercase `_ATTRIBUTES` suffix to the table name, which
  fails on MySQL servers with `lower_case_table_names=0`, so `SessionTableConfiguration` overrides the
  five attribute queries. `spring.session.jdbc.initialize-schema=never`: Spring Session never creates tables.
- `auth_session_activity`: the server-side 30-minute user-idle deadline, keyed by the session's
  `primary_id`. Session ID rotation changes only `session_id`, and deleting a session cascades to
  its attributes and activity row. `spring.session.jdbc.flush-mode=immediate` writes a new session
  row before the request ends, so the activity row can reference it.
- `auth_rate_limit`: persistent login, registration and anonymous-session limits, keyed by an HMAC-SHA256 subject hash.
  No raw email or IP address is stored.
- String foreign-key columns use the same `utf8mb4_bin` collation, as MySQL requires.
- V5 checksum: `2075387523`.

The authentication API itself is described in [docs/authentication-api.md](docs/authentication-api.md), with the OpenAPI 3.1 specification in [docs/openapi/authentication-api.yaml](docs/openapi/authentication-api.yaml):

- the six `/api/v1/auth` endpoints and `PUT /api/v1/profile/tckn`;
- the native `X-Auth-Transport`/`X-Auth-Token` headers;
- the web cookie and CSRF flow;
- the idle deadline;
- rate limits, error codes and the approved decisions.

Spring Security now denies every path that is not explicitly public. `/api/ping`, the medication endpoints and `/actuator/health` stay public.

### TCKN registration (SCRUM-130)

V6 creates patient_tckn and tckn_rate_limit.
Its locally verified checksum is -605039843.

The runtime requires independent encryption and lookup keys.
Never regenerate a deployed lookup key during redeployment.

See [TCKN registration](docs/tckn-registration.md).

### Patient health profile (SCRUM-133)

See the [profile API](docs/openapi/profile-api.yaml) and [verification and dependency checklist](docs/scrum-133-verification.md).
The application checks the authenticated patient against V6 before profile access. Encrypted profile reads
and writes require a unique profile key provider. TCKN keys must never be used as profile keys.
Use `powershell -NoProfile -File .\scripts\verify-profile-offline.ps1` for the cached, DB-independent suite.
On 2026-12-16 the local disposable MySQL 8.4.13 run passed:

- `verify-privilege-separation.ps1 -RunMaven` with an image built from the working tree: 105/105 checks, including V5 → V6 → V7 → V8.
- Maven: 1167 tests, including 130 MySQL tests in the 11 required database classes, with 0 failures, errors or skips.

It used test keys only. It is not evidence of a production key provider, condition or excipient catalog, client
integration, acceptance tests or an Azure migration.

## Cloud database decision and historical comparison

> **Database decision vs. Statement of Work (SOW).** The current SOW still names PostgreSQL
> (Section 9, factor T1; Section 12, "Database and medication data"). The team has since decided to
> use **MySQL 8**, and this backend is implemented and tested against MySQL 8. The official SOW must
> be revised separately to reflect this decision. This section only covers MySQL hosting options.

The current team-approved database provider is **Azure Database for MySQL Flexible Server**, with
**MySQL 8.4 LTS** as the target. This supersedes the earlier Aiven recommendation. The SoW's
requirements and API-hosting/authentication decisions remain unchanged; its Render/Aiven and
PostgreSQL references require separate baseline-document corrections. Local development and
automated database tests remain isolated from the shared cloud database.

> **Historical comparison only:** the following provider comparison, regions and SoW matrix record
> the earlier investigation on **2026-11-25** and are not the current recommendation or current
> pricing verification. The current Azure decision is in section 3 below. Prices depend on region, instance
> size, storage, traffic and plan, and change often. Only list or starting prices are shown; no
> monthly cost for PharmAssist was estimated in that investigation. "Not verified" means the official pages we read did not
> confirm the point; it must be checked before relying on it.

### 1. Provider comparison

| Service | MySQL offering | Free option / starting price | Main limits | Backups and availability |
|---|---|---|---|---|
| **Render** (SOW) | **No managed MySQL.** Render manages only Postgres and Key Value. MySQL 8 runs as a self-managed Docker **private service** with a persistent disk (Render's example repo). The team is responsible for configuration, upgrades and backups. | No free option: private services and disks are paid. Prices: see the pricing page (not verified). | One instance per disk (no scaling, no HA); deploys cause a few seconds of downtime. Private services are reachable only from other Render services; access from developers' machines needs extra setup (not verified). | Daily disk snapshots kept 7 days, but Render advises **against** restoring snapshots of a MySQL disk (risk of corruption) and recommends `mysqldump`, which the team must schedule itself. |
| **Aiven for MySQL** (SOW) | Native MySQL, fully managed. | **Free MySQL tier retired:** closed to new services on 2026-11-06; remaining free services and their backups are deleted on 2026-12-21. Developer **$5/month**, Hobbyist from $19/month, Startup from $75/month, Business from $180/month. | Developer: 1 CPU, 1 GB RAM, 8 GB storage; region cannot be chosen. | Developer/Hobbyist: single backup for disaster recovery only, **no HA, no SLA**. Startup: 2-day PITR, 99.99% SLA listed (terms require validation). HA (automatic failover) from Business. |
| **Railway** | **MySQL Docker template**, not a fully managed DBaaS. Railway maintains the template (official `mysql` image); changing the image, start command or variables makes the database the team's responsibility. | Free $0 (incl. $1 usage/month); Hobby **$5/month** incl. $5 usage; Pro $20/month. Usage billed per resource (RAM $10/GB, CPU $20/vCPU, volume $0.15/GB per month). | Free: 0.5 GB RAM, 0.5 GB volume, single node, sleeps after 5–10 min idle. Hobby: volume up to 5 GB. | Daily/weekly/monthly backup schedules (daily kept 6 days) and 7-day PITR; plan eligibility not verified. HA cluster from Hobby. |
| **Amazon RDS for MySQL** | Native MySQL, fully managed. | New accounts: Free plan with up to $200 credits for up to 6 months (`db.t3.micro`/`db.t4g.micro`), then pay-as-you-go by region and instance. | Free plan instance classes only; IAM/VPC setup adds complexity. | Automated backups in a daily window + PITR (transaction logs uploaded every 5 min); restore creates a new instance. Multi-AZ at extra cost. |
| **Google Cloud SQL for MySQL** | Native MySQL, fully managed. | No always-free tier. 30-day free trial instance (no backups, no SLA), plus $300 / 90-day credit for new customers. Then billed by vCPU, memory, storage, region and edition. | Trial: one instance per new project, billing account required. | Automated backups (7 kept by default, 1–365), PITR, regional HA. SLA covers **HA-enabled** instances only. |
| **TiDB Cloud Starter** | **MySQL-compatible, not MySQL** (distributed TiDB engine; see below). | Free for up to 5 instances: 5 GiB row + 5 GiB columnar storage, 50M Request Units/month each. | Over quota: new connections refused until next month or a spending limit is set. 400 connections (free), transactions ≤ 30 min. | Automatic backups kept 1 day (free) or 1–30 days (paid). |

**TiDB compatibility.** TiDB does not support stored procedures/functions, triggers, events,
user-defined functions, SPATIAL types, XA or `SKIP LOCKED`. `AUTO_INCREMENT` values are unique but not
necessarily sequential, views are not updatable, the default collation is `utf8mb4_bin`, and locking
differs from InnoDB. `DatabaseMigrationTest` asserts MySQL 8, so the tests would fail against TiDB.

### Regions and connection limits

| Service | Region options | Concurrent connection limit |
|---|---|---|
| **Render** | Oregon, Ohio, Virginia (USA), Frankfurt, Singapore. Chosen at creation; cannot be changed later. Each region has its own private network, and private services are not reachable from the public internet. | Render does not manage MySQL. The MySQL 8 server default `max_connections` is 151 (configurable by the team); the practical limit depends on the instance RAM. |
| **Aiven** | Developer: **no choice of cloud or region** (DigitalOcean; Aiven may change provider or region). Hobbyist: DigitalOcean, Google Cloud, OVH. Startup and above: AWS, Azure, Google Cloud, DigitalOcean, OVH, UpCloud. Available regions can differ per project. | Depends on RAM and is not configurable: `75 × RAM (GiB) + 1` below 4 GiB, `100 × RAM (GiB) + 1` from 4 GiB. For Developer (1 GB) this formula gives about 76; this number is our calculation, not stated by Aiven. |
| **Railway** | US West (California), US East (Virginia), EU West (Amsterdam), Southeast Asia (Singapore). Region can be changed later, but moving a volume causes downtime. Which plans may choose a region: not verified. | Not verified. |
| **Amazon RDS** | Most AWS Regions; chosen at creation. Whether the Free plan covers every Region: not verified. | Default `{DBInstanceClassMemory/12582880}` (about RAM in MB / 12), configurable 1–100000. AWS gives about **60** for `db.t3.micro`; `db.t4g.micro` not stated. |
| **Google Cloud SQL** | About 40 regions; chosen at creation and **cannot be changed** later. | Depends on the machine type's memory; default values not verified. |
| **TiDB Cloud Starter** | Not verified (the official region page was unavailable). | **400** concurrent connections; **5,000** with a spending limit. Connections open longer than 30 minutes may be terminated. |

### 2. SOW operational requirements

A provider feature only *enables* a requirement. **No provider guarantees successful restores or a
specific recovery time:** NFR-5.2 and NFR-5.3 must be proven by the team's own restore tests before
each release, with measured recovery time and data loss recorded in the evaluation reports (D4). Likewise, a daily
backup schedule or PITR does **not by itself guarantee RPO ≤ 24 h**: backups can fail, run late or
expire. The actual RPO must be measured in restore tests.

| SOW requirement | Render (self-managed MySQL) | Aiven Developer | Aiven Startup / Business | Railway | AWS RDS | Cloud SQL | TiDB Starter (free) |
|---|---|---|---|---|---|---|---|
| Shared cloud access for the team (Section 7.1) | Not verified: private services are internal only | Yes (connection URI) | Yes | Yes, via TCP proxy | Yes (network setup needed) | Yes (network setup needed) | Yes |
| TLS 1.2+ (NFR-3.1) | Not verified (team must configure) | Not verified | Not verified | Not verified | TLS supported; version not verified | TLS can be enforced; version not verified | TLS required; version not verified |
| Backup at least every 24 h (NFR-5.1) | Only via team-run `mysqldump` | Not verified ("single backup only") | Yes (PITR 2 / 14 days) | Daily schedule available; plan not verified | Yes (daily + PITR) | Yes (daily + PITR) | Yes, 1-day retention |
| 100% successful scheduled restores, tested each release (NFR-5.2) | Team test required | Team test required; restore path not verified | Team test required | Team test required (same project only) | Team test required | Team test required | Team test required |
| RTO ≤ 4 h (NFR-5.3) | Requires validation | Requires validation | Requires validation | Requires validation | Requires validation | Requires validation | Requires validation |
| RPO ≤ 24 h (NFR-5.3) | Only if dumps run daily | Not verified | Supported by PITR; requires validation | Supported by daily backup/PITR; requires validation | Supported by PITR; requires validation | Supported by PITR; requires validation | Supported by daily backup; requires validation |
| Availability ≥ 95% in evaluation (NFR-5.4) | No HA; requires monitoring | No HA, no SLA; requires monitoring | 99.99% SLA listed for Startup on the MySQL pricing page; applicability under Aiven's SLA terms requires validation. HA from Business. Requires monitoring | Not verified; requires monitoring | Not verified; requires monitoring | SLA only with HA; requires monitoring | Not verified; requires monitoring |
| 50 concurrent users, p95 < 2.5 s (NFR-1.1) | Load test required (smallest plan 0.5 CPU / 512 MB) | Load test required (1 CPU / 1 GB) | Load test required | Load test required | Load test required | Load test required | Load test required (400 connections) |

### 3. Current team decision: Azure MySQL Flexible Server

The following deployment settings and portal estimate were provided by the team/user. They were
not independently read back from the Azure control plane during this local validation phase.

| Setting | Team-approved/reported value |
|---|---|
| Provider and subscription | Azure Database for MySQL Flexible Server; Azure for Students |
| Target version and region | MySQL 8.4 LTS; Poland Central |
| Compute | `Standard_B1ms`, 1 vCore, 2 GiB RAM |
| Storage | 20 GiB, 360 provisioned IOPS; storage auto-growth disabled |
| Backup/availability | 7-day retention; HA disabled; geo-redundancy disabled |
| Network/transport | Public endpoint with restricted IP access; TLS with hostname verification (`VERIFY_IDENTITY`) |
| Encryption | Service-managed encryption |
| Cost | Earlier user-provided monthly list-price estimate **18.82 USD**; current user-reported Azure charges display **0**. Remaining credit, spending limit, actual billing and free-quota eligibility remain unverified |

The user reported that West US 2 was denied by the subscription's **Allowed resource deployment
regions** policy and that Poland Central deployment succeeded. Earlier read-only SQL evidence
recorded `8.4.11-azure`, TLS 1.3 (`TLS_AES_256_GCM_SHA384`), `require_secure_transport=ON`,
successful hostname verification, `lower_case_table_names=1`, `utf8mb4`, `utf8mb4_0900_ai_ci` and
SQL modes `ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO`.
That earlier connection check does not verify billing, restore behavior or every portal setting.

The real local MySQL 8.4.13 compatibility results above support the 8.4 target within their tested
scope. The separate Phase 3 checks establish the initial Azure schema/account/TLS setup, not
operational acceptance. Before each
release, prove backup/restore success, RTO ≤ 4 h, RPO ≤ 24 h, availability ≥ 95% and the 50-user
performance requirement with measured tests. Retention settings alone do not satisfy these SoW
requirements. Keep all credentials in runtime secrets, never in the repository.

### 4. Connecting to the Shared Cloud Database

The staging profile reads the required database, CORS and truststore variables listed above.
Use runtime environment injection and the read-only truststore mount described under
**Staging TLS and runtime truststore**. Local `.env` is for isolated local development only.

1. Get the connection details (host, port, database name, user, password, CA certificate if needed)
   from the person who manages the database, via the team's secret manager or another secure,
   one-to-one channel.
2. Configure the staging runtime (placeholders shown, never commit real values):

   ```properties
   DB_URL=jdbc:mysql://<certificate-hostname>:<db-port>/<db-name>?sslMode=VERIFY_IDENTITY
   DB_USERNAME=pharmassist_app
   DB_PASSWORD=<db-password>
   PHARMASSIST_CORS_ALLOWED_ORIGINS=https://<approved-web-origin>
   DB_TRUSTSTORE_URL=file:/run/secrets/mysql-truststore.p12
   DB_TRUSTSTORE_TYPE=PKCS12
   DB_TRUSTSTORE_PASSWORD=<truststore-password>
   SPRING_PROFILES_ACTIVE=staging
   SPRING_FLYWAY_ENABLED=false
   ```

3. Complete the reviewed migration, grants and migrator-lock checks above. Activate `staging`, mount
   the CA truststore, start the backend and check `GET /actuator/health`
   returns `UP`. Use a separate local/default configuration and database for local development.

**TLS.** Staging requires `sslMode=VERIFY_IDENTITY`; it authenticates the server certificate chain
and hostname and permits only TLS 1.2/1.3. It rejects Connector/J's permissive default and all weaker
SSL modes, including `REQUIRED` and `VERIFY_CA`. There is no temporary staging fallback while CA
trust is being configured. Supply the truststore path/type/password through the dedicated
`DB_TRUSTSTORE_*` variables, never JDBC URL parameters. Use absolute `file:` URLs with forward
slashes (e.g. `file:///C:/secure/mysql-truststore.p12` for a process running directly on Windows).

- The **truststore password is also a secret**: inject it only at runtime through a protected
  environment or secret manager. Never commit the truststore or put its password in logs/chat.
- Keep server-side secure transport enabled. The earlier Azure read-only check observed
  `require_secure_transport=ON`; application-side identity verification remains mandatory.

The application requires the mounted CA truststore to be readable. Verify the CA fingerprint and
server hostname before use. Phase 3 verified Azure hostname/CA validation; the reviewed backend
is now live on Render with runtime secret-file delivery. Future CA rotation needs separate checks;
the documentation HTTP verification does not repeat the Azure TLS/account probes.

**IP allowlist.** The team-reported Azure configuration uses a public endpoint restricted to
approved IP addresses. Keep this restriction in place; this phase does not change firewall rules.
Any later address updates require the database owner's separately authorized deployment process.

**Rules for the shared database.**

- Never put credential values, encoded truststores or private connection bundles in GitHub,
  issues, pull requests or group chats. Non-secret host/database/account identifiers may be
  documented. Share credentials through the team's secret manager or a secure channel and rotate
  an exposed password.
- Automatic startup migration is the isolated local/default behavior. Against the shared database,
  run only reviewed migrations merged to `main`, through the one-shot migrator and the deployment
  order above. The cloud backend requires the application account and `SPRING_FLYWAY_ENABLED=false`.
- `./mvnw clean verify` runs only against the disposable local fixture; the test gate rejects the
  shared database.

### 5. Live Render Free staging deployment (Phase 4)

The backend staging URL is **https://pharmassist-backend-staging.onrender.com**. It uses Render Free
in Frankfurt and Azure MySQL **8.4.11** in Poland Central.

**Last verified release (2026-12-18).** Render deployed the reviewed `main` commit
[`fc5a60f`](https://github.com/pharmassist-yu/pharmassist-backend/commit/fc5a60fc45b0388b9b6c98b947b9df073d204625).
Azure staging was at V9 and the runtime validated all 10 Flyway migrations.
HTTPS checks returned `UP` for health and `ok` for ping. The PAROL search returned results,
and the selected product detail returned KÜB and KT sources. The release record also covers
CORS, signed-in profile access, confirmed medication assessment and the rollback route.
[SCRUM-128 release evidence](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-128?focusedCommentId=10074)
and [Render deployment](https://dashboard.render.com/web/srv-dce26ed9el5s738hfsvg/deploys/dep-dcioinutlv9c738h3okg).

**Initial deployment history.** Phase 3 configured the Azure schema, service accounts and minimum
grants, applied V1/V2 and locked the migrator. The first Render deployment used feature-branch
commit `613e1441c7d20598dc8c16bb60b11abf3ddd7d86`. After PR #9 merged, the V2.1 deployment
used `main` commit `0a1a01d`. See [section 6](#6-v21-staging-upgrade-before-deploying-main).

**Initial live verification (2026-12-11).** Independent read-only HTTPS GETs returned:

| Endpoint | HTTP status | JSON status | Observation |
|---|---|---|---|
| [`/api/ping`](https://pharmassist-backend-staging.onrender.com/api/ping) | **200** | `ok` | Status-code check at 16:49:46 UTC |
| [`/actuator/health`](https://pharmassist-backend-staging.onrender.com/actuator/health) | **200** | `UP` | Status-code check at 16:49:46 UTC; body confirmed in a follow-up GET |

Only the public HTTP results were independently checked in this documentation pass. The live
commit, regions, outbound ranges, cost displays and dashboard limitations below are deployment
facts supplied by the operator; no cloud control-plane changes or Azure probes were performed.
These point-in-time results establish endpoint reachability/readiness, not sustained performance
or availability. Phase 3 and approved local evidence are reused rather than rerun.

**Setup and redeployment instructions.** Reuse the existing staging service and select a reviewed
commit from `main`. Before deploying, verify that the applied schema history matches the migrations
packaged in that revision. Keep runtime Flyway disabled and apply any planned migrations through the
controlled migration process.

| Render field | Exact setting |
|---|---|
| Service type / language | **Web Service / Docker** |
| Service / public hostname | `pharmassist-backend-staging.onrender.com` (existing live service) |
| Region | **Frankfurt**; Azure remains in Poland Central |
| Instance type | **Free**; no disk, database, paid job or dedicated IP |
| Repository / deployed revision | `pharmassist-yu/pharmassist-backend`, reviewed `main` commit. Last verified staging revision: `fc5a60f`. |
| Root Directory | Leave blank (repository root) |
| Dockerfile Path / Docker Build Context | `./Dockerfile` / `.` |
| Docker Command / pre-deploy command | Leave blank; use the default cloud entrypoint, no migration command |
| Health Check Path | `/actuator/health` |
| Auto-Deploy | Keep **Off** for controlled manual releases; recheck before each deployment |

Set these runtime variables in Render's **Environment** page. Secret placeholders below mean
existing Phase 3 values from the password manager, not new passwords:

```properties
SPRING_PROFILES_ACTIVE=staging
SPRING_FLYWAY_ENABLED=false
DB_URL=jdbc:mysql://pharmassist-stg-mysql.mysql.database.azure.com:3306/pharmassist_staging?sslMode=VERIFY_IDENTITY
DB_USERNAME=pharmassist_app
DB_PASSWORD=<existing-app-password>
DB_TRUSTSTORE_TYPE=PKCS12
DB_TRUSTSTORE_PASSWORD=<existing-PKCS12-v2-password>
PHARMASSIST_CORS_ALLOWED_ORIGINS=https://pharmassist-web-staging.vercel.app
SERVER_ADDRESS=0.0.0.0
```

Render supplies `PORT` (default **10000**); leave `SERVER_PORT` unset so Spring uses it.
Leave `DB_TRUSTSTORE_URL` unset: the cloud entrypoint exports the decoded file's absolute `file:`
URL before Java starts. Do not configure admin/migrator credentials, Flyway overrides or secret
Docker build arguments. Render makes environment values available as build arguments, but this
Dockerfile neither declares nor consumes secret arguments. See [Docker deployment](https://render.com/docs/docker),
[port binding](https://render.com/docs/web-services#port-binding) and [health checks](https://render.com/docs/health-checks).

The approved staging web origin is `https://pharmassist-web-staging.vercel.app`. The SCRUM-128
catalog preflight returned HTTP 200 for this origin and HTTP 403 for an unapproved origin.
Use exact approved origins. Route web API requests through the web origin for the cookie session
and CSRF. The Expo Web deployment and browser verification are tracked in
[SCRUM-140](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-140).

**PKCS12 secret delivery.** Use the existing Phase 3 `azure-mysql-truststore-v2.p12`, containing
the two verified public root CAs and no private keys. Its SHA-256 is
`3A2E082C3871339F4914E22B551B57BC0E5036A2CDE7B40A0319C0707D26011A`.
Keep the original and the encoded delivery file outside the repository in the protected evidence
directory. The prepared `render-preparation/mysql-truststore.p12.b64` is a base64 transport of
those exact bytes; base64 is not encryption. Do not print its contents or commit it.

In Render **Environment → Secret Files**, add a file named exactly **`mysql-truststore.p12.b64`**
and supply the prepared file's contents through the secret editor. Supply its existing password
separately as `DB_TRUSTSTORE_PASSWORD`. Secret Files are plaintext, so the binary PKCS12 must be
encoded for delivery; Render exposes it at `/etc/secrets/mysql-truststore.p12.b64`.
The cloud process keeps UID **10001** and uses GID **1000**, as required for Render secret-file
readability. At each startup, it decodes into a fresh `/tmp/pharmassist-truststore.*` directory
(0700), sets the PKCS12 to 0400 and exports its URL before executing Java as PID 1. Malformed,
empty or unreadable delivery fails closed. Supplying both the encoded file and an explicit
`DB_TRUSTSTORE_URL` is rejected. Existing direct read-only PKCS12 mounts remain supported when
the encoded file is absent. The Java guard still validates the PKCS12, password and TLS policy.
See [secret files](https://render.com/docs/configure-environment-variables#secret-files) and
[Docker runtime permissions](https://render.com/docs/docker-secrets#accessing-secret-files-at-runtime).

Render also places secret files in the build context. `.dockerignore` excludes the encoded file,
certificate/key/truststore formats and secret directories; `.gitignore` excludes them from Git.
The Dockerfile copies only declared build inputs and the cloud script; credentials and CA material
are not copied into image layers. Do not add build-time decoding or `COPY . .`.

**Network and startup checks.** The operator-provided Render outbound CIDRs are
**`74.220.51.0/24`** and **`74.220.59.0/24`**. Retain the restricted Azure IP policy. Before any
future address change, compare Render **Connect → Outbound** with the database owner's approved
allowlist; do not broaden access to all IPs. No firewall or allowlist changes were made during
this documentation pass. After a later deployment, recheck the selected revision, startup schema
validation with Flyway disabled and public HTTPS ping/health. Never run cloud automated database
tests or repeat the initial migration. See [outbound IPs](https://render.com/docs/outbound-ip-addresses).

Render Free currently provides **0.1 CPU / 512 MB RAM**, idles after 15 minutes and has an ephemeral
filesystem; persistent disks, one-off jobs and shell access are unavailable. Runtime decoding
therefore repeats on every fresh start and needs no persistent disk. The current Free deployment
does not expose CPU/RAM metrics (operator-reported); actual application CPU/RAM usage, headroom
and cold-start duration have not been measured. Missing metrics are not zero usage and the local
heap estimate below is not a production measurement. The existing `MaxRAMPercentage=75.0` is
unchanged; JVM tuning remains deferred. See [compute plans](https://render.com/docs/compute-plans) and
[Free limitations](https://render.com/docs/free).

**Phase 4 focused verification (2026-12-11).** The cloud image rebuilt using the existing
Maven/JAR cache. All **11** synthetic delivery/startup cases passed (decode bytes, UID/GID,
0700/0400 permissions, Render-style group-readable mount, invalid/empty/unreadable/conflicting
inputs, direct-mount compatibility and argument forwarding). Network-disabled container checks
confirmed missing-profile rejection before datasource startup and the exact three-file `/app`
payload. Java 21 under a 512 MiB / 0.1 CPU limit reported a 371.25 MiB estimated maximum heap
with the unchanged 75% option; this does not measure total application memory or cold-start time.
Actual readonly BuildKit context checks passed **42/42**; Git exclusion checks passed **44/44**.
Changed script syntax, LF/shebang, draw.io XML and `git diff --check` passed. Existing local
regression and Phase 3 Azure evidence were reused; no cloud connection or mutation was made.

**Cost observations and limits.** At the operator's current review, displayed Azure charges are
**0** (currency not specified) and Render displays **$0**. These are reported dashboard snapshots,
not independently audited billing, remaining Azure credit or a guarantee of future cost. The Azure
remaining credit and spending limit have **not** been verified; Azure for Students eligibility,
quota consumption and unbilled usage remain unverified. No paid resources or plan changes were
introduced in this documentation pass.

**Acceptance criteria status.** The initial database/backend staging setup and live smoke checks
have evidence; the broader operational criteria retain their own status:

| Criterion | Status / evidence |
|---|---|
| Deployment platform and regions | **Recorded:** Azure MySQL 8.4.11 / Poland Central; Render Free / Frankfurt |
| Initial schema, verified TLS and account separation | **Passed in Phase 3:** V1/V2 once, exact minimum grants, `REQUIRE SSL`, app identity and locked migrator; evidence reused |
| Secure runtime configuration | **Implemented:** explicit staging, `pharmassist_app`, `VERIFY_IDENTITY`, Flyway disabled and runtime PKCS12; deployed revision recorded above |
| Public backend ping and health | **Passed:** independent HTTPS GETs, HTTP 200 with `ok` / `UP` on 2026-12-11 |
| Frontend integration | **Backend CORS verified in SCRUM-128.** Expo Web deployment and browser verification are tracked in SCRUM-140. |
| Displayed cost | **Reported:** Azure 0 / Render $0; remaining Azure credit, spending limit and billing/quota validation **pending** |
| Runtime CPU/RAM and cold-start measurements | **Unverified:** Free metrics unavailable; local heap estimate is not live usage |
| Backups at least every 24 h / 100% successful scheduled restores, tested each release (NFR-5.1/5.2) | **Pending measured evidence:** retention settings alone are insufficient |
| RTO ≤ 4 h / RPO ≤ 24 h (NFR-5.3) | **Pending measured recovery evidence** |
| Availability ≥ 95% during evaluation (NFR-5.4) | **Pending monitoring evidence:** two HTTP checks do not establish uptime |
| 50 concurrent users, p95 < 2.5 s (NFR-1.1) | **Pending authorized load measurement:** not inferred from smoke latency or resource quota |

CI/CD, base-image digest/cache optimization, JVM tuning and future CA rotation remain deferred.
Successful initial staging deployment does not by itself complete all SoW operational acceptance.

### 6. V2.1 staging upgrade (before deploying main)

SCRUM-110 added `V2_1__create_sample_medication_import.sql` to `main`. A runtime built from
`main` refuses a V1/V2-only database with `SCHEMA_NOT_READY` (Flyway is disabled at runtime), so
Render must not switch to `main` until the steps below are done. They are the database owner's
job and need explicit authorization. These steps were completed on Azure staging on 2026-12-11
(record below); keep the table as the pattern for future migrations.

| Step | Who / account | Action | Success criterion | If it fails |
|---|---|---|---|---|
| 1 | Reviewer | Merge PR #9 into `main`; record the merge commit | `main` contains V1, V2 and V2.1 | Do not continue |
| 2 | Administrator | Read-only check: history shows V1/V2 only, both `success=1`, checksums `1238033334` / `270210483` | Exactly two rows, as in Phase 3 | Stop; investigate before any migration |
| 3 | Administrator | `ALTER USER 'pharmassist_migrator'@'%' ACCOUNT UNLOCK;` | Migrator can log in over TLS | Stop; runtime is unaffected |
| 4 | Migrator (one-shot) | Run `MigrationApplication` from an image built from the merge commit, with the Phase 3 staging profile, TLS truststore and migrator credentials. No HTTP server, no published port | Exit 0, `MIGRATION_COMPLETE`, log shows migration to version `2.1` only | Lock migrator again (step 6); review partial DDL; do not retry automatically |
| 5 | Administrator | Verify history: V1/V2 unchanged, V2.1 `success=1` with checksum `-1481248648`; `sample_medication_import` exists (12 application tables). Then `GRANT SELECT, INSERT, UPDATE, DELETE ON pharmassist_staging.sample_medication_import TO 'pharmassist_app'@'%';` | `SHOW GRANTS` for the app lists 12 table DML grants plus `SELECT` on `flyway_schema_history`; nothing else added | Revoke the new grant; keep Render on the feature commit |
| 6 | Administrator | `ALTER USER 'pharmassist_migrator'@'%' ACCOUNT LOCK;` | A new migrator login is rejected with **3118** | Do not deploy until locked |
| 7 | Operator | In Render, deploy the reviewed `main` merge commit (Auto-Deploy stays Off) | Startup log shows `Successfully validated 3 migrations`; `/actuator/health` `UP`; `/api/ping` `ok` | Fix forward on `main`; see the rollback note below |

**Local verification of this upgrade (2026-12-11).** After merging `main` into the SCRUM-114
branch, on official MySQL 8.4.13 only: Maven `clean verify` passed **303** tests (0 failures,
errors or skips; 302 earlier plus a V2.1 migration test); `verify-privilege-separation.ps1 -RunMaven`
passed **73/73** checks, including the V1/V2 → V2.1 upgrade above with the restricted migrator;
`verify-staging.ps1` passed **32/32**. The expected history, the 12-table count and the 48 runtime
DML grants now include V2.1 in both scripts and the database tests.

**Azure staging record (2026-12-11, operator-authorized).** All connections used the admin or
migrator account over TLS 1.3 with `VERIFY_IDENTITY`; credentials were read from temporary files
outside the repository and deleted afterwards.

| Check | Result |
|---|---|
| Preflight | Server `8.4.11-azure`; history V1/V2 only with expected checksums; migrator locked with the Phase 3 grants |
| Migration | Image built from `main` `0a1a01d` (JAR contains V1, V2, V2.1). Two earlier attempts stopped before any schema change (wrong truststore password, then MySQL 1045 for the migrator); the migrator was relocked after each. The third run exited 0: `Current version ... 2`, `Migrating schema ... to version "2.1 - create sample medication import"`, `Successfully applied 1 migration`, `Successfully validated 3 migrations`, `MIGRATION_COMPLETE` |
| History | `1 / 1238033334 / 1`, `2 / 270210483 / 1`, `2.1 / -1481248648 / 1` |
| Schema / grants | 13 tables (12 application + history); `sample_medication_import` empty; app has 49 table privileges (48 DML + history `SELECT`); migrator grants unchanged |
| Migrator lock | `account_locked = Y`; new login rejected with **3118** |
| Render | Manual deploy of `main` `0a1a01d` succeeded; `/api/ping` HTTP 200 `ok` and `/actuator/health` HTTP 200 `UP` at 19:59:57 UTC |
| Evidence | Outside Git; no credential value appears in the 12 database/migration log files (the 13th holds only the public HTTP checks) |

**Rollback note.** The feature-commit runtime knows only V1/V2. With V2.1 applied, its Flyway
validation reports an applied migration it cannot resolve and fails closed (`SCHEMA_NOT_READY`).
So once step 4 succeeds, roll back by fixing forward on `main`, not by redeploying `613e1441…`.
Until step 7, the live service keeps running unchanged on its open connections; if it restarts
between steps 4 and 7, it stays down until `main` is deployed. Do steps 4–7 in one session.

The app grant on `sample_medication_import` follows the same pattern as every other application
table (full DML). Which component performs the sample import is outside SCRUM-114; narrow this
grant if the team decides the runtime only reads it.

### 7. V3/V4 staging upgrade (SCRUM-111)

SCRUM-111 adds `V3__create_medication_section_coverage.sql` and `V4__create_validation_record.sql`.
Both run under the controlled migration process with the existing migrator privileges
(`SELECT, INSERT, CREATE, INDEX, REFERENCES` plus history-only `UPDATE`). V4 creates its unique
index with `CREATE INDEX` and declares its foreign keys in `CREATE TABLE`, so it needs no `ALTER`.
The runtime account gains only table DML on the two new tables. The upgrade follows the steps of
section 6, with these values:

| Step | Change for V3/V4 |
|---|---|
| 2 | History is V1/V2/V2.1, all `success=1`. If V2.1 is still missing, the same job applies V2.1, V3 and V4 in order |
| 4 | The migrator log shows migrations to versions `3` and `4` (and `2.1` if it was pending) and none to `1` or `2` |
| 5 | V3 checksum `871703047`, V4 checksum `772848217`; 14 application tables. Then `GRANT SELECT, INSERT, UPDATE, DELETE` on `pharmassist_staging.medication_section_coverage` and `pharmassist_staging.validation_record` to `'pharmassist_app'@'%'`. `SHOW GRANTS` lists 14 table DML grants plus `SELECT` on `flyway_schema_history` |
| 7 | Startup log shows `Successfully validated 5 migrations` |

**Local verification (2026-12-12).** After merging `main` into the SCRUM-111 branch, on official
MySQL 8.4 only: `verify-privilege-separation.ps1 -RunMaven -DataRepository …` passed **80/80** checks.
These include a V1/V2 → V2.1/V3/V4 upgrade with the restricted migrator, 56 runtime DML grants,
Maven `clean verify` with **312** tests (0 failures, errors or skips) and the SCRUM-119 acceptance
test on the disposable schema (see [docs/scrum-111-acceptance.md](docs/scrum-111-acceptance.md)).
`verify-staging.ps1` passed **32/32** checks, including Flyway V1/V2/V2.1/V3/V4 and 57 runtime
table grants (56 DML plus history `SELECT`). No Azure connection was made.

### 8. V5 staging upgrade (SCRUM-132)

V5 runs after V3/V4 (SCRUM-126) under the same controlled process, with the existing migrator
privileges. The upgrade follows the steps of section 6, with these values:

| Step | Change for V5 |
|---|---|
| 2 | History is V1/V2/V2.1/V3/V4, all `success=1`. If V3/V4 are still pending, the same job applies them first, in order |
| 4 | The migrator log shows a migration to version `5` and none to an earlier, already applied version |
| 5 | V5 checksum `2075387523`; 19 application tables. Then `GRANT SELECT, INSERT, UPDATE, DELETE` on `pharmassist_staging.user_account`, `spring_session`, `spring_session_attributes`, `auth_session_activity` and `auth_rate_limit` to `'pharmassist_app'@'%'`. `SHOW GRANTS` lists 19 table DML grants plus `SELECT` on `flyway_schema_history` (77 table privileges) |
| 7 | Startup log shows `Successfully validated 6 migrations` |

The runtime needs `DELETE` on the session tables: Spring Session removes expired sessions every
minute, and logout deletes the current session. Do not deploy a backend that includes V5 until
these grants are in place. V5 has not been applied to Azure.

The backend that includes SCRUM-132 also needs `PHARMASSIST_RATE_LIMIT_HMAC_KEY` as a runtime secret. Leave `PHARMASSIST_CLIENT_IP_HEADER` empty until the spoofing check in [docs/authentication-api.md](docs/authentication-api.md) §5 has passed.

### 9. V6 staging upgrade (SCRUM-130)

Pending separate migration authorization.

| Check | Expected V6 state |
|---|---|
| Migration history | V1 through V5 unchanged; V6 success=1 |
| V6 checksum | -605039843 |
| Application tables | 21 |
| New runtime grants | SELECT, INSERT, UPDATE, DELETE on patient_tckn and tckn_rate_limit |
| Total privileges | 84 application DML plus history SELECT |
| Migrator | Existing restricted permissions; locked after migration |
| Runtime | Independent TCKN encryption and lookup keys |
| Readiness | Seven validated migrations |

These counts apply to a release ending at V6. For a build containing V7, require eight successful
migrations including V2.1, with V6 before V7 (expected V7 checksum `-553852777`). The three additional
tables are `patient_health_profile`, `patient_profile_list_state` and `patient_profile_entry`.
A build containing V8 requires nine successful migrations (expected V8 checksum `1975835585`) and adds
`excipient` and `excipient_source`. The V8 fixture expects 26 application tables, 104 DML privileges and one history SELECT.
These are verification targets. Applying migrations requires separate authorization.

V6 has not been applied to Azure.

### Sources for the historical comparison (official provider pages)

- Render – Deploy MySQL: <https://render.com/docs/deploy-mysql>
- Render – Databases: <https://render.com/docs/databases>
- Render – Persistent disks: <https://render.com/docs/disks>
- Render – Private network: <https://render.com/docs/private-network>
- Render – Compute plans: <https://render.com/docs/compute-plans>
- Render – Pricing: <https://render.com/pricing>
- Aiven – MySQL free tier retirement: <https://aiven.io/docs/products/mysql/howto/mysql-free-tier-migration-options>
- Aiven – MySQL pricing: <https://aiven.io/pricing/mysql>
- Aiven – Service backups: <https://aiven.io/docs/platform/concepts/service_backups>
- Aiven – SLA: <https://aiven.io/sla>
- Railway – Pricing plans: <https://docs.railway.com/pricing/plans>
- Railway – Free plan: <https://docs.railway.com/pricing/free-plan>
- Railway – MySQL: <https://docs.railway.com/databases/mysql>
- Railway – Backups: <https://docs.railway.com/reference/backups>
- AWS – RDS free tier: <https://aws.amazon.com/rds/free/>
- AWS – RDS for MySQL pricing: <https://aws.amazon.com/rds/mysql/pricing/>
- AWS – RDS automated backups: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/USER_WorkingWithAutomatedBackups.html>
- AWS – RDS point-in-time recovery: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/USER_PIT.html>
- AWS – RDS for MySQL SSL/TLS: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/mysql-ssl-connections.html>
- Google Cloud – Cloud SQL pricing: <https://cloud.google.com/sql/pricing>
- Google Cloud – Cloud SQL free trial instance: <https://docs.cloud.google.com/sql/docs/mysql/free-trial-instance>
- Google Cloud – Cloud SQL high availability: <https://docs.cloud.google.com/sql/docs/mysql/high-availability>
- Google Cloud – Cloud SQL SSL/TLS: <https://docs.cloud.google.com/sql/docs/mysql/configure-ssl-instance>
- Google Cloud – Cloud SQL SLA: <https://cloud.google.com/sql/sla>
- TiDB Cloud – Starter limitations and quotas: <https://docs.pingcap.com/tidbcloud/serverless-limitations/>
- TiDB Cloud – Starter backup and restore: <https://docs.pingcap.com/tidbcloud/backup-and-restore-serverless/>
- TiDB – MySQL compatibility: <https://docs.pingcap.com/tidb/stable/mysql-compatibility>
- Render – Regions: <https://render.com/docs/regions>
- Render – Private services: <https://render.com/docs/private-services>
- Aiven – Developer plan: <https://aiven.io/docs/platform/concepts/free-plan>
- Aiven – List of clouds: <https://aiven.io/docs/platform/reference/list_of_clouds>
- Aiven – MySQL max connections: <https://aiven.io/docs/products/mysql/concepts/max-number-of-connections>
- Aiven – Restrict access (IP filter): <https://aiven.io/docs/platform/howto/restrict-access>
- Aiven – TLS/SSL certificates: <https://aiven.io/docs/platform/concepts/tls-ssl-certificates>
- Aiven – Connect with Java: <https://aiven.io/docs/products/mysql/howto/connect-with-java>
- Railway – Deployment regions: <https://docs.railway.com/reference/deployment-regions>
- Railway – TCP proxy: <https://docs.railway.com/reference/tcp-proxy>
- AWS – RDS Regions: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.RegionsAndAvailabilityZones.html>
- AWS – RDS quotas and max connections: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/CHAP_Limits.html>
- AWS – RDS in a VPC: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/USER_VPC.WorkingWithRDSInstanceinaVPC.html>
- AWS – RDS require TLS: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/mysql-ssl-connections.require-ssl.html>
- AWS – RDS for MySQL TLS versions: <https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/MySQL.Concepts.SSLSupport.html>
- Google Cloud – Cloud SQL locations: <https://docs.cloud.google.com/sql/docs/mysql/locations>
- Google Cloud – Cloud SQL quotas and limits: <https://docs.cloud.google.com/sql/docs/quotas>
- Google Cloud – Cloud SQL authorized networks: <https://docs.cloud.google.com/sql/docs/mysql/authorize-networks>
- TiDB Cloud – Plans: <https://docs.pingcap.com/tidbcloud/select-cluster-tier>
- TiDB Cloud – Secure connections (TLS): <https://docs.pingcap.com/tidbcloud/secure-connections-to-serverless-clusters>
- TiDB Cloud – Firewall rules: <https://docs.pingcap.com/tidbcloud/configure-serverless-firewall-rules-for-public-endpoints>
- MySQL Connector/J – Security properties (`sslMode`, `tlsVersions`): <https://dev.mysql.com/doc/connector-j/en/connector-j-connp-props-security.html>
- MySQL 8.0 – `max_connections`: <https://dev.mysql.com/doc/refman/8.0/en/server-system-variables.html>

## Medication text search (SCRUM-112 / P-17a)

`GET /api/medications/search` searches the local medication catalogue through `JdbcTemplate`.
This implementation has not been deployed. The existing Azure V2.1 / Render `main` deployment
and all SCRUM-114 records above are unchanged; commit `d7114c9` remains part of this feature branch.

### Provisional API contract

Validation and sorting follow the existing client mock at
[`098f492`](https://github.com/pharmassist-yu/pharmassist-client/blob/098f492ab10c6fe09ea962603eedc30de2830b8c/src/services/medicationSearch.ts)
and its [query validator](https://github.com/pharmassist-yu/pharmassist-client/blob/098f492ab10c6fe09ea962603eedc30de2830b8c/src/services/medicationSearchValidation.ts).
The HTTP contract is **provisional until frontend confirmation**; no frontend changes are included.

| Parameter | Rules |
|---|---|
| `query` | Required. Trim and collapse whitespace; 2 or more ASCII/Turkish letters, at most 100 normalized UTF-16 characters. Digits alone are invalid. Allowed: ASCII/Turkish letters, digits, spaces and `./+-(),%&` |
| `filter` | Optional; `name` (default) searches product names, `activeIngredient` searches any Turkish ingredient name. Both use literal partial matching |
| `sortBy` | Optional; `relevance` (default), `nameAsc`, `nameDesc`; values are case-sensitive |

Repeated or unsupported parameter names return HTTP 400. An explicitly empty filter/sort value
is invalid. Underscores, backslashes, quotation marks and unsupported Unicode characters are
rejected by the mock-compatible query allowlist; percent is allowed and treated literally.
The search fold treats `I/İ/ı/i` alike and folds `ç/ğ/ö/ş/ü` and accents, on both query and stored
names. Returned names retain the database spelling. Database values with repeated whitespace
also match normalized queries. All SQL input is bound; `LIKE` escapes `!`, `%` and `_`.

Name sorting uses a per-request Turkish collator. Relevance scores name prefixes first, then
ingredient prefixes, name substrings and ingredient substrings; this ranking considers both
fields even when the filter selects one. Ties use Turkish name order, then numeric product ID
for deterministic same-name results. Different product IDs, strengths and forms stay distinct;
matching one component still returns all components of that product without duplicate products.

Run against a backend explicitly configured for the isolated local dataset, for example:

```sh
curl --get 'http://localhost:8080/api/medications/search' --data-urlencode 'query=parol 500'
curl --get 'http://localhost:8080/api/medications/search' --data-urlencode 'query=ibuprofen' --data-urlencode 'filter=activeIngredient' --data-urlencode 'sortBy=nameAsc'
curl --get 'http://localhost:8080/api/medications/search' --data-urlencode 'query=pedifen cold&flu'
```

The response mirrors the client's `MedicationSearchResult`: `items`, `totalCount` and the applied
`query` (normalized), `filter` and `sortBy`; no pagination is introduced. Example for
`query=parol 500` (the ID is illustrative and depends on the local import):

```json
{
  "items": [{
    "id": "1",
    "name": "PAROL 500 mg tablet",
    "activeIngredients": ["parasetamol"],
    "strength": "500 mg",
    "pharmaceuticalForm": "Tablet"
  }],
  "totalCount": 1,
  "query": "parol 500",
  "filter": "name",
  "sortBy": "relevance"
}
```

IDs are database IDs serialized as strings. No match returns HTTP 200 with
`"items": []` and `"totalCount": 0`. Strength is derived only from verified ingredient rows and
canonical units already supplied by the importer: single-unit doses use `500 mg`, larger
denominators remain explicit (`500 mg / 2 tablet`), concentrations include the denominator
(`120 mg / 5 mL`), and combinations join each complete component with
` + `. No dose is inferred from the product name or converted into a different unit. If any
component is missing, UNVERIFIED or AMBIGUOUS, the entire `strength` field is **omitted** instead
of returning a partial combination or implying that an unknown strength is verified.

HTTP 400 responses consistently contain `code`, `message`, `parameter`, `reason`, for example:

```json
{"code":"INVALID_QUERY","message":"Arama metni en az iki harf içermelidir.","parameter":"query","reason":"too-short"}
```

| Code | HTTP / reason |
|---|---|
| `INVALID_QUERY` | 400; in mock order: `empty`, `invalid-chars`, `too-long`, `digits-only`, `too-short` |
| `INVALID_FILTER` / `INVALID_SORT_BY` | 400; `unsupported` |
| `INVALID_PARAMETER` | 400; `unsupported-or-repeated` |
| `SEARCH_UNAVAILABLE` | 503; fixed safe message, no SQL/connection details |

Frontend confirmation must settle optional strength/formatting, HTTP error-code mapping and exact
cross-runtime collation ties. The client accepts optional string strength; `null` is not sent.
Real database IDs still need medication-details integration. Mock-only `hata`/`detayhata`
sentinels, clinical summaries, tags, OCR, voice and treatment/equivalent recommendations are not
implemented by this endpoint.

### Temporary visibility decision and real-data verification

**Team-leader approval:** the temporary exception below was approved as communicated in the
SCRUM-112 implementation request. It is centralized in `MedicationCatalogRules`, shared by
search and details, does not promote or rewrite any source status, and requires
**mandatory team reassessment before production**:

- Include globally `VERIFIED` products.
- Include `DRAFT` only with VERIFIED product name and form, at least one ingredient, and every
  ingredient relation VERIFIED. There is no separate ingredient-name verification column in V2;
  its relation status is therefore required for DRAFT. Route is not a returned search field and
  is not an additional visibility gate.
- Exclude `IN_REVIEW`, `REJECTED` and `WITHDRAWN`.
- A globally VERIFIED product does not bypass the separate all-components strength check above.
  Search visibility is not a claim that the entire DRAFT record or its clinical sections are verified.
- Every stored `VERIFIED` above counts only under the SCRUM-111 review rule (see
  [docs/scrum-111-acceptance.md](docs/scrum-111-acceptance.md)): the latest `validation_record` in
  the product's dataset version that lists the key in `checked_fields` must be `APPROVED`. The keys
  are `record`, `product_name`, `pharmaceutical_form` and `active_ingredients`. Without that
  approval a VERIFIED record is excluded as `IN_REVIEW`, a DRAFT record with an unreviewed name,
  form or ingredients is excluded, and an unreviewed ingredient's strength is withheld.

Before production, reassess the DRAFT exception, capture the renewed team decision, and confirm
the frontend contract. Missing clinical reviews must not be treated as completed by search access.

All **20 real SCRUM-119 samples** from data commit
[`35e0ae7`](https://github.com/pharmassist-yu/pharmassist-data/tree/35e0ae762189009bd8281ce0cc521d755da70661/samples/scrum-119)
were imported by the unchanged [SCRUM-110 importer](https://github.com/pharmassist-yu/pharmassist-data/tree/35e0ae762189009bd8281ce0cc521d755da70661/source/sample_import)
into a fresh isolated local MySQL 8.4 fixture. Existing V1/V2/V2.1 migrations were reused; no
migration or second importer was added. The operational fixture supplied strict CA/hostname TLS
to the existing importer connection without changing its import logic or source files.

Readback verified **20 products, 29 ingredient relations and 7 combinations**; all 20 products
retain DRAFT, all name/form/route fields retain VERIFIED, and all 29 ingredient rows retain
VERIFIED. All **20 products are searchable** under the approved temporary policy. Original
payload hashes and migration checksums remained unchanged. Shared lookup labels and unit aliases
follow the existing importer (for example, `supozituvar` → `suppository`); source statuses were
not upgraded. Existing local MySQL 8.0/8.4 databases were not used or modified.

Since SCRUM-111 the importer stores the samples as DRAFT with UNVERIFIED fields, and
`scripts/scrum-119-reviews.sql` records the documented review that makes the name, form, route
and ingredient fields VERIFIED.

**SCRUM-111 compatibility verification (2026-12-12, local only).** After synchronizing with
`main` at `1fb6ce8`, `verify-privilege-separation.ps1 -RunMaven -DataRepository` passed all
**82 checks** on a fresh disposable MySQL **8.4.13** fixture. `mvnw clean verify` passed
**403/403** tests, followed by **1/1** `Scrum119TraceabilityAcceptance` test and **30/30**
`MedicationSearchAcceptance` tests, with zero failures, errors or skips. The run used the
SCRUM-111 importer at data commit `23be343` and the 20 original samples at `35e0ae7`.
All 20 reviewed products were searchable; the acceptance cases also verified missing approvals,
superseding rejections and withholding unapproved ingredient strengths.

`MedicationSearchUnitTest` needs no database and runs in every `mvnw verify`. The real-MySQL class
`MedicationSearchAcceptance` follows the SCRUM-111 acceptance convention: its name does not match
Surefire's default includes, so `mvnw clean verify` does not run it against the still-empty
fixture schema. It reuses `@IsolatedDatabaseTest` and its nonce/UUID/CA/manifest gate, and its
edge-case fixtures record their own `APPROVED` reviews. `verify-privilege-separation.ps1
-DataRepository` runs it after the import, the coverage backfill, the documented reviews and
`Scrum119TraceabilityAcceptance`. The script sets `PHARMASSIST_SCRUM112_SAMPLES` to the sample
directory and `PHARMASSIST_IMPORTER_UNIT_CODES` to unit codes exported from the importer's
`unit()`/`UNITS` registry, so canonicalization is not duplicated in the backend:

```powershell
docker build -t pharmassist-backend:scrum112-privsep .
powershell -NoProfile -File scripts/verify-privilege-separation.ps1 -Image pharmassist-backend:scrum112-privsep -RunMaven -DataRepository C:\path\to\pharmassist-data
```

Do not point these tests at Azure, Render or an existing developer database. The verification
used only freshly created local Docker resources and made no Azure or Render requests.

## Medication details (SCRUM-113 / P-32a)

`GET /api/medications/{id}` returns one medication for the client's details screen. `id` is the
`items[].id` value returned by search (the database `medication_id`, as a string). It reads the
existing catalogue and review tables through `JdbcTemplate`; no migration was added. The contract
mirrors the client mock's `MedicationDetails` type at
[`098f492`](https://github.com/pharmassist-yu/pharmassist-client/blob/098f492ab10c6fe09ea962603eedc30de2830b8c/src/services/medicationDetails.ts)
and is **provisional**: the frontend will adapt to it.

```json
{
  "id": "1",
  "name": "PAROL 500 mg tablet",
  "verificationStatus": "unverified",
  "fieldVerification": { "name": "verified", "pharmaceuticalForm": "verified", "routeOfAdministration": "verified" },
  "activeIngredients": [{ "name": "parasetamol", "strength": "500 mg", "verificationStatus": "verified" }],
  "pharmaceuticalForm": "Tablet",
  "routeOfAdministration": "ORAL",
  "overview": null,
  "dosage": null,
  "commonSideEffects": null,
  "precautions": null,
  "tags": [],
  "sources": [{
    "id": "1", "title": "KISA ÜRÜN BİLGİSİ", "publisher": "TİTCK", "documentType": "KÜB",
    "lastUpdated": "2020-02-11", "url": "https://titck.gov.tr/...", "verificationStatus": "unverified"
  }]
}
```

| Field | Source and rule |
|---|---|
| `verificationStatus` | `verified` only for a `VERIFIED` product backed by an approved `record` review; `DRAFT` stays `unverified` even when visible |
| `fieldVerification` | Effective product name/form/route statuses under SCRUM-111: stored `VERIFIED` needs the latest matching field review in the product's dataset version to be `APPROVED`. Without it, `VERIFIED` is reported as `unverified`; no route row is `missing` |
| `activeIngredients[]` | Every ingredient with its own strength (same format as search) and effective status. A stored `VERIFIED` relation requires an approved `active_ingredients` review. Unlike search, an unverified strength is returned, labelled by its own status |
| `routeOfAdministration` | `route_of_administration.name_tr` as stored (imported data holds codes such as `ORAL`); several routes are joined with `, `; `null` when none |
| Clinical fields | `overview`, `dosage`, `commonSideEffects`, `precautions` are `null` and `tags` is `[]`: the schema holds no such content and nothing is generated |
| `sources[]` | Current (non-superseded) documents, KÜB first. `SMPC_KUB` → `KÜB`, `PIL_KT` → `KT`; `lastUpdated` = document version date; `url` is an additional field |
| `sources[].publisher` | `TİTCK` only when the URL host is `titck.gov.tr` or a subdomain; otherwise omitted |
| `sources[].verificationStatus` | Always `unverified`: SCRUM-111 reviews product fields without per-document approval evidence or a review-to-source link. Product approval, document dates and publisher identity do not verify a source document |

Visibility reuses the temporary search policy (now `MedicationCatalogRules`, shared by both
endpoints), preserving SCRUM-112's review-backed visibility and strength rules. A later `REJECTED`
or `NEEDS_CORRECTION` review supersedes an approval for the same field; reviews of other fields
do not change it. Ties on review date use the latest validation ID. Details reads run in a
read-only transaction so product and ingredient statuses use a consistent snapshot.
Errors use the search shape (`code`, `message`, `parameter`, `reason`):

| Case | HTTP | `code` |
|---|---|---|
| `id` is not a positive decimal integer of at most 18 digits | 400 | `INVALID_MEDICATION_ID` |
| No record, or a record outside the visibility policy (`IN_REVIEW`, `REJECTED`, `WITHDRAWN`, DRAFT with unverified required fields) | 404 | `MEDICATION_NOT_FOUND` |
| Database failure | 503 | `DETAILS_UNAVAILABLE` (fixed message, no SQL details) |

`MedicationDetailsUnitTest` covers ID parsing, status mapping, publisher rules, the shared strength
format, explicit nulls and safe errors without a database. `MedicationDetailsAcceptance` follows
the same isolated-test convention as search: it runs explicitly after importing the 20 SCRUM-119
samples, coverage backfill and `scrum-119-reviews.sql`, following traceability and search acceptance.
It reads the sample directory from `PHARMASSIST_SCRUM112_SAMPLES` and canonical unit codes from
`PHARMASSIST_IMPORTER_UNIT_CODES`, both set by the fixture script. Its synthetic fixtures create
their own reviews and roll back after each test.

**SCRUM-111/112 compatibility verification (2026-12-12, local only).** After merging `main`
at `2000b52` and resolving the README and search-policy conflicts, the isolated MySQL **8.4.13**
runner passed **83/83 checks**. `mvnw clean verify` passed **443/443** tests, including **91**
search and **40** details unit/controller tests. The subsequent acceptance runs passed
**1/1** traceability, **30/30** search and **22/22** details tests, with zero failures, errors
or skips. The 20 original samples at data commit `35e0ae7` were imported using the SCRUM-111
importer at `23be343` and reviewed through `scrum-119-reviews.sql`.
The details regressions cover missing and rejected approvals, per-field review ordering,
search/details visibility agreement, unverified ingredient strengths and source documents that
remain unverified despite product approval. The unit suite also verifies safe 503 responses
when opening a database transaction fails. The runner removed its temporary resources and
made no Azure or Render requests.

```powershell
docker build -t pharmassist-backend:scrum113-privsep .
powershell -NoProfile -File scripts/verify-privilege-separation.ps1 -Image pharmassist-backend:scrum113-privsep -RunMaven -DataRepository C:\path\to\pharmassist-data -Scrum119Samples C:\path\to\scrum-119
```
