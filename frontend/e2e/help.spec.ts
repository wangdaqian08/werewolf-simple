import { expect, test } from '@playwright/test'

// A visitor with no session opens /help from the lobby ? button and finds the
// refund rule and a live price (mock facts use production numbers).
test('logged-out visitor reaches the refund rule', async ({ page }) => {
  await page.goto('/')
  await page.evaluate(() => localStorage.clear())
  await page.reload()

  await page.getByTestId('help-btn').click()
  await expect(page).toHaveURL(/\/help$/)

  await page.getByTestId('help-toc-perks').click()
  await expect(page.getByTestId('help-section-perks')).toHaveAttribute('open', '')
  await expect(page.getByTestId('help-seal').first()).toBeVisible()
  await expect(page.getByTestId('help-seal').first()).toContainText('沒生效，金幣全額退回')
  await expect(page.getByTestId('help-price-ROLE_PICK_WOLF')).toContainText('30')
})
