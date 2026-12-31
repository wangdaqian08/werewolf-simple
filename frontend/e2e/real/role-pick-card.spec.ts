/**
 * Real-backend E2E: 点将卡 (role-pick card).
 *
 * The host buys the WOLF card (30 coins, frozen until game end when it takes
 * effect; a card that misses is refunded at the deal — second describe), five
 * bots choose NONE and ready up (join-room.sh), the host starts, and the dealer
 * honours the card: the host is a wolf and the band at the top of the
 * role-reveal card says the card took effect. A bot's own game state carries no role-pick data
 * (picks are private). Settlement at game end is covered by backend tests.
 *
 * A card that misses is refunded at the deal: the host buys VILLAGER, then
 * sets a board with no villagers, so the card cannot take effect. The
 * role-reveal card says it was refunded because the board has no such role
 * (not 未抽中: there was no draw) and the wallet is whole again.
 *
 * Run locally with:
 *   npx playwright test --config=playwright.real.config.ts role-pick-card
 */
import { rmSync } from 'fs'
import { expect, test, type BrowserContext, type Page } from '@playwright/test'
import { joinBots, readStateFile } from './helpers/shell-runner'
import { fetchGameState, waitForPhase } from './helpers/state-polling'
import { cleanupRoomData, grantCredits } from './helpers/test-support'
import { API_BASE, BASE_URL, stateFilePath } from './helpers/e2e-env'

const BASE = BASE_URL
const API = API_BASE
const ci = !!process.env.CI
const NAV_TIMEOUT = ci ? 60_000 : 30_000
const UI_TIMEOUT = ci ? 30_000 : 15_000
const SEATS = 6
const WOLF_ROLES = ['WEREWOLF', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'MECHANICAL_WOLF']

/** Logs in as a guest host with 100 coins and opens a [SEATS]-seat room, seated at seat 1. */
async function openRoomAsHost(
  page: Page,
  nickname: string,
): Promise<{ code: string; roomId: number }> {
  await page.goto(`${BASE}/`)
  await page.evaluate(() => localStorage.clear())
  await page.goto(`${BASE}/`)
  const guestToggle = page.getByTestId('guest-toggle')
  if (await guestToggle.count()) await guestToggle.click()
  await page.getByTestId('nickname-input').fill(nickname)
  await page.getByTestId('create-room-btn').click()
  await page.waitForURL(/\/create-room/, { timeout: NAV_TIMEOUT })

  // Logged in now; top up before the room view loads the balance.
  const userId = await page.evaluate(() => localStorage.getItem('userId'))
  expect(userId, 'host is logged in').toBeTruthy()
  await grantCredits(page, userId!, 100)

  await page.getByTestId('create-room-submit').click()
  await page.waitForURL(/\/room\//, { timeout: NAV_TIMEOUT })
  await page.getByTestId('room-setup-panel').waitFor({ state: 'visible', timeout: UI_TIMEOUT })
  for (let i = 0; i < 12; i++) {
    if ((await page.getByTestId('player-count-value').textContent())?.trim() === `${SEATS}`) break
    await page.getByTestId('player-count-decrement').click()
  }
  await expect(page.getByTestId('player-count-value')).toHaveText(`${SEATS}`)
  await page.getByTestId('room-setup-done').click()
  await page.getByTestId('room-code').waitFor({ state: 'visible', timeout: UI_TIMEOUT })
  const code = (await page.getByTestId('room-code').textContent())!.trim()
  await page.getByTestId('room-seat-1').click()
  await expect(page.getByTestId('room-seat-1')).toContainText(nickname, { timeout: UI_TIMEOUT })
  return { code, roomId: Number(page.url().match(/\/room\/(\d+)/)![1]) }
}

/** Five bots join and ready with NONE (join-room.sh); the host starts. Returns the game id. */
async function botsJoinAndHostStarts(page: Page, code: string): Promise<string> {
  // Room codes recycle and join-room.sh merges into an existing state file (see setupGame).
  rmSync(stateFilePath(code), { force: true })
  joinBots(code, SEATS - 1, true)
  const startBtn = page.getByTestId('start-game-btn')
  await expect(startBtn).toBeEnabled({ timeout: UI_TIMEOUT })
  await startBtn.click()
  await page.waitForURL(/\/game\/\d+/, { timeout: NAV_TIMEOUT })
  return page.url().match(/\/game\/(\d+)/)![1]!
}

/** Flips the role card on a small phone: the band shows [text] and is on screen without a scroll. */
async function flipAndExpectBand(page: Page, text: string) {
  await page.setViewportSize({ width: 375, height: 553 })
  await page.getByTestId('reveal-role-btn').click()
  const band = page.getByTestId('role-pick-result')
  await expect(band).toHaveText(text, { timeout: UI_TIMEOUT })
  expect(await page.evaluate(() => window.scrollY), 'the page is not scrolled').toBe(0)
  await expect(band).toBeInViewport({ ratio: 1 })
}

/** The page's own wallet balance. */
async function balance(page: Page): Promise<number> {
  return page.evaluate(async () => {
    const res = await fetch('/api/wallet', {
      headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` },
    })
    return (await res.json()).balance as number
  })
}

test.describe('Role-pick card', () => {
  test.describe.configure({ mode: 'serial' })
  test.setTimeout(ci ? 240_000 : 120_000)

  let hctx: BrowserContext
  let host: Page
  let code = ''
  let gameId = ''

  test.afterAll(async () => {
    if (code) await cleanupRoomData(host, code)
    await hctx?.close()
  })

  test('host buys WOLF, the panel shows the frozen credits and gates nothing else', async ({
    browser,
  }) => {
    hctx = await browser.newContext()
    host = await hctx.newPage()
    ;({ code } = await openRoomAsHost(host, 'PickHost'))

    await host.getByTestId('role-pick-WOLF').click()
    await expect(host.getByTestId('role-pick-frozen')).toContainText('30', { timeout: UI_TIMEOUT })
    await expect(host.getByTestId('role-pick-draw-note')).toBeVisible()
  })

  test('bots join and ready with NONE, host starts', async () => {
    gameId = await botsJoinAndHostStarts(host, code)
  })

  test('host is dealt a wolf and sees the took-effect band', async () => {
    expect(await waitForPhase(host, gameId, 'ROLE_REVEAL'), 'game is in ROLE_REVEAL').toBe(true)

    const state = await fetchGameState(host, gameId)
    expect(WOLF_ROLES, `host role ${state?.myRole}`).toContain(state?.myRole)
    expect(state?.myRolePick).toEqual({
      choice: 'WOLF',
      tookEffect: true,
      noSeats: false,
      price: 30,
    })

    await flipAndExpectBand(host, '✓ 點將卡生效 你點了「狼人」· 花費 30◈')

    // Privacy: a bot's own state carries its role but no role-pick data.
    const bot = readStateFile(code).bots[0]!
    const res = await fetch(`${API}/game/${gameId}/state`, {
      headers: { Authorization: `Bearer ${bot.token}` },
    })
    expect(res.ok, 'bot state request succeeds').toBe(true)
    const botState = await res.json()
    expect(botState.myRole, 'bot sees its own role').toBeTruthy()
    expect(botState.myRolePick ?? null).toBeNull()
  })
})

test.describe('Role-pick card that misses', () => {
  test.setTimeout(ci ? 240_000 : 120_000)

  let hctx: BrowserContext
  let host: Page
  let code = ''

  test.afterAll(async () => {
    if (code) await cleanupRoomData(host, code)
    await hctx?.close()
  })

  test('is refunded at the deal and the role card says so', async ({ browser }) => {
    hctx = await browser.newContext()
    host = await hctx.newPage()
    const room = await openRoomAsHost(host, 'MissHost')
    code = room.code

    await host.getByTestId('role-pick-VILLAGER').click()
    await expect(host.getByTestId('role-pick-frozen')).toBeVisible({ timeout: UI_TIMEOUT })
    const afterBuy = await balance(host)
    expect(afterBuy, 'the card is paid when chosen').toBeLessThan(100)

    // No villager seats left: the VILLAGER card cannot take effect.
    const board = await host.evaluate(async (roomId) => {
      const res = await fetch('/api/room/board', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${localStorage.getItem('jwt')}`,
        },
        body: JSON.stringify({
          roomId,
          totalPlayers: 6,
          wolfCount: 2,
          roles: ['SEER', 'WITCH', 'HUNTER', 'GUARD'],
        }),
      })
      return res.status
    }, room.roomId)
    expect(board, 'board without villagers is saved').toBe(200)

    const gameId = await botsJoinAndHostStarts(host, code)
    expect(await waitForPhase(host, gameId, 'ROLE_REVEAL'), 'game is in ROLE_REVEAL').toBe(true)

    const state = await fetchGameState(host, gameId)
    expect(state?.myRolePick).toEqual({
      choice: 'VILLAGER',
      tookEffect: false,
      noSeats: true,
      price: 100 - afterBuy,
    })
    expect(await balance(host), 'refunded at the deal, before the game ends').toBe(100)

    await flipAndExpectBand(host, `本局無此陣營 你點了「村民」· ${100 - afterBuy}◈ 已退回`)
  })
})
