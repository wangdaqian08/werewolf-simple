/**
 * 投票倾向 during a real game.
 * A bot player with its own page opens the notes sheet on day 2: too few coins → buy sheet
 * opens and closes; coins → unlock; the view shows only public votes and no roles; the host
 * starts the vote while the sheet is open; the game goes on to the end.
 */
import { expect, test, type Page } from '@playwright/test'
import { setupGame } from '../real/helpers/multi-browser'
import { act, type BotInfo, type RoleName } from '../real/helpers/shell-runner'
import { completeDay, completeNight } from '../real/helpers/flow-drivers'
import { hostStartsNight } from '../real/helpers/night-driver'
import { finishDaySpeeches } from '../real/helpers/speeches'
import {
  fetchGameState,
  waitForCondition,
  waitForDayRevealed,
  waitForUiSubPhase,
} from '../real/helpers/state-polling'
import { readBackendLogLineCount, readBackendLogSince } from '../real/helpers/backend-log'
import { findNightOrderViolations } from '../real/helpers/audio-manifest'
import { cleanupRoomData, grantCredits } from '../real/helpers/test-support'

const ROLE_WORDS = /WEREWOLF|VILLAGER|SEER|WITCH|GUARD|HUNTER|"role"/

async function get(page: Page, path: string): Promise<any> {
  return page.evaluate(async (p) => {
    const r = await fetch(`/api${p}`, { headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` } })
    return r.ok ? r.json() : { __status: r.status }
  }, path)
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

test.describe('投票倾向 in a real game', () => {
  test.setTimeout(480_000)

  test('locked → buy sheet → unlock → vote starts under the sheet → game ends', async ({ browser }, testInfo) => {
    const logStart = readBackendLogLineCount()
    const ctx = await setupGame(browser, {
      totalPlayers: 9,
      hasSheriff: false,
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD'] as RoleName[],
      browserRoles: ['VILLAGER', 'SEER'] as RoleName[],
      guardSkipAllowed: true,
    })
    try {
      // The buyer: a bot with its own page (not the host).
      const label = ctx.pages.has('VILLAGER') && ctx.hostRole !== 'VILLAGER' ? 'VILLAGER' : 'SEER'
      const buyerPage = ctx.pages.get(label)!
      const buyer = ctx.bots.get(label)!
      const wolves = ctx.roleMap.WEREWOLF!
      const notWolf = (b: BotInfo) => !wolves.some((w) => w.userId === b.userId)
      const others = ctx.allBots.filter((b) => notWolf(b) && b.userId !== buyer.userId)
      const guard = ctx.roleMap.GUARD![0]!
      console.log(`[vote-insight] game=${ctx.gameId} buyer=${label}:${buyer.nick} seat=${buyer.seat} wolves=${wolves.map((w) => w.seat)} host=${ctx.hostRole}`)

      // N1 + D1: one villager knifed, one wolf voted out → night 2 → day 2.
      await hostStartsNight(ctx)
      await completeNight(ctx, { wolfKillSeat: others[0]!.seat, witch: { mode: 'pass' }, guard: { mode: 'protect', targetSeat: buyer.seat } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
      await completeDay(ctx, testInfo, { targetSeat: wolves[0]!.seat, label: 'vi-d1' })
      await completeNight(ctx, { wolfKillSeat: others[1]!.seat, witch: { mode: 'pass' }, guard: { mode: 'protect', targetSeat: guard.seat === buyer.seat ? others[2]!.seat : guard.seat } })
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
      await ctx.hostPage.getByTestId('day-reveal-result').click({ timeout: 30_000 })
      expect(await waitForDayRevealed(ctx.hostPage, ctx.gameId)).not.toBe('GAME_OVER')

      // Day 2, buyer opens the overview; the vote block is locked.
      await waitForUiSubPhase(buyerPage, 'RESULT_REVEALED')
      const bal0 = (await get(buyerPage, '/wallet')).balance
      console.log(`[vote-insight] buyer balance=${bal0}`)
      const locked = await get(buyerPage, `/game/${ctx.gameId}/vote-insight`)
      console.log(`[vote-insight] locked view=${JSON.stringify(locked)}`)
      expect(locked.unlocked).toBe(false)
      expect(locked.votes ?? null).toBeNull()
      // Open a player page in the sheet (tap a voter's avatar).
      await buyerPage.getByTestId(`day-slot-${wolves[1]!.seat}`).click()
      await expect(buyerPage.getByTestId('notes-sheet')).toBeVisible({ timeout: 15_000 })
      await buyerPage.getByTestId('insight-toggle').click()
      if (bal0 < 150) {
        await buyerPage.getByTestId('insight-unlock').click()
        await buyerPage.getByTestId('insight-unlock').click()
        await expect(buyerPage.getByTestId('insight-error')).toBeVisible({ timeout: 15_000 })
        console.log(`[vote-insight] error line: ${await buyerPage.getByTestId('insight-error').innerText()}`)
        await buyerPage.getByTestId('insight-topup').click()
        await expect(buyerPage.getByTestId('buy-sheet')).toBeVisible({ timeout: 15_000 })
        console.log(`[vote-insight] buy sheet: ${(await buyerPage.getByTestId('buy-sheet').innerText()).replace(/\n/g, ' | ')}`)
        await buyerPage.getByTestId('buy-close').click()
        await expect(buyerPage.getByTestId('buy-sheet')).toHaveCount(0)
        await expect(buyerPage.getByTestId('notes-sheet')).toBeVisible()
        await expect(buyerPage.getByTestId('insight-locked')).toBeVisible()
        expect((await get(buyerPage, '/wallet')).balance, 'nothing charged').toBe(bal0)
        const st = await fetchGameState(ctx.hostPage, ctx.gameId)
        expect(st?.phase, 'the game did not move').toBe('DAY_DISCUSSION')
        await grantCredits(buyerPage, buyer.userId, 200)
      }
      const bal1 = (await get(buyerPage, '/wallet')).balance
      await buyerPage.getByTestId('insight-unlock').click()
      await buyerPage.getByTestId('insight-unlock').click()
      await expect(buyerPage.getByTestId('insight-rows')).toBeVisible({ timeout: 15_000 })
      console.log(`[vote-insight] rows: ${(await buyerPage.getByTestId('insight-rows').innerText()).replace(/\n/g, ' | ')}`)
      expect((await get(buyerPage, '/wallet')).balance, 'charged 150 once').toBe(bal1 - 150)
      const view = await get(buyerPage, `/game/${ctx.gameId}/vote-insight`)
      const vs = Object.values(view.votes ?? {}).flat() as any[]
      console.log(`[vote-insight] unlocked rounds=${view.rounds} votes=${JSON.stringify(view.votes)}`)
      expect(vs.every((v) => v.dayNumber === 1 && v.context === 'ELIMINATION'), 'only day-1 exile votes').toBe(true)
      expect(vs.length).toBeGreaterThan(0)
      expect(JSON.stringify(view)).not.toMatch(ROLE_WORDS)

      // The host starts the vote while the buyer's sheet is open.
      await finishDaySpeeches(ctx.hostPage)
      await ctx.hostPage.getByTestId('day-start-vote').click({ timeout: 15_000 })
      await waitForUiSubPhase(buyerPage, 'VOTING')
      console.log(`[vote-insight] sheet after vote start: ${await buyerPage.getByTestId('notes-sheet').count()}`)
      // The buyer votes through the page (a wolf), others by script; mid-vote, the view shows no day-2 vote.
      await buyerPage.getByTestId(`seat-${wolves[1]!.seat}`).first().click()
      await buyerPage.getByTestId('voting-vote').click({ timeout: 15_000 })
      // click() does not wait for the request: read only once the vote is in (its 撤回 shows).
      await expect(buyerPage.getByTestId('voting-unvote')).toBeVisible({ timeout: 10_000 })
      // Another player votes too: the buyer's own vote is never in its view, so only another
      // player's vote can show a leak of the running round.
      const live = (await fetchGameState(ctx.hostPage, ctx.gameId))?.players ?? []
      const voter = ctx.allBots.find(
        (b) =>
          b.nick !== 'Host' &&
          b.userId !== buyer.userId &&
          b.userId !== wolves[1]!.userId &&
          live.some((p: any) => p.userId === b.userId && p.isAlive),
      )!
      const voted = act('SUBMIT_VOTE', voter.nick, { target: String(wolves[1]!.seat), room: ctx.roomCode })
      expect(voted, `${voter.nick} votes on day 2`).not.toMatch(/reject/i)
      const mid = await get(buyerPage, `/game/${ctx.gameId}/vote-insight`)
      expect(mid.unlocked, `mid-vote view read (${JSON.stringify(mid)})`).toBe(true)
      const midVotes = Object.values(mid.votes ?? {}).flat() as any[]
      expect(midVotes.some((v) => v.dayNumber === 2), 'no day-2 vote while it runs').toBe(false)
      // Finish the game.
      await completeDay(ctx, testInfo, { targetSeat: wolves[1]!.seat, label: 'vi-d2' })
      let nights = 2
      for (let i = 0; i < 4; i++) {
        const ph = await topPhase(ctx.hostPage, ctx.gameId, ['NIGHT', 'GAME_OVER', 'DAY_DISCUSSION'])
        if (ph === 'GAME_OVER') break
        const alive = (await fetchGameState(ctx.hostPage, ctx.gameId))?.players?.filter((p: any) => p.isAlive) ?? []
        const wolfLeft = wolves.find((w) => alive.some((p: any) => p.userId === w.userId))!
        const target = alive.find((p: any) => !wolves.some((w) => w.userId === p.userId) && p.userId !== buyer.userId)!
        nights++
        await completeNight(ctx, { wolfKillSeat: target.seatIndex!, witch: { mode: 'pass' }, guard: { mode: 'skip' } })
        if ((await topPhase(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])) === 'GAME_OVER') break
        await completeDay(ctx, testInfo, { targetSeat: wolfLeft.seat, label: `vi-d${i + 3}` })
      }
      expect(await topPhase(ctx.hostPage, ctx.gameId, ['GAME_OVER'])).toBe('GAME_OVER')
      const end = await get(buyerPage, '/wallet')
      const st = await fetchGameState(buyerPage, ctx.gameId)
      const perks = ((await get(buyerPage, `/perks/my?gameId=${ctx.gameId}`)) as any[]).map((p) => [p.perkCode, p.status, p.pricePaid])
      console.log(`[vote-insight] end winner=${st?.winner} wallet=${end.balance} earned=${st?.settlement?.myEarned} perks=${JSON.stringify(perks)}`)
      expect(perks).toEqual([['VOTE_INSIGHT', 'CONSUMED', 150]])
      expect(end.balance).toBe(bal1 - 150 + (st?.settlement?.myEarned ?? 0))
      expect(findNightOrderViolations(readBackendLogSince(logStart), ctx.gameId, nights, { guard: true })).toEqual([])
    } finally {
      await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
      await ctx.cleanup()
    }
  })
})
