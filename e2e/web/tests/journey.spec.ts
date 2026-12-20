// P-37d AC1: registration, TCKN, profile reload, Turkish name search, details, confirmation, warning, logout.
import { test, expect, type BrowserContext, type Page } from '@playwright/test';
import { CONFIRM, REJECT, WARNING_TITLE, assessmentRequests, maskTckn, modalSave, newAccount, uiOpenAllergyEditor, uiSearch } from './support';

const acc = newAccount('journey');
const QUERY = process.env.E2E_QUERY ?? 'parol';
const INGREDIENT = process.env.E2E_INGREDIENT ?? 'parasetamol';

test.describe.serial('Journey @narrow', () => {
  // One browser context for the whole journey: the session cookie must survive between steps.
  let context: BrowserContext;
  let page: Page;
  test.beforeAll(async ({ browser, baseURL }) => {
    context = await browser.newContext({ baseURL });
    page = await context.newPage();
  });
  test.afterAll(async () => { await context.close(); });

  test('J01 register through the UI', async () => {
    await page.goto('/register');
    await page.getByLabel('Ad Soyad').fill('E2E Journey');
    await page.getByLabel('E-posta').fill(acc.email);
    await page.getByLabel('Şifre', { exact: true }).fill(acc.password);
    await page.getByLabel('Şifre Tekrarı', { exact: true }).fill(acc.password);
    await page.getByRole('button', { name: 'Kayıt Ol', exact: true }).click();
    await expect(page.getByText(/Hesabınız (başarıyla )?oluşturuldu/)).toBeVisible();
    await page.screenshot({ path: `results/${test.info().project.name}-J01-registered.png` });
  });

  test('J02-J03 login, profile redirects to TCKN, register TCKN', async () => {
    await page.goto('/login');
    await page.getByLabel('E-posta').fill(acc.email);
    await page.getByLabel('Şifre', { exact: true }).fill(acc.password);
    await page.getByRole('button', { name: 'Giriş Yap', exact: true }).click();
    await expect(page).toHaveURL(/\/home/);
    await page.goto('/health-profile'); // direct load before TCKN (A08)
    await expect(page).toHaveURL(/\/tckn-registration/);
    await page.getByLabel('T.C. Kimlik Numarası').fill(acc.tckn);
    await page.getByRole('button', { name: 'Kaydet ve devam et' }).click();
    await expect(page).toHaveURL(/\/health-profile/);
    await expect(page.getByText(/Kayıtlı(?!\s*değil)/).first()).toBeVisible(); // status shown once the profile has loaded
    await expect(page.getByText(acc.tckn)).toHaveCount(0); // the number is never shown back
    await page.screenshot({ path: `results/${test.info().project.name}-J03-profile-after-tckn-${maskTckn(acc.tckn).replace(/\*/g, 'x')}.png` });
  });

  test('J04-J05 allergy saved through the UI, survives a reload', async () => {
    await page.goto('/health-profile');
    await uiOpenAllergyEditor(page, INGREDIENT);
    const saved = page.waitForResponse((r) => r.url().includes('/api/v1/profile/allergies/active') && r.request().method() === 'POST');
    await modalSave(page).click();
    expect((await saved).status(), 'allergy POST').toBe(201);
    await expect(page.getByText('Değişiklikler kaydedildi.')).toBeVisible();
    await page.reload(); // J05: session restored from the cookie, still on the profile
    await expect(page).toHaveURL(/\/health-profile/);
    await expect(page.getByText(new RegExp(INGREDIENT, 'i')).first()).toBeVisible();
    await page.getByText(new RegExp(INGREDIENT, 'i')).first().scrollIntoViewIfNeeded(); // show the saved allergy in the shot
    await page.screenshot({ path: `results/${test.info().project.name}-J05-profile-reloaded.png` });
  });

  test('J06-J10 search, details, reject sends nothing, confirm shows the warning', async () => {
    const calls = assessmentRequests(page);
    await uiSearch(page, QUERY);
    const card = page.getByLabel(/detaylarını görüntüle/).first();
    await expect(card).toBeVisible();
    await page.screenshot({ path: `results/${test.info().project.name}-J06-search.png` });
    await card.click();
    await expect(page).toHaveURL(/\/medications\//);
    await expect(page.getByLabel(CONFIRM)).toBeVisible();
    expect(calls, 'no assessment before confirmation').toHaveLength(0);
    await page.getByLabel(REJECT).click();
    expect(calls, 'rejecting sends no assessment').toHaveLength(0);
    // Back to the product and confirm.
    await page.goBack();
    if (!(await page.getByLabel(CONFIRM).isVisible())) await page.getByLabel(/detaylarını görüntüle/).first().click();
    await page.getByLabel(CONFIRM).click();
    await expect(page.getByText(WARNING_TITLE)).toBeVisible(); // a missing warning here is a blocker
    expect(calls).toHaveLength(1);
    const body = JSON.parse(calls[0].body ?? '{}');
    expect(Object.keys(body).sort()).toEqual(['confirmed', 'medicationId']);
    expect(body.confirmed).toBe(true);
    await page.screenshot({ path: `results/${test.info().project.name}-J10-warning.png`, fullPage: true });
  });

  test('J11 active-ingredient search finds the product by its ingredient', async () => {
    await uiSearch(page, INGREDIENT, 'Etken Madde');
    await expect(page.getByLabel(/detaylarını görüntüle/).first()).toBeVisible();
    await expect(page.getByText(new RegExp(`Etken Madde:.*${INGREDIENT}`, 'i')).first()).toBeVisible();
    await page.screenshot({ path: `results/${test.info().project.name}-J11-ingredient-search.png` });
  });

  test('J12 logout clears the session', async () => {
    await page.goto('/home');
    const logoutResponse = page.waitForResponse((r) => r.url().includes('/api/v1/auth/logout') && r.request().method() === 'POST');
    await page.getByLabel('Çıkış Yap').first().click();
    const out = await logoutResponse;
    console.log(`J12 logout request -> HTTP ${out.status()} ${(await out.text()).slice(0, 200)}`);
    expect(out.status(), 'logout request').toBe(204);
    await expect(page).toHaveURL(/\/(welcome|login)/);
    const me = await page.request.get('/api/v1/auth/me'); // the old cookie must be dead on the server
    expect(me.status(), 'session after logout').toBe(401);
    await page.goto('/health-profile');
    await expect(page).toHaveURL(/\/(welcome|login)/); // denied access after logout
    await expect(page.getByText('Giriş Yap').first()).toBeVisible(); // the login screen has rendered, not a blank page
    await expect(page.getByText('Önceki oturum kapatılamadı')).toHaveCount(0); // no "logout failed" banner
    await page.screenshot({ path: `results/${test.info().project.name}-J12-after-logout.png` });
  });
});
