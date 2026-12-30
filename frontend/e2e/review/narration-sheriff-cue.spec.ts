/**
 * The day-1 morning cue on a sheriff board (release review suite).
 * N1 → SHERIFF_ELECTION carries rooster + day_time (delayed); SHERIFF_ELECTION → DAY_DISCUSSION
 * must not repeat it; D1 vote → N2 → DAY_DISCUSSION carries it again. Host playback is recorded.
 * Not a duplicate of flow-5night-hardmode: that spec counts the broadcast; this one counts what the
 * host page plays (the only playback check on a sheriff board).
 */
import { expect, type Page, test } from '@playwright/test'
import * as fs from 'fs'
import { setupGame } from '../real/helpers/multi-browser'
import { completeDay, completeNight, runSheriffElection } from '../real/helpers/flow-drivers'
import { waitForCondition, waitForPhaseIn } from '../real/helpers/state-polling'
import { hostStartsNight, waitForDayDiscussionAfterSheriff, waitForSheriffOrDayDiscussion } from '../real/helpers/night-driver'
import { cleanupRoomData } from '../real/helpers/test-support'
import { STATE_DIR } from '../real/helpers/e2e-env'

test('sheriff board: morning cue once per dawn', async ({ browser }, testInfo) => {
  test.setTimeout(600_000)
  const starts: string[] = []
  const log: string[] = []
  let hostPage: Page | undefined
  const ctx = await setupGame(browser, {
    totalPlayers: 9,
    hasSheriff: true,
    roles: ['WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'],
    browserRoles: ['VILLAGER'],
    onPage: (label, p) => {
      if (label !== 'HOST') return
      hostPage = p
      p.on('console', (m) => {
        const t = m.text()
        if (t.includes('[AudioService]') || t.includes('[useAudioService]') || t.includes('[stomp] received AudioSequence')) log.push(`${Date.now()} ${t}`)
        const s = t.match(/Starting playback: ([^\s]+\.mp3)/)
        if (s) starts.push(s[1])
      })
    },
  })
  const marks: Record<string, number> = {}
  try {
    const page = hostPage ?? ctx.hostPage
    const vill = [...(ctx.roleMap.VILLAGER ?? []), ...(ctx.roleMap.SEER ?? []), ...(ctx.roleMap.GUARD ?? [])].filter((v) => v.nick !== 'Host')
    const wolves = (ctx.roleMap.WEREWOLF ?? []).filter((v) => v.nick !== 'Host')
    await hostStartsNight(ctx)
    await completeNight(ctx, { wolfKillSeat: vill[0].seat, witch: { mode: 'pass' }, guard: { mode: 'protect', targetSeat: vill[1].seat }, seerCheckSeat: vill[1].seat })
    await waitForSheriffOrDayDiscussion(ctx, 60_000)
    marks.sheriffStart = starts.length
    await runSheriffElection(ctx, [vill[1].nick, vill[2].nick])
    await waitForDayDiscussionAfterSheriff(ctx)
    marks.dayStart = starts.length
    await completeDay(ctx, testInfo, { targetSeat: wolves[0].seat, label: 'd1' })
    marks.n2Start = starts.length
    await completeNight(ctx, { wolfKillSeat: vill[2].seat, witch: { mode: 'pass' }, guard: { mode: 'protect', targetSeat: vill[3].seat }, seerCheckSeat: vill[3].seat })
    await waitForPhaseIn(page, ctx.gameId, ['DAY_DISCUSSION', 'GAME_OVER'], 120_000)
    await waitForCondition(async () => page.evaluate(() => {
      const s = (window as unknown as { __audioService?: { audioQueue: unknown[]; isPlayingQueue: boolean } }).__audioService
      return !!s && s.audioQueue.length === 0 && !s.isPlayingQueue
    }), 'host queue drained', 120_000)
    const count = (f: string) => starts.filter((x) => x === f).length
    const out = { gameId: ctx.gameId, hostRole: ctx.hostRole, marks, starts, rooster: count('rooster_crowing.mp3'), dayTime: count('day_time.mp3') }
    fs.writeFileSync(`${STATE_DIR}/sheriff-${ctx.gameId}.json`, JSON.stringify(out, null, 2))
    fs.writeFileSync(`${STATE_DIR}/sheriff-${ctx.gameId}-hostconsole.log`, log.join('\n'))
    console.warn(`[narration] sheriff report ${JSON.stringify(out)}`)
    // Per dawn, not only in total: a cue missing at dawn 1 and repeated at sheriff → day 1 also
    // totals 2. The host plays a queue that runs behind the test, so split the played sequence
    // at each night's first cue (not at test marks): every night + dawn has the cue once.
    const nights: string[][] = []
    for (const f of starts) {
      if (f === 'goes_dark_close_eyes.mp3') nights.push([])
      nights.at(-1)?.push(f)
    }
    expect.soft(nights.length, 'host played 2 nights').toBe(2)
    nights.forEach((cues, i) => {
      for (const f of ['rooster_crowing.mp3', 'day_time.mp3']) {
        expect.soft(cues.filter((x) => x === f).length, `${f} once after night ${i + 1}`).toBe(1)
      }
    })
  } finally {
    await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
    await ctx.cleanup()
  }
})
