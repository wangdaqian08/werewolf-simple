import { expect, test, type Page } from '@playwright/test'

// Private notes in the day phase + the paid 本局VIP block (mock backend).
async function loadAliveDay(page: Page) {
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
  await page.getByRole('button', { name: 'Alive·Revealed', exact: true }).click()
  await expect(page.getByTestId('day-wrap')).toBeVisible()
}

// Mock game: I am seat 1.
const SEAT = 3
const other = (page: Page) => page.getByTestId(`day-slot-${SEAT}`)

test('a note written on a player is saved, marked on the avatar and listed in the overview', async ({
  page,
}) => {
  await loadAliveDay(page)
  const seat = SEAT

  await other(page).click()
  await page.getByTestId('note-input').fill('claims seer, checked seat 8')
  await page.getByTestId('notes-close').click()
  await expect(page.getByTestId('notes-sheet')).toBeHidden()

  await expect(page.getByTestId(`note-mark-${seat}`)).toBeVisible()
  await page.getByTestId('notes-all').click()
  await expect(page.getByTestId(`notes-player-${seat}`)).toContainText(
    'claims seer, checked seat 8',
  )

  // From the overview back to that player: the text is still in today's box.
  await page.getByTestId(`notes-player-${seat}`).click()
  await expect(page.getByTestId('note-input')).toHaveValue('claims seer, checked seat 8')
})

test('tapping my own avatar opens nothing', async ({ page }) => {
  await loadAliveDay(page)
  await page.getByTestId('day-slot-1').click()
  await expect(page.getByTestId('notes-all')).toBeVisible() // the page is live, the tap just did nothing
  await expect(page.getByTestId('notes-sheet')).toBeHidden()
})

test('voting tendency: locked shows the lure, the second tap unlocks the real rows', async ({
  page,
}) => {
  await loadAliveDay(page)
  await other(page).click()

  await page.getByTestId('insight-toggle').click()
  await expect(page.getByTestId('insight-locked')).toBeVisible()
  await expect(page.getByTestId('insight-rows')).toHaveCount(0)

  await page.getByTestId('insight-unlock').click() // asks
  await expect(page.getByTestId('insight-locked')).toBeVisible()
  await page.getByTestId('insight-unlock').click() // pays
  await expect(page.getByTestId('insight-rows')).toBeVisible()
  await expect(page.getByTestId('insight-locked')).toHaveCount(0)
})
