/**
 * 点将卡: the room before the start, tap by tap.
 * A guest player (P2, own browser) taps the 点将卡 panel; after each step the panel,
 * the wallet and the backend agree. Ends with "host starts right after a change".
 */
import { rmSync } from 'fs'
import { expect, test, type Browser, type Page } from '@playwright/test'
import { joinBots } from '../real/helpers/shell-runner'
import { fetchGameState, waitForPhase } from '../real/helpers/state-polling'
import { cleanupRoomData, grantCredits } from '../real/helpers/test-support'
import { BASE_URL, stateFilePath } from '../real/helpers/e2e-env'

const UI = 15_000

async function login(browser: Browser, nick: string): Promise<Page> {
  const ctx = await browser.newContext()
  const page = await ctx.newPage()
  await page.goto(`${BASE_URL}/`)
  await page.evaluate(() => localStorage.clear())
  await page.goto(`${BASE_URL}/`)
  const t = page.getByTestId('guest-toggle')
  if (await t.count()) await t.click()
  await page.getByTestId('nickname-input').fill(nick)
  return page
}

async function get(page: Page, path: string): Promise<any> {
  return page.evaluate(async (p) => {
    const r = await fetch(`/api${p}`, { headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` } })
    return r.ok ? r.json() : { __status: r.status }
  }, path)
}

/** Panel, wallet and backend agree. */
async function agree(page: Page, roomId: number, choice: string | null, frozen: number, label: string) {
  const view = await get(page, `/room/${roomId}/role-pick`)
  const w = await get(page, '/wallet')
  const live = ((await get(page, '/perks/my')) as any[]).filter((p) => p.perkCode.startsWith('ROLE_PICK') && p.status === 'ACTIVE')
  const panelBal = (await page.getByTestId('rp-balance').innerText()).trim()
  const selL = page.locator('.rp-card.rp-sel')
  const sel = (await selL.count()) ? await selL.first().getAttribute('data-testid') : null
  console.log(`[rolepick-room] ${label}: view=${JSON.stringify({ c: view.choice, f: view.frozenCredits })} wallet=${w.balance} live=${live.map((p) => p.perkCode)} panel="${panelBal}" sel=${sel}`)
  expect(view.choice, `${label}: backend choice`).toBe(choice)
  expect(view.frozenCredits, `${label}: frozen`).toBe(frozen)
  expect(live.reduce((a, p) => a + p.pricePaid, 0), `${label}: live cards = frozen`).toBe(frozen)
  expect(panelBal, `${label}: panel balance`).toContain(`◈${w.balance}`)
  if (frozen > 0) await expect(page.getByTestId('role-pick-frozen')).toContainText(String(frozen))
  else await expect(page.getByTestId('role-pick-frozen')).toHaveCount(0)
  expect(sel, `${label}: selected card`).toBe(choice ? `role-pick-${choice}` : null)
  return w.balance as number
}

test.describe('点将卡 room taps', () => {
  test.setTimeout(300_000)

  test('pick, switch, none, ready, leave, reload, kick, start right after a change', async ({ browser }) => {
    // Host opens a 6-seat room (default board) and sits on seat 1.
    const host = await login(browser, 'L4Host')
    await host.getByTestId('create-room-btn').click()
    await host.waitForURL(/\/create-room/, { timeout: 30_000 })
    await host.getByTestId('create-room-submit').click()
    await host.waitForURL(/\/room\//, { timeout: UI })
    await host.getByTestId('room-setup-panel').waitFor({ state: 'visible', timeout: UI })
    for (let i = 0; i < 12; i++) {
      if ((await host.getByTestId('player-count-value').textContent())?.trim() === '6') break
      await host.getByTestId('player-count-decrement').click()
    }
    await host.getByTestId('room-setup-done').click()
    const code = (await host.getByTestId('room-code').innerText()).trim()
    const roomId = Number(host.url().match(/\/room\/(\d+)/)![1])
    await host.getByTestId('room-seat-1').click()
    try {
      // P2 joins by code with 0 coins.
      const nick = `L4P${Date.now() % 100000}`
      let p2 = await login(browser, nick)
      const join = async (pg: Page) => {
        await pg.goto(`${BASE_URL}/`)
        await pg.getByTestId('room-code-input').fill(code)
        await pg.getByTestId('join-room-btn').click()
        await pg.waitForURL(/\/room\//, { timeout: UI })
        await pg.getByTestId('role-pick-panel').waitFor({ state: 'visible', timeout: UI })
        await pg.getByTestId('room-seat-2').click()
        await expect(pg.getByTestId('room-seat-2')).toContainText(nick, { timeout: UI })
      }
      await p2.getByTestId('room-code-input').fill(code)
      await p2.getByTestId('join-room-btn').click()
      await p2.waitForURL(/\/room\//, { timeout: UI })
      await p2.getByTestId('role-pick-panel').waitFor({ state: 'visible', timeout: UI })
      await p2.getByTestId('room-seat-2').click()
      await expect(p2.getByTestId('room-seat-2')).toContainText(nick, { timeout: UI })
      const userId = (await p2.evaluate(() => localStorage.getItem('userId')))!
      const b0 = (await get(p2, '/wallet')).balance
      console.log(`[rolepick-room] P2 start balance=${b0}`)

      // 1. Too few coins: WOLF is off, 去充值 opens the buy sheet; close it; the room still works.
      if (b0 < 30) {
        await expect(p2.getByTestId('role-pick-WOLF')).toBeDisabled()
        await p2.getByTestId('role-pick-topup-WOLF').click()
        await expect(p2.getByTestId('buy-sheet')).toBeVisible({ timeout: UI })
        console.log(`[rolepick-room] buy sheet: ${(await p2.getByTestId('buy-sheet').innerText()).replace(/\n/g, ' | ')}`)
        await p2.getByTestId('buy-close').click()
        await expect(p2.getByTestId('buy-sheet')).toHaveCount(0)
        await expect(p2.getByTestId('room-seat-2')).toContainText(nick)
        await expect(p2.getByTestId('ready-btn')).toBeDisabled() // still needs a pick
        await agree(p2, roomId, null, 0, 'after buy sheet closed')
      }

      // 2. Coins arrive (as after a top-up); a reload reads them from the server.
      await grantCredits(p2, userId, 100)
      await p2.reload()
      await p2.getByTestId('role-pick-panel').waitFor({ state: 'visible', timeout: UI })
      const base = await agree(p2, roomId, null, 0, 'after top-up + reload')

      // 3. Pick WOLF, switch to GOD, then NONE.
      await p2.getByTestId('role-pick-WOLF').click()
      await expect(p2.getByTestId('role-pick-WOLF')).toHaveClass(/rp-sel/, { timeout: UI })
      expect(await agree(p2, roomId, 'WOLF', 30, 'WOLF')).toBe(base - 30)
      await p2.getByTestId('role-pick-GOD').click()
      await expect(p2.getByTestId('role-pick-GOD')).toHaveClass(/rp-sel/, { timeout: UI })
      expect(await agree(p2, roomId, 'GOD', 25, 'WOLF→GOD')).toBe(base - 25)
      await p2.getByTestId('role-pick-NONE').click()
      await expect(p2.getByTestId('role-pick-NONE')).toHaveClass(/rp-sel/, { timeout: UI })
      expect(await agree(p2, roomId, 'NONE', 0, 'GOD→NONE')).toBe(base)

      // 4. VILLAGER, ready (panel locks), cancel ready (unlocks).
      await p2.getByTestId('role-pick-VILLAGER').click()
      await expect(p2.getByTestId('role-pick-VILLAGER')).toHaveClass(/rp-sel/, { timeout: UI })
      await p2.getByTestId('ready-btn').click()
      await expect(p2.getByTestId('role-pick-locked')).toBeVisible({ timeout: UI })
      await expect(p2.getByTestId('role-pick-WOLF')).toBeDisabled()
      expect(await agree(p2, roomId, 'VILLAGER', 10, 'ready')).toBe(base - 10)
      // 取消準備 has no test id (RoomView.vue): the footer's outline button.
      await p2.locator('.room-footer .btn-outline').click()
      await expect(p2.getByTestId('role-pick-locked')).toHaveCount(0, { timeout: UI })
      await expect(p2.getByTestId('role-pick-WOLF')).toBeEnabled()

      // 5. Leave the room: the card is refunded; come back: no pick.
      await p2.locator('.back-btn').first().click()
      await p2.waitForURL(`${BASE_URL}/`, { timeout: UI })
      const afterLeave = (await get(p2, '/wallet')).balance
      console.log(`[rolepick-room] after leave wallet=${afterLeave}`)
      expect(afterLeave, 'leave refunds the card').toBe(base)
      await join(p2)
      expect(await agree(p2, roomId, null, 0, 'rejoined')).toBe(base)

      // 6. Pick WOLF, reload: same state.
      await p2.getByTestId('role-pick-WOLF').click()
      await expect(p2.getByTestId('role-pick-WOLF')).toHaveClass(/rp-sel/, { timeout: UI })
      await p2.reload()
      await p2.getByTestId('role-pick-panel').waitFor({ state: 'visible', timeout: UI })
      await expect(p2.getByTestId('role-pick-WOLF')).toHaveClass(/rp-sel/, { timeout: UI })
      expect(await agree(p2, roomId, 'WOLF', 30, 'reloaded')).toBe(base - 30)

      // 7. Host kicks P2: refunded.
      await host.getByTestId('kick-player-2').click()
      await p2.waitForURL(`${BASE_URL}/`, { timeout: UI }).catch(() => {})
      console.log(`[rolepick-room] P2 url after kick: ${p2.url()}`)
      const afterKick = (await get(p2, '/wallet')).balance
      expect(afterKick, 'kick refunds the card').toBe(base)

      // 8. Back in; bots fill the room; host NONE; P2 WOLF then GOD + ready; host starts at once.
      await join(p2)
      await p2.getByTestId('role-pick-WOLF').click()
      await expect(p2.getByTestId('role-pick-WOLF')).toHaveClass(/rp-sel/, { timeout: UI })
      rmSync(stateFilePath(code), { force: true })
      joinBots(code, 4, true)
      await host.getByTestId('role-pick-NONE').click()
      await p2.getByTestId('role-pick-GOD').click()
      await expect(p2.getByTestId('role-pick-GOD')).toHaveClass(/rp-sel/, { timeout: UI })
      await p2.getByTestId('ready-btn').click()
      const start = host.getByTestId('start-game-btn')
      await expect(start).toBeEnabled({ timeout: UI })
      await start.click()
      await host.waitForURL(/\/game\/\d+/, { timeout: 30_000 })
      const gameId = host.url().match(/\/game\/(\d+)/)![1]!
      expect(await waitForPhase(p2, gameId, 'ROLE_REVEAL')).toBe(true)
      const s = await fetchGameState(p2, gameId)
      const w = await get(p2, '/wallet')
      const perks = ((await get(p2, '/perks/my')) as any[]).filter((p) => p.perkCode.startsWith('ROLE_PICK'))
      console.log(`[rolepick-room] dealt P2 role=${s?.myRole} pick=${JSON.stringify(s?.myRolePick)} wallet=${w.balance} perks=${JSON.stringify(perks.map((p) => [p.perkCode, p.status, p.gameId]))}`)
      expect(s?.myRolePick).toEqual({ choice: 'GOD', tookEffect: true, price: 25 })
      expect(['SEER', 'WITCH', 'HUNTER', 'GUARD', 'IDIOT']).toContain(s?.myRole)
      expect(w.balance, 'charged 25 once').toBe(base - 25)
      expect(perks.filter((p) => p.status === 'ACTIVE' || p.status === 'CONSUMED').map((p) => p.perkCode)).toEqual(['ROLE_PICK_GOD'])
      await p2.context().close()
    } finally {
      await cleanupRoomData(host, code).catch(() => {})
      await host.context().close()
    }
  })
})
