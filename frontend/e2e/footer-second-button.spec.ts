import { expect, test, type Page } from '@playwright/test'

// The narrow second button of a two-button footer (.skip-btn: 棄權, 放棄, 銷燬) keeps its
// label on one line on a phone. One CSS rule (assets/game.css) serves the day and the voting
// footers; the mock can show only the voting one, 棄權.
async function startGame(page: Page) {
  await page.setViewportSize({ width: 390, height: 664 })
  await page.goto('/')
  await page.evaluate(() => localStorage.clear())
  await page.goto('/')
  await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('TestHost')
  await page
    .getByRole('button', { name: /創建房間|Create Room/i })
    .first()
    .click()
  await page.waitForURL(/\/create-room/)
  await page.getByRole('button', { name: /創建房間|Create Room/i }).click()
  await page.getByTestId('room-setup-done').click()
  await page.waitForURL(/\/room\//)
  await page.getByRole('button', { name: /Debug: Launch Game/i }).click()
  await page.waitForURL(/\/game\//)
  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).click()
}

test('footer second button: 棄權 reads on one line at 390 px', async ({ page }) => {
  await startGame(page)
  await page.evaluate('window.__debug.votingScenario("DAY_VOTING")')
  const button = page.getByTestId('voting-skip')
  await expect(button).toBeVisible()

  const m = await button.evaluate((el) => {
    const label = document.createRange()
    label.selectNodeContents(el)
    const row = el.parentElement as HTMLElement
    return {
      lines: label.getClientRects().length,
      // The row still fits: the wider button takes its room from the main button.
      overflow: row.scrollWidth - row.clientWidth,
      text: el.textContent?.trim(),
    }
  })
  expect(m.text).toBe('棄權')
  expect(m.lines).toBe(1)
  expect(m.overflow).toBe(0)
})
