#!/usr/bin/env node
// SCRUM-123 / P-40b: read-only smoke tests for the PharmAssist staging backend.
//
// Only anonymous GET and OPTIONS requests are sent. No credentials are needed or read, and nothing
// is written to the database. Never run Maven or database tests against staging.
//
// Usage (Node 20+, no dependencies):
//   node scripts/smoke-staging.mjs [--base-url https://...] [--origin https://pharmassist.invalid]
//        [--sample-query parol] [--evidence-dir D:\path\outside\repo] [--timeout 120]
//        [--report docs/testing/staging-smoke-test-report.md] [--render-commit 0a1a01d]
//        [--flyway-validated 10] [--run-type cold|warm]
//        [--denied-origin https://a.example,https://b.example] [--redacted-samples]
//        [--previous <evidence.json from an earlier run>]
//
// --report writes the filled-in smoke test report (environment, results, defect candidates and the
// readiness assessment). Render commit and the Flyway log line cannot be read over HTTP: pass them
// as options, or the report marks them "to fill in".
//
// SCRUM-148 additions: --denied-origin (comma-separated, default includes the old placeholder
// https://pharmassist.invalid), per-check latency, --redacted-samples (short masked body excerpts
// written to --evidence-dir), and --previous (adds a before/after table to the report).
//
// Exit code: 0 = no FAIL, 1 = at least one FAIL, 2 = usage error.
// Statuses: PASS, FAIL, SKIP (could not be evaluated), OBS (observation only, never fails the run).
import http from 'node:http';
import https from 'node:https';
import tls from 'node:tls';
import fs from 'node:fs';
import path from 'node:path';
import { performance } from 'node:perf_hooks';

const args = parseArgs(process.argv.slice(2));
const BASE = (args['base-url'] ?? 'https://pharmassist-backend-staging.onrender.com').replace(/\/+$/, '');
const ALLOWED_ORIGIN = args.origin ?? 'https://pharmassist.invalid';
const SAMPLE_QUERY = args['sample-query'] ?? 'parol';
const WARMUP_SECONDS = Number(args.timeout ?? 120);
const EVIDENCE_DIR = args['evidence-dir'];
const DENIED_ORIGINS = (args['denied-origin'] ?? 'https://evil.example,http://localhost:8081,https://pharmassist.invalid')
  .split(',').map((o) => o.trim()).filter((o) => o && o !== ALLOWED_ORIGIN);
const SAMPLES = Object.hasOwn(args, 'redacted-samples');
const sampleStore = {};
let lastMs;
const url = new URL(BASE);
const isHttps = url.protocol === 'https:';

const results = [];
const runStarted = new Date();
let coldStartSeconds;
const captured = []; // every response (status, headers, body) for the secret scan

function parseArgs(argv) {
  const out = {};
  for (let i = 0; i < argv.length; i += 1) {
    if (!argv[i].startsWith('--')) {
      console.error(`Unexpected argument: ${argv[i]}`);
      process.exit(2);
    }
    const key = argv[i].slice(2);
    if (key === 'redacted-samples') {
      out[key] = 'true';
      continue;
    }
    out[key] = argv[i + 1];
    i += 1;
  }
  return out;
}

function request(method, pathAndQuery, { headers = {}, timeoutMs = 30000, base = BASE } = {}) {
  const target = new URL(pathAndQuery, base + '/');
  const lib = target.protocol === 'https:' ? https : http;
  const started = performance.now();
  return new Promise((resolve) => {
    const req = lib.request(
      target,
      { method, headers: { 'User-Agent': 'pharmassist-smoke/1.0', Accept: 'application/json', ...headers }, timeout: timeoutMs },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          const body = Buffer.concat(chunks).toString('utf8');
          const out = { ok: true, status: res.statusCode, headers: res.headers, body, ms: Math.round(performance.now() - started), label: `${method} ${pathAndQuery}` };
          captured.push(out);
          lastMs = out.ms;
          resolve(out);
        });
      },
    );
    req.on('timeout', () => req.destroy(new Error('timeout')));
    req.on('error', (error) => resolve({ ok: false, error: error.code ?? error.message, ms: Math.round(performance.now() - started), label: `${method} ${pathAndQuery}` }));
    req.end();
  });
}

function json(res) {
  try { return JSON.parse(res.body); } catch { return undefined; }
}

// Evidence, samples and the report must never hold raw response text: a server error or a validation
// message can echo what was sent. Only these fields are kept, strings are capped and masked, and
// anything else (message, url, unknown fields, non-JSON bodies) is dropped.
const SAFE_KEYS = new Set(['status', 'groups', 'id', 'name', 'strength',
  'pharmaceuticalForm', 'verificationStatus', 'totalCount', 'items', 'activeIngredients', 'sources', 'tags',
  'overview', 'fieldVerification']);

// Error responses (HTTP >= 400) are reduced to the status plus code, parameter and reason, and each of
// those is kept only when it is a value the backend contract defines (search and details controllers,
// AuthError). Any other value is replaced by a fixed phrase, so a server that echoes input into an error
// cannot put it into the evidence. A body that is not a JSON object is recorded by type and size only.
const KNOWN_ERROR = {
  code: new Set(['INVALID_QUERY', 'INVALID_FILTER', 'INVALID_SORT_BY', 'INVALID_PARAMETER', 'INVALID_MEDICATION_ID',
    'MEDICATION_NOT_FOUND', 'SEARCH_UNAVAILABLE', 'DETAILS_UNAVAILABLE', 'UNAUTHENTICATED', 'FORBIDDEN', 'CSRF_INVALID',
    'INTERNAL_ERROR']),
  parameter: new Set(['query', 'filter', 'sortBy', 'id', 'parameters']),
  reason: new Set(['empty', 'invalid-chars', 'too-long', 'digits-only', 'too-short', 'unsupported',
    'unsupported-or-repeated', 'invalid', 'not-found']),
};
const UNEXPECTED = '[unexpected value]';

function bodyKind(res, parsed) {
  const bytes = Buffer.byteLength(res.body ?? '', 'utf8');
  if (parsed === undefined) return `non-JSON body (${bytes} bytes)`;
  if (parsed === null) return `JSON null (${bytes} bytes)`;
  if (Array.isArray(parsed)) return `JSON array (${bytes} bytes)`;
  return `JSON ${typeof parsed} (${bytes} bytes)`;
}

function safeError(res, parsed) {
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return { status: res.status, body: bodyKind(res, parsed) };
  const out = { status: res.status };
  for (const key of Object.keys(KNOWN_ERROR)) {
    if (!(key in parsed)) continue;
    const v = parsed[key];
    out[key] = v === null ? null : typeof v === 'string' && KNOWN_ERROR[key].has(v) ? v : UNEXPECTED;
  }
  return out;
}

function maskText(text) {
  let out = String(text).slice(0, 80);
  for (const re of SECRET_PATTERNS) out = out.replace(new RegExp(re.source, `${re.flags.replace('g', '')}g`), '[REDACTED]');
  return out;
}

function safeValue(value, depth = 0) {
  if (value === null || typeof value === 'number' || typeof value === 'boolean') return value;
  if (typeof value === 'string') return maskText(value);
  if (Array.isArray(value)) return { count: value.length, first: depth < 3 && value.length ? safeValue(value[0], depth + 1) : undefined };
  if (typeof value === 'object' && depth < 3) {
    const out = {};
    for (const [k, v] of Object.entries(value)) if (SAFE_KEYS.has(k)) out[k] = safeValue(v, depth + 1);
    return out;
  }
  return undefined;
}

function brief(res) {
  if (!res?.ok) return 'no response';
  const parsed = json(res);
  if (res.status >= 400) return JSON.stringify(safeError(res, parsed));
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return bodyKind(res, parsed);
  return JSON.stringify(safeValue(parsed)).slice(0, 300);
}

function sample(name, res) {
  if (!SAMPLES || !res?.ok) return;
  sampleStore[name] = { status: res.status, ms: res.ms, body: brief(res) };
}

function record(id, title, status, expected, actual, ac = '') {
  results.push({ id, title, status, expected, actual, ac, ms: lastMs, at: new Date().toISOString() });
  console.log(`${status.padEnd(4)} ${id.padEnd(4)} ${title}${status === 'PASS' ? '' : `\n         expected: ${expected}\n         actual:   ${actual}`}`);
}

function check(id, title, condition, expected, actual, ac) {
  record(id, title, condition ? 'PASS' : 'FAIL', expected, actual, ac);
}

const describe = (res) => (res.ok ? `HTTP ${res.status} in ${res.ms} ms` : `no response (${res.error})`);

async function warmUp() {
  const deadline = Date.now() + WARMUP_SECONDS * 1000;
  const started = performance.now();
  let last;
  while (Date.now() < deadline) {
    last = await request('GET', '/actuator/health', { timeoutMs: 30000 });
    if (last.ok && last.status === 200) {
      const seconds = ((performance.now() - started) / 1000).toFixed(1);
      return { ok: true, seconds, res: last };
    }
    await new Promise((r) => setTimeout(r, 3000));
  }
  return { ok: false, seconds: ((performance.now() - started) / 1000).toFixed(1), res: last };
}

function tlsInfo() {
  return new Promise((resolve) => {
    const socket = tls.connect({ host: url.hostname, port: Number(url.port || 443), servername: url.hostname, minVersion: 'TLSv1.2' }, () => {
      const info = { authorized: socket.authorized, authError: socket.authorizationError, protocol: socket.getProtocol(), validTo: socket.getPeerCertificate().valid_to };
      socket.end();
      resolve(info);
    });
    socket.setTimeout(15000, () => socket.destroy(new Error('timeout')));
    socket.on('error', (error) => resolve({ error: error.code ?? error.message }));
  });
}

function tlsLegacyRejected() {
  // The server must refuse TLS 1.0/1.1. A refusal (error) is the expected result.
  return new Promise((resolve) => {
    const socket = tls.connect({ host: url.hostname, port: Number(url.port || 443), servername: url.hostname, maxVersion: 'TLSv1.1', minVersion: 'TLSv1', ciphers: 'DEFAULT:@SECLEVEL=0' }, () => {
      socket.end();
      resolve(false);
    });
    socket.setTimeout(15000, () => socket.destroy(new Error('timeout')));
    socket.on('error', () => resolve(true));
  });
}

const NOT_EXPOSED = [401, 403, 404];
// An allowed preflight must be a successful response that carries the expected header: a 4xx/5xx
// with the header must not pass.
const corsAllowed = (res) => res.ok && res.status >= 200 && res.status < 300 && res.headers['access-control-allow-origin'] === ALLOWED_ORIGIN;
// The raw Access-Control-Allow-Origin value is used only for the comparison. Output (console, evidence JSON,
// report) gets one of three fixed phrases, never the server's text.
const originState = (res) => {
  const v = res.headers?.['access-control-allow-origin'];
  if (v === undefined) return 'absent';
  return v === ALLOWED_ORIGIN ? 'matches approved origin' : 'unexpected value';
};
const credentialsState = (res) => {
  const v = res.headers?.['access-control-allow-credentials'];
  return v === undefined ? 'absent' : v === 'true' ? 'true' : 'unexpected value';
};
const varyState = (res) => {
  const v = res.headers?.vary;
  return v === undefined ? 'absent' : /(^|,\s*)origin(\s*,|$)/i.test(v) ? 'includes Origin' : 'does not include Origin';
};
const hstsState = (v) => (v === undefined ? 'absent' : /^max-age=\d+(\s*;\s*includeSubDomains)?(\s*;\s*preload)?$/i.test(v.trim()) ? v.trim() : 'unexpected value');
const corsDenied = (res) => res.ok && res.status === 403 && !res.headers['access-control-allow-origin']
  && res.headers['access-control-allow-credentials'] !== 'true';

const SECRET_PATTERNS = [
  /jdbc:/i, /DB_(URL|USERNAME|PASSWORD|TRUSTSTORE)/i, /password/i, /truststore/i, /mysql\.database\.azure\.com/i,
  /pharmassist_(app|migrator)/i, /\bat (com|org|java)\.[\w.$]+\(/, /"trace"\s*:/, /"exception"\s*:/,
  /stack ?trace/i, /SQLException|SQLSyntaxError|HikariPool/i,
];

async function main() {
  console.log(`Staging smoke test\nBase URL: ${BASE}\nCORS origin under test: ${ALLOWED_ORIGIN}\nMust be rejected: ${DENIED_ORIGINS.join(', ')}\nStarted: ${new Date().toISOString()}\n`);

  // S1 warm-up / cold start
  const warm = await warmUp();
  coldStartSeconds = warm.ok ? warm.seconds : undefined;
  check('S1', 'Backend reachable; time to first healthy response (cold start)', warm.ok,
    `200 from /actuator/health within ${WARMUP_SECONDS} s`, warm.ok ? `healthy after ${warm.seconds} s` : `no healthy response after ${warm.seconds} s (${describe(warm.res ?? { ok: false, error: 'none' })})`, '2');
  if (!warm.ok) {
    console.log('\nBackend not reachable; remaining checks skipped.');
    return finish();
  }

  // S2 ping
  const ping = await request('GET', '/api/ping');
  check('S2', 'GET /api/ping', ping.ok && ping.status === 200 && json(ping)?.status === 'ok' && /application\/json/.test(ping.headers['content-type'] ?? ''),
    '200, {"status":"ok"}, application/json', `${describe(ping)} body=${brief(ping)}`, '2,3');

  sample('ping', ping);

  // S3 health
  const health = await request('GET', '/actuator/health');
  sample('health', health);
  const healthBody = json(health);
  check('S3', 'GET /actuator/health', health.ok && health.status === 200 && healthBody?.status === 'UP' && Object.keys(healthBody).every((k) => ['status', 'groups'].includes(k)),
    '200, status UP, no components/details (a `groups` list is allowed)', `${describe(health)} body=${brief(health)}`, '4,8');

  // S4 DB connectivity (application level). Health UP includes the datasource indicator.
  const dbLive = health.ok && health.status === 200 && healthBody?.status === 'UP';
  record('S4', 'Database connectivity (application level)', dbLive ? 'PASS' : 'FAIL',
    '/actuator/health UP (includes datasource check). Also confirm in Render log: "Successfully validated N migrations", no SCHEMA_NOT_READY',
    dbLive ? 'health UP; Render log line must be confirmed manually' : 'health not UP', '5');

  // S5 http -> https
  if (isHttps) {
    const plain = await request('GET', '/api/ping', { base: `http://${url.host}`, timeoutMs: 20000 });
    const loc = plain.headers?.location ?? '';
    const refused = !plain.ok;
    const redirected = plain.ok && [301, 302, 307, 308].includes(plain.status) && loc.startsWith('https://');
    check('S5', 'Plain HTTP is refused or redirected to HTTPS', refused || redirected,
      'redirect (301/302/307/308) to https:// or connection refused', plain.ok ? `${describe(plain)} location=${loc === '' ? 'absent' : loc.startsWith(`https://${url.host}`) ? 'https, same host' : 'unexpected value'}` : `refused (${plain.error})`, '7');

    // S6 TLS
    const info = await tlsInfo();
    check('S6a', 'TLS certificate valid for the hostname', !info.error && info.authorized === true, 'valid chain and hostname',
      info.error ? `error ${info.error}` : `authorized=${info.authorized} ${info.authError ?? ''} protocol=${info.protocol} validTo=${info.validTo}`, '7');
    const legacyRejected = await tlsLegacyRejected();
    check('S6b', 'TLS 1.0/1.1 rejected', legacyRejected, 'handshake with TLS 1.0/1.1 fails', legacyRejected ? 'rejected' : 'accepted', '7');
    record('S6c', 'HSTS header (observation)', 'OBS', 'Strict-Transport-Security present (nice to have)',
      hstsState(health.headers?.['strict-transport-security']), '7');
  } else {
    record('S5', 'HTTPS checks', 'SKIP', 'https base URL', `base URL is ${url.protocol}`, '7');
  }

  // S7-S9 CORS
  const preflight = (origin, p = '/api/ping') => request('OPTIONS', p, { headers: { Origin: origin, 'Access-Control-Request-Method': 'GET' } });
  const allowed = await preflight(ALLOWED_ORIGIN);
  check('S7', 'CORS preflight allowed for the configured origin', corsAllowed(allowed),
    `HTTP 2xx and Access-Control-Allow-Origin: ${ALLOWED_ORIGIN}`, `${describe(allowed)} allow-origin=${originState(allowed)}`, '7');
  for (const origin of DENIED_ORIGINS) {
    const denied = await preflight(origin);
    check('S8', `CORS preflight denied for ${origin}`, corsDenied(denied),
      'HTTP 403 and no Access-Control-Allow-Origin header', `${describe(denied)} allow-origin=${originState(denied)}`, '7');
  }
  // S9: credentialed CORS is allowed (SCRUM-128), but only for the exact approved origin. A wildcard origin,
  // or Allow-Credentials: true on a response that does not echo exactly the approved origin, is a failure.
  const badCors = captured.filter((r) => {
    const origin = r.headers?.['access-control-allow-origin'];
    return origin === '*' || (r.headers?.['access-control-allow-credentials'] === 'true' && origin !== ALLOWED_ORIGIN);
  });
  check('S9', 'No wildcard origin; Allow-Credentials only together with the exact approved origin', badCors.length === 0,
    'no `*` origin, and Access-Control-Allow-Credentials: true only on responses with Access-Control-Allow-Origin equal to the approved origin',
    badCors.map((r) => r.label).join(', ') || 'none', '7,8');
  record('S9b', 'Credentialed CORS and Vary on the allowed preflight (observation)', 'OBS',
    'Allow-Credentials: true and Vary: Origin when credentialed CORS is enabled',
    `allow-credentials=${credentialsState(allowed)} vary=${varyState(allowed)}`, '7');

  // S10 actuator lock-down
  for (const p of ['/actuator/env', '/actuator/configprops', '/actuator/beans', '/actuator/heapdump', '/actuator/info', '/actuator/mappings', '/actuator/metrics', '/actuator/loggers']) {
    const r = await request('GET', p);
    check('S10', `${p} not exposed`, r.ok && NOT_EXPOSED.includes(r.status) && !SECRET_PATTERNS.some((re) => re.test(r.body)), '401, 403 or 404 (Spring Security denyAll answers 401 since SCRUM-132), no leaking body', describe(r), '8');
  }
  const index = await request('GET', '/actuator');
  const indexLinks = Object.keys(json(index)?._links ?? {}).filter((k) => k !== 'self');
  check('S10', '/actuator index lists only health', index.ok && (NOT_EXPOSED.includes(index.status) || (index.status === 200 && indexLinks.every((k) => k.startsWith('health')))),
    '401/403/404, or 200 listing only health', `${describe(index)} links=${indexLinks.join(',') || 'none'}`, '8');

  // S11 error bodies
  for (const p of ['/does-not-exist', '/api/medications/abc']) {
    const r = await request('GET', p);
    sample(`error ${p}`, r);
    check('S11', `Error response for ${p} leaks nothing`, r.ok && r.status >= 400 && r.status < 500 && !SECRET_PATTERNS.some((re) => re.test(r.body)),
      '4xx without stack trace, SQL, JDBC or host details', `${describe(r)} body=${brief(r)}`, '8');
  }

  // Medication API
  const search = await request('GET', '/api/medications/search?query=zzzzqq');
  const deployed = search.ok && search.status !== 404;
  if (!deployed) {
    for (const id of ['M1', 'M2', 'M3', 'M4', 'M5', 'M6', 'M7', 'M8', 'M9']) {
      record(id, 'Medication API check', 'FAIL', 'Medication endpoints deployed on staging',
        `GET /api/medications/search returned ${search.ok ? 'HTTP 404' : `no response (${search.error})`}: endpoints are not deployed (blocking defect, re-run after release)`, '6');
    }
  } else {
    await medicationChecks(search);
  }

  // S12 secret scan over everything captured
  const hits = [];
  for (const r of captured) {
    const text = `${JSON.stringify(r.headers)}\n${r.body}`;
    for (const re of SECRET_PATTERNS) if (re.test(text)) hits.push(`${r.label} matches ${re}`);
  }
  check('S12', 'Secret scan of all captured responses and headers', hits.length === 0, 'no match', hits.slice(0, 5).join('; ') || 'no match', '8');

  return finish();
}

async function medicationChecks(emptySearch) {
  const errShape = (b) => b && ['code', 'message', 'parameter', 'reason'].every((k) => k in b);
  const expect400 = async (id, title, p, code, reason) => {
    const r = await request('GET', p);
    const b = json(r);
    check(id, title, r.ok && r.status === 400 && b?.code === code && (!reason || b?.reason === reason) && errShape(b),
      `400 ${code}${reason ? ` (${reason})` : ''} with code/message/parameter/reason`, `${describe(r)} body=${brief(r)}`, '6');
  };
  await expect400('M1', 'Search without query', '/api/medications/search', 'INVALID_QUERY');
  await expect400('M2', 'Search with too-short query', '/api/medications/search?query=a', 'INVALID_QUERY', 'too-short');
  await expect400('M2', 'Search with digits-only query', '/api/medications/search?query=12345', 'INVALID_QUERY', 'digits-only');
  await expect400('M2', 'Search with disallowed characters', '/api/medications/search?query=x_y', 'INVALID_QUERY', 'invalid-chars');
  await expect400('M3', 'Search with unsupported filter', '/api/medications/search?query=parol&filter=bad', 'INVALID_FILTER');
  await expect400('M3', 'Search with unsupported sortBy', '/api/medications/search?query=parol&sortBy=bad', 'INVALID_SORT_BY');
  await expect400('M3', 'Search with repeated query parameter', '/api/medications/search?query=parol&query=aspirin', 'INVALID_PARAMETER');

  const b = json(emptySearch);
  check('M4', 'Search with no match returns an empty result', emptySearch.status === 200 && Array.isArray(b?.items) && b.items.length === 0 && b.totalCount === 0,
    '200, items [], totalCount 0', `${describe(emptySearch)} body=${brief(emptySearch)}`, '6');

  await expect400('M5', 'Details with non-numeric id', '/api/medications/abc', 'INVALID_MEDICATION_ID');
  await expect400('M5', 'Details with id 0', '/api/medications/0', 'INVALID_MEDICATION_ID');
  await expect400('M5', 'Details with 19-digit id', '/api/medications/1234567890123456789', 'INVALID_MEDICATION_ID');
  const missing = await request('GET', '/api/medications/999999999');
  sample('details unknown id', missing);
  check('M6', 'Details for unknown id', missing.ok && missing.status === 404 && json(missing)?.code === 'MEDICATION_NOT_FOUND',
    '404 MEDICATION_NOT_FOUND', `${describe(missing)} body=${brief(missing)}`, '6');

  const hit = await request('GET', `/api/medications/search?query=${encodeURIComponent(SAMPLE_QUERY)}`);
  const hb = json(hit);
  sample('search hit', hit);
  if (hit.ok && hit.status === 200 && Array.isArray(hb?.items) && hb.items.length > 0) {
    const item = hb.items[0];
    check('M7', `Search for "${SAMPLE_QUERY}" returns data`, typeof item.id === 'string' && typeof item.name === 'string' && (item.strength === undefined || typeof item.strength === 'string'),
      '200, >=1 item, string id and name, strength absent or string', `${describe(hit)} first=${JSON.stringify(safeValue(item)).slice(0, 140)}`, '6');
    const det = await request('GET', `/api/medications/${item.id}`);
    const d = json(det);
    sample('details of first hit', det);
    check('M8', 'Details for an id returned by search', det.ok && det.status === 200 && d?.id === item.id && 'verificationStatus' in (d ?? {}) && d.overview === null
      && Array.isArray(d.tags) && (d.sources ?? []).every((s) => s.verificationStatus === 'unverified'),
      '200, same id, verificationStatus present, clinical fields null, sources unverified', `${describe(det)} body=${brief(det)}`, '6');
    const cors = await request('OPTIONS', `/api/medications/${item.id}`, { headers: { Origin: ALLOWED_ORIGIN, 'Access-Control-Request-Method': 'GET' } });
    check('M9', 'CORS preflight on a medication route', corsAllowed(cors),
      `HTTP 2xx and Access-Control-Allow-Origin: ${ALLOWED_ORIGIN}`, `${describe(cors)} allow-origin=${originState(cors)}`, '7');
  } else {
    record('M7', `Search for "${SAMPLE_QUERY}" returns data`, 'FAIL', '>=1 item (needs seeded sample data on staging)',
      `${describe(hit)} items=${Array.isArray(hb?.items) ? hb.items.length : 'n/a'}: staging has no medication data (blocking defect)`, '6');
    record('M8', 'Details for an id returned by search', 'SKIP', 'needs M7', 'no id available', '6');
    const cors = await request('OPTIONS', '/api/medications/search', { headers: { Origin: ALLOWED_ORIGIN, 'Access-Control-Request-Method': 'GET' } });
    check('M9', 'CORS preflight on a medication route', corsAllowed(cors),
      `HTTP 2xx and Access-Control-Allow-Origin: ${ALLOWED_ORIGIN}`, `${describe(cors)} allow-origin=${originState(cors)}`, '7');
  }
}

function finish() {
  const count = (s) => results.filter((r) => r.status === s).length;
  console.log(`\nSummary: ${count('PASS')} PASS, ${count('FAIL')} FAIL, ${count('SKIP')} SKIP, ${count('OBS')} OBS (${results.length} checks)`);
  if (EVIDENCE_DIR) {
    fs.mkdirSync(EVIDENCE_DIR, { recursive: true });
    const stamp = new Date().toISOString().replace(/[:.]/g, '-');
    const file = path.join(EVIDENCE_DIR, `smoke-staging-${stamp}.json`);
    // Evidence holds check results only; `actual` text is built from brief()/safeValue(), never raw bodies or headers.
    fs.writeFileSync(file, JSON.stringify({ baseUrl: BASE, origin: ALLOWED_ORIGIN, finishedAt: new Date().toISOString(), results }, null, 2));
    console.log(`Evidence written to ${file}`);
    if (SAMPLES) {
      const sf = path.join(EVIDENCE_DIR, `smoke-staging-samples-${stamp}.json`);
      fs.writeFileSync(sf, JSON.stringify(sampleStore, null, 2));
      console.log(`Redacted samples written to ${sf}`);
    }
  }
  if (args.report) {
    fs.mkdirSync(path.dirname(path.resolve(args.report)), { recursive: true });
    fs.writeFileSync(args.report, buildReport());
    console.log(`Report written to ${args.report}`);
  }
  process.exitCode = count('FAIL') > 0 ? 1 : 0;
}

const cell = (v) => String(v ?? '').replace(/\|/g, '\\|').replace(/\r?\n/g, ' ');

const AREAS = [
  ['Reachability and health', (id) => ['S1', 'S2', 'S3'].includes(id)],
  ['Database connectivity', (id) => id === 'S4'],
  ['HTTPS and CORS', (id) => /^S(5|6|7|8|9)/.test(id)],
  ['Secret exposure', (id) => ['S10', 'S11', 'S12'].includes(id)],
  ['Medication API', (id) => /^M[1-9]$/.test(id)],
];

function assess(rows) {
  if (rows.some((r) => r.status === 'FAIL')) return 'Not ready';
  if (rows.some((r) => r.status === 'SKIP')) return 'Ready with limitations';
  return 'Ready';
}

function rollup(rows) {
  if (rows.some((r) => r.status === 'FAIL')) return 'FAIL';
  if (rows.some((r) => r.status === 'SKIP')) return 'SKIP';
  if (rows.every((r) => r.status === 'OBS')) return 'OBS';
  return 'PASS';
}

function comparison() {
  if (!args.previous) return [];
  let before;
  try { before = JSON.parse(fs.readFileSync(args.previous, 'utf8')).results; } catch (e) { return ['', `Comparison skipped: cannot read --previous (${e.code ?? e.message}).`]; }
  const ids = [...new Set([...before, ...results].map((r) => r.id))];
  const lines = ['', '### Before / after (rolled up per check id)', '', '| ID | Before | Now | Change |', '|---|---|---|---|'];
  for (const id of ids) {
    const b = before.filter((r) => r.id === id);
    const n = results.filter((r) => r.id === id);
    const bs = b.length ? rollup(b) : 'n/a';
    const ns = n.length ? rollup(n) : 'n/a';
    lines.push(`| ${id} | ${bs} | ${ns} | ${bs === ns ? 'same' : `${bs} -> ${ns}`} |`);
  }
  return lines;
}

function buildReport() {
  const missing = 'to fill in (not readable over HTTP)';
  const fails = results.filter((r) => r.status === 'FAIL');
  const medFails = fails.filter((r) => /^M\d/.test(r.id));
  const otherFails = fails.filter((r) => !/^M\d/.test(r.id));
  const hsts = results.find((r) => r.id === 'S6c');
  const lines = [];
  lines.push(`# ${args.title ?? 'Staging smoke test report (SCRUM-123 / P-40b)'}`, '');
  lines.push(`Generated by \`scripts/smoke-staging.mjs\` on ${new Date().toISOString()}. Manual items are marked "to fill in".`, '');
  lines.push('## 1. Environment', '', '| Item | Value |', '|---|---|');
  lines.push(`| Backend URL | ${BASE} |`);
  lines.push(`| Deployed revision (Render dashboard) | ${args['render-commit'] ?? missing} |`);
  lines.push(`| Startup log: \`Successfully validated N migrations\` | ${args['flyway-validated'] ? `N = ${args['flyway-validated']}` : missing} |`);
  lines.push(`| Run started (UTC) | ${runStarted.toISOString()} |`);
  lines.push(`| Run type | ${args['run-type'] ?? 'to fill in (cold = after more than 15 min idle)'} |`);
  lines.push(`| Time to first healthy response | ${coldStartSeconds ? `${coldStartSeconds} s` : 'no healthy response'} |`);
  lines.push(`| CORS origin under test (allowed) | ${ALLOWED_ORIGIN} |`);
  lines.push(`| CORS origins that must be rejected | ${DENIED_ORIGINS.join(', ')} |`);
  lines.push(`| Node | ${process.version} |`, '');
  lines.push('Read-only: anonymous GET and OPTIONS requests only. No database tests were run against Azure.', '');
  lines.push('## 2. Results', '', '| ID | Check | Expected | Actual | Status | ms | AC |', '|---|---|---|---|---|---|---|');
  for (const r of results) {
    lines.push(`| ${r.id} | ${cell(r.title)} | ${cell(r.expected)} | ${cell(r.status === 'PASS' ? 'as expected' : r.actual)} | ${r.status} | ${r.ms ?? ''} | ${r.ac} |`);
  }
  lines.push(...comparison());
  lines.push('', '## 3. Manual checks', '');
  lines.push('- C1: Expo Go on a phone with `EXPO_PUBLIC_API_URL` set to the staging URL (ping, search, details): to fill in.');
  lines.push('- S4: confirm the Render startup log shows no `SCHEMA_NOT_READY`: to fill in.', '');
  lines.push('## 4. Defect candidates (file in Jira, then add the keys)', '', '| Jira key | Summary | Source checks |', '|---|---|---|');
  if (medFails.length) {
    lines.push(`| _to file_ | Medication API not usable on staging: ${cell(medFails[0].actual)} | ${medFails.map((r) => r.id).join(', ')} |`);
  }
  for (const r of otherFails) lines.push(`| _to file_ | ${cell(r.title)}: ${cell(r.actual)} | ${r.id} |`);
  if (!fails.length) lines.push('| none | No failing checks | |');
  if (hsts && /absent/.test(hsts.actual)) lines.push('| _optional_ | No Strict-Transport-Security header (observation) | S6c |');
  lines.push('', 'Fixing defects is out of scope for this smoke test.', '');
  lines.push('## 5. Known limitations (not defects)', '');
  lines.push(`- CORS is exact-origin only (no wildcard). Allowed origin tested: ${ALLOWED_ORIGIN}. Native Expo Go sends no Origin header and is unaffected.`);
  lines.push('- Latency per check is the response time of the last HTTP request before the check; TLS checks carry no figure.');
  lines.push('- Render Free cold starts and has no CPU/RAM metrics. No load, penetration, backup/restore or DR testing (out of scope).', '');
  lines.push('## 6. Staging readiness assessment', '', '| Area | Assessment | Failing or skipped checks |', '|---|---|---|');
  const verdicts = [];
  for (const [name, match] of AREAS) {
    const rows = results.filter((r) => match(r.id));
    const bad = rows.filter((r) => r.status === 'FAIL' || r.status === 'SKIP').map((r) => r.id);
    const verdict = assess(rows);
    verdicts.push(verdict);
    lines.push(`| ${name} | ${verdict} | ${[...new Set(bad)].join(', ') || 'none'} |`);
  }
  lines.push('| Client (Expo Go) | to fill in (manual C1) | |');
  const overall = verdicts.includes('Not ready') ? 'Not ready' : verdicts.includes('Ready with limitations') ? 'Ready with limitations' : 'Ready';
  lines.push('', `Overall (automated checks only): **${overall}**`, '');
  return lines.join('\n');
}

await main();
