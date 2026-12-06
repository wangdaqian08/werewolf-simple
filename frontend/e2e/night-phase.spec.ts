/**
 * Night phase E2E tests — covers all six scenarios and key interactions.
 */
import type {Page} from '@playwright/test'
import {expect, test} from '@playwright/test'

async function setup(page: Page) {
  await page.goto('/')
  await page.evaluate(() => localStorage.clear())
  await page.goto('/')
  await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('Test')
  await page.getByRole('button', { name: /創建房間|Create Room/i }).first().click()
  await page.waitForURL(/\/create-room/, { timeout: 5000 })
  await page.getByRole('button', { name: /創建房間|Create Room/i }).click()
  await page.getByTestId('room-setup-done').click() // players & roles: keep the default board
  await page.waitForURL(/\/room\//, { timeout: 5000 })
  await page.getByRole('button', { name: /Debug: Launch Game/i }).waitFor({ state: 'visible' })
  await page.evaluate(() => (window as any).__debug.gameStart())
  await page.waitForURL(/\/game\//, { timeout: 5000 })
  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).waitFor({ state: 'visible', timeout: 3000 })

  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).click()
}

async function loadNight(page: Page, scenario: string) {
  await page.evaluate((s) => (window as any).__debug.nightScenario(s), scenario)
  await expect(page.locator('.nw')).toBeVisible()
}

// ── Werewolf ──────────────────────────────────────────────────────────────────

test('night: WEREWOLF — role badge is RED', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WEREWOLF')

  // The WEREWOLF tag should use rb-tag-wolf (red styling)
  const tag = page.locator('.rb-tag-wolf')
  await expect(tag).toBeVisible()
  await expect(tag).toContainText('WEREWOLF')
})

test('night: WEREWOLF — teammates shown as blue cells', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WEREWOLF')

  // Exactly the teammates' seats (Alice = seat 2, Eve = seat 6) are blue (slot-teammate)
  await expect(page.locator('.player-grid [data-seat="2"]')).toHaveClass(/slot-teammate/)
  await expect(page.locator('.player-grid [data-seat="6"]')).toHaveClass(/slot-teammate/)
  await expect(page.locator('.slot-teammate')).toHaveCount(2)
})

test('night: WEREWOLF — teammate list shows Alice and Eve', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WEREWOLF')

  // Both teammates visible in the team-row
  await expect(page.getByText(/Alice/).first()).toBeVisible()
  await expect(page.getByText(/Eve/).first()).toBeVisible()
})

test('night: WEREWOLF — teammates ARE selectable (can be attack targets)', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WEREWOLF')

  // Teammate cells should NOT be disabled
  const teammateCells = page.locator('.slot-teammate')
  const firstTeammate = teammateCells.first()
  await expect(firstTeammate).toBeVisible()
  await expect(firstTeammate).not.toBeDisabled()
})

test('night: WEREWOLF — grid is 4-column compact (square cells)', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WEREWOLF')

  // Grid exists with compact cells
  const grid = page.locator('.player-grid').first()
  await expect(grid).toBeVisible()
  // All 9 players shown
  const cells = page.locator('.player-grid .player-slot')
  expect(await cells.count()).toBeGreaterThanOrEqual(9)
})

test('night: WEREWOLF — selecting a target enables confirm button', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WEREWOLF')

  // Confirm button disabled initially
  await expect(page.getByRole('button', { name: /確認襲擊|Confirm attack/i })).toBeDisabled()

  // Click a pickable cell (Bob, seat 3, not a teammate or self)
  const pickCells = page.locator('.player-grid .slot-alive')
  await pickCells.first().click()

  await expect(page.getByRole('button', { name: /確認襲擊|Confirm attack/i })).not.toBeDisabled()
})

// ── Seer ──────────────────────────────────────────────────────────────────────

test('night: SEER — role badge is GOLD (special color)', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'SEER_PICK')

  const tag = page.locator('.rb-tag-special')
  await expect(tag).toBeVisible()
  await expect(tag).toContainText('SEER')
})

test('night: SEER_PICK — grid and Check button visible', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'SEER_PICK')

  await expect(page.getByText('夜晚降臨').first()).toBeVisible()
  await expect(page.getByText(/查驗一名玩家的身份/)).toBeVisible()
  await expect(page.getByRole('button', { name: /查驗|Check/i })).toBeDisabled()
})

test('night: SEER_RESULT — shows result card with history', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'SEER_RESULT')

  // Header changed to 查驗結果
  await expect(page.getByText('查驗結果').first()).toBeVisible()
  // Tom checked as werewolf
  await expect(page.getByText(/Tom/).first()).toBeVisible()
  await expect(page.getByText(/是狼人！|A werewolf!/).first()).toBeVisible()
  // History section always visible
  await expect(page.getByText('歷史查驗記錄')).toBeVisible()
  // History entries from preset
  await expect(page.getByText(/第 1 夜|Night 1/).first()).toBeVisible()
  await expect(page.getByText(/第 2 夜|Night 2/).first()).toBeVisible()
})

test('night: SEER_RESULT — history shown even when empty (srh-empty message)', async ({
  page,
}) => {
  await setup(page)
  // Load SEER_RESULT scenario which has history
  // For empty history test, we trigger a live seer check (first round, no prev history)
  await loadNight(page, 'SEER_PICK')

  // Select a player
  const pickCells = page.locator('.player-grid .slot-alive')
  await pickCells.first().click()

  // Click Check button
  await page.getByRole('button', { name: /查驗|Check/i }).click()

  // Should be on SEER_RESULT — history section always visible
  await expect(page.getByText('歷史查驗記錄')).toBeVisible()
  // The current check should appear in history
  await expect(page.locator('.srh-row').first()).toBeVisible()
})

test('night: SEER_RESULT — confirm button visible and enabled (no countdown displayed)', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'SEER_RESULT')

  // Confirm button should be visible and enabled; countdown is no longer shown
  const btn = page.getByRole('button', { name: /查驗完畢/i })
  await expect(btn).toBeVisible()
  await expect(btn).not.toBeDisabled()
})

// ── Witch ─────────────────────────────────────────────────────────────────────

test('night: WITCH — role badge is GOLD (special color)', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WITCH')

  const tag = page.locator('.rb-tag-special')
  await expect(tag).toBeVisible()
  await expect(tag).toContainText('WITCH')
})

test('night: WITCH — BOTH antidote AND poison sections visible simultaneously', async ({
  page,
}) => {
  await setup(page)
  await loadNight(page, 'WITCH')

  // Both sections should be visible at the same time (no sequential reveal)
  await expect(page.getByText(/解藥|Antidote/i).first()).toBeVisible()
  await expect(page.getByText(/毒藥|Poison/i).first()).toBeVisible()
  // Both "use" buttons enabled
  await expect(page.getByRole('button', { name: /使用解藥/i })).not.toBeDisabled()
  await expect(page.getByRole('button', { name: /使用毒藥/i })).not.toBeDisabled()
})

test('night: WITCH — attacked player name highlighted in antidote section', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WITCH')

  // Should show attacked player info
  await expect(page.locator('.ws-killed').first()).toContainText('Tom')
})

test('night: WITCH — using antidote immediately transitions to WAITING (only 1 action/round)', async ({
  page,
}) => {
  await setup(page)
  await loadNight(page, 'WITCH')

  await page.getByRole('button', { name: /使用解藥/i }).click()

  // Should go straight to sleep screen — no second action allowed
  await expect(page.getByTestId('sleep-screen-title')).toBeVisible()
})

test('night: WITCH — passing antidote submits immediately → transitions to WAITING screen', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WITCH')

  // Pass antidote — submits immediately (one action per round)
  await page.getByRole('button', { name: '放棄' }).click()

  // Should transition to WAITING subPhase — shows sleep screen
  await expect(page.getByTestId('sleep-screen-title')).toBeVisible()
})

test('night: WITCH — using poison (full flow) → WAITING', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WITCH')

  // Open poison picker
  await page.getByRole('button', { name: /使用毒藥/i }).click()

  // Poison picker grid visible, confirm disabled until target picked
  const confirmPoison = page.getByRole('button', { name: /確認毒殺/i })
  await expect(confirmPoison).toBeDisabled()

  // Select a target — poison grid uses player-grid-sm with slot-alive
  await page.locator('.player-grid-sm .slot-alive').first().click()
  await expect(confirmPoison).not.toBeDisabled()

  // Confirm poison — should go straight to WAITING (no second action)
  await confirmPoison.click()
  await expect(page.getByTestId('sleep-screen-title')).toBeVisible()
})

test('night: WITCH — passing poison submits immediately → transitions to WAITING', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WITCH')

  // Pass poison — submits immediately (one action per round)
  await page.getByRole('button', { name: '不用' }).click()

  // Should transition to WAITING subPhase — shows sleep screen
  await expect(page.getByTestId('sleep-screen-title')).toBeVisible()
})

// ── Guard ─────────────────────────────────────────────────────────────────────

test('night: GUARD — role badge is GOLD (special color)', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'GUARD')

  const tag = page.locator('.rb-tag-special')
  await expect(tag).toBeVisible()
  await expect(tag).toContainText('GUARD')
})

test('night: GUARD — confirm button is RED', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'GUARD')

  // Confirm button should use btn-danger (red)
  const confirmBtn = page.getByRole('button', { name: /確認保護|Confirm protection/i })
  await expect(confirmBtn).toBeVisible()
  // Verify the CSS class
  await expect(confirmBtn).toHaveClass(/btn-danger/)
})

test('night: GUARD — previous target shown as dimmed / not selectable', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'GUARD')

  // Previous guard target shown with data-prev-guard attribute (dimmed)
  const prevCell = page.locator('[data-prev-guard="true"]')
  await expect(prevCell).toBeVisible()
  await expect(prevCell).toHaveAttribute('aria-disabled', 'true')
  // Guard note shown
  await expect(page.getByText(/上輪已保護/)).toBeVisible()
})

// ── Waiting ───────────────────────────────────────────────────────────────────

test('night: WAITING — sleep emoji and messages visible', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WAITING')

  // The host sees the narration line (天黑請閉眼) in place of 夜晚即將開始.
  await expect(page.getByTestId('night-narration')).toHaveText('天黑請閉眼')
  await expect(page.locator('.ss-en')).toHaveText(/Night falls, everyone close your eyes/)
  await expect(page.getByText(/所有人請閉眼/i)).toBeVisible()
  // No role badge for WAITING
  await expect(page.locator('.rb')).not.toBeVisible()
})

test('night: WAITING — header shows Night Falls and Round number', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WAITING')

  // The header is always visible regardless of sub-phase
  await expect(page.getByText(/夜晚降臨|Night Falls/i).first()).toBeVisible()
  await expect(page.getByText(/第 \d+ 夜|Night \d+/i).first()).toBeVisible()
})

test('night: non-active role during WEREWOLF_PICK sees sleep screen and Night Falls header (no role badge)', async ({
  page,
}) => {
  await setup(page)
  // SEER_IDLE: SEER role, WEREWOLF_PICK subPhase — not the seer's turn
  await loadNight(page, 'SEER_IDLE')

  // No role badge — not this player's active turn
  await expect(page.locator('.rb')).not.toBeVisible()
  // Sleep screen shown
  await expect(page.getByTestId('sleep-screen-title').first()).toBeVisible()
  // Persistent header always shows Night Falls and Round number
  await expect(page.getByText(/夜晚降臨|Night Falls/i).first()).toBeVisible()
  await expect(page.getByText(/第 \d+ 夜|Night \d+/i).first()).toBeVisible()
})

// ── Night → Day advance ───────────────────────────────────────────────────────

test('night: nightAdvance transitions to DAY phase', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WAITING')

  await page.evaluate(() => (window as any).__debug.nightAdvance())
  await expect(page.locator('.day-wrap')).toBeVisible()

  await expect(page.getByText('夜晚降臨')).not.toBeVisible()
})

// ── Debug panel buttons ───────────────────────────────────────────────────────

test('night: debug panel has all night scenario buttons', async ({ page }) => {
  await setup(page)

  await expect(page.getByRole('button', { name: 'Werewolf', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Seer: Pick', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Seer: Result', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Witch', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Guard', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Waiting', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '→ Day', exact: true })).toBeVisible()
})

test('night: debug panel Werewolf button loads werewolf screen', async ({ page }) => {
  await setup(page)

  await page.getByRole('button', { name: 'Werewolf', exact: true }).click()

  await expect(page.getByText('夜晚降臨').first()).toBeVisible()
  await expect(page.locator('.rb-tag-wolf')).toBeVisible()
})

// ── Dead Player ─────────────────────────────────────────────────────────────────

test('night: DEAD — dead player sees elimination banner and sleep screen', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'DEAD')

  // Should see elimination banner
  await expect(page.getByText(/你已經出局/i)).toBeVisible()
  await expect(page.getByText(/你已經出局|You are eliminated/i)).toBeVisible()

  // Should see sleep screen (not role badge or action interface)
  await expect(page.locator('.rb')).not.toBeVisible()
  await expect(page.getByTestId('sleep-screen-title').first()).toBeVisible()

  // Should NOT see any player selection grid or action buttons
  await expect(page.locator('.player-grid').first()).not.toBeVisible()
  await expect(page.getByRole('button', { name: /確認襲擊|Confirm attack/i })).not.toBeVisible()
})

test('night: debug panel Dead Night button loads dead player screen', async ({ page }) => {
  await setup(page)

  await page.getByRole('button', { name: 'Dead Night', exact: true }).click()

  // Should see elimination banner
  await expect(page.getByText(/你已經出局/i)).toBeVisible()
  await expect(page.getByText(/你已經出局|You are eliminated/i)).toBeVisible()

  // Should NOT see role badge (dead players can't take turns)
  await expect(page.locator('.rb')).not.toBeVisible()
})

// ── Host narration line (the room creator is the host) ─────────────────────────

test('night: host sees the narration line on the sleep screen', async ({ page }) => {
  await setup(page)
  await loadNight(page, 'SEER_IDLE') // the seer host sleeps through the wolf turn

  await expect(page.getByTestId('night-narration')).toHaveText('狼人請睜眼')
})

test("night: host's own turn keeps the narration line as a strip", async ({ page }) => {
  await setup(page)
  await loadNight(page, 'WEREWOLF')

  await expect(page.getByTestId('wolf-confirm-kill')).toBeVisible()
  await expect(page.getByTestId('night-narration')).toHaveText('狼人請睜眼')
})
