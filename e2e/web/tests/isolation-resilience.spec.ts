// P-37d AC2: two-account isolation, no results, retry after a failure, account switch on one browser.
import { test, expect, type BrowserContext, type Page } from '@playwright/test';
import { CONFIRM, WARNING_TITLE, addAllergy, loginByApi, newAccount, registerByApi, registerTckn, uiLogin, uiSearch } from './support';

const QUERY = process.env.E2E_QUERY ?? 'parol';
const INGREDIENT = process.env.E2E_INGREDIENT ?? 'parasetamol';

async function openFirstProduct(page: import('@playwright/test').Page) {
  await uiSearch(page, QUERY);
  await page.getByLabel(/detaylarını görüntüle/).first().click();
  await expect(page.getByLabel(CONFIRM)).toBeVisible();
}

test.describe('Isolation and resilience', () => {
  test('I01 + S03 two accounts on one browser never see each other', async ({ browser, baseURL }) => {
    const A = newAccount('iso-a');
    const B = newAccount('iso-b');
    const context = await browser.newContext({ baseURL });
    const page = await context.newPage();

    await registerByApi(context, baseURL!, A);
    await loginByApi(context, baseURL!, A);
    await registerTckn(context, baseURL!, A);
    await addAllergy(context, baseURL!, INGREDIENT);
    await page.goto('/home');
    await openFirstProduct(page);
    await page.getByLabel(CONFIRM).click();
    await expect(page.getByText(WARNING_TITLE)).toBeVisible();

    // S03: A logs out, B logs in on the same browser. Wait for the logout request to finish first;
    // navigating away mid-request leaves the client's "previous session could not be closed" state.
    const logout = page.waitForResponse((r) => r.url().includes('/api/v1/auth/logout') && r.request().method() === 'POST');
    await page.getByLabel('Çıkış Yap').first().click();
    expect((await logout).status(), 'logout request').toBe(204);
    await expect(page).toHaveURL(/\/(welcome|login)/);
    await registerByApi(context, baseURL!, B);
    await uiLogin(page, B);
    await registerTckn(context, baseURL!, B);
    await page.goto('/health-profile');
    await expect(page.getByText(new RegExp(INGREDIENT, 'i'))).toHaveCount(0); // no allergy of A on B's profile
    await openFirstProduct(page);
    await page.getByLabel(CONFIRM).click();
    await expect(page.getByText(/değerlendirme|eşleşme/i).first()).toBeVisible();
    await expect(page.getByText(WARNING_TITLE)).toHaveCount(0); // B has no allergy: no warning
    await page.screenshot({ path: `results/${test.info().project.name}-I01-account-b-no-warning.png`, fullPage: true });
    await context.close();
  });

  test.describe('signed-in search states', () => {
    let context: BrowserContext;
    let page: Page;
    test.beforeAll(async ({ browser, baseURL }) => {
      const acc = newAccount('res');
      context = await browser.newContext({ baseURL });
      page = await context.newPage();
      await registerByApi(context, baseURL!, acc);
      await loginByApi(context, baseURL!, acc);
      await registerTckn(context, baseURL!, acc);
      await page.goto('/home');
    });
    test.afterAll(async () => { await context.close(); });

    test('N01 no results shows an empty state, not an error', async () => {
      await uiSearch(page, 'xyzqwe');
      await expect(page.getByText('Sonuç bulunamadı')).toBeVisible(); // explicit empty state, loading finished
      await expect(page.getByLabel(/detaylarını görüntüle/)).toHaveCount(0);
      await expect(page.getByRole('alert')).toHaveCount(0);
      await page.screenshot({ path: `results/${test.info().project.name}-N01-no-results.png` });
    });

    test('R01 a failed search offers a retry that works', async () => {
      await page.route('**/api/medications/search*', (route) => route.abort('connectionrefused'));
      await uiSearch(page, QUERY);
      const retry = page.getByLabel('Aramayı tekrar dene');
      await expect(retry).toBeVisible();
      await page.screenshot({ path: `results/${test.info().project.name}-R01-search-failed.png` });
      await page.unroute('**/api/medications/search*');
      await retry.click();
      await expect(page.getByLabel(/detaylarını görüntüle/).first()).toBeVisible();
    });
  });
  });
