/**
 * 点将卡: more holders than places.
 * Three players pick WOLF on a 2-wolf board; two pick MIXED_BLOOD with one 混血兒.
 * The game is played to the end; wallets, ledgers, reveal cards and narration are checked.
 */
import { readFileSync } from 'fs'
import { expect, test, type Browser, type Page } from '@playwright/test'
import { setupGame, type GameContext } from '../real/helpers/multi-browser'
import { getConsoleLogin, type BotInfo, type RoleName } from '../real/helpers/shell-runner'
import { completeDay, completeNight } from '../real/helpers/flow-drivers'
import { hostStartsNight } from '../real/helpers/night-driver'
import { fetchGameState, waitForCondition, waitForNightSubPhase } from '../real/helpers/state-polling'
import { readBackendLogLineCount, readBackendLogSince } from '../real/helpers/backend-log'
import { findNightOrderViolations, type NightBoard } from '../real/helpers/audio-manifest'
import { cleanupRoomData } from '../real/helpers/test-support'
import { API_BASE, BASE_URL, stateFilePath } from '../real/helpers/e2e-env'

const WOLF_ROLES = ['WEREWOLF', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'MECHANICAL_WOLF', 'GARGOYLE', 'WOLF_BEAUTY']

async function api(token: string, path: string): Promise<any> {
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

/** A fresh page for [who] at the game: the role card shows again; returns the card line. */
async function revealLine(browser: Browser, who: BotInfo, roomCode: string, gameId: string, hostToken?: string): Promise<string> {
  const ctx = await browser.newContext()
  const page = await ctx.newPage()
  const creds =
    who.nick === 'Host'
      ? { jwt: hostToken!, nickname: 'Host', userId: who.userId }
      : getConsoleLogin(who.nick, roomCode)
  await page.goto(`${BASE_URL}/`)
  await page.evaluate(
    ({ jwt, nickname, userId }) => {
      localStorage.setItem('jwt', jwt)
      localStorage.setItem('nickname', nickname)
      localStorage.setItem('userId', userId)
    },
    creds,
  )
  await page.goto(`${BASE_URL}/game/${gameId}`)
  await page.getByTestId('reveal-role-btn').click({ timeout: 20_000 })
  // Every holder gets a pick line on the card (took effect or refunded).
  const line = page.getByTestId('role-pick-result')
  await line.waitFor({ state: 'visible', timeout: 15_000 })
  // The band is <strong>title</strong> + detail; compare as one line.
  const text = (await line.innerText()).replace(/\s+/g, ' ').trim()
  await ctx.close()
  return text
}

// zh rv.rolePickCamp: the camp names the reveal band shows.
const CAMP_ZH: Record<string, string> = { GOD: '神', VILLAGER: '村民', WOLF: '狼人', MIXED_BLOOD: '混血兒' }

/**
 * This game's 点将卡 rows: newer than the holder's coin grant (setupGame grants before the
 * pick) and noted ROLE_PICK_*. The shared Host keeps rows from earlier specs.
 */
function pickRows(ledger: any[], nick: string): any[] {
  const grant = ledger.findIndex((t) => t.type === 'ADMIN_GRANT')
  expect(grant, `${nick}: this game's coin grant is in the last 20 rows`).toBeGreaterThanOrEqual(0)
  return ledger.slice(0, grant).filter((t) => String(t.note).startsWith('ROLE_PICK_'))
}

interface Holder {
  bot: BotInfo
  token: string
  before: number
}

async function holdersOf(ctx: GameContext, botIdx: number[]): Promise<Holder[]> {
  const st = JSON.parse(readFileSync(stateFilePath(ctx.roomCode), 'utf-8'))
  const host: BotInfo = { nick: 'Host', token: st.hostToken, userId: st.hostUserId, seat: 0 }
  return [host, ...botIdx.map((i) => ctx.allBots[i]!)].map((b) => ({ bot: b, token: b.token, before: NaN }))
}

async function checkDraw(
  browser: Browser,
  ctx: GameContext,
  holders: Holder[],
  pick: string,
  price: number,
  isCamp: (role: string) => boolean,
  places: number,
) {
  const results: { nick: string; role: string; took: boolean; balance: number; ledger: any[] }[] = []
  for (const h of holders) {
    const st = await api(h.token, `/game/${ctx.gameId}/state`)
    const w = await api(h.token, '/wallet')
    results.push({ nick: h.bot.nick, role: st.myRole, took: st.myRolePick?.tookEffect, balance: w.balance, ledger: w.recent })
    expect(st.myRolePick?.choice, `${h.bot.nick} sees its own pick`).toBe(pick)
  }
  console.log(`[rolepick-draw] game=${ctx.gameId} pick=${pick} ` + results.map((r) => `${r.nick}:${r.role}:took=${r.took}:bal=${r.balance}`).join(' '))
  const winners = results.filter((r) => r.took)
  expect(winners.length, 'exactly the number of places took effect').toBe(places)
  for (const r of results) expect(isCamp(r.role), `${r.nick} took=${r.took} role=${r.role}`).toBe(r.took)
  // Totals still match the board.
  const all = await api(holders[0]!.token, `/game/${ctx.gameId}/state`)
  expect(all.players.length).toBe(ctx.allBots.length + 1)
  // Ledger: every holder paid once; losers got exactly one refund at the deal.
  for (const r of results) {
    const rows = pickRows(r.ledger, r.nick)
    const spends = rows.filter((t: any) => t.type === 'PERK_SPEND' && t.amount === -price).length
    const refunds = rows.filter((t: any) => t.type === 'REFUND' && t.amount === price).length
    expect(spends, `${r.nick} paid once`).toBe(1)
    expect(refunds, `${r.nick} refunds`).toBe(r.took ? 0 : 1)
  }
  // The reveal card of one winner and one loser, as each sees it.
  const st = JSON.parse(readFileSync(stateFilePath(ctx.roomCode), 'utf-8'))
  for (const want of [true, false]) {
    const r = results.find((x) => x.took === want)!
    const h = holders.find((x) => x.bot.nick === r.nick)!
    const line = await revealLine(browser, h.bot, ctx.roomCode, ctx.gameId, st.hostToken)
    console.log(`[rolepick-draw] reveal ${r.nick} took=${want}: ${line}`)
    const camp = CAMP_ZH[pick]
    expect(line).toBe(want ? `✓ 點將卡生效 你點了「${camp}」· 花費 ${price}◈` : `點將卡未抽中 你點了「${camp}」· ${price}◈ 已退回`)
  }
  // Other players: no pick in their state.
  for (const b of ctx.allBots) {
    if (holders.some((h) => h.bot.userId === b.userId)) continue
    const s = await api(b.token, `/game/${ctx.gameId}/state`)
    expect(s.myRolePick ?? null).toBeNull()
  }
  return results
}

async function checkAfterEnd(ctx: GameContext, holders: Holder[], price: number, results: any[], logStart: number, nights: number, board: NightBoard) {
  for (const h of holders) {
    const w = await api(h.token, '/wallet')
    const perks = (await api(h.token, `/perks/my?gameId=${ctx.gameId}`)) as any[]
    const r = results.find((x: any) => x.nick === h.bot.nick)
    const st = await api(h.token, `/game/${ctx.gameId}/state`)
    const earned = st.settlement?.myEarned ?? 0
    console.log(`[rolepick-end] ${h.bot.nick} took=${r.took} perks=${JSON.stringify(perks.map((p) => [p.perkCode, p.status]))} bal=${w.balance} dealBal=${r.balance} earned=${earned}`)
    expect(w.balance, `${h.bot.nick}: no second refund or charge at settlement`).toBe(r.balance + earned)
    expect(perks.filter((p) => p.perkCode.startsWith('ROLE_PICK')).map((p) => p.status)).toEqual([r.took ? 'CONSUMED' : 'REFUNDED'])
    expect(pickRows(w.recent, h.bot.nick).filter((t: any) => t.type === 'REFUND' && t.amount === price).length).toBe(r.took ? 0 : 1)
  }
  expect(findNightOrderViolations(readBackendLogSince(logStart), ctx.gameId, nights, board)).toEqual([])
}

test.describe('点将卡 draw — more holders than places', () => {
  test.setTimeout(400_000)

  test('three WOLF holders, two wolf places', async ({ browser }, testInfo) => {
    const logStart = readBackendLogLineCount()
    const ctx = await setupGame(browser, {
      totalPlayers: 6,
      hasSheriff: false,
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'] as RoleName[],
      browserRoles: ['SEER'] as RoleName[],
      hostRolePick: 'WOLF',
      botRolePicks: { 0: 'WOLF', 1: 'WOLF' },
    })
    try {
      const holders = await holdersOf(ctx, [0, 1])
      const results = await checkDraw(browser, ctx, holders, 'WOLF', 30, (r) => WOLF_ROLES.includes(r), 2)
      // Wolves win: knife the seer, vote out the witch.
      const seer = ctx.roleMap.SEER![0]!
      const witch = ctx.roleMap.WITCH![0]!
      await hostStartsNight(ctx)
      await completeNight(ctx, { wolfKillSeat: seer.seat, witch: { mode: 'pass' } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
      await completeDay(ctx, testInfo, { targetSeat: witch.seat, label: 'mh-wolf-d1' })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['GAME_OVER'])).toBe('GAME_OVER')
      await checkAfterEnd(ctx, holders, 30, results, logStart, 1, { guard: false })
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })

  test('two MIXED_BLOOD holders, one 混血兒', async ({ browser }, testInfo) => {
    const logStart = readBackendLogLineCount()
    const ctx = await setupGame(browser, {
      totalPlayers: 9,
      hasSheriff: false,
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD', 'MIXED_BLOOD'] as RoleName[],
      browserRoles: ['MIXED_BLOOD', 'SEER'] as RoleName[],
      hostRolePick: 'MIXED_BLOOD',
      botRolePicks: { 0: 'MIXED_BLOOD' },
    })
    try {
      const holders = await holdersOf(ctx, [0])
      const results = await checkDraw(browser, ctx, holders, 'MIXED_BLOOD', 30, (r) => r === 'MIXED_BLOOD', 1)
      const mb = ctx.roleMap.MIXED_BLOOD![0]!
      const wolves = ctx.roleMap.WEREWOLF!
      const seer = ctx.roleMap.SEER![0]!
      const witch = ctx.roleMap.WITCH![0]!
      const guard = ctx.roleMap.GUARD![0]!
      await hostStartsNight(ctx)
      expect(await waitForNightSubPhase(ctx.hostPage, ctx.gameId, 'MIXED_BLOOD_PICK', 25_000)).toBe(true)
      const mbPage = ctx.pages.get('MIXED_BLOOD')!
      await mbPage.getByTestId(`mixed-blood-target-${wolves[0]!.seat}`).click()
      await mbPage.getByTestId('mixed-blood-confirm').click()
      await expect(mbPage.getByTestId('mixed-blood-picked')).toBeVisible({ timeout: 15_000 })
      // Wolves win by 屠神: knife seer N1, vote witch D1, knife guard N2.
      await completeNight(ctx, { wolfKillSeat: seer.seat, witch: { mode: 'pass' }, guard: { mode: 'protect', targetSeat: mb.seat } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
      await completeDay(ctx, testInfo, { targetSeat: witch.seat, label: 'mh-mb-d1' })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['NIGHT', 'DAY_DISCUSSION', 'DAY_VOTING', 'GAME_OVER'])).not.toBe('GAME_OVER')
      await completeNight(ctx, { wolfKillSeat: guard.seat, witch: { mode: 'pass' }, guard: { mode: 'protect', targetSeat: wolves[0]!.seat } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['GAME_OVER', 'DAY_DISCUSSION'])).toBe('GAME_OVER')
      await checkAfterEnd(ctx, holders, 30, results, logStart, 2, { guard: true, mixedBlood: true })
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })
})
