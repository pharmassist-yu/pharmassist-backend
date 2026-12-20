#!/usr/bin/env node
// SCRUM-151 / P-37d: end-to-end API journey against the hosted PharmAssist staging build.
//
// Runs the cross-module journey at HTTP level with fresh synthetic accounts:
//   register -> login -> TCKN -> profile allergy -> reload (second session) -> Turkish name and
//   ingredient search -> details -> confirmation -> warning -> two-account isolation -> stale data
//   -> logout.
// It writes to the staging database (accounts, one allergy per account). Use it only with the
// team's agreement, and clean the accounts up afterwards (the address list printed at the end).
// Never run Maven or database tests against staging.
//
// Usage (Node 20+, no dependencies):
//   node scripts/e2e-staging.mjs [--base-url URL] [--transport native|web] [--origin URL]
//        [--query parol] [--ingredient-query parasetamol] [--warm-samples 10]
//        [--report docs/testing/e2e-staging-run.md] [--evidence-dir DIR] [--run-type cold|warm]
//        [--client-commit 2d8be34] [--backend-commit a25374d]
//
// Transports:
//   native (default): X-Auth-Transport / X-Auth-Token against --base-url (default the Render API).
//   web: cookie session + CSRF against the same-origin Vercel proxy; use
//        --base-url https://pharmassist-web-staging.vercel.app --transport web.
//
// Secrets: passwords are random and never printed. TCKN values are generated from an artificial
// prefix at run time and only shown masked (NNN******NN). Session tokens and cookies are not logged.
// The synthetic e-mail addresses (e2e-<run>-<a|b>@example.test) are printed, because the clean-up needs them.
// Only response codes, status words, ids and counts are recorded.
//
// Exit code: 0 = no FAIL, 1 = at least one FAIL, 2 = usage error.
// Statuses: PASS, FAIL, SKIP (could not be evaluated), OBS (observation only, never fails the run).
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { performance } from 'node:perf_hooks';

const args = parseArgs(process.argv.slice(2));
const TRANSPORT = args.transport ?? 'native';
if (!['native', 'web'].includes(TRANSPORT)) usage(`--transport must be native or web`);
const BASE = (args['base-url'] ?? (TRANSPORT === 'web'
  ? 'https://pharmassist-web-staging.vercel.app'
  : 'https://pharmassist-backend-staging.onrender.com')).replace(/\/+$/, '');
const ORIGIN = args.origin ?? (TRANSPORT === 'web' ? BASE : undefined);
const QUERY = args.query ?? 'parol';
const INGREDIENT_QUERY = args['ingredient-query'] ?? 'parasetamol';
const WARM_SAMPLES = Number(args['warm-samples'] ?? 10);
const RUN_TYPE = args['run-type'] ?? 'warm';
const RUN_ID = new Date().toISOString().replace(/[-:T]/g, '').slice(0, 12) + crypto.randomBytes(2).toString('hex');
const AUTH = '/api/v1/auth';
const PROFILE = '/api/v1/profile';

const results = [];
const timings = {}; // label -> ms[]
const createdAccounts = []; // masked
const runStarted = new Date();
let firstRequestMs; // observed latency of the first request: > 5000 ms means the service was cold

function usage(message) {
  console.error(message);
  process.exit(2);
}
function parseArgs(argv) {
  const out = {};
  for (let i = 0; i < argv.length; i += 1) {
    if (!argv[i].startsWith('--')) usage(`Unexpected argument: ${argv[i]}`);
    const key = argv[i].slice(2);
    out[key] = argv[i + 1] && !argv[i + 1].startsWith('--') ? argv[++i] : 'true';
  }
  return out;
}

// ---------- recording ----------
function record(id, ac, title, status, detail = '', http = '', ms = '') {
  results.push({ id, ac, title, status, detail, http, ms });
  const tag = status.padEnd(4);
  console.log(`${tag} ${id.padEnd(5)} ${title}${detail ? ` -- ${detail}` : ''}${ms !== '' ? ` (${ms} ms)` : ''}`);
}
function time(label, ms) {
  (timings[label] ??= []).push(ms);
}
const median = (a) => { const s = [...a].sort((x, y) => x - y); return s[Math.floor((s.length - 1) / 2)]; };

// ---------- HTTP client (native token or web cookie + CSRF) ----------
function newSession(kind) {
  return { kind, token: undefined, jar: new Map(), csrf: undefined };
}
function jarHeader(session) {
  return [...session.jar].map(([k, v]) => `${k}=${v}`).join('; ');
}
function storeCookies(session, res) {
  for (const line of res.headers.getSetCookie?.() ?? []) {
    const [pair, ...attrs] = line.split(';');
    const eq = pair.indexOf('=');
    const name = pair.slice(0, eq).trim();
    const value = pair.slice(eq + 1).trim();
    const expired = attrs.some((a) => /^\s*max-age=0/i.test(a)) || value === '';
    if (expired) session.jar.delete(name); else session.jar.set(name, value);
  }
}

async function call(session, method, urlPath, { body, headers = {}, label, raw } = {}) {
  const h = { Accept: 'application/json', ...headers };
  if (body !== undefined) h['Content-Type'] = 'application/json';
  if (ORIGIN && method !== 'GET') h.Origin = ORIGIN;
  if (session?.kind === 'native' && session.token) h['X-Auth-Token'] = session.token;
  if (session?.kind === 'web') {
    const cookie = jarHeader(session);
    if (cookie) h.Cookie = cookie;
    if (session.csrf && method !== 'GET') h['X-CSRF-TOKEN'] = session.csrf;
  }
  const started = performance.now();
  let res;
  try {
    res = await fetch(BASE + urlPath, {
      method, headers: h, redirect: 'manual', signal: AbortSignal.timeout(Number(args.timeout ?? 120) * 1000),
      body: body === undefined ? undefined : (raw ? body : JSON.stringify(body)),
    });
  } catch (error) {
    return { status: 0, ms: Math.round(performance.now() - started), error: String(error.cause?.code ?? error.message), json: undefined, headers: new Headers() };
  }
  const ms = Math.round(performance.now() - started);
  if (session?.kind === 'web') storeCookies(session, res);
  const text = await res.text();
  let json;
  try { json = text ? JSON.parse(text) : undefined; } catch { json = undefined; }
  if (label) time(label, ms);
  return { status: res.status, ms, json, headers: res.headers };
}

async function webCsrf(session) {
  if (session.kind !== 'web') return;
  const r = await call(session, 'GET', `${AUTH}/csrf`);
  session.csrf = r.json?.token;
}

// ---------- synthetic data ----------
function syntheticTckn() {
  // Artificial prefix 9 + 8 random digits; both check digits computed. Never printed in full.
  const d = [9, ...Array.from({ length: 8 }, () => crypto.randomInt(0, 10))];
  const odd = d[0] + d[2] + d[4] + d[6] + d[8];
  const even = d[1] + d[3] + d[5] + d[7];
  d.push((((odd * 7 - even) % 10) + 10) % 10);
  d.push(d.reduce((s, x) => s + x, 0) % 10);
  return d.join('');
}
const maskTckn = (t) => `${t.slice(0, 3)}******${t.slice(-2)}`;

async function makeAccount(label) {
  const email = `e2e-${RUN_ID}-${label}@example.test`;
  const password = crypto.randomBytes(24).toString('hex'); // 48 hex chars, never printed
  return { label, email, password, tckn: syntheticTckn(), session: undefined };
}

async function register(acc) {
  const s = newSession(TRANSPORT);
  const headers = TRANSPORT === 'native' ? { 'X-Auth-Transport': 'native' } : {};
  await webCsrf(s);
  const r = await call(s, 'POST', `${AUTH}/register`, {
    headers, label: 'register', body: { fullName: `E2E Test ${acc.label.toUpperCase()}`, email: acc.email, password: acc.password },
  });
  if (r.status === 201) createdAccounts.push(acc.email);
  return r;
}
async function login(acc) {
  const s = newSession(TRANSPORT);
  const headers = TRANSPORT === 'native' ? { 'X-Auth-Transport': 'native' } : {};
  await webCsrf(s);
  const r = await call(s, 'POST', `${AUTH}/login`, { headers, label: 'login', body: { email: acc.email, password: acc.password } });
  if (r.status === 200) {
    if (TRANSPORT === 'native') s.token = r.headers.get('x-auth-token') || undefined;
    else await webCsrf(s); // login starts a new session: fetch a fresh CSRF token
  }
  return { ...r, session: s, ok: r.status === 200 && (TRANSPORT === 'web' || Boolean(s.token)) };
}

// ---------- the journey ----------
async function main() {
  console.log(`# SCRUM-151 e2e journey ${RUN_ID}  transport=${TRANSPORT}  base=${BASE}  run=${RUN_TYPE}`);

  // Cold-start probe: the first request after idle on Render Free is slow.
  const ping = await call(undefined, 'GET', '/api/ping');
  firstRequestMs = ping.ms;
  record('P00', 'AC2', 'API reachable; first request timed', ping.status === 200 ? (ping.ms > 5000 ? 'OBS' : 'PASS') : 'FAIL',
    ping.status === 200 ? (ping.ms > 5000 ? `slow first request (${ping.ms} ms), treat as cold start` : 'warm') : `HTTP ${ping.status} ${ping.error ?? ''}`, ping.status, ping.ms);
  if (ping.status !== 200) return;

  // ---- Account A: register, login, access before TCKN ----
  const A = await makeAccount('a');
  const B = await makeAccount('b');

  let r = await register(A);
  record('J01', 'AC1', 'Register synthetic patient A', r.status === 201 ? 'PASS' : 'FAIL', `HTTP ${r.status} ${r.json?.code ?? ''}`, r.status, r.ms);
  if (r.status !== 201) return;
  const dup = await register({ ...A, label: 'a' });
  record('J01b', 'AC1', 'Duplicate registration is refused', dup.status === 409 ? 'PASS' : 'FAIL', `HTTP ${dup.status} ${dup.json?.code ?? ''}`, dup.status, dup.ms);

  const la = await login(A);
  record('J02', 'AC1', 'Login A', la.ok ? 'PASS' : 'FAIL', `HTTP ${la.status}, tcknRegistered=${la.json?.tcknRegistered}`, la.status, la.ms);
  if (!la.ok) return;
  A.session = la.session;
  record('J02a', 'AC1', 'Login response says TCKN not registered', la.json?.tcknRegistered === false ? 'PASS' : 'FAIL', `tcknRegistered=${la.json?.tcknRegistered}`);

  const anon = await call(newSession(TRANSPORT), 'GET', `${PROFILE}/allergies/active`);
  record('A01', 'AC3', 'Profile without a session is refused', anon.status === 401 ? 'PASS' : 'FAIL', `HTTP ${anon.status}`, anon.status, anon.ms);
  const junk = newSession('native'); junk.token = 'not-a-session';
  const junkRes = TRANSPORT === 'native' ? await call(junk, 'GET', `${PROFILE}/allergies/active`) : undefined;
  if (junkRes) record('A01b', 'AC3', 'Profile with a made-up token is refused', junkRes.status === 401 ? 'PASS' : 'FAIL', `HTTP ${junkRes.status}`, junkRes.status, junkRes.ms);

  const gate = await call(A.session, 'GET', `${PROFILE}/allergies/active`);
  record('A02', 'AC3', 'Profile before TCKN is gated (403 TCKN_REQUIRED, no data)',
    gate.status === 403 && gate.json?.code === 'TCKN_REQUIRED' && !('items' in (gate.json ?? {})) ? 'PASS' : 'FAIL', `HTTP ${gate.status} ${gate.json?.code ?? ''}`, gate.status, gate.ms);

  // ---- TCKN ----
  r = await call(A.session, 'PUT', `${PROFILE}/tckn`, { body: { tckn: A.tckn }, label: 'tckn' });
  record('J03', 'AC1', `Register TCKN ${maskTckn(A.tckn)}`, r.status === 200 && r.json?.tcknRegistered === true ? 'PASS' : 'FAIL', `HTTP ${r.status} ${r.json?.code ?? ''}`, r.status, r.ms);
  const me = await call(A.session, 'GET', `${AUTH}/me`);
  record('J03a', 'AC1', '/me reports tcknRegistered=true and never returns the number',
    me.json?.tcknRegistered === true && !JSON.stringify(me.json).includes(A.tckn) ? 'PASS' : 'FAIL', `HTTP ${me.status}`, me.status, me.ms);

  // ---- search and details (public) ----
  const pub = newSession(TRANSPORT);
  const search = await searchOnce(pub, QUERY, 'name', 'search-name');
  const hits = search.json?.items ?? [];
  const lowered = QUERY.toLocaleLowerCase('tr');
  record('J06', 'AC1', `Search by Turkish product name "${QUERY}"`,
    search.status === 200 && hits.length > 0 && hits.some((i) => String(i.name).toLocaleLowerCase('tr').includes(lowered)) ? 'PASS' : 'FAIL',
    `HTTP ${search.status}, ${hits.length} item(s)`, search.status, search.ms);
  for (const variant of [QUERY.toLocaleUpperCase('tr'), QUERY[0].toLocaleUpperCase('tr') + QUERY.slice(1)]) {
    const v = await searchOnce(pub, variant, 'name');
    record('J06b', 'AC1', `Search is case-insensitive ("${variant}")`, v.status === 200 && v.json?.totalCount === search.json?.totalCount ? 'PASS' : 'FAIL',
      `HTTP ${v.status}, ${v.json?.totalCount} vs ${search.json?.totalCount}`, v.status, v.ms);
  }
  const ing = await searchOnce(pub, INGREDIENT_QUERY, 'activeIngredient', 'search-ingredient');
  record('J07', 'AC1', `Search by active ingredient "${INGREDIENT_QUERY}"`, ing.status === 200 && (ing.json?.items?.length ?? 0) > 0 ? 'PASS' : 'FAIL',
    `HTTP ${ing.status}, ${ing.json?.items?.length ?? 0} item(s)`, ing.status, ing.ms);

  const product = hits[0];
  let details;
  if (product) {
    details = await call(pub, 'GET', `/api/medications/${encodeURIComponent(product.id)}`, { label: 'details' });
    const d = details.json;
    const ok = details.status === 200 && String(d?.id) === String(product.id) && Array.isArray(d?.activeIngredients) && d.activeIngredients.length > 0;
    record('J08', 'AC1', 'Details match the search row (id, ingredients)', ok ? 'PASS' : 'FAIL', `HTTP ${details.status}, ${d?.activeIngredients?.length ?? 0} ingredient(s)`, details.status, details.ms);
  } else {
    record('J08', 'AC1', 'Details match the search row', 'SKIP', 'no search result to open');
  }

  // ---- no results, bad input, unknown ids ----
  const none = await searchOnce(pub, 'xyzqwe', 'name');
  record('N01', 'AC2', 'No results: 200 with an empty list', none.status === 200 && none.json?.totalCount === 0 && (none.json?.items?.length ?? 0) === 0 ? 'PASS' : 'FAIL', `HTTP ${none.status}, total=${none.json?.totalCount}`, none.status, none.ms);
  const badQueries = ['', '   ', 'a', '%', '_', "'", "'; --", 'x'.repeat(300), 'İıŞşĞğ'];
  const bad = [];
  for (const q of badQueries) { const x = await searchOnce(pub, q, 'name'); bad.push(x.status); }
  record('N02', 'AC2', 'Odd search inputs never cause a 5xx or a network error', bad.every((s) => s >= 200 && s < 500) ? 'PASS' : 'FAIL', `statuses ${bad.join(',')}`);
  const unknownId = await call(pub, 'GET', '/api/medications/999999999999999999');
  const textId = await call(pub, 'GET', '/api/medications/abc');
  record('N03', 'AC2', 'Unknown id is 404, non-numeric id is 400', unknownId.status === 404 && textId.status === 400 ? 'PASS' : 'FAIL', `HTTP ${unknownId.status}/${textId.status}`);

  // ---- profile allergy for the product's ingredient ----
  const catalog = await call(A.session, 'GET', `${PROFILE}/catalog/active-ingredients`);
  const names = (details?.json?.activeIngredients ?? []).map((i) => String(i.name).toLocaleLowerCase('tr'));
  const match = (Array.isArray(catalog.json) ? catalog.json : []).find((c) => names.includes(String(c.name).toLocaleLowerCase('tr')));
  if (!match) {
    record('J04', 'AC1', 'Add the product ingredient as an allergy', 'SKIP', `no catalog match for ${names.join(', ') || 'unknown'} (catalog HTTP ${catalog.status})`);
    return;
  }
  const list0 = await call(A.session, 'GET', `${PROFILE}/allergies/active`);
  const add = await call(A.session, 'POST', `${PROFILE}/allergies/active`, {
    label: 'profile-write', headers: { 'If-Match': `"${list0.json?.version ?? 0}"` }, body: { type: 'ACTIVE', activeIngredientId: Number(match.activeIngredientId) },
  });
  record('J04', 'AC1', 'Add the product ingredient as an allergy', add.status === 201 && add.json?.status === 'PRESENT' ? 'PASS' : 'FAIL', `HTTP ${add.status} ${add.json?.code ?? ''}`, add.status, add.ms);
  if (add.status !== 201) return;

  // ---- reload: a second session sees the same profile ----
  const la2 = await login(A);
  const reload = la2.ok ? await call(la2.session, 'GET', `${PROFILE}/allergies/active`) : undefined;
  record('J05', 'AC1', 'Reload: a new session sees the saved allergy',
    reload?.status === 200 && reload.json?.status === 'PRESENT' && reload.json.items?.length === 1 && reload.json.items[0].activeIngredientId === add.json.items[0].activeIngredientId ? 'PASS' : 'FAIL',
    la2.ok ? `HTTP ${reload.status}, status=${reload.json?.status}` : `login HTTP ${la2.status}`, reload?.status ?? la2.status, reload?.ms ?? la2.ms);
  const session2 = la2.session;

  // ---- confirmation and warning ----
  const rejected = await assess(A.session, product.id, false);
  record('J09', 'AC1', 'Not confirmed: NOT_ASSESSED / NOT_CONFIRMED, nothing checked',
    rejected.status === 200 && rejected.json?.assessmentStatus === 'NOT_ASSESSED' && rejected.json?.reason === 'NOT_CONFIRMED' && (rejected.json?.warnings?.length ?? 0) === 0 ? 'PASS' : 'FAIL',
    `HTTP ${rejected.status}`, rejected.status, rejected.ms);
  const warn = await assess(A.session, product.id, true, 'assess');
  const w = warn.json?.warnings ?? [];
  const warnOk = warn.status === 200 && w.length >= 1 && w.every((x) => x.riskType === 'ACTIVE_INGREDIENT_ALLERGY') && Boolean(warn.json?.notice) && warn.json?.noMatch === null;
  record('J10', 'AC1', 'Confirmed: the known allergy produces a warning with notice (BLOCKER if missing)', warnOk ? 'PASS' : 'FAIL',
    `HTTP ${warn.status}, status=${warn.json?.assessmentStatus}, warnings=${w.length}, sourceStatus=${w.map((x) => x.sourceStatus).join('|')}, unavailable=${(warn.json?.unavailableChecks ?? []).map((u) => u.code ?? u).join('|')}`, warn.status, warn.ms);
  record('J10a', 'AC1', 'Result is never COMPLETE/no-match while a warning exists', !(w.length && (warn.json?.assessmentStatus === 'COMPLETE' && warn.json?.noMatch)) ? 'PASS' : 'FAIL', `status=${warn.json?.assessmentStatus}`);
  record('J10b', 'AC1', 'Assessment status on staging data', 'OBS', `status=${warn.json?.assessmentStatus} (staging records are unverified, so INCOMPLETE is expected)`);

  // ---- two-account isolation ----
  const rb = await register(B);
  const lb = rb.status === 201 ? await login(B) : undefined;
  if (lb?.ok) {
    B.session = lb.session;
    await call(B.session, 'PUT', `${PROFILE}/tckn`, { body: { tckn: B.tckn } });
    const bList = await call(B.session, 'GET', `${PROFILE}/allergies/active`);
    record('I01', 'AC2', 'Account B starts with no allergy data of A', bList.status === 200 && bList.json?.status === 'NOT_RECORDED' && bList.json.items?.length === 0 ? 'PASS' : 'FAIL', `HTTP ${bList.status}, status=${bList.json?.status}`, bList.status, bList.ms);
    const bAssess = await assess(B.session, product.id, true);
    record('I01a', 'AC2', "Same product for B: no warning from A's allergy, and no safety claim",
      bAssess.status === 200 && (bAssess.json?.warnings?.length ?? 0) === 0 && bAssess.json?.noMatch === null ? 'PASS' : 'FAIL',
      `status=${bAssess.json?.assessmentStatus}, warnings=${bAssess.json?.warnings?.length}, reasons=${(bAssess.json?.unavailableChecks ?? []).map((u) => u.code ?? u).join('|')}`, bAssess.status, bAssess.ms);
    const dupTckn = await call(B.session, 'PUT', `${PROFILE}/tckn`, { body: { tckn: A.tckn } });
    record('I01b', 'AC2', "B cannot take A's TCKN (409, no owner details)", dupTckn.status === 409 && dupTckn.json?.code === 'TCKN_REGISTRATION_CONFLICT' ? 'PASS' : 'FAIL', `HTTP ${dupTckn.status} ${dupTckn.json?.code ?? ''}`, dupTckn.status, dupTckn.ms);
  } else {
    record('I01', 'AC2', 'Account B isolation', 'SKIP', `B setup failed (register ${rb.status}, login ${lb?.status})`);
  }

  // ---- stale data: change the allergy list from session 2, assess from session 1 ----
  if (session2) {
    const cur = await call(session2, 'GET', `${PROFILE}/allergies/active`);
    const entry = cur.json?.items?.[0];
    const staleVersion = cur.json?.version;
    const del = await call(session2, 'DELETE', `${PROFILE}/allergies/active/${entry?.entryId}`, {
      headers: { 'If-Match': `"${staleVersion}"`, 'X-Entry-Version': String(entry?.version) },
    });
    record('S01a', 'AC2', 'Session 2 removes the allergy', [200, 204].includes(del.status) ? 'PASS' : 'FAIL', `HTTP ${del.status} ${del.json?.code ?? ''}`, del.status, del.ms);
    const after = await assess(A.session, product.id, true);
    record('S01', 'AC2', 'Session 1 assessment follows the server profile (warning gone, not cached)',
      after.status === 200 && (after.json?.warnings?.length ?? 0) === 0 && after.json?.noMatch === null ? 'PASS' : 'FAIL', `status=${after.json?.assessmentStatus}, warnings=${after.json?.warnings?.length}`, after.status, after.ms);
    const stale = await call(A.session, 'POST', `${PROFILE}/allergies/active`, {
      headers: { 'If-Match': `"${staleVersion}"` }, body: { type: 'ACTIVE', activeIngredientId: Number(match.activeIngredientId) },
    });
    record('S01b', 'AC2', 'A write with the old list version is refused (412)', stale.status === 412 ? 'PASS' : 'FAIL', `HTTP ${stale.status} ${stale.json?.code ?? ''}`, stale.status, stale.ms);
  }

  // ---- warm timings (informative; no p95 claim) ----
  for (let i = 0; i < WARM_SAMPLES; i += 1) {
    await searchOnce(pub, QUERY, 'name', 'warm-search');
    await call(pub, 'GET', `/api/medications/${encodeURIComponent(product.id)}`, { label: 'warm-details' });
    await assess(A.session, product.id, true, 'warm-assess');
  }

  // ---- logout ----
  const out = await call(A.session, 'POST', `${AUTH}/logout`, { label: 'logout' });
  record('J12', 'AC1', 'Logout A', out.status === 204 ? 'PASS' : 'FAIL', `HTTP ${out.status}`, out.status, out.ms);
  const gone = await call(A.session, 'GET', `${AUTH}/me`);
  record('J12a', 'AC1', 'The logged-out session is refused (401)', gone.status === 401 ? 'PASS' : 'FAIL', `HTTP ${gone.status}`, gone.status, gone.ms);
  if (session2) {
    const still = await call(session2, 'GET', `${AUTH}/me`);
    record('I03', 'AC2', "Logout of one session leaves A's other session valid", 'OBS', `HTTP ${still.status} (documented: logout deletes only the current session)`, still.status, still.ms);
    await call(session2, 'POST', `${AUTH}/logout`);
  }
  if (B.session) await call(B.session, 'POST', `${AUTH}/logout`);
}

async function searchOnce(session, query, filter, label) {
  const qs = new URLSearchParams({ query, filter, sortBy: 'relevance' });
  return call(session, 'GET', `/api/medications/search?${qs}`, { label });
}
async function assess(session, medicationId, confirmed, label) {
  return call(session, 'POST', `${PROFILE}/risk-assessment/active-ingredient-allergy`, { body: { medicationId: String(medicationId), confirmed }, label });
}

// ---------- report ----------
function summary() {
  const count = (s) => results.filter((r) => r.status === s).length;
  const lines = [];
  lines.push(`# SCRUM-151 e2e API journey ${RUN_ID}`, '');
  lines.push(`Transport **${TRANSPORT}**, base \`${BASE}\`, run type **${RUN_TYPE}**, started ${runStarted.toISOString()}.`);
  lines.push(`Client commit: ${args['client-commit'] ?? 'to fill in'}. Backend commit: ${args['backend-commit'] ?? 'to fill in'}.`, '');
  const observed = firstRequestMs === undefined ? 'unknown' : firstRequestMs > 5000 ? 'cold' : 'warm';
  lines.push(`First request took ${firstRequestMs ?? '?'} ms, so the service was **${observed}** when the run started.` +
    (observed !== RUN_TYPE && observed !== 'unknown' ? ` **The --run-type label (${RUN_TYPE}) does not match what was observed; report it as ${observed}.**` : ''), '');
  lines.push(`PASS ${count('PASS')}, FAIL ${count('FAIL')}, SKIP ${count('SKIP')}, OBS ${count('OBS')}.`, '');
  lines.push('| ID | AC | Check | Status | HTTP | ms | Detail |', '|---|---|---|---|---|---|---|');
  for (const r of results) lines.push(`| ${r.id} | ${r.ac} | ${r.title} | ${r.status} | ${r.http} | ${r.ms} | ${String(r.detail).replace(/\|/g, '/')} |`);
  lines.push('', '## Timings (ms, informative; cold and warm runs are separate files)', '', '| Call | n | median | max |', '|---|---|---|---|');
  for (const [k, v] of Object.entries(timings)) lines.push(`| ${k} | ${v.length} | ${median(v)} | ${Math.max(...v)} |`);
  lines.push('', '## Synthetic accounts created on staging (to be cleaned up; all synthetic)', '', ...createdAccounts.map((a) => `- ${a}`), '');
  return lines.join('\n');
}

try {
  await main();
} catch (error) {
  record('ERR', '', 'Unexpected script error', 'FAIL', String(error.message));
}
const text = summary();
console.log(`\n${text}`);
if (args.report) { fs.mkdirSync(path.dirname(args.report), { recursive: true }); fs.writeFileSync(args.report, text); }
if (args['evidence-dir']) {
  fs.mkdirSync(args['evidence-dir'], { recursive: true });
  fs.writeFileSync(path.join(args['evidence-dir'], `e2e-${TRANSPORT}-${RUN_ID}.json`), JSON.stringify({ runId: RUN_ID, transport: TRANSPORT, base: BASE, runType: RUN_TYPE, results, timings, createdAccounts }, null, 2));
}
process.exit(results.some((r) => r.status === 'FAIL') ? 1 : 0);
