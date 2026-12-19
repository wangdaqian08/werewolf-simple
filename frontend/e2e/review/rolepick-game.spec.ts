/**
 * Whole games with a 点将卡 that took effect, played to the result page.
 * The post-game review (/review) of a non-holder is logged, not asserted: whether it may show
 * every player's 点将卡 is an open owner question.
 */
import { expect, test, type Page } from '@playwright/test'
import { setupGame, type GameContext } from '../real/helpers/multi-browser'
import { type RoleName } from '../real/helpers/shell-runner'
import { completeDay, completeNight } from '../real/helpers/flow-drivers'
import { driveMinimalNight1ViaDom, hostStartsNight } from '../real/helpers/night-driver'
import { fetchGameState, waitForCondition } from '../real/helpers/state-polling'
import { readBackendLogLineCount, readBackendLogSince } from '../real/helpers/backend-log'
import { findNightOrderViolations, type NightBoard } from '../real/helpers/audio-manifest'
import { recordPayloads, type PayloadLog } from '../real/helpers/role-leak'
import { cleanupRoomData } from '../real/helpers/test-support'
import { API_BASE } from '../real/helpers/e2e-env'

const WOLF_ROLES = ['WEREWOLF', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'MECHANICAL_WOLF', 'GARGOYLE', 'WOLF_BEAUTY']
const GOD_ROLES = ['SEER', 'WITCH', 'HUNTER', 'GUARD', 'IDIOT', 'MEDIUM', 'KNIGHT', 'GRAVEKEEPER']

export async function wallet(page: Page): Promise<{ balance: number; recent: any[] }> {
  return page.evaluate(async () => {
    const r = await fetch('/api/wallet', { headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` } })
    return r.json()
  })
}
export async function myPerks(page: Page, gameId?: string): Promise<any[]> {
  return page.evaluate(async (g) => {
    const r = await fetch(`/api/perks/my${g ? `?gameId=${g}` : ''}`, {
      headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` },
    })
    return r.json()
  }, gameId)
}
export async function apiAs(token: string, path: string): Promise<any> {
  const r = await fetch(`${API_BASE}${path}`, { headers: { Authorization: `Bearer ${token}` } })
  return r.ok ? r.json() : { __status: r.status }
}

async function topPhase(page: Page, gameId: string, phases: string[], ms = 60_000): Promise<string | null> {
  let last: string | null = null
  await waitForCondition(
    async () => {
      last = (await fetchGameState(page, gameId))?.phase ?? null
      return last !== null && phases.includes(last)
    },
    `phase in ${phases.join('|')}`,
    ms,
    300,
  ).catch(() => {})
  return last
}

/** No page other than the host's (the holder) may carry pick data. */
function pickLeaks(logs: Map<string, PayloadLog>): string[] {
  const out: string[] = []
  for (const [label, log] of logs) {
    if (label === 'HOST') continue
    for (const b of log.bodies)
      // The post-game review is the open owner question (header): logged, not a leak here.
      if (!/\/review$/.test(b.src) && /ROLE_PICK|"myRolePick":\{|"rolePicks?":\s*[\[{"]|點將|点将/.test(b.body)) out.push(`${label} ${b.src}: ${b.body.slice(0, 200)}`)
  }
  return out
}

interface Run {
  ctx: GameContext
  b0: number
  b1: number
  logStart: number
  payloads: Map<string, PayloadLog>
}

async function start(
  browser: any,
  pick: 'WOLF' | 'GOD' | 'VILLAGER' | 'MIXED_BLOOD',
  roles: RoleName[],
  browserRoles: RoleName[],
  totalPlayers = 6,
): Promise<Run> {
  const logStart = readBackendLogLineCount()
  const payloads = new Map<string, PayloadLog>()
  let b0 = NaN
  let b1 = NaN
  const ctx = await setupGame(browser, {
    totalPlayers,
    hasSheriff: false,
    roles,
    browserRoles,
    hostRolePick: pick,
    onPage: (label, page) => payloads.set(label, recordPayloads(page)),
    afterGrant: async (p) => {
      b0 = (await wallet(p)).balance
    },
    beforeStart: async (p) => {
      b1 = (await wallet(p)).balance
    },
  })
  return { ctx, b0, b1, logStart, payloads }
}

/** Checks right after the deal: role of the right camp, card took effect, paid once, private. */
async function checkDeal(run: Run, pick: string, price: number, camp: string[]) {
  const { ctx } = run
  expect(run.b1, 'the card is paid when chosen').toBe(run.b0 - price)
  const s = await fetchGameState(ctx.hostPage, ctx.gameId)
  console.log(`[rolepick-game] game=${ctx.gameId} pick=${pick} hostRole=${s?.myRole} rolePick=${JSON.stringify(s?.myRolePick)} roles=${JSON.stringify(Object.fromEntries(Object.entries(ctx.roleMap).map(([r, b]) => [r, (b ?? []).map((x) => x.seat)])))}`)
  expect(camp, `host role ${s?.myRole}`).toContain(s?.myRole)
  expect(s?.myRolePick).toEqual({ choice: pick, tookEffect: true, price })
  expect((await wallet(ctx.hostPage)).balance, 'no refund for a card that took effect').toBe(run.b1)
  for (const bot of ctx.allBots) {
    const st = await apiAs(bot.token, `/game/${ctx.gameId}/state`)
    expect(st.myRolePick ?? null, `bot ${bot.nick} sees no pick`).toBeNull()
    expect(JSON.stringify(st)).not.toMatch(/ROLE_PICK|rolePick"\s*:\s*"/)
  }
}

/** After GAME_OVER: result page, ledger, account history, narration, privacy. */
async function checkEnd(run: Run, pick: string, nights: number, board: NightBoard, winner: string) {
  const { ctx } = run
  const s = await fetchGameState(ctx.hostPage, ctx.gameId)
  expect(s?.phase).toBe('GAME_OVER')
  expect(s?.winner).toBe(winner)
  await ctx.hostPage.waitForURL(/\/result\//, { timeout: 20_000 })
  await ctx.hostPage.getByTestId('result-wrap').waitFor({ state: 'visible' })
  // The result page lists only kept 道具 cards, by design (ResultView CARD_CODES).
  const perkLines = await ctx.hostPage.getByTestId('result-perk').allInnerTexts()
  console.log(`[rolepick-game] result perk lines: ${JSON.stringify(perkLines)}`)
  expect(perkLines.filter((l) => /點將|点将/.test(l)), 'no 道具 line for a role pick').toEqual([])

  const w = await wallet(ctx.hostPage)
  const code = `ROLE_PICK_${pick}`
  const rows = (await myPerks(ctx.hostPage, ctx.gameId)).filter((r) => r.perkCode === code)
  console.log(`[rolepick-game] end game=${ctx.gameId} perks=${JSON.stringify(rows)} recent=${JSON.stringify(w.recent.slice(0, 6))}`)
  expect(rows.map((r) => r.status), 'one card, CONSUMED').toEqual(['CONSUMED'])
  const earned = s?.settlement?.myEarned ?? 0
  expect(w.balance, `balance = after-pick + earned(${earned})`).toBe(run.b1 + earned)

  // Post-game review as a NON-holder: API and page.
  const bot = ctx.allBots[0]!
  const rv = await apiAs(bot.token, `/game/${ctx.gameId}/review`)
  console.log(`[rolepick-game] review as ${bot.nick}: rolePicks=${JSON.stringify(rv.rolePicks)}`)
  const seerPage = ctx.pages.get('SEER')
  if (seerPage && seerPage !== ctx.hostPage) {
    await seerPage.goto(`/review/${ctx.gameId}`)
    await seerPage.locator('.rv-line').first().waitFor({ timeout: 15_000 })
    const txt = (await seerPage.locator('.rv-line').allInnerTexts()).filter((l) => /點將|点将|生效|未抽中/.test(l))
    console.log(`[rolepick-game] review page of SEER (non-holder): ${JSON.stringify(txt)}`)
  }
  // Account page: newest perk row is this card, shown as used.
  await ctx.hostPage.goto('/account')
  const row = ctx.hostPage.getByTestId('perk-row').first()
  await row.waitFor({ state: 'visible', timeout: 15_000 })
  console.log(`[rolepick-game] account perk row: ${(await row.innerText()).replace(/\n/g, ' | ')}`)

  // Narration: the normal order for this board, every night.
  const lines = readBackendLogSince(run.logStart)
  expect(findNightOrderViolations(lines, ctx.gameId, nights, board)).toEqual([])
  expect(pickLeaks(run.payloads), 'no other page saw a pick').toEqual([])
}

test.describe('点将卡 — a whole game with a card that took effect', () => {
  test.setTimeout(400_000)

  test('WOLF card, wolves win', async ({ browser }, testInfo) => {
    const run = await start(browser, 'WOLF', ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'] as RoleName[], ['SEER', 'WITCH'] as RoleName[])
    const { ctx } = run
    try {
      await checkDeal(run, 'WOLF', 30, WOLF_ROLES)
      const seer = ctx.roleMap.SEER![0]!
      const witch = ctx.roleMap.WITCH![0]!
      await hostStartsNight(ctx)
      await completeNight(ctx, { wolfKillSeat: seer.seat, witch: { mode: 'pass' } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
      await completeDay(ctx, testInfo, { targetSeat: witch.seat, label: 'wolf-win-d1' })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['GAME_OVER'])).toBe('GAME_OVER')
      await checkEnd(run, 'WOLF', 1, { guard: false }, 'WEREWOLF')
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })

  test('WOLF card, village wins', async ({ browser }, testInfo) => {
    const run = await start(browser, 'WOLF', ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'] as RoleName[], ['SEER', 'WITCH'] as RoleName[])
    const { ctx } = run
    try {
      await checkDeal(run, 'WOLF', 30, WOLF_ROLES)
      const otherWolf = ctx.roleMap.WEREWOLF!.find((b) => b.nick !== 'Host')!
      const hostSeat = ctx.roleMap.WEREWOLF!.find((b) => b.nick === 'Host')!.seat
      const villager = ctx.roleMap.VILLAGER![0]!
      await hostStartsNight(ctx)
      await completeNight(ctx, { wolfKillSeat: villager.seat, witch: { mode: 'poison', targetSeat: otherWolf.seat } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
      await completeDay(ctx, testInfo, { targetSeat: hostSeat, label: 'village-win-d1' })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['GAME_OVER'])).toBe('GAME_OVER')
      await checkEnd(run, 'WOLF', 1, { guard: false }, 'VILLAGER')
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })

  test('GOD card: the holder plays its night turn in the UI; wolves win', async ({ browser }, testInfo) => {
    const run = await start(
      browser,
      'GOD',
      ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD'] as RoleName[],
      ['WEREWOLF', 'SEER', 'WITCH', 'GUARD'] as RoleName[],
    )
    const { ctx } = run
    try {
      await checkDeal(run, 'GOD', 25, GOD_ROLES)
      const wolves = ctx.roleMap.WEREWOLF!
      const villager = ctx.roleMap.VILLAGER![0]!
      const seer = ctx.roleMap.SEER![0]!
      const guard = ctx.roleMap.GUARD![0]!
      const gods = [...ctx.roleMap.SEER!, ...ctx.roleMap.WITCH!, ...ctx.roleMap.GUARD!]
      const victim = gods.find((g) => g.nick !== 'Host')!
      // Night 1 every role acts through its own page; the host is one of them.
      await driveMinimalNight1ViaDom(ctx, {
        wolfTargetSeat: victim.seat,
        seerCheckSeat: seer.nick === 'Host' ? wolves[0]!.seat : wolves[0]!.seat,
        guardTargetSeat: villager.seat,
      })
      await completeDay(ctx, testInfo, { targetSeat: wolves[0]!.seat, label: 'god-d1' })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['NIGHT', 'GAME_OVER', 'DAY_DISCUSSION', 'DAY_VOTING'])).not.toBe('GAME_OVER')
      const guardAlive = victim.userId !== guard.userId
      await completeNight(ctx, {
        wolfKillSeat: villager.seat,
        witch: { mode: 'pass' },
        guard: guardAlive ? { mode: 'protect', targetSeat: guard.seat } : { mode: 'skip' },
      })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['GAME_OVER', 'DAY_DISCUSSION'])).toBe('GAME_OVER')
      const nights = 2
      await checkEnd(run, 'GOD', nights, { guard: true }, 'WEREWOLF')
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })

  test('VILLAGER card, wolves win', async ({ browser }, testInfo) => {
    const run = await start(browser, 'VILLAGER', ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'] as RoleName[], ['SEER', 'WITCH'] as RoleName[])
    const { ctx } = run
    try {
      await checkDeal(run, 'VILLAGER', 10, ['VILLAGER'])
      const seer = ctx.roleMap.SEER![0]!
      const witch = ctx.roleMap.WITCH![0]!
      await hostStartsNight(ctx)
      await completeNight(ctx, { wolfKillSeat: seer.seat, witch: { mode: 'pass' } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
      await completeDay(ctx, testInfo, { targetSeat: witch.seat, label: 'vill-d1' })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['GAME_OVER'])).toBe('GAME_OVER')
      await checkEnd(run, 'VILLAGER', 1, { guard: false }, 'WEREWOLF')
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })
})
