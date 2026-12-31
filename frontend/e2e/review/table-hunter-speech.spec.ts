/**
 * The night-killed hunter takes their private shot in the middle of the day speeches
 * (a real table: the hunter thinks while others talk).
 * speaker → shoots the player who is speaking now.
 * sheriff → shoots the sheriff (badge handover inside the speeches).
 * The game must keep moving: next speaker, all pages in step, vote opens, night starts.
 */
import { expect, test } from '@playwright/test'
import { type GameContext, setupGame } from '../real/helpers/multi-browser'
import { type RoleName } from '../real/helpers/shell-runner'
import { hostStartsNight } from '../real/helpers/night-driver'
import { completeNight } from '../real/helpers/flow-drivers'
import {
  type S,
  type Table,
  alive,
  closeTable,
  continueToNightDom,
  idAt,
  inSync,
  openTable,
  revealDayDom,
  runSpeechTurns,
  seatOf,
  sheriffSignupDom,
  sheriffSpeechesDom,
  sheriffVoteDom,
  startVoteDom,
  voteRoundDom,
  waitState,
} from './helpers/table'

for (const MODE of ['speaker', 'sheriff'] as const) {
  test.describe(`hunter shoots mid-speech (${MODE})`, () => {
    let ctx: GameContext
    let t: Table
    const seatsOf = (role: RoleName) => (ctx.roleMap[role] ?? []).map((b) => b.seat)

    test.describe.configure({ mode: 'serial' })
    test.setTimeout(400_000)
    test.beforeAll(async ({ browser }, testInfo) => {
      testInfo.setTimeout(240_000)
      ctx = await setupGame(browser, {
        totalPlayers: 6,
        hasSheriff: true,
        roles: ['WEREWOLF', 'SEER', 'WITCH', 'HUNTER'] as RoleName[],
        browserRoles: [] as RoleName[],
      })
      t = await openTable(browser, ctx)
      console.warn(
        `[table] roles ${JSON.stringify(Object.fromEntries(Object.entries(ctx.roleMap).map(([r, b]) => [r, b?.map((x) => x.seat)])))}`,
      )
    })
    test.afterAll(async () => {
      await closeTable(t)
      await ctx?.cleanup()
    })

    test('shot during speeches', async () => {
      await hostStartsNight(ctx)
      const hunter = seatsOf('HUNTER')[0]
      const seer = seatsOf('SEER')[0]
      await completeNight(ctx, { wolfKillSeat: hunter, witch: { mode: 'pass' } })
      await waitState(t, (x) => x.phase === 'SHERIFF_ELECTION', 'sheriff', 60_000)
      await sheriffSignupDom(t, [seer, seatsOf('WEREWOLF')[0]])
      await sheriffSpeechesDom(t)
      await sheriffVoteDom(t, seer)
      await ctx.hostPage.getByTestId('sheriff-end-result').click()
      await waitState(t, (x) => x.phase === 'DAY_DISCUSSION', 'day 1')
      let s = await revealDayDom(t)
      await inSync(t, 'revealed')
      const hp = t.pages.get(idAt(s, hunter))!
      await expect(hp.getByTestId('day-hunter-night-shoot')).toBeVisible({ timeout: 10_000 })

      // the sheriff sets the order; the first speaker starts.
      // Shooting the last villager ends the game (屠邊) before the next speaker: never put them first.
      const villagers = seatsOf('VILLAGER')
      const notLast = villagers.length === 1 ? `:not([data-testid="day-slot-${villagers[0]}"])` : ''
      const sp = t.pages.get(s.sheriffUserId)!
      await sp
        .locator(`[data-testid^="day-slot-"][data-pickable]${notLast}`)
        .first()
        .click({ timeout: 10_000 })
      await sp.getByTestId('day-order-confirm').click()
      s = await waitState(t, (x) => x.speech?.status === 'WAITING', 'order set')
      const speaker = s.speech.currentSpeakerId as string
      await t.pages.get(speaker)!.locator('[data-testid^="speech-start-"]').first().click()
      await expect(ctx.hostPage.getByTestId('speech-card')).toHaveAttribute(
        'data-status',
        'RUNNING',
        { timeout: 10_000 },
      )

      const targetId = MODE === 'sheriff' ? s.sheriffUserId : speaker
      const targetSeat = seatOf(s, targetId)
      console.warn(
        `[table] hunter seat ${hunter} shoots seat ${targetSeat} (${MODE}); speaker seat ${seatOf(s, speaker)}`,
      )
      await hp.getByTestId(`day-slot-${targetSeat}`).click()
      await hp.getByTestId('day-hunter-night-shoot').click()
      s = await waitState(
        t,
        (x) => x.phase === 'GAME_OVER' || !x.players.find((p: S) => p.userId === targetId)?.isAlive,
        'shot landed',
      )
      s = await inSync(t, 'after shot')
      console.warn(
        `[table] after shot: sub=${s.dayPhase?.subPhase} speech=${JSON.stringify(s.speech && { status: s.speech.status, cur: s.speech.currentSpeakerId && seatOf(s, s.speech.currentSpeakerId), order: s.speech.order?.map((o: S) => `${o.seatIndex}${o.out ? 'x' : ''}`) })} timer=${JSON.stringify(s.timer ?? s.hostTimer ?? null)}`,
      )
      expect(s.phase, 'the shot must not end the game: the speeches must go on').not.toBe(
        'GAME_OVER',
      )
      // The sheriff speaks last, so only the sheriff case shoots the badge holder.
      expect(
        s.dayPhase?.subPhase === 'BADGE_HANDOVER',
        'badge handover opens when the sheriff is shot',
      ).toBe(MODE === 'sheriff')

      if (s.dayPhase?.subPhase === 'BADGE_HANDOVER') {
        const dying = t.pages.get(targetId)!
        const heir = alive(s)[0]
        await dying.getByTestId(`day-slot-${heir.seatIndex}`).click()
        await dying.getByTestId('day-badge-pass').click()
        s = await waitState(t, (x) => x.dayPhase?.subPhase === 'RESULT_REVEALED', 'badge passed')
        s = await inSync(t, 'after badge')
        console.warn(
          `[table] after badge: speech=${JSON.stringify(s.speech && { status: s.speech.status, cur: s.speech.currentSpeakerId && seatOf(s, s.speech.currentSpeakerId), order: s.speech.order?.map((o: S) => `${o.seatIndex}${o.out ? 'x' : ''}`) })}`,
        )
      }
      if (MODE === 'speaker') {
        expect(s.speech?.currentSpeakerId, 'the shot speaker no longer holds the turn').not.toBe(
          speaker,
        )
      }
      // whoever holds the turn now must be able to go on
      await runSpeechTurns(t, 'DAY')
      s = await inSync(t, 'speeches done')
      expect(s.speech?.status).toBe('DONE')
      await startVoteDom(t)
      s = await voteRoundDom(t, {}) // all abstain → re-vote open to all
      await inSync(t, 'tally')
      if (s.votingPhase?.subPhase === 'RE_VOTING') s = await voteRoundDom(t, {}) // all abstain again → night
      if (s.phase === 'DAY_VOTING') await continueToNightDom(t)
      await inSync(t, 'night 2')
    })
  })
}
