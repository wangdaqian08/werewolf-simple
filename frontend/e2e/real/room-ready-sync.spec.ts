/**
 * Real-backend E2E regression: the host must not miss a player's ready/undo
 * that lands while the host's STOMP socket is briefly down.
 *
 * Bug: a ROOM_UPDATE broadcast sent while the host is disconnected is dropped by
 * the SimpleBroker, and RoomView's reconnect handler only redirected on
 * GAME_STARTED — it never re-fetched the WAITING-room player list. So the host's
 * ready count / Start button went stale (reported: "bot3 ready/undo, host
 * doesn't notice, Start Game not updated"). Fix: RoomView.checkActiveGame now
 * re-syncs the WAITING-room players on reconnect.
 *
 * Run locally with:
 *   npx playwright test --config=playwright.real.config.ts room-ready-sync
 */
import { expect, test } from '@playwright/test'
import { type Browser, type BrowserContext, type Page } from '@playwright/test'
import { joinBots, readStateFile } from './helpers/shell-runner'
import { API_BASE, BASE_URL } from './helpers/e2e-env'

const BASE = BASE_URL
const API = API_BASE
const ci = !!process.env.CI

async function createWaitingRoom(browser: Browser): Promise<{
  hctx: BrowserContext
  host: Page
  roomId: string
  roomCode: string
}> {
  const hctx = await browser.newContext()
  const host = await hctx.newPage()
  await host.goto(`${BASE}/`)
  await host.evaluate(() => localStorage.clear())
  await host.goto(`${BASE}/`)
  // The real-backend lobby may show OAuth with a collapsed guest section —
  // reveal it before filling the nickname.
  const contAsGuest = host.getByRole('button', { name: /Continue as guest|繼續以訪客/i })
  if (await contAsGuest.count())
    await contAsGuest
      .first()
      .click()
      .catch(() => {})
  await host.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('Host')
  await host
    .getByRole('button', { name: /創建房間|Create Room/i })
    .first()
    .click()
  await host.waitForURL(/\/create-room/, { timeout: ci ? 60_000 : 30_000 })

  // Turn sheriff off to keep setup minimal.
  const sheriffRow = host.locator('.role-row').filter({ hasText: /Sheriff|警長競選/ })
  const sToggle = sheriffRow.locator('.toggle-on')
  if ((await sToggle.count()) > 0) await sToggle.click()

  await host.getByRole('button', { name: /創建房間|Create Room/i }).click()
  await host.waitForURL(/\/room\//, { timeout: ci ? 30_000 : 15_000 })
  // Players & roles: use the minimum (6) players.
  for (let i = 0; i < 10; i++) {
    if ((await host.getByTestId('player-count-value').textContent())?.trim() === '6') break
    await host.getByTestId('player-count-decrement').click()
  }
  await host.getByTestId('room-setup-done').click()
  await host.getByTestId('room-code').waitFor({ state: 'visible' })
  const roomId = host.url().match(/\/room\/(\d+)/)![1]
  const roomCode = (await host.locator('[data-testid="room-code"]').textContent())!.trim()

  // Host claims a seat (auto-readies the host): 5 of the 6 seats stay free.
  await host.locator('.slot-selectable').first().click()
  await expect(host.locator('.slot-selectable')).toHaveCount(5, { timeout: 10_000 })
  // 点将卡: Start stays disabled until the host has chosen a card.
  await host.getByTestId('role-pick-NONE').click()
  return { hctx, host, roomId, roomCode }
}

async function setReady(token: string, roomId: string, ready: boolean) {
  // Ready is rejected without a role-pick choice (a no-op when NONE is already held).
  if (ready)
    await fetch(`${API}/room/role-pick`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ roomId: Number(roomId), choice: 'NONE' }),
    })
  await fetch(`${API}/room/ready`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify({ ready, roomId: Number(roomId) }),
  })
}

test.describe('Room ready-sync across a STOMP disconnect — real-backend flow', () => {
  test.setTimeout(ci ? 240_000 : 120_000)

  test('host recovers a bot ready/undo that landed while its socket was down', async ({
    browser,
  }) => {
    const { hctx, host, roomId, roomCode } = await createWaitingRoom(browser)

    // 5 bots join + ready → room is host + 5 ready bots = 6/6.
    joinBots(roomCode, 5, true)
    const bot = readStateFile(roomCode).bots[4]

    const startBtn = host.getByRole('button', { name: /Start Game|開始遊戲/i })
    await expect(startBtn, 'host sees all-ready before disconnect').toBeEnabled({
      timeout: ci ? 30_000 : 15_000,
    })

    // ── CONTROL: host ONLINE — a bot undo-ready reaches the host live. ──
    await setReady(bot.token, roomId, false)
    await expect(startBtn, 'online: undo-ready → Start disabled').toBeDisabled({ timeout: 10_000 })
    await setReady(bot.token, roomId, true)
    await expect(startBtn, 'online: re-ready → Start enabled').toBeEnabled({ timeout: 10_000 })

    // ── DISCONNECT WINDOW: drop the host socket, undo-ready while it's down. ──
    // setOffline resolves once the context is offline: anything the broker
    // sends from here on is dropped on the host side (the open socket is only
    // torn down at the next missed heartbeat, which is the real-world shape).
    await hctx.setOffline(true)
    await setReady(bot.token, roomId, false)
    const snapshot = await fetch(`${API}/room/${roomId}`, {
      headers: { Authorization: `Bearer ${bot.token}` },
    }).then((r) => r.json())
    const botStatus = snapshot.players.find(
      (p: { userId: string }) => p.userId === bot.userId,
    )?.status
    expect(botStatus, 'backend recorded the bot NOT_READY during the offline window').toBe(
      'NOT_READY',
    )

    // Host comes back online → STOMP auto-reconnects (reconnectDelay 3s) and
    // RoomView re-syncs the WAITING-room players, recovering the missed undo.
    await hctx.setOffline(false)

    await expect(
      startBtn,
      'after reconnect the host reflects the missed undo-ready (Start disabled)',
    ).toBeDisabled({ timeout: ci ? 30_000 : 15_000 })

    await hctx.close()
  })
})

/**
 * The host must be able to see who is and isn't ready, at both ready points:
 * the waiting room (each not-ready seat is tagged 「未準備」) and role reveal
 * (a seat-by-seat 已確認／未確認 list). Asserts test ids and the
 * data-confirmed attribute only — never seat colours.
 */
test.describe('Host sees who is (not) ready — real-backend flow', () => {
  test.setTimeout(ci ? 240_000 : 120_000)

  async function confirmRole(token: string, gameId: string) {
    const res = await fetch(`${API}/game/action`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ gameId: Number(gameId), actionType: 'CONFIRM_ROLE' }),
    })
    expect(res.ok, `CONFIRM_ROLE accepted (HTTP ${res.status})`).toBe(true)
  }

  test('waiting room and role reveal both show each player as ready / not ready', async ({
    browser,
  }) => {
    const { hctx, host, roomId, roomCode } = await createWaitingRoom(browser)
    const t = ci ? 30_000 : 15_000

    // 5 bots join WITHOUT readying.
    joinBots(roomCode, 5, false)
    const bots = readStateFile(roomCode).bots
    const room = await fetch(`${API}/room/${roomId}`, {
      headers: { Authorization: `Bearer ${bots[0]!.token}` },
    }).then((r) => r.json())
    const seatOf = (userId: string): number =>
      room.players.find((p: { userId: string }) => p.userId === userId).seatIndex
    const hostSeat: number = room.players.find((p: { isHost: boolean }) => p.isHost).seatIndex
    const botSeats = bots.map((b) => seatOf(b.userId))
    console.log(`[ready-visibility] host seat=${hostSeat} bot seats=${botSeats.join(',')}`)

    // ── Waiting room: every not-ready seat says so in words ──
    const tags = host.locator('[data-testid^="not-ready-tag-"]')
    for (const seat of botSeats) {
      await expect(host.getByTestId(`not-ready-tag-${seat}`), `seat ${seat} tagged`).toBeVisible({
        timeout: t,
      })
    }
    // The host never readies, so their seat is never tagged.
    await expect(host.getByTestId(`not-ready-tag-${hostSeat}`)).toHaveCount(0)

    // One bot readies → its tag disappears live; the others keep theirs.
    await setReady(bots[0]!.token, roomId, true)
    await expect(host.getByTestId(`not-ready-tag-${botSeats[0]}`)).toHaveCount(0, { timeout: t })
    await expect(tags).toHaveCount(botSeats.length - 1)

    // Everyone else readies → no tags left and Start enables.
    for (const b of bots.slice(1)) await setReady(b.token, roomId, true)
    await expect(tags).toHaveCount(0, { timeout: t })
    const startBtn = host.getByRole('button', { name: /Start Game|開始遊戲/i })
    await expect(startBtn).toBeEnabled({ timeout: t })

    // ── Role reveal: host confirms in the UI, then sees who has confirmed ──
    await startBtn.click()
    await host.waitForURL(/\/game\/\d+/, { timeout: t })
    const gameId = host.url().match(/\/game\/(\d+)/)![1]!
    await host.getByTestId('reveal-role-btn').click({ timeout: t })
    await host.getByTestId('confirm-role-btn').click()
    // A bot confirms right behind the host: its RoleConfirmed can land while the host's
    // post-confirm state fetch is in flight — that fetch must not wipe it out.
    await confirmRole(bots[0]!.token, gameId)

    await expect(host.getByTestId('role-confirm-list')).toBeVisible({ timeout: t })
    for (const seat of [hostSeat, botSeats[0]!]) {
      await expect(host.getByTestId(`role-confirm-row-${seat}`)).toHaveAttribute(
        'data-confirmed',
        'true',
        { timeout: t },
      )
    }
    for (const seat of botSeats.slice(1)) {
      await expect(host.getByTestId(`role-confirm-row-${seat}`)).toHaveAttribute(
        'data-confirmed',
        'false',
      )
    }

    // The rest confirm → every row confirmed and Start Night appears.
    for (const b of bots.slice(1)) await confirmRole(b.token, gameId)
    for (const seat of botSeats) {
      await expect(host.getByTestId(`role-confirm-row-${seat}`)).toHaveAttribute(
        'data-confirmed',
        'true',
        { timeout: t },
      )
    }
    await expect(host.getByTestId('start-night')).toBeVisible({ timeout: t })

    await hctx.close()
  })
})
