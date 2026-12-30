/**
 * Reload and "phone off" (context offline) in the middle of
 * every phase a real table goes through. After each: the page shows the backend phase,
 * the control that player needs is there, and the game still moves.
 */
import { expect, type Page, test } from '@playwright/test'
import { type GameContext, setupGame } from '../real/helpers/multi-browser'
import { type RoleName } from '../real/helpers/shell-runner'
import { hostStartsNight } from '../real/helpers/night-driver'
import { completeNight } from '../real/helpers/flow-drivers'
import { waitForNightSubPhase } from '../real/helpers/state-polling'
import { endSpeechViaDom } from '../real/helpers/speeches'
import {
  type S,
  type Table,
  alive,
  closeTable,
  continueToNightDom,
  idAt,
  inSync,
  openTable,
  pageAt,
  revealDayDom,
  runSpeechTurns,
  sheriffSignupDom,
  sheriffVoteDom,
  st,
  startVoteDom,
  voteRoundDom,
  waitState,
} from './helpers/table'

let ctx: GameContext
let t: Table
const seatsOf = (role: RoleName) => (ctx.roleMap[role] ?? []).map((b) => b.seat)

async function reload(page: Page, label: string) {
  await page.reload()
  await inSync(t, `after reload: ${label}`, 15_000)
}

/** Phone off: the context goes offline while [during] runs, then comes back. */
async function offlineDuring(page: Page, label: string, during: () => Promise<void>) {
  await page.context().setOffline(true)
  try {
    await during()
  } finally {
    await page.context().setOffline(false)
  }
  // a locked phone that comes back also fires visibilitychange
  await page.evaluate(() => {
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => 'hidden' })
    document.dispatchEvent(new Event('visibilitychange'))
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => 'visible' })
    document.dispatchEvent(new Event('visibilitychange'))
  })
  await inSync(t, `after offline: ${label}`, 20_000)
}

test.describe('table reload / reconnect mid-phase (6p, sheriff)', () => {
  test.describe.configure({ mode: 'serial' })
  test.setTimeout(600_000)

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

  test('role reveal + night 1', async () => {
    let s = await st(t)
    await reload(ctx.hostPage, 'host at ROLE_REVEAL')
    await reload(pageAt(t, s, seatsOf('VILLAGER')[0]), 'villager at ROLE_REVEAL')
    await hostStartsNight(ctx)
    expect(await waitForNightSubPhase(ctx.hostPage, ctx.gameId, 'WEREWOLF_PICK', 20_000)).toBe(true)
    s = await st(t)
    const wolfPage = pageAt(t, s, seatsOf('WEREWOLF')[0])
    await reload(wolfPage, 'wolf on own turn')
    await expect(wolfPage.getByTestId('wolf-confirm-kill')).toBeVisible({ timeout: 10_000 })
    await reload(pageAt(t, s, seatsOf('VILLAGER')[0]), 'villager during wolf turn')
    // A player's phone is off while the night ends and the election opens. Not the host:
    // completeNight polls through the host page. (6p has one villager: killing it ends the
    // game, so the wolves kill the witch.)
    const offId = alive(s)
      .map((p: S) => p.userId)
      .find((u: string) => u !== t.hostId && u !== idAt(s, seatsOf('WITCH')[0]))!
    await offlineDuring(t.pages.get(offId)!, 'a player over night end', async () => {
      await completeNight(ctx, { wolfKillSeat: seatsOf('WITCH')[0], witch: { mode: 'pass' } })
      await waitState(t, (x) => x.phase === 'SHERIFF_ELECTION', 'sheriff election', 60_000)
    })
  })

  test('sheriff election with reloads', async () => {
    let s = await st(t)
    const seer = seatsOf('SEER')[0]
    const w2 = seatsOf('WEREWOLF')[1]
    await reload(pageAt(t, s, seer), 'seer at SIGNUP')
    await sheriffSignupDom(t, [seer, w2])
    s = await waitState(t, (x) => x.sheriffElection?.subPhase === 'SPEECH', 'SPEECH')
    await inSync(t, 'speech')
    // RANDOM order: the first speaker is already set
    for (let i = 0; i < 4; i++) {
      s = await st(t)
      if (s.sheriffElection?.subPhase !== 'SPEECH') break
      const speaker = s.sheriffElection.currentSpeakerId
      const sp = t.pages.get(speaker)!
      await sp.locator('[data-testid^="speech-start-"]').first().click()
      await expect(sp.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING', {
        timeout: 10_000,
      })
      await reload(sp, 'sheriff speaker while RUNNING')
      await expect(sp.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING', {
        timeout: 10_000,
      })
      await expect(sp.getByTestId('speech-pause')).toBeVisible()
      await reload(ctx.hostPage, 'host during sheriff speech')
      await endSpeechViaDom(ctx.hostPage)
      await waitState(
        t,
        (x) =>
          x.sheriffElection?.currentSpeakerId !== speaker ||
          x.sheriffElection?.subPhase !== 'SPEECH',
        'next sheriff speaker',
      )
    }
    await inSync(t, 'sheriff voting')
    await reload(pageAt(t, s, seatsOf('HUNTER')[0]), 'voter at sheriff VOTING')
    // w2 (a wolf) gets the badge: voting the sheriff out on day 1 then still leaves a god
    // and the villager, so night 2 can end in a day 2 (one villager on 6p: see night 2).
    await sheriffVoteDom(t, w2)
    await reload(ctx.hostPage, 'host at sheriff RESULT')
    await ctx.hostPage.getByTestId('sheriff-end-result').click()
    await waitState(t, (x) => x.phase === 'DAY_DISCUSSION', 'day')
    await inSync(t, 'day hidden')
  })

  test('day 1: reloads during order choice, speeches, vote, PK, re-vote, badge handover', async () => {
    let s = await revealDayDom(t)
    await inSync(t, 'revealed')
    const sheriffPage = t.pages.get(s.sheriffUserId)!
    expect(s.speech?.status).toBe('CHOOSING')
    await reload(sheriffPage, 'sheriff choosing the order')
    const pick = sheriffPage.locator('[data-testid^="day-slot-"][data-pickable]').first()
    await pick.click({ timeout: 10_000 })
    await sheriffPage.getByTestId('day-order-confirm').click()
    s = await waitState(t, (x) => x.speech?.status === 'WAITING', 'order set')
    // first speaker reloads before starting, then starts, host reloads while running
    const spId = s.speech.currentSpeakerId
    const sp = t.pages.get(spId)!
    await reload(sp, 'day speaker WAITING')
    await sp.locator('[data-testid^="speech-start-"]').first().click({ timeout: 10_000 })
    await expect(ctx.hostPage.getByTestId('speech-card')).toHaveAttribute(
      'data-status',
      'RUNNING',
      { timeout: 10_000 },
    )
    await reload(ctx.hostPage, 'host mid day speech')
    await expect(ctx.hostPage.getByTestId('speech-card')).toHaveAttribute(
      'data-status',
      'RUNNING',
      { timeout: 10_000 },
    )
    await endSpeechViaDom(ctx.hostPage)
    await waitState(t, (x) => x.speech?.currentSpeakerId !== spId, 'next speaker')
    await runSpeechTurns(t, 'DAY')
    await reload(ctx.hostPage, 'host after speeches done')
    await startVoteDom(t)
    await inSync(t, 'vote')

    const seer = seatsOf('SEER')[0]
    const [w1, w2] = seatsOf('WEREWOLF')
    const hunter = seatsOf('HUNTER')[0]
    const witch = seatsOf('VILLAGER')[0] // the witch died on N1
    // tie seer vs w2 (sheriff): hunter→seer, w1→w2; the rest abstain
    s = await voteRoundDom(t, { [hunter]: seer, [w1]: w2 })
    expect(s.votingPhase?.subPhase).toBe('PK_SPEECH')
    await inSync(t, 'pk')
    s = await st(t)
    const pk1 = t.pages.get(s.speech.currentSpeakerId)!
    await reload(pk1, 'PK speaker WAITING')
    await reload(pageAt(t, s, witch), 'non-PK voter during PK speech')
    await runSpeechTurns(t, 'PK')
    await waitState(t, (x) => x.votingPhase?.subPhase === 'RE_VOTING', 're-vote')
    await inSync(t, 're-vote')
    // witch votes w2, then reloads; w1 + hunter vote w2 too → w2 (sheriff) out
    s = await st(t)
    const wp = pageAt(t, s, witch)
    await wp.getByTestId(`seat-${w2}`).first().click()
    await wp.getByTestId('voting-vote').click()
    await expect(wp.getByTestId('voting-unvote')).toBeVisible({ timeout: 10_000 })
    await reload(wp, 'voter after re-vote')
    await expect(wp.getByTestId('voting-unvote')).toBeVisible({ timeout: 10_000 })
    await reload(ctx.hostPage, 'host during re-vote')
    s = await voteRoundDom(t, { [w1]: w2, [hunter]: w2 })
    expect(s.votingPhase?.subPhase).toBe('BADGE_HANDOVER')
    await inSync(t, 'badge handover (vote)')
    const dying = t.pages.get(idAt(s, w2))!
    await reload(dying, 'voted-out sheriff at BADGE_HANDOVER')
    await dying.getByTestId(`seat-${hunter}`).first().click()
    await dying.getByTestId('badge-pass').click()
    s = await waitState(t, (x) => x.votingPhase?.subPhase !== 'BADGE_HANDOVER', 'badge passed')
    await inSync(t, 'after badge')
    expect(s.sheriffUserId).toBe(idAt(s, hunter))
  })

  test('night 2 with the host phone off over the day boundary', async () => {
    let s = await continueToNightDom(t)
    await inSync(t, 'night 2')
    // Left: w1, seer, hunter (sheriff), the villager. Killing the seer leaves a god and the
    // villager, so the game goes on to day 2 (killing the villager or the last god ends it).
    const victim = seatsOf('SEER')[0]
    // The host's phone and one player's phone are off while the night ends.
    // Polls run on a third page meanwhile (completeNight polls through ctx.hostPage).
    const others = alive(s)
      .map((p: S) => p.userId)
      .filter((u: string) => u !== t.hostId)
    const offId = others[0]
    const pollPage = t.pages.get(others[1])!
    const realHost = ctx.hostPage
    await offlineDuring(t.pages.get(offId)!, 'player phone off over night 2 → day 2', async () => {
      await realHost.context().setOffline(true)
      ctx.hostPage = pollPage
      try {
        await completeNight(ctx, { wolfKillSeat: victim, witch: { mode: 'pass' } })
        await waitState(t, (x) => x.phase !== 'NIGHT', 'night 2 over', 60_000)
      } finally {
        ctx.hostPage = realHost
        await realHost.context().setOffline(false)
      }
      await realHost.evaluate(() => {
        Object.defineProperty(document, 'visibilityState', {
          configurable: true,
          get: () => 'hidden',
        })
        document.dispatchEvent(new Event('visibilitychange'))
        Object.defineProperty(document, 'visibilityState', {
          configurable: true,
          get: () => 'visible',
        })
        document.dispatchEvent(new Event('visibilitychange'))
      })
    })
    s = await st(t)
    expect(s.phase, 'night 2 ends in a day 2 (the game is not over)').toBe('DAY_DISCUSSION')
    await reload(ctx.hostPage, 'host at day 2 RESULT_HIDDEN')
    s = await revealDayDom(t)
    await inSync(t, 'day 2 revealed')
  })
})
