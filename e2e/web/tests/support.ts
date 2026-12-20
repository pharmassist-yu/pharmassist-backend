import crypto from 'node:crypto';
import { expect, type APIRequestContext, type BrowserContext, type Page } from '@playwright/test';

export const AUTH = '/api/v1/auth';
export const PROFILE = '/api/v1/profile';

export type Account = { label: string; email: string; password: string; tckn: string };

export function newAccount(label: string): Account {
  const run = new Date().toISOString().replace(/[-:T]/g, '').slice(0, 12) + crypto.randomBytes(2).toString('hex');
  return { label, email: `e2e-${run}-${label}@example.test`, password: crypto.randomBytes(24).toString('hex'), tckn: syntheticTckn() };
}

// Artificial prefix 9 + 8 random digits, both check digits computed. Shown only masked.
export function syntheticTckn(): string {
  const d = [9, ...Array.from({ length: 8 }, () => crypto.randomInt(0, 10))];
  const odd = d[0] + d[2] + d[4] + d[6] + d[8];
  const even = d[1] + d[3] + d[5] + d[7];
  d.push((((odd * 7 - even) % 10) + 10) % 10);
  d.push(d.reduce((s, x) => s + x, 0) % 10);
  return d.join('');
}
export const maskTckn = (t: string) => `${t.slice(0, 3)}******${t.slice(-2)}`;

async function csrf(request: APIRequestContext): Promise<string> {
  const res = await request.get(`${AUTH}/csrf`);
  expect(res.status()).toBe(200);
  return (await res.json()).token as string;
}
const originOf = (url: string) => new URL(url).origin;

/** API call from the browser context: shares its cookies, sends CSRF and Origin like the app does. */
export async function write(context: BrowserContext, base: string, method: 'POST' | 'PUT' | 'DELETE', path: string, data?: unknown, headers: Record<string, string> = {}) {
  const token = await csrf(context.request);
  return context.request.fetch(path, {
    method, data, headers: { 'X-CSRF-TOKEN': token, Origin: originOf(base), ...headers },
  });
}

export async function registerByApi(context: BrowserContext, base: string, acc: Account) {
  const token = await csrf(context.request);
  const res = await context.request.post(`${AUTH}/register`, {
    data: { fullName: `E2E ${acc.label.toUpperCase()}`, email: acc.email, password: acc.password },
    headers: { 'X-CSRF-TOKEN': token, Origin: originOf(base) },
  });
  expect(res.status(), 'register').toBe(201);
}

export async function loginByApi(context: BrowserContext, base: string, acc: Account) {
  let token = await csrf(context.request);
  const res = await context.request.post(`${AUTH}/login`, {
    data: { email: acc.email, password: acc.password }, headers: { 'X-CSRF-TOKEN': token, Origin: originOf(base) },
  });
  expect(res.status(), 'login').toBe(200);
  token = await csrf(context.request); // login starts a new session
  return token;
}

export async function registerTckn(context: BrowserContext, base: string, acc: Account) {
  const res = await write(context, base, 'PUT', `${PROFILE}/tckn`, { tckn: acc.tckn });
  expect(res.status(), `TCKN ${maskTckn(acc.tckn)}`).toBe(200);
}

/** Adds the active ingredient with this name (case-insensitive) to the account's allergy list. */
export async function addAllergy(context: BrowserContext, base: string, ingredient: string) {
  const catalogRes = await context.request.get(`${PROFILE}/catalog/active-ingredients`);
  const catalog = await catalogRes.json();
  expect(Array.isArray(catalog), `catalog HTTP ${catalogRes.status()} ${JSON.stringify(catalog).slice(0, 120)}`).toBe(true);
  const hit = (catalog as { activeIngredientId: number; name: string }[]).find((c) => c.name.toLocaleLowerCase('tr').includes(ingredient.toLocaleLowerCase('tr')));
  expect(hit, `catalog has ${ingredient}`).toBeTruthy();
  const list = await (await context.request.get(`${PROFILE}/allergies/active`)).json();
  const res = await write(context, base, 'POST', `${PROFILE}/allergies/active`,
    { type: 'ACTIVE', activeIngredientId: Number(hit!.activeIngredientId) }, { 'If-Match': `"${list.version}"` });
  expect(res.status(), 'add allergy').toBe(201);
}

export async function uiLogin(page: Page, acc: Account) {
  await page.goto('/login');
  await page.getByLabel('E-posta').fill(acc.email);
  await page.getByLabel('Şifre', { exact: true }).fill(acc.password);
  await page.getByRole('button', { name: 'Giriş Yap', exact: true }).click();
  await expect(page).toHaveURL(/\/(home|tckn-registration|health-profile)/);
}

export async function uiSearch(page: Page, query: string, filter?: 'Etken Madde' | 'İlaç Adı') {
  await page.goto('/medication-search');
  if (filter) await page.getByLabel(`${filter} filtresini seç`).click();
  const box = page.getByLabel('İlaç adı veya etken madde arama alanı');
  await box.fill(query);
  await box.press('Enter');
}

export const CONFIRM = 'Bu ilacı onayla ve sınırlı alerji kontrolü yap';
export const REJECT = 'Bu ilaç değil, reddet';
export const WARNING_TITLE = 'Kayıtlı etken madde alerjinizle eşleşme bulundu';
export const assessmentRequests = (page: Page) => {
  const seen: { body: string | null }[] = [];
  page.on('request', (r) => {
    if (r.method() === 'POST' && r.url().includes('/risk-assessment/active-ingredient-allergy')) seen.push({ body: r.postData() });
  });
  return seen;
};

/** Opens the active-ingredient allergy editor on /health-profile and picks the ingredient (does not save). */
export async function uiOpenAllergyEditor(page: Page, ingredient: string) {
  // Cards on the page: conditions, active-ingredient allergies, excipient allergies, medications.
  // force: on web the whole profile screen sits inside a TouchableWithoutFeedback with disabled={Platform.OS === 'web'},
  // which renders aria-disabled="true" on the container (defect D-A11Y-1 in the report). The button itself works.
  await page.getByRole('button', { name: 'Ekle', exact: true }).nth(1).click({ force: true });
  await expect(page.getByText('Etken madde alerjisi ekle')).toBeVisible();
  await page.getByLabel('Etken madde alerjisi ara').fill(ingredient);
  await page.getByRole('radio', { name: new RegExp(ingredient, 'i') }).first().click();
}

export const modalSave = (page: Page) => page.getByRole('button', { name: 'Kaydet', exact: true }).last();
