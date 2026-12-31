/**
 * A 6-player table (the smallest the UI allows), one page per player, sheriff on (HOST_DRAW).
 * Every day action through the DOM, from the player whose job it is.
 * Nights via the API night driver. After every step: every page shows the backend phase
 * (stuck check). One sheriff speech and one PK speech run out (75 s).
 * Not here (other specs cover it): the RANDOM speech order (sheriff/flow specs),
 * 再來一局 → lobby (mocked result.spec.ts).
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
  daySpeechesDom,
  idAt,
  inSync,
  openTable,
  revealDayDom,
  runSpeechTurns,
  sheriffSignupDom,
  sheriffSpeechesDom,
  sheriffVoteDom,
  st,
  startVoteDom,
  voteRoundDom,
  waitState,
} from './helpers/table'

const ROLE_ZH: Record<string, string> = {
  WEREWOLF: '狼人',
  SEER: '預言家',
  WITCH: '女巫',
  HUNTER: '獵人',
  VILLAGER: '村民',
}

test.describe('6p table (HOST_DRAW)', () => {
  let ctx: GameContext
  let t: Table
  const seatsOf = (role: RoleName) => (ctx.roleMap[role] ?? []).map((b) => b.seat)
  const roleAt = (seat: number): string =>
    Object.entries(ctx.roleMap).find(([, bots]) => bots?.some((b) => b.seat === seat))?.[0] ?? '?'

  test.describe.configure({ mode: 'serial' })
  test.setTimeout(900_000)

  test.beforeAll(async ({ browser }, testInfo) => {
    testInfo.setTimeout(240_000)
    ctx = await setupGame(browser, {
      totalPlayers: 6,
      hasSheriff: true,
      sheriffSpeechOrder: 'HOST_DRAW',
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

  test('N1 + sheriff election through the DOM', async () => {
    await inSync(t, 'role reveal')
    await hostStartsNight(ctx)
    await inSync(t, 'night 1 start')
    // 6p has one villager: killing it ends the game at dawn (屠邊). Kill the witch instead.
    await completeNight(ctx, { wolfKillSeat: seatsOf('WITCH')[0], witch: { mode: 'pass' } })
    await waitState(t, (x) => x.phase === 'SHERIFF_ELECTION', 'sheriff election')
    await inSync(t, 'sheriff signup')
    const seer = seatsOf('SEER')[0]
    const wolf = seatsOf('WEREWOLF')[0]
    await sheriffSignupDom(t, [seer, wolf])
    await waitState(t, (x) => x.sheriffElection?.subPhase === 'SPEECH', 'sheriff SPEECH')
    await inSync(t, 'sheriff speech')
    await sheriffSpeechesDom(t, { letExpire: true, hostDraw: true })
    await inSync(t, 'sheriff voting')
    await sheriffVoteDom(t, seer)
    const s = await inSync(t, 'sheriff result')
    expect(s.sheriffElection?.subPhase).toBe('RESULT')
    await t.ctx.hostPage.getByTestId('sheriff-end-result').click()
    await waitState(t, (x) => x.phase === 'DAY_DISCUSSION', 'day 1')
    await inSync(t, 'day1 hidden')
  })

  test('D1: double-tap reveal, speeches (pause/resume), tie → PK (expiry) → second tie → night', async () => {
    await revealDayDom(t, { doubleTap: true })
    let s = await inSync(t, 'day1 revealed')
    expect(alive(s).length).toBe(5)
    await daySpeechesDom(t, { pauseIdx: 0 })
    s = await inSync(t, 'day1 speeches done')
    expect(s.speech?.status).toBe('DONE')
    await startVoteDom(t, { doubleTap: true })
    await inSync(t, 'vote open')

    const [w1, w2] = seatsOf('WEREWOLF')
    const hunter = seatsOf('HUNTER')[0]
    const witch = seatsOf('VILLAGER')[0] // the witch died on N1
    // A = w2, B = hunter: hunter→A, w2→B, everyone else (incl. sheriff) abstains → 1:1
    s = await voteRoundDom(t, { [hunter]: w2, [w2]: hunter }, { doubleTapReveal: true })
    expect(s.votingPhase?.subPhase).toBe('PK_SPEECH')
    await inSync(t, 'pk speech')
    await runSpeechTurns(t, 'PK', { expireIdx: 1 })
    s = await waitState(t, (x) => x.votingPhase?.subPhase === 'RE_VOTING', 're-vote open')
    await inSync(t, 're-vote')
    // Second tie: w1→w2, witch→hunter, sheriff abstains
    s = await voteRoundDom(t, { [w1]: w2, [witch]: hunter })
    s = await waitState(t, (x) => x.phase === 'NIGHT', 'second tie → night')
    await inSync(t, 'night 2 start')
    expect(alive(s).length).toBe(5)
  })

  test('play on until GAME_OVER, all through the DOM', async () => {
    let s: S = await st(t)
    let daysVoted = 0
    for (let day = 2; day < 8 && s.phase !== 'GAME_OVER'; day++) {
      // Night: the wolves kill a player whose death does not end the game (not the last
      // villager or the last god) while one is left, so each day's DOM steps run.
      const wolves = new Set(seatsOf('WEREWOLF'))
      const good = alive(s)
        .map((p) => p.seatIndex)
        .filter((x) => !wolves.has(x))
      const isVill = (x: number) => roleAt(x) === 'VILLAGER'
      const lastOfSide = (x: number) => good.filter((y) => isVill(y) === isVill(x)).length === 1
      const victim = good.find((x) => !lastOfSide(x)) ?? good[0]!
      const hunterAliveBefore = alive(s).some((p) => p.seatIndex === seatsOf('HUNTER')[0])
      console.warn(`[table] night ${day}: kill seat ${victim} (${roleAt(victim)})`)
      await completeNight(ctx, { wolfKillSeat: victim, witch: { mode: 'pass' } })
      s = await waitState(t, (x) => x.phase !== 'NIGHT', `night ${day} over`, 60_000)
      await inSync(t, `day ${day} hidden`)
      if (s.phase === 'GAME_OVER') break
      s = await revealDayDom(t)
      await inSync(t, `day ${day} revealed`)
      if (s.phase === 'GAME_OVER') break
      // Night-killed sheriff: badge to the first living player
      if (s.dayPhase?.subPhase === 'BADGE_HANDOVER') {
        const sp = t.pages.get(s.sheriffUserId)!
        const to = alive(s).find((p) => p.userId !== s.sheriffUserId)!
        await sp.getByTestId(`day-slot-${to.seatIndex}`).click()
        await sp.getByTestId('day-badge-pass').click()
        s = await waitState(t, (x) => x.dayPhase?.subPhase === 'RESULT_REVEALED', 'badge passed')
        await inSync(t, `day ${day} badge passed`)
      }
      // Night-killed hunter shoots a wolf through the DOM (the witch never poisons here)
      const hunterId = idAt(s, seatsOf('HUNTER')[0])
      const hp = t.pages.get(hunterId)!
      if (hunterAliveBefore && !s.players.find((p: S) => p.userId === hunterId)?.isAlive) {
        await expect(hp.getByTestId('day-hunter-night-shoot')).toBeVisible({ timeout: 10_000 })
        const target = alive(s).find((p) => wolves.has(p.seatIndex))!
        await hp.getByTestId(`day-slot-${target.seatIndex}`).click()
        await hp.getByTestId('day-hunter-night-shoot').click()
        s = await waitState(
          t,
          (x) =>
            x.phase === 'GAME_OVER' ||
            !x.players.find((p: S) => p.seatIndex === target.seatIndex)?.isAlive,
          'hunter shot',
        )
        await inSync(t, `day ${day} hunter shot`)
        if (s.phase === 'GAME_OVER') break
      }
      await daySpeechesDom(t)
      await startVoteDom(t)
      // Everyone votes the first living wolf
      s = await st(t)
      const wolf = alive(s).find((p) => wolves.has(p.seatIndex))!
      const votes = Object.fromEntries(
        alive(s).map((p) => [p.seatIndex, p.seatIndex === wolf.seatIndex ? null : wolf.seatIndex]),
      )
      s = await voteRoundDom(t, votes)
      daysVoted++
      await inSync(t, `day ${day} tally`)
      if (s.phase === 'GAME_OVER') break
      if (s.votingPhase?.subPhase === 'BADGE_HANDOVER') {
        const sp = t.pages.get(s.sheriffUserId)!
        await sp.getByTestId('badge-destroy').click()
        s = await waitState(
          t,
          (x) => x.votingPhase?.subPhase !== 'BADGE_HANDOVER',
          'badge destroyed',
        )
      }
      s = await continueToNightDom(t, { doubleTap: true })
      await inSync(t, `night ${day + 1} start`)
    }
    expect(s.phase).toBe('GAME_OVER')
    expect(daysVoted, 'at least one more day was played to its vote').toBeGreaterThan(0)
  })

  test('result page: right winner and every role on every page', async () => {
    const s = await st(t)
    expect(s.phase).toBe('GAME_OVER')
    await inSync(t, 'game over')
    for (const [, page] of t.pages) {
      await expect(page.getByTestId('result-wrap')).toHaveAttribute('data-winner', s.winner, {
        timeout: 15_000,
      })
      for (const p of s.players as S[]) {
        const card = page.getByTestId(`role-reveal-${p.seatIndex}`)
        await expect(card).toBeVisible()
        // The dealt role (roles.sh), by its zh name (role.* in zh.ts); '?' = missing role.
        await expect(card.getByTestId('role-reveal-name')).toHaveText(
          ROLE_ZH[roleAt(p.seatIndex)] ?? `no name for ${roleAt(p.seatIndex)}`,
        )
      }
    }
    console.warn(`[table] winner=${s.winner}`)
  })
})
