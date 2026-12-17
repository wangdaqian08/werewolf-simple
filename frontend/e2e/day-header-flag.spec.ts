import { expect, test, type Page } from '@playwright/test'

// The language flag sits on the right of the day header, next to the timer, in the day and the
// voting phase (it used to float in the middle of the header).
async function startGame(page: Page) {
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

/** Gap from the flag to the header's last item, and from the header's first item to the flag. */
const gaps = (page: Page) =>
  page.evaluate(() => {
    const header = document.querySelector('.day-header') as HTMLElement
    const box = (el: Element) => el.getBoundingClientRect()
    const flag = box(header.querySelector('[data-testid="lang-toggle"]') as Element)
    const first = box(header.firstElementChild as Element)
    const last = box(header.lastElementChild as Element)
    return {
      toRight: last.left - flag.right,
      toLeft: flag.left - first.right,
      sameRow: Math.abs((flag.top + flag.bottom) / 2 - (last.top + last.bottom) / 2) < 12,
    }
  })

test('day header: the flag is next to the timer, not in the middle', async ({ page }) => {
  await startGame(page)
  await page.getByRole('button', { name: 'Alive·Revealed', exact: true }).click()
  await expect(page.getByTestId('day-wrap')).toBeVisible()

  const g = await gaps(page)
  expect(g.sameRow).toBe(true)
  expect(g.toRight).toBeLessThan(12)
  expect(g.toLeft).toBeGreaterThan(g.toRight * 4)
})

test('voting header: the flag is next to the timer, not in the middle', async ({ page }) => {
  await startGame(page)
  await page.evaluate('window.__debug.votingScenario("DAY_VOTING")')
  await page.locator('.game-wrap[data-phase=DAY_VOTING]').waitFor()

  const g = await gaps(page)
  expect(g.sameRow).toBe(true)
  expect(g.toRight).toBeLessThan(12)
  expect(g.toLeft).toBeGreaterThan(g.toRight * 4)
})
