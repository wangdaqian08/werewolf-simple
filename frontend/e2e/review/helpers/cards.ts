/**
 * First-night cards (首夜免死 / 免刀 / 免毒 / 免查) through the real room UI: the host
 * buys on the room panel, chooses in the sheet Start opens, and is then pinned to a role.
 */
import { expect, type Browser, type Page, type TestInfo } from '@playwright/test'
import { choosePerksInSheet, type GameContext, setupGame } from '../../real/helpers/multi-browser'
import { type BotInfo, getConsoleLogin, getRoles, type RoleName } from '../../real/helpers/shell-runner'
import { BASE_URL } from '../../real/helpers/e2e-env'
import { grantCredits, swapRoles } from '../../real/helpers/test-support'
import { recordPayloads, type PayloadLog } from '../../real/helpers/role-leak'
import { readBackendLogLineCount, readBackendLogSince } from '../../real/helpers/backend-log'
import { findNightOrderViolations, type NightBoard } from '../../real/helpers/audio-manifest'
import { fetchGameState, waitForCondition, waitForDaySubPhase, waitForPhase } from '../../real/helpers/state-polling'
import { driveMinimalNight1ViaDom } from '../../real/helpers/night-driver'

export type Card =
  | 'NIGHT1_IMMUNITY'
  | 'NIGHT1_KNIFE_IMMUNITY'
  | 'NIGHT1_POISON_IMMUNITY'
  | 'NIGHT1_CHECK_IMMUNITY'
export const PRICE: Record<Card, number> = {
  NIGHT1_IMMUNITY: 50,
  NIGHT1_KNIFE_IMMUNITY: 30,
  NIGHT1_POISON_IMMUNITY: 20,
  NIGHT1_CHECK_IMMUNITY: 20,
}
const USELESS_ROLE: Partial<Record<Card, RoleName>> = {
  NIGHT1_KNIFE_IMMUNITY: 'WOLF_BEAUTY' as RoleName,
  NIGHT1_POISON_IMMUNITY: 'WITCH',
  NIGHT1_CHECK_IMMUNITY: 'SEER',
}
export const NAME_ZH: Record<Card, string> = {
  NIGHT1_IMMUNITY: '首夜免死',
  NIGHT1_KNIFE_IMMUNITY: '首夜免刀',
  NIGHT1_POISON_IMMUNITY: '首夜免毒',
  NIGHT1_CHECK_IMMUNITY: '首夜免查',
}

export async function api<T = any>(page: Page, path: string, init?: { method?: string; body?: unknown }): Promise<{ status: number; body: T }> {
  return page.evaluate(
    async ([p, i]) => {
      const res = await fetch(`/api${p}`, {
        method: i?.method ?? 'GET',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${localStorage.getItem('jwt')}`,
        },
        body: i?.body === undefined ? undefined : JSON.stringify(i.body),
      })
      const text = await res.text()
      let body: unknown = text
      try {
        body = JSON.parse(text)
      } catch {
        /* keep text */
      }
      return { status: res.status, body }
    },
    [path, init] as const,
  ) as Promise<{ status: number; body: T }>
}

export const gstate = async (p: Page, id: string): Promise<any> => (await api(p, `/game/${id}/state`)).body
export const balance = async (p: Page): Promise<number> => (await api(p, '/wallet')).body.balance
export const inventory = async (p: Page, roomId?: number | string) =>
  (await api<{ owned: Record<string, number>; chosen: string[] }>(p, `/perks/inventory${roomId ? `?roomId=${roomId}` : ''}`)).body
/** The player's first-night card rows (a 点将卡 row from cardGame's role pick is left out). */
export const myPerks = async (p: Page, gameId?: number | string) =>
  (await api<Array<{ perkCode: string; status: string; pricePaid: number; gameId: number | null }>>(p, `/perks/my${gameId ? `?gameId=${gameId}` : ''}`)).body
    .filter((r) => r.perkCode.startsWith('NIGHT1_'))

/** Buy one card on the room panel as a player would, wait for 購買成功. */
export async function buyInRoom(page: Page, card: Card): Promise<void> {
  const before = Number(((await page.getByTestId(`perk-count-${card}`).textContent()) ?? '×0').replace('×', ''))
  await page.getByTestId(`perk-buy-${card}`).click()
  await expect(page.getByTestId('perk-success')).toBeVisible({ timeout: 10_000 })
  await expect(page.getByTestId(`perk-count-${card}`)).toHaveText(`×${before + 1}`)
}

/** Open a bot's own room page (same login the scripts use). */
export async function openAsBot(browser: Browser, bot: BotInfo, roomCode: string, path: string, log?: Map<string, PayloadLog>): Promise<Page> {
  const creds = getConsoleLogin(bot.nick, roomCode)
  const ctx = await browser.newContext()
  const page = await ctx.newPage()
  if (log) log.set(bot.nick, recordPayloads(page))
  await page.goto(`${BASE_URL}/`)
  await page.evaluate(
    ({ jwt, nickname, userId }) => {
      localStorage.setItem('jwt', jwt)
      localStorage.setItem('nickname', nickname)
      localStorage.setItem('userId', userId)
    },
    { jwt: creds.jwt, nickname: creds.nickname, userId: creds.userId },
  )
  await page.goto(`${BASE_URL}${path}`)
  return page
}

export interface CardGame {
  ctx: GameContext
  hostId: string
  hostSeat: number
  logStart: number
  payloads: Map<string, PayloadLog>
  /** role → page of a non-host player with that role, plus 'OBSERVER' (a plain villager) */
  pages: Map<string, Page>
  role: (r: RoleName) => BotInfo[]
}

/**
 * A room where the host buys [cards] in the room, picks [choice] in the sheet Start opens, and
 * the game starts. The host is then pinned to [hostRole]. Opens a page for one non-host player of
 * each of WEREWOLF / WITCH / SEER / GUARD and one plain villager (OBSERVER).
 */
export async function cardGame(
  browser: Browser,
  opts: {
    cards: Card[]
    choice: { night: Card | null; check: boolean }
    hostRole: RoleName
    roles?: RoleName[]
    totalPlayers?: number
    extraBrowserRoles?: RoleName[]
    noKillAllowed?: boolean
    beforeStartExtra?: (hostPage: Page, roomCode: string) => Promise<void>
  },
): Promise<CardGame> {
  const payloads = new Map<string, PayloadLog>()
  const logStart = readBackendLogLineCount()
  const roles = opts.roles ?? (['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD'] as RoleName[])
  // A card that can never help its holder's dealt role is voided at the deal (PerkService
  // cardUseless: 免刀 → 狼美人, 免毒 → witch, 免查 → seer). A 点将卡 · 村民 keeps the host off
  // that role, so the case never depends on the roll; swapRoles pins the wanted role after.
  const chosen = [opts.choice.night, opts.choice.check ? 'NIGHT1_CHECK_IMMUNITY' : null]
  const voidable = chosen.some((c) => c && USELESS_ROLE[c as Card] && roles.includes(USELESS_ROLE[c as Card]!))
  const ctx = await setupGame(browser, {
    totalPlayers: opts.totalPlayers ?? 9,
    hasSheriff: false,
    noKillAllowed: opts.noKillAllowed,
    roles,
    browserRoles: [],
    hostRolePick: voidable ? 'VILLAGER' : undefined,
    onPage: (label, p) => payloads.set(label, recordPayloads(p)),
    beforeStart: async (hostPage, roomCode) => {
      const uid = await hostPage.evaluate(() => localStorage.getItem('userId'))
      await grantCredits(hostPage, uid!, 200)
      for (const c of opts.cards) await buyInRoom(hostPage, c)
      if (opts.beforeStartExtra) await opts.beforeStartExtra(hostPage, roomCode)
    },
    hostPerkChoice: opts.choice,
  })
  const hostId = (await ctx.hostPage.evaluate(() => localStorage.getItem('userId')))!
  // The draw: a card that can never help the dealt role is voided at the start (cardUseless).
  const lost = readBackendLogSince(logStart).filter(
    (l) => l.includes(`[perk] draw lost game=${ctx.gameId} `) && l.includes(`user=${hostId} `) && l.includes('useless=true'),
  )
  if (lost.length) throw new Error(`host card voided at the deal although the host took 点将卡 · 村民: ${lost.join(' | ')}`)

  if (ctx.hostRole !== opts.hostRole) {
    const other = (ctx.roleMap[opts.hostRole] ?? []).find((b) => b.nick !== 'Host')
    if (!other) throw new Error(`no ${opts.hostRole} bot to swap with`)
    await swapRoles(ctx.hostPage, Number(ctx.gameId), hostId, other.userId)
    ctx.roleMap = getRoles(ctx.roomCode)
    ctx.hostRole = opts.hostRole
    ctx.isHostRole = (r) => r === opts.hostRole
  }
  await ctx.hostPage.reload()
  await ctx.hostPage.getByTestId('game-wrap').waitFor({ state: 'visible', timeout: 15_000 })

  const role = (r: RoleName) => ctx.roleMap[r] ?? []
  const pages = new Map<string, Page>()
  const want = ['WEREWOLF', 'WITCH', 'SEER', 'GUARD', ...(opts.extraBrowserRoles ?? [])] as RoleName[]
  for (const r of want) {
    const bot = role(r).find((b) => b.nick !== 'Host')
    if (!bot) continue
    const p = await openAsBot(browser, bot, ctx.roomCode, `/game/${ctx.gameId}`, payloads)
    await p.getByTestId('game-wrap').waitFor({ state: 'visible', timeout: 15_000 })
    pages.set(r, p)
    ctx.pages.set(r, p)
  }
  const observer = role('VILLAGER').find((b) => b.nick !== 'Host')
  if (observer) {
    const p = await openAsBot(browser, observer, ctx.roomCode, `/game/${ctx.gameId}`, payloads)
    await p.getByTestId('game-wrap').waitFor({ state: 'visible', timeout: 15_000 })
    pages.set('OBSERVER', p)
    payloads.set('OBSERVER', payloads.get(observer.nick)!)
  }
  const state = await gstate(ctx.hostPage, ctx.gameId)
  const hostSeat = state!.players!.find((p: { userId: string }) => p.userId === hostId)!.seatIndex
  return { ctx, hostId, hostSeat, logStart, payloads, pages, role }
}

/** Host reveals the night; returns the seats each page shows as killed (null = peaceful). */
export async function revealAndRead(g: CardGame): Promise<Record<string, number[] | 'peaceful'>> {
  const host = g.ctx.hostPage
  const btn = host.getByTestId('day-reveal-result')
  await btn.waitFor({ state: 'visible', timeout: 30_000 })
  await btn.click()
  expect(await waitForDaySubPhase(host, g.ctx.gameId, 'RESULT_REVEALED', 15_000)).toBe(true)
  const out: Record<string, number[] | 'peaceful'> = {}
  for (const [label, p] of [['HOST', host] as const, ...g.pages.entries()]) {
    const kill = p.getByTestId('day-banner-kill')
    const peace = p.getByTestId('day-banner-peaceful')
    await expect(kill.or(peace).first()).toBeVisible({ timeout: 15_000 })
    if (await peace.count()) out[label] = 'peaceful'
    else {
      const ids = await p.locator('[data-testid^="day-killed-seat-"]').evaluateAll((els) =>
        els.map((e) => Number(e.getAttribute('data-testid')!.replace('day-killed-seat-', ''))),
      )
      out[label] = [...new Set(ids)].sort((a, b) => a - b)
    }
  }
  return out
}

/** Night-1 role audio in the backend log must be exactly the board's order (no card effect). */
export function narrationViolations(g: CardGame, nights: number, board: NightBoard = {}): string[] {
  const lines = readBackendLogSince(g.logStart)
  return findNightOrderViolations(lines, g.ctx.gameId, nights, board)
}

/** AudioSequence file lists each page received over STOMP, in order. */
export function audioFramesPerPage(g: CardGame): Record<string, string[]> {
  const out: Record<string, string[]> = {}
  for (const [label, log] of g.payloads) {
    out[label] = log.bodies
      .filter((b) => b.src === 'stomp' && b.body.includes('AudioSequence'))
      .map((b) => {
        try {
          const o = JSON.parse(b.body)
          const files = Object.values(o).find((v) => Array.isArray(v) && v.some((x) => typeof x === 'string' && x.endsWith('.mp3')))
          return JSON.stringify(files ?? o)
        } catch {
          return b.body
        }
      })
  }
  return out
}

/** Anything about perks/cards in what a non-holder page received during the game. */
export function cardLeaks(g: CardGame, holderLabels: string[] = ['HOST']): string[] {
  const hits: string[] = []
  const re = /perk|NIGHT1_|immun|免死|免刀|免毒|免查|triggered/i
  for (const [label, log] of g.payloads) {
    if (holderLabels.includes(label)) continue
    for (const b of log.bodies) {
      const m = b.body.replace(/perksAllowed/g, '').match(re)
      if (m) hits.push(`${label} ${b.src}: …${b.body.slice(Math.max(0, m.index! - 80), m.index! + 80)}…`)
    }
  }
  return hits
}

/** Host declares players out (day menu) until the game is over. Wolves first unless [wolvesWin]. */
export async function endByDeclareOut(g: CardGame, wolvesWin = false): Promise<void> {
  const host = g.ctx.hostPage
  const wolfRoles = ['WEREWOLF', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'MECHANICAL_WOLF', 'WOLF_BEAUTY', 'GARGOYLE']
  for (let i = 0; i < 12; i++) {
    const st = await gstate(host, g.ctx.gameId)
    if (st?.phase === 'GAME_OVER') return
    const roleOf = (uid: string) =>
      (Object.entries(g.ctx.roleMap) as [string, BotInfo[]][]).find(([, bs]) => bs.some((b) => b.userId === uid))?.[0]
    const alive = (st!.players as Array<{ userId: string; isAlive: boolean }>).filter(
      (p) => p.isAlive && p.userId !== g.hostId,
    )
    const pick =
      alive.find((p) => wolfRoles.includes(roleOf(p.userId) ?? '') !== wolvesWin) ?? alive[0]
    if (!pick) throw new Error('nobody left to declare out')
    await host.getByTestId('action-menu-btn').click()
    await host.getByTestId('action-menu-declare-out').click()
    await host.getByTestId(`action-menu-declare-${pick.userId}`).click()
    await host.getByTestId('action-menu-declare-confirm').click()
    await waitForCondition(
      async () => {
        const s = await gstate(host, g.ctx.gameId)
        return s?.phase === 'GAME_OVER' || s?.players?.find((p: { userId: string }) => p.userId === pick.userId)?.isAlive === false
      },
      `declare-out of ${pick.userId} lands`,
      15_000,
    )
  }
  expect(await waitForPhase(host, g.ctx.gameId, 'GAME_OVER', 15_000)).toBe(true)
}

/** The 本局道具 rows on the result page: name → shown text. */
export async function resultCards(page: Page, gameId: string): Promise<string[]> {
  if (!page.url().includes(`/result/${gameId}`)) await page.waitForURL(new RegExp(`/result/${gameId}`), { timeout: 20_000 })
  const rows = page.getByTestId('result-perk')
  await expect(rows.first()).toBeVisible({ timeout: 10_000 })
  return (await rows.allTextContents()).map((s) => s.trim())
}

export { driveMinimalNight1ViaDom, waitForPhase, fetchGameState }
export type { TestInfo }

/** A bot (already in the room, READY from join-room.sh) gets coins, un-readies, buys, and readies with [choice]. */
export async function botBuysAndReadies(
  page: Page,
  cards: Card[],
  choice: { night: Card | null; check: boolean },
  coins = 200,
): Promise<void> {
  await page.getByTestId('perk-panel').waitFor({ state: 'visible', timeout: 15_000 })
  const uid = await page.evaluate(() => localStorage.getItem('userId'))
  await grantCredits(page, uid!, coins)
  const undo = page.getByTestId('undo-ready-btn')
  if (await undo.count()) await undo.click()
  await page.getByTestId('ready-btn').waitFor({ state: 'visible', timeout: 10_000 })
  for (const c of cards) await buyInRoom(page, c)
  await page.getByTestId('ready-btn').click()
  await pickInSheet(page, choice)
  await page.getByTestId('perk-using').waitFor({ state: 'visible', timeout: 10_000 })
}

export const pickInSheet = choosePerksInSheet
