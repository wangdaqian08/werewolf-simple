/**
 * 点将卡 and 投票倾向 in a game that does not finish, then a new game in the same room.
 * Needs the short abandon limit; playwright.review.config.ts runs the *-cancel specs only then:
 *   scripts/e2e-lane.sh 5 --prop werewolf.games.abandon-after-minutes=1 \
 *     --prop werewolf.games.abandon-sweep-interval-ms=10000 --config=playwright.review.config.ts
 * The UI has no host "cancel game" button: the abandon sweep (GameCanceller) is the only cancel
 * path a player can reach (plus a backend restart).
 */
import { writeFileSync } from 'fs'
import { expect, test, type Page } from '@playwright/test'
import { setupGame, startGameAsHost } from '../real/helpers/multi-browser'
import { act, readStateFile, type RoleName } from '../real/helpers/shell-runner'
import { hostStartsNight } from '../real/helpers/night-driver'
import { completeNight } from '../real/helpers/flow-drivers'
import { fetchGameState, waitForCondition, waitForNightSubPhase, waitForPhase, waitForUiSubPhase } from '../real/helpers/state-polling'
import { readBackendLogLineCount, readBackendLogSince, waitForBackendLog } from '../real/helpers/backend-log'
import { cleanupRoomData } from '../real/helpers/test-support'
import { API_BASE, stateFilePath } from '../real/helpers/e2e-env'


async function get(page: Page, path: string): Promise<any> {
  return page.evaluate(async (p) => {
    const r = await fetch(`/api${p}`, { headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` } })
    return r.ok ? r.json() : { __status: r.status }
  }, path)
}
async function botPost(token: string, path: string, body: unknown) {
  const r = await fetch(`${API_BASE}${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify(body),
  })
  if (!r.ok) throw new Error(`${path} -> ${r.status} ${await r.text()}`)
}

async function waitCancelled(page: Page, gameId: string) {
  await waitForCondition(
    async () => {
      const s = await fetchGameState(page, gameId)
      return s?.phase === 'GAME_OVER'
    },
    `game ${gameId} cancelled by the abandon sweep`,
    180_000,
    1_000,
  )
  const s = await fetchGameState(page, gameId)
  expect(s?.winner ?? null, 'cancelled = no winner').toBeNull()
}

test.describe('点将卡 / 投票倾向 — cancelled games and a second game in the room', () => {
  test.setTimeout(900_000)

  test('cancel in role reveal, new game, cancel in night 1 (the day cancel is the next test)', async ({ browser }) => {
    const ctx = await setupGame(browser, {
      totalPlayers: 6,
      hasSheriff: false,
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'] as RoleName[],
      browserRoles: ['SEER'] as RoleName[],
      hostRolePick: 'WOLF',
      botRolePicks: { 0: 'GOD' },
    })
    const host = ctx.hostPage
    const roomId = Number(readStateFile(ctx.roomCode).roomId)
    const bot0 = ctx.allBots[0]!
    const botWallet = async () => (await (await fetch(`${API_BASE}/wallet`, { headers: { Authorization: `Bearer ${bot0.token}` } })).json()).balance
    try {
      const w0 = (await get(host, '/wallet')).balance
      const b0 = await botWallet()
      console.log(`[rolepick-cancel] game1=${ctx.gameId} host wallet=${w0} bot0 wallet=${b0}`)

      // ── Game 1: idle in ROLE_REVEAL until cancelled ───────────────────
      await waitCancelled(host, ctx.gameId)
      await host.waitForURL(/\/result\//, { timeout: 30_000 })
      await host.getByTestId('result-wrap').waitFor({ state: 'visible', timeout: 15_000 })
      const title = await host.getByTestId('result-wrap').innerText()
      console.log(`[rolepick-cancel] result text: ${title.slice(0, 120).replace(/\n/g, ' | ')}`)
      const w1 = (await get(host, '/wallet')).balance
      const b1 = await botWallet()
      const p1 = ((await get(host, `/perks/my?gameId=${ctx.gameId}`)) as any[]).map((p) => [p.perkCode, p.status])
      console.log(`[rolepick-cancel] after cancel1 host wallet=${w1} perks=${JSON.stringify(p1)} bot0 wallet=${b1}`)
      const hostPick = (await fetchGameState(host, ctx.gameId))?.myRolePick
      expect(w1 - w0, 'host card refunded at cancel only if it took effect').toBe(hostPick?.tookEffect ? 30 : 0)
      expect(p1).toEqual([['ROLE_PICK_WOLF', 'REFUNDED']])

      // Account page shows the refunded card.
      await host.goto('/account')
      const row = host.getByTestId('perk-row').first()
      await row.waitFor({ state: 'visible', timeout: 15_000 })
      console.log(`[rolepick-cancel] account row: ${(await row.innerText()).replace(/\n/g, ' | ')}`)

      // ── Back to the same room (lobby 重新加入) ─────────────────────────
      await host.goto('/')
      await host.getByTestId('rejoin-room-btn').click({ timeout: 15_000 })
      await host.waitForURL(/\/room\//, { timeout: 15_000 })
      await host.getByTestId('role-pick-panel').waitFor({ state: 'visible', timeout: 15_000 })
      const view = await get(host, `/room/${roomId}/role-pick`)
      console.log(`[rolepick-cancel] room after cancel: view=${JSON.stringify(view)} status-bar=${await host.getByTestId('role-pick-status').count()}`)
      expect(view.choice, 'pick cleared').toBeNull()
      expect(view.frozenCredits).toBe(0)
      await expect(host.locator('[data-testid^="role-pick-"][aria-pressed="true"]')).toHaveCount(0)
      await expect(host.getByTestId('start-game-btn')).toBeDisabled()

      // Bots pick again and ready (bot0: GOD again; the rest NONE).
      const st = readStateFile(ctx.roomCode)
      for (const [i, b] of st.bots.entries()) {
        await botPost(b.token, '/room/role-pick', { roomId, choice: i === 0 ? 'GOD' : 'NONE' })
        await botPost(b.token, '/room/ready', { ready: true, roomId })
      }
      // ── Game 2: host picks GOD; start; idle in night 1 until cancelled ──
      await host.getByTestId('role-pick-GOD').click()
      await expect(host.getByTestId('role-pick-GOD')).toHaveAttribute('aria-pressed', 'true', { timeout: 15_000 })
      const w2a = (await get(host, '/wallet')).balance
      const g2 = await startGameAsHost(host)
      expect(await waitForPhase(host, g2, 'ROLE_REVEAL')).toBe(true)
      const s2 = await fetchGameState(host, g2)
      const w2 = (await get(host, '/wallet')).balance
      console.log(`[rolepick-cancel] game2=${g2} host role=${s2?.myRole} pick=${JSON.stringify(s2?.myRolePick)} wallet before=${w2a} after deal=${w2}`)
      expect(s2?.myRolePick?.choice).toBe('GOD')
      // Only this game's card: nothing frozen or carried from game 1.
      const live = ((await get(host, '/perks/my')) as any[]).filter((p) => p.status === 'ACTIVE')
      console.log(`[rolepick-cancel] host ACTIVE rows: ${JSON.stringify(live.map((p) => [p.perkCode, p.gameId]))}`)
      expect(live.every((p) => String(p.gameId) === g2)).toBe(true)

      // Confirm roles and start night 1; nobody acts in WEREWOLF_PICK.
      const stf = readStateFile(ctx.roomCode)
      stf.gameId = Number(g2)
      writeFileSync(stateFilePath(ctx.roomCode), JSON.stringify(stf))
      act('CONFIRM_ROLE', undefined, { room: ctx.roomCode })
      await host.reload()
      const logAt = readBackendLogLineCount()
      await hostStartsNight({ ...ctx, gameId: g2 })
      expect(await waitForNightSubPhase(host, g2, 'WEREWOLF_PICK', 30_000)).toBe(true)
      await waitCancelled(host, g2)
      const w3 = (await get(host, '/wallet')).balance
      const p2 = ((await get(host, `/perks/my?gameId=${g2}`)) as any[]).map((p) => [p.perkCode, p.status])
      console.log(`[rolepick-cancel] after cancel2 wallet=${w3} perks=${JSON.stringify(p2)}`)
      expect(p2).toEqual([['ROLE_PICK_GOD', 'REFUNDED']])
      expect(w3, 'all coins back').toBe(w2a + 25)
      // The night loop stops. Nobody acts, so silence alone proves nothing: the sweep must
      // reach the night cancel path (its log line; logged before the job is looked up, so it
      // does not prove a job was stopped), and no audio follows the cancel.
      const stopped = new RegExp(`\\[cancelNightPhase\\] Cancelling night phase for game ${g2}$`)
      await waitForBackendLog(logAt, (ls) => ls.some((l) => stopped.test(l.trimEnd())), `night job of game ${g2} cancelled`)
      const lines = readBackendLogSince(logAt).filter((l) => l.includes(`game=${g2}`))
      const cancelIdx = lines.findIndex((l) => l.includes('[game-cancel]'))
      const after = lines.slice(cancelIdx + 1).filter((l) => l.includes('[broadcastAudio]'))
      console.log(`[rolepick-cancel] audio after cancel: ${after.length}`)
      expect(cancelIdx).toBeGreaterThanOrEqual(0)
      expect(after).toEqual([])
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })

  test('投票倾向 bought on day 1, then the game is cancelled: refunded with the card', async ({ browser }) => {
    const ctx = await setupGame(browser, {
      totalPlayers: 6,
      hasSheriff: false,
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'] as RoleName[],
      browserRoles: ['SEER'] as RoleName[],
      hostRolePick: 'VILLAGER',
      credits: 300,
    })
    const host = ctx.hostPage
    try {
      const seer = ctx.roleMap.SEER![0]!
      const victim = (ctx.roleMap.VILLAGER ?? []).find((b) => b.nick !== 'Host') ?? seer
      await hostStartsNight(ctx)
      await completeNight(ctx, { wolfKillSeat: victim.seat, witch: { mode: 'pass' } })
      await host.getByTestId('day-reveal-result').click({ timeout: 30_000 })
      await waitForUiSubPhase(host, 'RESULT_REVEALED')
      const w0 = (await get(host, '/wallet')).balance
      await host.getByTestId('notes-all').click({ timeout: 10_000 })
      await host.getByTestId('insight-unlock').click({ timeout: 10_000 })
      await host.getByTestId('insight-unlock').click({ timeout: 10_000 })
      await expect(host.getByTestId('insight-locked')).toHaveCount(0, { timeout: 15_000 })
      const w1 = (await get(host, '/wallet')).balance
      console.log(`[rolepick-cancel] VI bought wallet ${w0} -> ${w1}`)
      expect(w1).toBe(w0 - 150)
      await waitCancelled(host, ctx.gameId)
      const w2 = (await get(host, '/wallet')).balance
      const perks = ((await get(host, `/perks/my?gameId=${ctx.gameId}`)) as any[]).map((p) => [p.perkCode, p.status, p.pricePaid])
      console.log(`[rolepick-cancel] VI after cancel wallet=${w2} perks=${JSON.stringify(perks)}`)
      expect(w2).toBe(w1 + 150 + 10)
      await host.goto('/account')
      await host.getByTestId('perk-row').first().waitFor({ state: 'visible', timeout: 15_000 })
      const rows = await host.getByTestId('perk-row').allInnerTexts()
      console.log(`[rolepick-cancel] account rows: ${JSON.stringify(rows.slice(0, 3).map((r) => r.replace(/\n/g, ' | ')))}`)
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })
})
