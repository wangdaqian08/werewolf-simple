/**
 * The largest table the UI allows (15), sheriff on, played to
 * the end with the suite's own drivers. Day 1: everybody abstains twice. Then the village
 * votes out a wolf each day and the wolves kill a villager each night. The winner on the
 * result page must match the roles left alive (CLASSIC 屠邊).
 */
import { expect, test } from '@playwright/test'
import { type GameContext, setupGame } from '../real/helpers/multi-browser'
import { type RoleName } from '../real/helpers/shell-runner'
import { driveMinimalNight1ViaDom, waitForDayDiscussionAfterSheriff } from '../real/helpers/night-driver'
import { completeDay, completeNight, runSheriffElection } from '../real/helpers/flow-drivers'
import { fetchGameState, readHostSeat, waitForPhaseIn } from '../real/helpers/state-polling'

let ctx: GameContext

test.describe('15p table to the end', () => {
  test.setTimeout(1_200_000)
  test.beforeAll(async ({ browser }, testInfo) => {
    testInfo.setTimeout(300_000)
    ctx = await setupGame(browser, {
      totalPlayers: 15,
      hasSheriff: true,
      guardSkipAllowed: true,
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD', 'HUNTER', 'IDIOT'] as RoleName[],
      browserRoles: ['WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'] as RoleName[],
    })
  })
  test.afterAll(async () => {
    await ctx?.cleanup()
  })

  test('15p: all-abstain day, then play to GAME_OVER', async ({}, testInfo) => {
    const counts = Object.fromEntries(Object.entries(ctx.roleMap).map(([r, b]) => [r, b?.length]))
    console.warn(`[table-15p] roles ${JSON.stringify(counts)}`)
    expect(counts.WEREWOLF).toBe(5)
    const villagers = (ctx.roleMap.VILLAGER ?? []).filter((b) => b.nick !== 'Host').map((b) => b.seat)
    const guardSeat = (ctx.roleMap.GUARD ?? [])[0]?.seat
    await driveMinimalNight1ViaDom(ctx, { wolfTargetSeat: villagers[0], guardTargetSeat: guardSeat })
    const seer = (ctx.roleMap.SEER ?? [])[0]
    const wolf = (ctx.roleMap.WEREWOLF ?? []).find((b) => b.nick !== 'Host')
    await runSheriffElection(ctx, [seer, wolf].filter((b) => b && b.nick !== 'Host').map((b) => b!.nick))
    await waitForDayDiscussionAfterSheriff(ctx)

    // Day 1: everybody abstains, twice → night 2 with nobody out
    const d1 = await completeDay(ctx, testInfo, { targetSeat: null, label: 'd1-abstain' })
    console.warn(`[table-15p] d1 → ${d1}`)
    expect(await waitForPhaseIn(ctx.hostPage, ctx.gameId, ['NIGHT', 'GAME_OVER'])).toBe('NIGHT')

    const hostSeat = await readHostSeat(ctx.hostPage, ctx.gameId)
    const wolves = (ctx.roleMap.WEREWOLF ?? []).map((b) => (b.nick === 'Host' && hostSeat != null ? hostSeat : b.seat))
    for (let round = 2; round < 9; round++) {
      await completeNight(ctx, { wolfKillSeat: villagers[(round - 1) % villagers.length], guard: { mode: 'skip' } })
      if ((await waitForPhaseIn(ctx.hostPage, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'], 60_000)) === 'GAME_OVER') break
      const s = await fetchGameState(ctx.hostPage, ctx.gameId)
      const aliveSeats = new Set((s?.players as any[]).filter((p) => p.isAlive).map((p) => p.seatIndex))
      const target = wolves.find((w) => aliveSeats.has(w)) ?? -1
      await completeDay(ctx, testInfo, { targetSeat: target, label: `d${round}` })
      if ((await waitForPhaseIn(ctx.hostPage, ctx.gameId, ['NIGHT', 'GAME_OVER'])) === 'GAME_OVER') break
    }
    const s: any = await fetchGameState(ctx.hostPage, ctx.gameId)
    expect(s.phase).toBe('GAME_OVER')
    const aliveRoles = (s.players as any[]).filter((p) => p.isAlive).map((p) => p.role)
    console.warn(`[table-15p] winner=${s.winner} alive=${JSON.stringify(aliveRoles)}`)
    const wolvesLeft = aliveRoles.filter((r) => r === 'WEREWOLF').length
    const villLeft = aliveRoles.filter((r) => r === 'VILLAGER').length
    const godsLeft = aliveRoles.filter((r) => !['WEREWOLF', 'VILLAGER'].includes(r)).length
    if (wolvesLeft === 0) expect(s.winner).toBe('VILLAGER')
    else {
      expect(s.winner, 'wolves left alive: the wolves won').toBe('WEREWOLF')
      expect(villLeft === 0 || godsLeft === 0, 'wolves win only by 屠邊').toBe(true)
    }
    await ctx.hostPage.waitForURL(/\/result\//, { timeout: 30_000 })
    await expect(ctx.hostPage.getByTestId('result-wrap')).toHaveAttribute('data-winner', s.winner)
    for (const p of s.players as any[]) await expect(ctx.hostPage.getByTestId(`role-reveal-${p.seatIndex}`)).toBeVisible()
  })
})
