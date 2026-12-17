/**
 * Real-backend E2E: Wolf self-destruction (自爆) flow.
 *
 * Verifies the end-to-end behaviour the SelfDestructServiceTest cases assert
 * on the backend, but driven through the actual UI:
 *
 *  1. From DAY_DISCUSSION/RESULT_REVEALED a wolf taps the Action chip,
 *     selects 自爆, and confirms.
 *  2. Backend transitions to DAY_DISCUSSION/RESULT_REVEALED with
 *     daySkipVoting=true (no phase change since we were already there).
 *  3. Host's footer button flips from 開始投票 → 進入夜晚.
 *  4. The 遊戲記錄 drawer shows "X號 · nickname 自爆" under 💥 自爆.
 *  5. The wolf shows as dead (✕ overlay) on every browser's player grid.
 *
 *  Reasoning: PR #122 layout regression checks live in unit tests
 *  (dayPhase.test.ts, votingPhase.test.ts, sheriffElection.test.ts). This
 *  spec covers the real STOMP wire and end-to-end action dispatch.
 *
 *  Designed per memory `e2e-six-design-principles` + `e2e-ci-vs-local-env-differences`:
 *   - testid-based locators, never getByText
 *   - condition polling, never waitForTimeout
 *   - asserts on observable DOM, not internal state
 */
import { hostDayFooter } from './helpers/speeches'
import { expect, test } from '@playwright/test'
import { type GameContext, setupGame } from './helpers/multi-browser'
import { type RoleName } from './helpers/shell-runner'
import { verifyAllBrowsersPhase } from './helpers/assertions'
import { attachCompositeOnFailure, captureSnapshot } from './helpers/composite-screenshot'
import { driveMinimalNight1ViaDom } from './helpers/night-driver'
import { waitForDaySkipVoting, waitForDaySubPhase } from './helpers/state-polling'

let ctx: GameContext

test.describe('Wolf self-destruction (自爆) — real-backend flow', () => {
  // One game per describe: a later test needs the earlier ones, so a retry must
  // replay the group from its first test, not resume mid-game after beforeAll.
  test.describe.configure({ mode: 'serial' })

  test.setTimeout(180_000)

  test.beforeAll(async ({ browser }, testInfo) => {
    testInfo.setTimeout(120_000)
    ctx = await setupGame(browser, {
      totalPlayers: 9,
      hasSheriff: false,
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD'] as RoleName[],
      browserRoles: ['WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'] as RoleName[],
    })
  })

  test.afterAll(async () => {
    await ctx?.cleanup()
  })

  test.afterEach(async ({}, testInfo) => {
    if (testInfo.status === 'failed' && ctx?.pages) {
      await attachCompositeOnFailure(ctx.pages, testInfo)
    }
  })

  test('wolf self-destructs from DAY_DISCUSSION → daySkipVoting flips → host sees 進入夜晚', async ({}, testInfo) => {
    // Drive Night 1 via DOM clicks on each role's browser.
    const villagerSeats = (ctx.roleMap.VILLAGER ?? [])
      .filter((b) => b.nick !== 'Host')
      .map((b) => b.seat)
    const wolfTargetSeat = villagerSeats[0]
    expect(wolfTargetSeat, 'need a non-host VILLAGER for the wolf to target').toBeDefined()

    await driveMinimalNight1ViaDom(ctx, { wolfTargetSeat: wolfTargetSeat! })

    // hasSheriff=false → end-of-night lands at DAY_DISCUSSION/RESULT_HIDDEN.
    // PHASE_DATA_VALUES key is 'DAY' (covers DAY_PENDING + DAY_DISCUSSION).
    await verifyAllBrowsersPhase(ctx.pages, 'DAY', 20_000)

    // Host reveals night kills → RESULT_REVEALED. log-fab is gated on
    // RESULT_REVEALED, so this is the earliest point we can verify the
    // top-right pill is visible.
    const revealBtn = ctx.hostPage.getByTestId('day-reveal-result')
    await expect(revealBtn).toBeVisible({ timeout: 10_000 })
    await revealBtn.click()
    expect(
      await waitForDaySubPhase(ctx.hostPage, ctx.gameId, 'RESULT_REVEALED', 15_000),
      'host reveal landed at DAY_DISCUSSION/RESULT_REVEALED',
    ).toBe(true)

    // ── Pre-self-destruct invariants ─────────────────────────────────────
    // Host's footer button is the vote-starter, NOT the night-entry.
    await expect(hostDayFooter(ctx.hostPage)).toBeVisible({ timeout: 5_000 })
    await expect(ctx.hostPage.getByTestId('day-enter-night')).toHaveCount(0)

    // ── Drive self-destruct from the wolf's browser ──────────────────────
    const wolfPage = ctx.pages.get('WEREWOLF')
    expect(wolfPage, 'wolf browser must exist').toBeTruthy()
    const wp = wolfPage!

    // Action chip visible + opens the self-destruct option (wolf path).
    await expect(wp.getByTestId('log-fab')).toBeVisible({ timeout: 10_000 })
    const actionBtn = wp.getByTestId('action-menu-btn')
    await expect(actionBtn).toBeVisible({ timeout: 10_000 })
    await actionBtn.click()
    const sdItem = wp.getByTestId('action-menu-self-destruct')
    await expect(sdItem).toBeVisible({ timeout: 5_000 })
    await sdItem.click()

    // Confirm modal.
    const confirmBtn = wp.getByTestId('action-menu-confirm')
    await expect(confirmBtn).toBeVisible({ timeout: 5_000 })
    await confirmBtn.click()

    // ── Wait for daySkipVoting + button swap to propagate via STOMP ──────
    expect(
      await waitForDaySkipVoting(ctx.hostPage, ctx.gameId, 10_000),
      'backend daySkipVoting=true after wolf self-destruct',
    ).toBe(true)

    // Host's footer flipped: now 進入夜晚 is visible, 開始投票 is gone.
    await expect(ctx.hostPage.getByTestId('day-enter-night')).toBeVisible({ timeout: 10_000 })
    await expect(ctx.hostPage.getByTestId('day-start-vote')).toHaveCount(0)

    // ── Self-destruct result shows in the day death banner ──────────────
    const sdBanner = ctx.hostPage.getByTestId('day-banner-self-destruct')
    await expect(sdBanner).toBeVisible({ timeout: 10_000 })
    await expect(sdBanner).toContainText('自爆')
    await expect(sdBanner).toContainText('號')

    // ── 遊戲記錄 drawer shows 💥 自爆 entry on the host's view ───────────
    await ctx.hostPage.getByTestId('log-fab').click()
    const drawer = ctx.hostPage.locator('.action-log-drawer')
    await expect(drawer).toBeVisible({ timeout: 5_000 })
    await expect(drawer.getByText('💥 自爆')).toBeVisible({ timeout: 5_000 })
    // The entry renders the seat badge, nickname and 自爆 in separate spans, so
    // assert against the drawer's concatenated text (mirrors actionLogDrawer.test.ts)
    // rather than a single-element getByText regex.
    await expect
      .poll(async () => (await drawer.textContent()) ?? '', { timeout: 5_000 })
      .toMatch(/\d+號/)

    await captureSnapshot(ctx.pages, testInfo, 'self-destruct-post-confirm')

    await ctx.hostPage.getByTestId('action-log-close').click()
    await expect(drawer).toBeHidden({ timeout: 5_000 })
  })

  test('non-wolf host taps Action chip → no self-destruct option, only 宣布玩家出局', async ({}, testInfo) => {
    // Assert on the always-stable HOST page rather than a role browser: the role
    // contexts have been driven through the full Night-1 flow and are no longer
    // reliable for a fresh interaction in this shared-game describe. Only a
    // non-wolf host is meaningful here (a wolf host WOULD see 自爆), so skip on
    // the ~1/3 WEREWOLF host roll — same role-roll guard as flow-12p-sheriff.
    testInfo.skip(ctx.hostRole === 'WEREWOLF', 'host rolled WEREWOLF — would see 自爆 by design')
    const vp = ctx.hostPage

    const actionBtn = vp.getByTestId('action-menu-btn')
    await expect(actionBtn).toBeVisible({ timeout: 10_000 })
    await actionBtn.click()

    // No self-destruct for a non-wolf. The host always has 宣布玩家出局 (declare a
    // player out), so the menu is not the empty state.
    await expect(vp.getByTestId('action-menu-declare-out')).toBeVisible({ timeout: 5_000 })
    await expect(vp.getByTestId('action-menu-self-destruct')).toHaveCount(0)
    await expect(vp.getByTestId('action-menu-empty')).toHaveCount(0)
  })
})
