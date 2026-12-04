/**
 * 混血兒 (MIXED_BLOOD) UI against the mock backend: room setup, the night-1 pick,
 * the role sheet, the result page and both reviews. The real-backend flow is
 * e2e/real/mixed-blood-flow.spec.ts; this file checks what each screen shows.
 *
 * Mock facts (src/mocks/data.ts): I am u1 (seat 1), u4 (seat 4) is dead, the 榜樣 is
 * Alice (seat 2, a wolf). The review mocks make seat 3 (Cat) the 混血兒 with seat 1 as 榜樣.
 */
import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

type Debug = Record<string, (arg?: string) => Promise<unknown>>
const debug = (page: Page, cmd: string, arg?: string) =>
  page.evaluate(({ c, a }) => (window as unknown as { __debug: Debug }).__debug[c](a), {
    c: cmd,
    a: arg,
  })

async function openSetup(page: Page) {
  await page.goto('/')
  await page.evaluate(() => localStorage.clear())
  await page.goto('/')
  await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('Test')
  await page
    .getByRole('button', { name: /創建房間|Create Room/i })
    .first()
    .click()
  await page.waitForURL(/\/create-room/)
  await page.getByRole('button', { name: /創建房間|Create Room/i }).click()
  await expect(page.getByTestId('room-setup-panel')).toBeVisible()
}

async function startGame(page: Page) {
  await openSetup(page)
  await page.getByTestId('room-setup-done').click()
  await page.waitForURL(/\/room\//)
  await page.getByRole('button', { name: /Debug: Launch Game/i }).waitFor()
  await debug(page, 'gameStart')
  await page.waitForURL(/\/game\//)
  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).click()
}

async function gameOver(page: Page, winner: 'MIXED_BLOOD_WIN' | 'MIXED_BLOOD_LOSS') {
  await startGame(page)
  await debug(page, 'gameOver', winner)
  await page.waitForURL(/\/result\//)
}

test('choose roles: 混血兒 joins the count bar and blocks the mechanical wolf', async ({
  page,
}) => {
  await openSetup(page)
  await page.getByTestId('open-role-select').click()
  const mb = page.getByTestId('role-toggle-MIXED_BLOOD')
  const mech = page.getByTestId('role-toggle-MECHANICAL_WOLF')

  await mb.click()
  await expect(mb).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByTestId('role-count-bar')).toContainText(/混血兒 1|Mixed Blood 1/)
  await expect(mech).toBeDisabled() // aria-disabled
  // The card still takes the tap, to say why (force: Playwright never clicks a disabled element).
  await mech.click({ force: true })
  await expect(page.getByRole('alert')).toContainText(/請先關閉混血兒|Mixed Blood/)
  await expect(mech).toHaveAttribute('aria-pressed', 'false')

  await mb.click() // off again: the mechanical wolf is free, the count bar drops it
  await expect(mech).toBeEnabled()
  await expect(page.getByTestId('role-count-bar')).not.toContainText(/混血兒|Mixed Blood/)
  await mech.click()
  await expect(mb).toBeDisabled()
})

test('night 1: the 混血兒 picks one living other player, with no skip', async ({ page }) => {
  await startGame(page)
  await debug(page, 'nightScenario', 'MIXED_BLOOD_PICK')
  const turn = page.getByTestId('mixed-blood-turn')
  await expect(turn).toBeVisible()

  await expect(page.getByTestId('mixed-blood-target-1'), 'not myself').toBeDisabled()
  await expect(page.getByTestId('mixed-blood-target-4'), 'not a dead player').toBeDisabled()
  await expect(page.getByTestId('mixed-blood-skip'), 'no skip').toHaveCount(0)
  await expect(page.getByTestId('mixed-blood-confirm'), 'nothing picked yet').toBeDisabled()

  await page.getByTestId('mixed-blood-target-2').click()
  await page.getByTestId('mixed-blood-confirm').click()
  // GameView re-reads the state after the accepted pick: the confirm card names the 榜樣.
  await expect(page.getByTestId('mixed-blood-picked')).toContainText('2號')
  await expect(page.getByTestId('mixed-blood-confirm')).toHaveCount(0)
})

test('night 1 after the pick: the card stays while the wolves act', async ({ page }) => {
  await startGame(page)
  await debug(page, 'nightScenario', 'MIXED_BLOOD_PICKED')
  await expect(page.getByTestId('mixed-blood-picked')).toContainText(/2號.*Alice/)
})

test('day: my role sheet shows 我的榜樣', async ({ page }) => {
  await startGame(page)
  await debug(page, 'dayScenario', 'MIXED_BLOOD')
  await page.getByTestId('my-role-chip').click()
  const sheet = page.getByTestId('role-card-sheet')
  await expect(sheet).toBeVisible()
  await expect(sheet.getByTestId('rc-mentor')).toContainText(/2號.*Alice/)
})

test('result: a wolf-side 混血兒 wins with the wolves', async ({ page }) => {
  await gameOver(page, 'MIXED_BLOOD_WIN')
  const card = page.getByTestId('my-mixed-blood-result')
  await expect(card).toContainText('你的榜樣是 2號（狼人），你屬於狼人陣營')
  await expect(card).toContainText('你的結果：勝利')
  await expect(page.getByTestId('reveal-mentor-1')).toContainText('→ 2號')
})

test('result: a wolf-side 混血兒 loses when the village wins', async ({ page }) => {
  await gameOver(page, 'MIXED_BLOOD_LOSS')
  await expect(page.getByTestId('my-mixed-blood-result')).toContainText('你的結果：失敗')
  await expect(page.getByTestId('reveal-mentor-1')).toContainText('→ 2號')
})

test('game review: names the pick with the 榜樣 role and the 混血兒 result', async ({ page }) => {
  await gameOver(page, 'MIXED_BLOOD_LOSS')
  await page.getByTestId('open-review').click()
  await page.waitForURL(/\/review\/[^/]+$/)
  const review = page.getByTestId('game-review')
  await expect(review).toContainText(/🧬\s*混血兒\s*3號\s*選擇\s*1號（狼人）為榜樣/)
  await expect(review).toContainText(/🧬\s*混血兒\s*3號\s*屬於狼人陣營，失敗/)
})

test('personal review: my pick with its true role, and the camp I followed', async ({ page }) => {
  await gameOver(page, 'MIXED_BLOOD_LOSS')
  await page.getByTestId('open-player-review').click()
  await page.waitForURL(/\/review\/.+\/me/)
  const mine = page.getByTestId('player-review')
  await expect(mine.getByTestId('my-mixed-blood')).toContainText(/跟隨 1號（狼人陣營）\s*·\s*失敗/)
  await expect(mine).toContainText(/🧬 選擇 1號.*Alice（狼人）為榜樣/)
})
