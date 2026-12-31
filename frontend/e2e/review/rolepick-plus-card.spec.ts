/**
 * A 点将卡 together with a first-night card on the same player (WOLF + 首夜免查).
 * One whole game; both cards settle, nothing is stuck.
 */
import { expect, test, type Page } from '@playwright/test'
import { setupGame } from '../real/helpers/multi-browser'
import { type RoleName } from '../real/helpers/shell-runner'
import { completeDay } from '../real/helpers/flow-drivers'
import { driveMinimalNight1ViaDom } from '../real/helpers/night-driver'
import { fetchGameState, waitForCondition } from '../real/helpers/state-polling'
import { readBackendLogLineCount, readBackendLogSince } from '../real/helpers/backend-log'
import { findNightOrderViolations } from '../real/helpers/audio-manifest'
import { cleanupRoomData } from '../real/helpers/test-support'
import { buyInRoom } from './helpers/cards'

async function get(page: Page, path: string): Promise<any> {
  return page.evaluate(async (p) => {
    const r = await fetch(`/api${p}`, { headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` } })
    return r.ok ? r.json() : { __status: r.status }
  }, path)
}
async function topPhase(page: Page, gameId: string, phases: string[], ms = 60_000) {
  let last: string | null = null
  await waitForCondition(async () => {
    last = (await fetchGameState(page, gameId))?.phase ?? null
    return last !== null && phases.includes(last)
  }, `phase in ${phases}`, ms, 300).catch(() => {})
  return last
}

test('点将卡 WOLF + 首夜免查 on the host, whole game', async ({ browser }, testInfo) => {
  test.setTimeout(300_000)
  const logStart = readBackendLogLineCount()
  let before = NaN
  const ctx = await setupGame(browser, {
    totalPlayers: 6,
    hasSheriff: false,
    roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'] as RoleName[],
    browserRoles: ['WEREWOLF', 'SEER', 'WITCH'] as RoleName[],
    hostRolePick: 'WOLF',
    credits: 100,
    hostPerkChoice: { night: null, check: true },
    afterGrant: async (p) => {
      before = (await get(p, '/wallet')).balance
      // Waits for the count to go up by one: the host may already own a 免查 from an earlier spec.
      await buyInRoom(p, 'NIGHT1_CHECK_IMMUNITY')
    },
  })
  try {
    const host = ctx.hostPage
    const s = await fetchGameState(host, ctx.gameId)
    const live = ((await get(host, `/perks/my?gameId=${ctx.gameId}`)) as any[]).map((p) => [p.perkCode, p.status])
    console.log(`[rolepick-plus-card] game=${ctx.gameId} role=${s?.myRole} pick=${JSON.stringify(s?.myRolePick)} perks=${JSON.stringify(live)} wallet before=${before} now=${(await get(host, '/wallet')).balance}`)
    expect(s?.myRole).toBe('WEREWOLF')
    const seer = ctx.roleMap.SEER![0]!
    const witch = ctx.roleMap.WITCH![0]!
    const hostSeat = ctx.roleMap.WEREWOLF!.find((b) => b.nick === 'Host')!.seat
    await driveMinimalNight1ViaDom(ctx, { wolfTargetSeat: seer.seat, seerCheckSeat: hostSeat })
    expect(await topPhase(host, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'])).toBe('DAY_DISCUSSION')
    await completeDay(ctx, testInfo, { targetSeat: witch.seat, label: 's8-d1' })
    expect(await topPhase(host, ctx.gameId, ['GAME_OVER'])).toBe('GAME_OVER')
    const end = ((await get(host, `/perks/my?gameId=${ctx.gameId}`)) as any[]).map((p) => [p.perkCode, p.status, p.pricePaid])
    const w = (await get(host, '/wallet')).balance
    const st = await fetchGameState(host, ctx.gameId)
    console.log(`[rolepick-plus-card] end winner=${st?.winner} perks=${JSON.stringify(end)} wallet=${w} earned=${st?.settlement?.myEarned}`)
    const lines = readBackendLogSince(logStart).filter((l) => l.includes(`game=${ctx.gameId}`) && /SEER|check|perk/i.test(l))
    console.log(`[rolepick-plus-card] seer/perk log:\n${lines.slice(0, 12).map((l) => l.slice(90, 330)).join('\n')}`)
    expect(end.find((r) => r[0] === 'ROLE_PICK_WOLF')?.[1]).toBe('CONSUMED')
    expect(end.find((r) => r[0] === 'NIGHT1_CHECK_IMMUNITY')?.[1]).toBe('CONSUMED')
    expect(w).toBe(before - 20 - 30 + (st?.settlement?.myEarned ?? 0))
    await host.waitForURL(/\/result\//, { timeout: 20_000 })
    await expect(host.getByTestId('result-perk')).toHaveCount(1, { timeout: 15_000 })
    console.log(`[rolepick-plus-card] result perk line: ${await host.getByTestId('result-perk').innerText()}`)
    expect(findNightOrderViolations(readBackendLogSince(logStart), ctx.gameId, 1, { guard: false })).toEqual([])
  } finally {
    await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
    await ctx.cleanup()
  }
})
