/**
 * A game with first-night cards, through the real room UI.
 * The host buys the card(s) on the room panel and picks them in the sheet that 開始遊戲 opens,
 * is pinned to a role, night 1 is driven by the role pages, and every page, the narration log,
 * the payloads, the result page and the backpack are checked.
 *
 *   scripts/e2e-lane.sh 5 --config=playwright.review.config.ts cards-night1 -g "S1 "
 */
import { expect, test } from '@playwright/test'
import {
  type Card,
  cardGame,
  cardLeaks,
  driveMinimalNight1ViaDom,
  endByDeclareOut,
  inventory,
  type CardGame,
  myPerks,
  NAME_ZH,
  narrationViolations,
  resultCards,
  revealAndRead,
  audioFramesPerPage,
  balance,
} from './helpers/cards'
import { cleanupRoomData } from '../real/helpers/test-support'
import { fetchGameState } from '../real/helpers/state-polling'
import { captureSnapshot } from '../real/helpers/composite-screenshot'
import type { RoleName } from '../real/helpers/shell-runner'

interface Case {
  id: string
  cards: Card[]
  choice: { night: Card | null; check: boolean }
  hostRole: RoleName
  knife: 'host' | 'other'
  poisonHost?: boolean
  antidote?: boolean
  guardHost?: boolean
  seer: 'host' | 'other'
  expectHostDies: boolean
  /** expected settled status per card brought */
  expectStatus: Partial<Record<Card, 'CONSUMED' | 'RETURNED'>>
  expectSeer?: 'blocked' | 'wolf' | 'village'
  roles?: RoleName[]
}

const CASES: Case[] = [
  { id: 'S1 免死 knifed', cards: ['NIGHT1_IMMUNITY'], choice: { night: 'NIGHT1_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'host', seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_IMMUNITY: 'CONSUMED' } },
  { id: 'S2 免死 poisoned', cards: ['NIGHT1_IMMUNITY'], choice: { night: 'NIGHT1_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'other', poisonHost: true, seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_IMMUNITY: 'CONSUMED' } },
  { id: 'S3a 免刀 knifed', cards: ['NIGHT1_KNIFE_IMMUNITY'], choice: { night: 'NIGHT1_KNIFE_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'host', seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_KNIFE_IMMUNITY: 'CONSUMED' } },
  { id: 'S3b 免刀 poisoned', cards: ['NIGHT1_KNIFE_IMMUNITY'], choice: { night: 'NIGHT1_KNIFE_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'other', poisonHost: true, seer: 'other', expectHostDies: true, expectStatus: { NIGHT1_KNIFE_IMMUNITY: 'RETURNED' } },
  { id: 'S3c 免毒 poisoned', cards: ['NIGHT1_POISON_IMMUNITY'], choice: { night: 'NIGHT1_POISON_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'other', poisonHost: true, seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_POISON_IMMUNITY: 'CONSUMED' } },
  { id: 'S3d 免毒 knifed', cards: ['NIGHT1_POISON_IMMUNITY'], choice: { night: 'NIGHT1_POISON_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'host', seer: 'other', expectHostDies: true, expectStatus: { NIGHT1_POISON_IMMUNITY: 'RETURNED' } },
  { id: 'S4 免死 not attacked', cards: ['NIGHT1_IMMUNITY'], choice: { night: 'NIGHT1_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'other', seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_IMMUNITY: 'RETURNED' } },
  { id: 'S5a 免死 knifed + antidote', cards: ['NIGHT1_IMMUNITY'], choice: { night: 'NIGHT1_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'host', antidote: true, seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_IMMUNITY: 'RETURNED' } },
  { id: 'S5b 免死 knifed + guard', cards: ['NIGHT1_IMMUNITY'], choice: { night: 'NIGHT1_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'host', guardHost: true, seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_IMMUNITY: 'RETURNED' } },
  { id: 'S5c 免死 knifed + guard + antidote', cards: ['NIGHT1_IMMUNITY'], choice: { night: 'NIGHT1_IMMUNITY', check: false }, hostRole: 'VILLAGER', knife: 'host', guardHost: true, antidote: true, seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_IMMUNITY: 'CONSUMED' } },
  { id: 'S6a 免查 villager checked', cards: ['NIGHT1_CHECK_IMMUNITY'], choice: { night: null, check: true }, hostRole: 'VILLAGER', knife: 'other', seer: 'host', expectHostDies: false, expectStatus: { NIGHT1_CHECK_IMMUNITY: 'CONSUMED' }, expectSeer: 'blocked' },
  { id: 'S6b 免查 wolf checked', cards: ['NIGHT1_CHECK_IMMUNITY'], choice: { night: null, check: true }, hostRole: 'WEREWOLF', knife: 'other', seer: 'host', expectHostDies: false, expectStatus: { NIGHT1_CHECK_IMMUNITY: 'CONSUMED' }, expectSeer: 'blocked' },
  { id: 'S6c 免查 other checked', cards: ['NIGHT1_CHECK_IMMUNITY'], choice: { night: null, check: true }, hostRole: 'VILLAGER', knife: 'other', seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_CHECK_IMMUNITY: 'RETURNED' }, expectSeer: 'village' },
  { id: 'S8c 免刀+免查 both brought, knifed and checked', cards: ['NIGHT1_KNIFE_IMMUNITY', 'NIGHT1_CHECK_IMMUNITY'], choice: { night: 'NIGHT1_KNIFE_IMMUNITY', check: true }, hostRole: 'VILLAGER', knife: 'host', seer: 'host', expectHostDies: false, expectStatus: { NIGHT1_KNIFE_IMMUNITY: 'CONSUMED', NIGHT1_CHECK_IMMUNITY: 'CONSUMED' }, expectSeer: 'blocked' },
  { id: 'S13 免死 hunter knifed (no shot prompt)', cards: ['NIGHT1_IMMUNITY'], choice: { night: 'NIGHT1_IMMUNITY', check: false }, hostRole: 'HUNTER', roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD', 'HUNTER'] as RoleName[], knife: 'host', seer: 'other', expectHostDies: false, expectStatus: { NIGHT1_IMMUNITY: 'CONSUMED' } },
]

test.describe('first-night cards', () => {
  test.setTimeout(300_000)

  for (const c of CASES) {
    test(c.id, async ({ browser }, testInfo) => {
      let g: CardGame | undefined
      try {
        // Backpack before: what the host already owns from earlier runs (same guest user).
        let ownedBefore: Record<string, number> = {}
        let balanceAfterBuy = 0
        g = await cardGame(browser, {
          cards: c.cards,
          choice: c.choice,
          hostRole: c.hostRole,
          roles: c.roles,
          beforeStartExtra: async (hostPage) => {
            balanceAfterBuy = await balance(hostPage)
            ownedBefore = (await inventory(hostPage)).owned
          },
        })
        const { ctx } = g
        const villagers = g.role('VILLAGER').filter((b) => b.nick !== 'Host')
        const otherVictim = villagers[villagers.length - 1]!
        const guard = g.role('GUARD')[0]!
        const seer = g.role('SEER')[0]!
        const seerOther = villagers.find((v) => v.userId !== otherVictim.userId) ?? villagers[0]!
        console.warn(`[cards] ${c.id} game=${ctx.gameId} host seat=${g.hostSeat} role=${ctx.hostRole} victim=${otherVictim.seat} guard=${guard.seat} seer=${seer.seat}`)

        const myRows = await myPerks(ctx.hostPage, ctx.gameId)
        console.warn(`[cards] host rows at start: ${JSON.stringify(myRows)}`)

        let seerAlignment: string | null = null
        await driveMinimalNight1ViaDom(ctx, {
          wolfTargetSeat: c.knife === 'host' ? g.hostSeat : otherVictim.seat,
          guardTargetSeat: c.guardHost ? g.hostSeat : guard.seat,
          seerCheckSeat: c.seer === 'host' ? g.hostSeat : seerOther.seat,
          witch: c.antidote
            ? { mode: 'save' }
            : c.poisonHost
              ? { mode: 'poison', targetSeat: g.hostSeat }
              : { mode: 'pass' },
          onSeerResult: async (sp) => {
            seerAlignment = await sp.getByTestId('seer-result-card').getAttribute('data-alignment')
            await captureSnapshot(new Map([['SEER', sp]]), testInfo, 'seer-result')
          },
        })
        console.warn(`[cards] seer alignment=${seerAlignment}`)
        if (c.expectSeer) expect.soft(seerAlignment, 'seer card').toBe(c.expectSeer)

        const shown = await revealAndRead(g)
        await captureSnapshot(new Map([['HOST', ctx.hostPage], ...g.pages.entries()]), testInfo, 'reveal')
        console.warn(`[cards] reveal per page: ${JSON.stringify(shown)}`)
        const views = Object.values(shown).map((v) => JSON.stringify(v))
        expect.soft(new Set(views).size, `every page shows the same night result ${JSON.stringify(shown)}`).toBe(1)
        const hostShown = shown.HOST
        const hostDead = hostShown !== 'peaceful' && hostShown.includes(g.hostSeat)
        expect.soft(hostDead, 'host died at the reveal').toBe(c.expectHostDies)

        if (c.hostRole === 'HUNTER') {
          const shoot = await ctx.hostPage.getByTestId('day-hunter-night-shoot').count()
          console.warn(`[cards] hunter shot prompt count=${shoot}`)
          expect.soft(shoot, 'a saved hunter gets no night shot').toBe(0)
        }
        const narr = narrationViolations(g, 1)
        expect.soft(narr, 'night-1 narration order').toEqual([])
        const frames = audioFramesPerPage(g)
        console.warn(`[cards] audio frames per page: ${JSON.stringify(Object.fromEntries(Object.entries(frames).map(([k, v]) => [k, v.length])))}`)
        console.warn(`[cards] host frames: ${JSON.stringify(frames.HOST)}`)
        const obs = frames.OBSERVER ?? []
        const hostTail = (frames.HOST ?? []).slice(-obs.length)
        expect.soft(hostTail, 'holder and a plain villager receive the same audio frames').toEqual(obs)

        const leaks = cardLeaks(g)
        expect.soft(leaks, 'no card data on other pages').toEqual([])

        await endByDeclareOut(g, c.hostRole === 'WEREWOLF')
        const rows = await resultCards(ctx.hostPage, ctx.gameId)
        await captureSnapshot(new Map([['HOST', ctx.hostPage]]), testInfo, 'result')
        console.warn(`[cards] result rows: ${JSON.stringify(rows)}`)
        const settled = await myPerks(ctx.hostPage, ctx.gameId)
        console.warn(`[cards] host rows at end: ${JSON.stringify(settled)}`)
        for (const [card, st] of Object.entries(c.expectStatus) as [Card, string][]) {
          const row = settled.find((r) => r.perkCode === card)
          expect.soft(row?.status, `${card} settled`).toBe(st)
          const text = rows.find((r) => r.startsWith(NAME_ZH[card]))
          expect.soft(text, `${card} on the result page`).toBe(
            `${NAME_ZH[card]}：${st === 'CONSUMED' ? '救了你，已用掉' : '沒有用上，下一局還能用'}`,
          )
        }
        expect.soft(rows.length, 'one result row per card brought').toBe(Object.keys(c.expectStatus).length)
        const ownedAfter = (await inventory(ctx.hostPage)).owned
        for (const card of c.cards) {
          // ownedBefore was read after the buy and before the choice: it includes the bought card.
          const want = (ownedBefore[card] ?? 0) - (c.expectStatus[card] === 'CONSUMED' ? 1 : 0)
          expect.soft(ownedAfter[card] ?? 0, `${card} owned after the game`).toBe(want)
        }
        const bal = await balance(ctx.hostPage)
        const earned = ((await fetchGameState(ctx.hostPage, ctx.gameId)) as any)?.settlement?.myEarned ?? 0
        console.warn(`[cards] balance after buy=${balanceAfterBuy} after game=${bal} reward=${earned}`)
        expect.soft(bal, 'no card coins move at game end: only the game reward is added').toBe(balanceAfterBuy + earned)
        await ctx.assertNoBackendErrors(testInfo)
      } finally {
        if (g) {
          await cleanupRoomData(g.ctx.hostPage, g.ctx.roomCode).catch(() => {})
          await g.ctx.cleanup()
          for (const p of g.pages.values()) await p.context().close().catch(() => {})
        }
      }
    })
  }
})
