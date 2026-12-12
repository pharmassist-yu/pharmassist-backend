# PharmAssist — Overall System Architecture

**Issue:** [SCRUM-48 (P-01)](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-48)  
**Status:** Architecture design baseline (AD-01–AD-09).  
**Diagram:** [Architecture overview](architecture.png) · [Editable draw.io source](architecture.drawio)

The diagram shows the live Render Free backend in Frankfurt and Azure MySQL 8.4.11 in Poland
Central. The PNG was re-exported from the draw.io source on 2026-12-11; both show the same labels.
The SCRUM-114 deployment table below records the current database decision.

## 1. Architecture description (one-page core)

### Summary

- One feature-based React Native/Expo/TypeScript client and a Spring Boot modular monolith serve Android, iOS and web.
- MySQL 8.4 LTS is the current target for authoritative persistent application data; a separate Python pipeline imports verified, versioned TİTCK records through the medication dataset module.
- Rule-based clinical information processing, least-privilege access, and isolated service adapters keep external providers outside assessment decisions.

| Component | Responsibility | Communication |
|---|---|---|
| Cross-platform client | Patient UI, read-only personnel UI, admin provisioning; shared components and central API client | REST/JSON/HTTPS (TLS 1.2+); multipart media |
| Spring Boot backend | Nine feature modules; controllers, services and owned repositories; Spring Security | Java service interfaces internally; OpenAPI; intended `/api/v1/` |
| MySQL 8.4 LTS | Accounts, encrypted profiles/TCKN, medications, sources, reminders, history and audit | Spring Data JPA, Connector/J, Flyway; cloud JDBC/TLS |
| Independent data pipeline | Acquire, extract, normalize, validate and version KÜB/KT data; no automatic refresh | Controlled JSON import through dataset module; no direct database writes |
| Search recognition adapters | Server-side Tesseract/Tess4J OCR and Turkish speech recognition; text fallback | Search module → local OCR library or speech provider via HTTPS |
| Information adapter | Turkish explanations from verified findings; validation and template fallback | Information module → LLM via HTTPS; source text and anonymized findings only |
| Email verification adapter | Verify account reactivation; fail closed | Authentication module → email provider via HTTPS; no health data |
| Device capabilities | Camera, microphone, Turkish TTS, offline notifications and pending intake events | Platform APIs; authenticated, idempotent synchronization |

**Security and data flow.** Patients manage their own records; personnel read active patient profiles only; admins provision personnel accounts and assign roles without patient-profile access. Product confirmation precedes rule-based assessment; known risks remain visible even with insufficient information. Deactivation revokes sessions, reactivation requires registered-email verification, media is temporary, and secrets stay outside Git. Synthetic data, encryption, audit logging and verification apply system-wide.

**Deployment.** The backend is live on Render Free in Frankfurt, using Azure Database for MySQL Flexible Server `8.4.11-azure` in Poland Central under the team-approved Azure for Students baseline. The live revision is a feature-branch commit, separate from the reviewed `main` release policy. Phase 3 completed database/account setup and the controlled V1/V2 migration. Local Docker MySQL supports isolated development/tests; 8.4.13 compatibility checks passed, while the existing 8.0 fallback remains preserved. Frontend deployment and approved frontend origins remain pending; Render remains a candidate for frontend hosting. Expo builds target Android/iOS; distribution details remain open. See the live staging record below and Appendix C for remaining verification.

## 2. Appendix A — Architecture decisions

The following nine decisions define the architecture design baseline; they do not imply completed implementation.

| ID | Decision | Rationale and implementation boundaries |
|---|---|---|
| AD-01 | Modular monolith | One Spring Boot deployable with explicit module boundaries; lower operational complexity than microservices. |
| AD-02 | Layered backend, package by feature | Controllers handle API requests; services implement business rules; repositories manage owned data. DTOs and entities where needed. No cross-module repository calls. |
| AD-03 | Feature-based cross-platform client | Shared React Native/Expo/TypeScript code, reusable components, central API client and intended Expo Router navigation. Preserve compatible existing repository structure; platform-specific capabilities where needed. |
| AD-04 | Component communication | REST/JSON/HTTPS, multipart media, internal Java service interfaces, adapter interfaces, JDBC/JPA, OpenAPI and intended `/api/v1/` versioning. No additional message broker or gateway required. |
| AD-05 | Shared MySQL 8.4 LTS target schema per environment | Module-level data ownership, relational constraints, Flyway-only schema evolution, Hibernate validation, environment-based settings. Azure Flexible Server replaces the earlier Aiven recommendation. Local tests stay isolated from cloud; the existing MySQL 8.0 development fallback is retained. |
| AD-06 | Independent medication pipeline | Python, JSON, automated and manual verification, versioned dataset, controlled importer, source version/access/review dates. Invalid records withheld; no runtime TİTCK fetch or automated refresh. Raw files subject to source terms and storage limits. |
| AD-07 | Adapter pattern | Server-side OCR; search → speech; information → LLM; authentication → email; device/browser TTS. Timeouts and text-search, template or written-information fallbacks; failed email verification never bypassed. Reminders use device notifications, not email; email reminders are outside the SoW scope. |
| AD-08 | Defense in depth and least privilege | Spring Security, RBAC, ownership/status checks, masked TCKN, AES-256 or equivalent health-data protection, salted password hashes, 30-minute idle expiry, session invalidation, secure errors, input validation, parameterized queries, CORS, rate limiting and privacy-preserving audit logs. Session mechanism and encryption/key details remain implementation decisions. |
| AD-09 | Data flow and storage | MySQL authoritative for persistent application records; no direct client DB access. Temporary media processing, device-based offline notifications, securely queued intake confirmations and idempotent synchronization. Account deactivation retains records but blocks patient/personnel access. |

### SCRUM-114 database deployment baseline

The following provider, subscription and portal settings were provided by the team/user; they
have not been independently verified through the Azure control plane. Phase 3 SQL/database
verification is recorded separately below.

| Setting | Current decision/reported configuration |
|---|---|
| Provider/subscription/region | Azure Database for MySQL Flexible Server; Azure for Students; Poland Central |
| Target/compute | MySQL 8.4 LTS; `Standard_B1ms`, 1 vCore, 2 GiB RAM |
| Storage | 20 GiB, 360 provisioned IOPS; storage auto-growth disabled |
| Backups/availability | 7-day retention; HA disabled; geo-redundancy disabled |
| Network/security | Public endpoint with restricted IP access; TLS with `VERIFY_IDENTITY`; service-managed encryption |
| Cost | Earlier user-provided estimated monthly list price 18.82 USD; the user now reports an Azure cost display of 0. Actual billing and free-quota applicability remain unverified |

The user reported a West US 2 deployment denial under the subscription's **Allowed resource
deployment regions** policy and successful deployment in Poland Central. Earlier read-only SQL
evidence recorded `8.4.11-azure`, TLS 1.3 with successful hostname verification and
`require_secure_transport=ON`. Local validation used official MySQL **8.4.13**, a different
patch/provider build; it does not fully reproduce Azure-managed behavior. Neither retention
settings nor local compatibility establish SoW restore/availability/performance compliance.

Each staging process retains one secured datasource, disabled Flyway clean and a reviewed-migration-only
policy. Phase 2.1 introduced account separation; the following model includes the Phase 2.2
hardening, validated on local MySQL 8.4.13 and applied to Azure in Phase 3:

- An administrator account manages the database, users and grants.
- A TLS-only `pharmassist_migrator` account has only schema-scoped `SELECT, INSERT, CREATE, INDEX,
  REFERENCES` for current migrations (V1, V2, V2.1, V3, V4), plus UPDATE only on Flyway history for its `SELECT ... FOR UPDATE`
  lock. No application-table UPDATE, DELETE, ALTER, DROP, global privileges or GRANT OPTION. Initial
  history pregrant includes CREATE (required before the table exists); the redundant table CREATE
  is revoked after Flyway creates history. It runs without HTTP and is locked afterwards.
- A TLS-only `pharmassist_app` account has DML on the application tables and read-only access to
  the Flyway history. The runtime uses it with `SPRING_FLYWAY_ENABLED=false`.
- The required order is authorized read-only preflight, provisioning, reviewed one-shot migration,
  exact history/grant verification, runtime grants, migrator lock/login-rejection verification, then
  runtime start. Phase 3 verified the database/account operations on the selected Azure server;
  the backend is now deployed on Render. Actual billing remains unverified.
- The cloud image rejects non-app runtime identities and missing/enabled automatic Flyway before
  a connection opens. The separate migration launcher requires the migrator identity in its dedicated
  non-web context. Within either process, separate Flyway datasource settings remain prohibited.
- A readiness gate stops the runtime before Hibernate and the web server start if the database is
  unreachable (`DATABASE_UNAVAILABLE`) or the schema history does not exactly match the packaged
  migrations (`SCHEMA_NOT_READY`). It does not grant the app permission to migrate or inspect account
  management metadata; exact grants and the migrator lock are checked separately by the administrator.

Database tests run only through a fail-closed isolation gate, which accepts only a loopback,
manifest-bound disposable fixture and rejects cloud targets before any connection. Final datasource
binding and each connection request are checked against the verified fixture, including late dynamic
URL, TLS, credential and schema/catalog overrides. The test account is restricted to its random local
test schema and is never provisioned on Azure.

Phase 3 completed the Azure schema, accounts, minimum grants, migration and app-account schema
readiness verification. Its provider-CA truststore authenticated the Azure connection, and the
Render backend now starts with runtime truststore delivery. Future CA rotation procedures, actual
billing/free-quota eligibility and measured restore, availability and performance acceptance remain
unverified. Service-managed encryption does not complete the application health-data protection
decisions in AD-08. Authentication and API-hosting decisions are unchanged.

### SCRUM-114 live staging deployment

| Item | Current deployment / evidence |
|---|---|
| Backend | [pharmassist-backend-staging.onrender.com](https://pharmassist-backend-staging.onrender.com); Render Free, Frankfurt |
| Live commit | `main` at `0a1a01d` since 2026-12-11 (after PR #9). Initial deployment was `613e1441c7d20598dc8c16bb60b11abf3ddd7d86` from `feature/SCRUM-114-initial-staging-environment` |
| Database | Azure MySQL `8.4.11-azure`, Poland Central; V1/V2 already applied once in Phase 3. V2.1 (SCRUM-110) applied on 2026-12-11 with checksum `-1481248648`; migrator relocked |
| Render outbound ranges | `74.220.51.0/24` and `74.220.59.0/24` |
| Endpoint observations | Independent HTTPS GETs at **2026-12-11 16:49:46 UTC** returned **HTTP 200** for `/api/ping` and `/actuator/health`; ping returned `status=ok`. A follow-up HTTPS GET during the same verification session independently confirmed health HTTP 200 and UTF-8-decoded `status=UP` |
| Frontend / CORS | Frontend pending; temporary exact origin `https://pharmassist.invalid` retained. This does not block backend deployment or checks without an Origin header; replace it with approved frontend origins before integration |
| Cost displays | User-reported Azure 0 and Render $0. These displays do not establish remaining credits, Spend Limit configuration, unbilled usage or future charges |
| Resource measurements | The user reports CPU/RAM metrics are unavailable on Render Free; no measured resource-usage or capacity claim is made |

This live staging deployment uses the feature commit recorded above; it is not a deployment from
`main`. The general policy for future releases and migrations remains reviewed code merged to
`main`, as described in the [README](../README.md). Do not repeat database/account bootstrap or
V1/V2 when deploying the backend.

**Before deploying `main` (V2.1).** A runtime built from `main` refuses the current V1/V2-only
staging database with `SCHEMA_NOT_READY`. An authorized administrator must first unlock the
migrator, run the one-shot migrator (it applies only V2.1, checksum `-1481248648`), grant the app
`SELECT, INSERT, UPDATE, DELETE` on `sample_medication_import`, and lock the migrator again
(new login rejected with 3118). Only then switch Render to the merged `main` commit and expect
`Successfully validated 3 migrations`. Once V2.1 is applied, the feature-commit runtime also fails
closed, so do these steps in one session. The full runbook is in the README, section 6. This
sequence was verified locally and then completed on Azure staging on 2026-12-11; Render now runs
`main` `0a1a01d` with ping `ok` and health `UP`.

Successful ping and health observations demonstrate the observed
endpoint state, not restore/RTO/RPO, sustained availability, 50-user performance or frontend
acceptance. Successful restore, RTO ≤ 4 h, RPO ≤ 24 h, availability ≥ 95% and 50 concurrent users
with p95 < 2.5 s still require measured evidence. Frontend integration remains separate pending work.

### Data flow and storage boundaries

| Flow / data | Architecture boundary |
|---|---|
| Search and assessment | Client input → search/recognition → verified candidates → explicit patient confirmation → rule-based risk/equivalent services reading the profile and dataset through module interfaces → source-linked result → optional validated Turkish explanation / TTS. Known risks remain visible even if information is insufficient. |
| Personnel access | Authorized personnel → API/security → personnel module → active-account and profile services → limited read-only response; access is logged. No personnel medication search, assessment, equivalent recommendations or intake-history reports. |
| Administrator | Personnel account creation and role assignment only within agreed SoW scope; no patient-profile access or clinical tools. Retained-record internal access policy remains to be documented separately. |
| Reminders | MySQL schedules → mobile local notifications (permission required); securely queued offline confirmations → authenticated API → idempotent sync to MySQL. Unconfirmed dose after two hours is “not marked as taken,” not confirmed non-adherence. |
| Medication data | Official documents and raw/processed files in a controlled pipeline workspace (physical storage location open under OD-09); versioned validated JSON plus provenance; authorized importer calls the dataset module, which validates and persists the records through its owned repository. No direct pipeline-to-persistence/database writes. Runtime reads verified MySQL data only. |
| Sensitive data and secrets | MySQL: protected health profiles/TCKN, salted password hashes, audit metadata without full health profiles. Environment variables or secret manager: credentials/API keys. Images/audio temporary, not persistently retained by default. Session storage to be selected under SCRUM-105. |

## 3. Appendix B — Epic-to-component mapping

| Epic | Architecture component | Responsibility |
|---|---|---|
| [SCRUM-20](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-20) | Cross-platform client; backend foundation | Shared UI, API and platform integration |
| [SCRUM-21](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-21) | Authentication & roles | Registration, login, TCKN, role assignment, deactivation/reactivation |
| [SCRUM-22](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-22) | Health profile | Conditions, allergies, demographics, current medications and dosage |
| [SCRUM-23](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-23) | Medication dataset; independent pipeline; MySQL | Verified data, provenance and controlled imports |
| [SCRUM-24](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-24) | Medication search; OCR/speech adapters | Text, image, voice, candidates and confirmation |
| [SCRUM-25](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-25) | Rule-based risk assessment | Documented risks and insufficient information |
| [SCRUM-26](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-26) | Equivalent assessment | All ingredients, respective strengths, form, route; profile screening |
| [SCRUM-27](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-27) | Information presentation; LLM adapter; device TTS | Source-linked Turkish explanations and validation/fallback |
| [SCRUM-28](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-28) | Personnel panel | Active-patient search and read-only profile access |
| [SCRUM-29](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-29) | Cross-cutting verification, security & deployment | Testing, security, performance, deployment and recovery |
| [SCRUM-96](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-96) | Reminders & intake history; device APIs | Schedules, offline notifications, confirmation and history |

## 4. Appendix C — Open decisions and resolution tracking

The architecture decisions are selected; the following lower-level choices remain open or require confirmation. Jira references identify related work; where a resolution task is not confirmed, the reference is marked as provisional.

| ID | Remaining decision / verification | Related Jira issues | Status |
|---|---|---|---|
| OD-01 | Complete Azure billing/quota and control-plane configuration verification, future CA rotation procedures and measured restore/operational checks | [SCRUM-102](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-102), [SCRUM-114](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-114), [SCRUM-89](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-89) | Azure Phase 3 complete; backend live on Render Free / Frankfurt from the recorded feature commit; billing and operational acceptance remain unverified |
| OD-02 | Confirm existing Expo/Java versions, API route compatibility, Render API/web hosting configuration and Expo mobile build/distribution approach | [SCRUM-50](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-50), [SCRUM-98](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-98), [SCRUM-100](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-100), [SCRUM-101](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-101), [SCRUM-89](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-89) | Foundation tasks reported Done; versions not fully verified |
| OD-03 | Select session/token mechanism, secure TCKN lookup/key management | [SCRUM-105](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-105), [SCRUM-52](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-52), [SCRUM-53](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-53), [SCRUM-55](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-55), [SCRUM-51](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-51) | Authentication design in progress; email provider tracked separately in OD-08 |
| OD-04 | Confirm schema, source access, extraction, validation and import implementation against selected pipeline | [SCRUM-61](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-61), [SCRUM-62](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-62), [SCRUM-63](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-63), [SCRUM-64](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-64), [SCRUM-65](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-65), [SCRUM-106](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-106), [SCRUM-107](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-107), [SCRUM-108](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-108) | Schema design reported Done; extraction/access under review; exact contracts not verified |
| OD-05 | OCR configuration and Turkish speech recognition provider/feasibility | [SCRUM-67](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-67), [SCRUM-68](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-68) | Open; provider and implementation tests pending |
| OD-06 | LLM provider, factual validation implementation and TTS platform compatibility | [SCRUM-80](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-80), [SCRUM-81](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-81), [SCRUM-82](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-82) | Open; LLM cannot determine assessment results |
| OD-07 | Mobile notification library, offline sync conflict handling, web reminder behavior | [SCRUM-96](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-96) | Open; provisional epic-level reference (specific resolution task not confirmed). |
| OD-08 | Select email verification provider, expiry/retry behavior and secure integration for account reactivation | [SCRUM-21](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-21), [SCRUM-105](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-105) (candidate) | Open; SCRUM-105 is a candidate resolution task; email scope not confirmed. |
| OD-09 | Decide physical storage for source PDFs and raw/processed data (controlled local workspace, private object storage or repository for permitted small files); define access, provenance, retention and reproducibility | [SCRUM-62](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-62), [SCRUM-65](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-65), [SCRUM-107](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-107) (candidate) | Open; related pipeline tasks are candidate resolution references. |

## 5. Requirements baseline and implementation evidence

- SoW §§3, 6.1–6.6, 7.1, 8, 9, 11, 12 and 15 form the requirements baseline. MySQL 8 supersedes the PostgreSQL references in P-01 and SoW §§9 (T1) and 12; those references require a separate documentation correction. P-01 groups OCR with external services; this design places Tesseract/Tess4J inside the backend behind an adapter, without requiring a remote OCR service.
- Historical evidence: [SCRUM-102](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-102) and [merged backend PR #2](https://github.com/pharmassist-yu/pharmassist-backend/pull/2) report MySQL/JPA/Connector/J/Flyway integration, V1 migration and 12 passing tests. The earlier Aiven recommendation and provider comparison are retained as history in the [README](../README.md); the current decision is Azure Flexible Server with MySQL 8.4 LTS. The SoW's PostgreSQL/hosting references need separate baseline correction; this change does not alter its requirements.
- SCRUM-114 local evidence on 2026-12-08: official MySQL 8.4.13 image `mysql:8.4@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378`; Maven `clean verify` passed 202 tests with 0 failures/errors/skips (33 database-dependent, 164 configuration, 5 MVC); 30/30 Docker/security checks and 12/12 additional runtime/preservation checks passed. V1/V2 validated and retained their checksums across database/application restarts. Schema tests exercised constraints, relationships and synthetic numeric/Unicode/time data on real 8.4.13. Details and limitations are in the [README](../README.md).
- SCRUM-114 Phase 2.1 historical evidence on 2026-12-08 (local only): 259 Maven tests and 39/39 privilege-separation script checks passed on disposable MySQL 8.4.13, covering test isolation, account separation, one-shot migration, readiness and deployment order. The historical staging run passed 30/30. Results and limitations are in the [README](../README.md).
- SCRUM-114 Phase 2.2 evidence produced on 2026-12-08: Maven `clean verify` passed **302 tests** with no failures/errors/skips, retaining all 259 earlier tests and adding **43** (24 late-override isolation regressions and 19 cloud-boundary checks). The 33 database-dependent tests ran on real isolated MySQL 8.4.13; all 81 isolation tests passed. The privilege-separation script passed **69/69** checks, including five-schema-grant calibration failure followed by successful history-only UPDATE, exact deployment preflight, two actual MySQL argv secret inspections, and seven distinct readiness/connection failure scenarios with no HTTP startup. Documentation and final staging verification resumed on 2026-12-11; the earlier evidence dates remain unchanged.
- SCRUM-114 final local staging evidence on **2026-12-11**: `verify-staging.ps1` exited 0 with **32/32 checks passed** (`docker-staging-2026-12-11.log`), covering verified TLS, ping/health, exact wrong-hostname/CA rejection, local port behavior, the immutable cloud marker and runtime-payload source/secret absence. This local result is separate from the 2026-12-08 Maven and privilege evidence; that verification run performed no Azure deployment.
- SCRUM-114 Phase 3 completed on **2026-12-11** against Azure MySQL `8.4.11-azure`: `pharmassist_staging` was created with `utf8mb4` / `utf8mb4_unicode_ci`; the one-shot migrator applied V1/V2 once with checksums `1238033334` / `270210483`. Verification confirmed 11 application tables, 15 foreign keys, 5 enforced CHECK constraints, exact minimum account grants, app TLS 1.3 and production schema readiness. The migrator is locked and a new login was rejected with MySQL **3118**. That database setup did not deploy a backend HTTP service or run the automated database test suite against Azure; Render was still in preparation at that stage.
- The later live Render staging revision, URL, regions, outbound ranges and endpoint observations are recorded in the live staging table above. This deployment has not merged the feature commit into `main` and does not establish NFR operational acceptance.
- SCRUM-114 V2.1 synchronization on **2026-12-11** (after merging `main` with SCRUM-110), local only on official MySQL 8.4.13: Maven `clean verify` passed **303** tests with 0 failures/errors/skips; the privilege-separation script passed **73/73** checks, including a V1/V2 → V2.1 upgrade with the restricted migrator; the Docker/staging security script passed **32/32**. No Azure connection was made.
- The editable diagram records Azure MySQL 8.4.11 / Poland Central, V1/V2 applied once and the live Render Free backend in Frankfurt. `architecture.png` was re-exported from this draw.io source on 2026-12-11 and shows the same labels.
- During the earlier local compatibility and Phase 2 verification runs, the isolated 8.4 database used host loopback port 3308; existing 8.0 resources were preserved and not retested. Earlier Azure read-only evidence was preserved before Maven clean. Those local runs performed no cloud writes, migrations, database/user creation or automated cloud tests. Their results and the completed Phase 3 database setup do not establish actual billing or NFR-5.x acceptance; measured restore/RTO/RPO, availability and load checks remain required.
