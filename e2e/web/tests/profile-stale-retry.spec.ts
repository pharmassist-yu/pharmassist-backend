// P-37d AC2 gaps: stale profile data between two sessions (UI), and retry after a failed profile save or risk assessment.
import { test, expect, type BrowserContext, type Page } from '@playwright/test';
import { CONFIRM, WARNING_TITLE, addAllergy, loginByApi, modalSave, newAccount, registerByApi, registerTckn, uiOpenAllergyEditor, uiSearch } from './support';

const QUERY = process.env.E2E_QUERY ?? 'parol';
const INGREDIENT = process.env.E2E_INGREDIENT ?? 'parasetamol';
const OTHER_INGREDIENT = process.env.E2E_INGREDIENT_2 ?? 'ibuprofen';

async function signedInContext(browser: import('@playwright/test').Browser, baseURL: string, label: string) {
  const acc = newAccount(label);
  const context = await browser.newContext({ baseURL });
  await registerByApi(context, baseURL, acc);
  await loginByApi(context, baseURL, acc);
  await registerTckn(context, baseURL, acc);
  return { acc, context };
}

test.describe('Stale data and retries', () => {
  test('S01-UI a profile changed in a second session is not silently overwritten', async ({ browser, baseURL }) => {
    const { acc, context: first } = await signedInContext(browser, baseURL!, 'stale');
    const page = await first.newPage();
    await page.goto('/health-profile');
    await expect(page.getByText(/Kayıtlı(?!\s*değil)/).first()).toBeVisible();
    // Session 1 opens the editor on a list version that is about to become old.
    await uiOpenAllergyEditor(page, INGREDIENT);
    // Session 2 (same account, other browser) changes the same list first.
    const second = await browser.newContext({ baseURL });
    await loginByApi(second, baseURL!, acc);
    await addAllergy(second, baseURL!, OTHER_INGREDIENT);
    // Session 1 now saves its draft: the server answers 412 and the UI must say so and keep the draft.
    const saved = page.waitForResponse((r) => r.url().includes('/api/v1/profile/allergies/active') && r.request().method() === 'POST');
    await modalSave(page).click();
    expect((await saved).status(), 'stale write').toBe(412);
    await expect(page.getByText(/Kayıt sunucuda değişmiş olabilir/)).toBeVisible();
    await expect(page.getByText(`Seçilen: `).first()).toBeVisible(); // the draft selection is kept
    await page.screenshot({ path: `results/${test.info().project.name}-S01UI-stale-conflict.png` });
    // Fetch the current list: it must show session 2's allergy, and nothing was lost.
    await page.getByRole('button', { name: 'Güncel listeyi getir (taslağı koru)' }).click();
    await expect(page.getByText('Sunucudaki güncel liste')).toBeVisible();
    await expect(page.getByText(new RegExp(OTHER_INGREDIENT, 'i')).first()).toBeVisible();
    await page.screenshot({ path: `results/${test.info().project.name}-S01UI-after-refresh.png` });
    await second.close();
    await first.close();
  });

  test('R04 a failed profile save can be retried and then succeeds', async ({ browser, baseURL }) => {
    const { context } = await signedInContext(browser, baseURL!, 'saveretry');
    const page = await context.newPage();
    await page.goto('/health-profile');
    await expect(page.getByText(/Kayıtlı(?!\s*değil)/).first()).toBeVisible();
    await uiOpenAllergyEditor(page, INGREDIENT);
    await page.route('**/api/v1/profile/allergies/active', (route) => route.abort('connectionrefused'));
    await modalSave(page).click();
    await expect(page.getByRole('alert').first()).toBeVisible(); // the failure is shown, the draft is kept
    await expect(page.getByText('Seçilen: ').first()).toBeVisible();
    await page.screenshot({ path: `results/${test.info().project.name}-R04-save-failed.png` });
    await page.unroute('**/api/v1/profile/allergies/active');
    const saved = page.waitForResponse((r) => r.url().includes('/api/v1/profile/allergies/active') && r.request().method() === 'POST');
    await modalSave(page).click(); // retry with the same draft
    expect((await saved).status(), 'retried save').toBe(201);
    await expect(page.getByText('Değişiklikler kaydedildi.')).toBeVisible();
    await context.close();
  });

  test('R05 a failed risk assessment offers a retry that shows the warning', async ({ browser, baseURL }) => {
    const { context } = await signedInContext(browser, baseURL!, 'riskretry');
    await addAllergy(context, baseURL!, INGREDIENT);
    const page = await context.newPage();
    await uiSearch(page, QUERY);
    await page.getByLabel(/detaylarını görüntüle/).first().click();
    await expect(page.getByLabel(CONFIRM)).toBeVisible();
    await page.route('**/risk-assessment/active-ingredient-allergy', (route) => route.abort('connectionrefused'));
    await page.getByLabel(CONFIRM).click();
    const retry = page.getByLabel('Alerji kontrolünü tekrar dene');
    await expect(retry).toBeVisible();
    await expect(page.getByText(WARNING_TITLE)).toHaveCount(0); // a failed check must never look like "no warning"
    await page.screenshot({ path: `results/${test.info().project.name}-R05-assessment-failed.png`, fullPage: true });
    await page.unroute('**/risk-assessment/active-ingredient-allergy');
    await retry.click();
    await expect(page.getByText(WARNING_TITLE)).toBeVisible();
    await context.close();
  });
});
