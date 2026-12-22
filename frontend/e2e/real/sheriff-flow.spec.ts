/**
 * Real-backend E2E: Sheriff election flow with multi-browser STOMP verification.
 *
 * Opens 4 browser contexts (host + wolf + seer + villager) and verifies
 * the sheriff election sub-game: signup → speech → vote → result.
 */
import {expect, type Page, test} from '@playwright/test'
import {type GameContext, setupGame} from './helpers/multi-browser'
import {actName, type BotInfo, type RoleName, sheriff} from './helpers/shell-runner'
import {verifyAllBrowsersPhase,} from './helpers/assertions'
import {attachCompositeOnFailure, captureSnapshot} from './helpers/composite-screenshot'
import {waitForCondition} from './helpers/state-polling'
import {advanceAllSheriffSpeeches, setSheriffSpeechOrderViaDom} from './helpers/flow-drivers'
import {driveMinimalNight1ViaDom} from './helpers/night-driver'

let ctx: GameContext

// Tests within this describe run serially (Playwright config workers:1) and
// share game state. Test 2 records which userIds entered the campaign so
// test 3 can drive every other alive player to pass. The SIGNUP state
// response deliberately hides other candidates' identities (2026-05-11),
// so we can't recover this from the state itself.
let test2CampaignerUserIds = new Set<string>()
// Nickname of the bot that signed up via DOM in test 2 — test 4 votes for
// this exact bot. Chosen at runtime as the first non-host browser-page
// role, so the host is structurally guaranteed not to become a candidate.
let test2BrowserCandidateNick: string | null = null

/** The sheriff vote status as a page receives it, in seats. */
async function readVoteStatus(page: Page, gameId: string) {
  return page.evaluate(async (id: string) => {
    const res = await fetch(`/api/game/${id}/state`, {
      headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` },
    })
    const s = await res.json()
    const seat = (uid: string): number =>
        s.players.find((p: { userId: string }) => p.userId === uid)?.seatIndex
    const e = s.sheriffElection
    return {
      hostSeat: seat(s.hostId),
      candidateSeats: (e.candidates as Array<{ userId: string; status: string }>)
          .filter((c) => c.status === 'RUNNING')
          .map((c) => seat(c.userId)),
      votedSeats: ((e.votedPlayerIds ?? []) as string[]).map(seat),
      voterCount: ((e.voterIds ?? []) as string[]).length,
      result: e.result ?? null,
    }
  }, gameId)
}

test.describe('Sheriff election — multi-browser STOMP verification', () => {
  // One game per describe: a later test needs the earlier ones, so a retry must
  // replay the group from its first test, not resume mid-game after beforeAll.
  test.describe.configure({ mode: 'serial' })

  test.setTimeout(180_000)

  test.beforeAll(async ({ browser }, testInfo) => {
    testInfo.setTimeout(120_000) // setup can take a while with shell scripts
    ctx = await setupGame(browser, {
      totalPlayers: 9,
      hasSheriff: true,
      // The room lets the host draw the first speaker (default is a random order).
      sheriffSpeechOrder: 'HOST_DRAW',
      // Variant B: each role's Night 1 action is DOM-driven from its own
      // browser context. driveMinimalNight1ViaDom drives WEREWOLF_PICK →
      // WITCH_ACT → SEER_PICK → SEER_RESULT → GUARD_PICK in order, so the
      // kit MUST include all four special roles; otherwise the missing
      // role's sub-phase never fires and the wait times out. Explicit
      // roles also bypass the default 9p kit which doesn't guarantee
      // GUARD presence.
      roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD'] as RoleName[],
      browserRoles: ['WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'] as RoleName[],
    })
  })

  test.afterAll(async () => {
    await ctx?.cleanup()
  })

  test.afterEach(async ({}, testInfo) => {
    if (testInfo.status === 'failed' && ctx?.pages) {
      await attachCompositeOnFailure(ctx.pages, testInfo)
    }
  })

  // ── Test 1: N1 + reveal → SHERIFF_ELECTION ────────────────────────────

  test('1. Day 1 morning — sheriff election opens at end-of-night (deferred kills)', async ({}, testInfo) => {
    // Variant B (correct order): setup leaves us in ROLE_REVEAL. Drive
    // Night 1 via DOM clicks on each role's browser. The backend
    // automatically opens SHERIFF_ELECTION at end-of-night when Day 1 +
    // hasSheriff + no sheriff yet — host does NOT click reveal yet
    // (kills are deferred until after the sheriff election so N1 victims
    // can still 上警 / use 擋刀 tactics).
    //
    // Wolves can target any non-host villager — even the seer's would-be
    // running mate works, because deferred kills mean no one is dead in
    // DB yet during sheriff signup.
    const villagerSeats = (ctx.roleMap.VILLAGER ?? [])
        .filter((b) => b.nick !== 'Host')
        .map((b) => b.seat)
    const wolfTargetSeat = villagerSeats[0]
    expect(
        wolfTargetSeat,
        'kit must include at least one non-host VILLAGER for the wolf to target',
    ).toBeDefined()

    // driveMinimalNight1ViaDom drives the 4 night sub-phases via DOM and
    // then waits for either SHERIFF_ELECTION/SIGNUP (Day 1 + hasSheriff)
    // or DAY_DISCUSSION/RESULT_HIDDEN (other days). Here we expect SHERIFF.
    await driveMinimalNight1ViaDom(ctx, { wolfTargetSeat: wolfTargetSeat! })

    // After the auto-transition, all browsers must be in SHERIFF_ELECTION.
    await verifyAllBrowsersPhase(ctx.pages, 'SHERIFF_ELECTION', 20_000)

    // Verify the signup sub-phase UI is shown on every browser.
    for (const [, page] of Array.from(ctx.pages.entries())) {
      await expect(page.locator('.sheriff-wrap')).toBeVisible({ timeout: 10_000 })
    }

    await captureSnapshot(ctx.pages, testInfo, 'sheriff-01-signup')
  })

  // ── Test 2: Players sign up, button changes ────────────────────────────

  test('2. Sheriff signup — browser player signs up, button changes', async ({}, testInfo) => {
    // Strong contract — three things this test exercises that no other
    // sheriff-flow test does:
    //   (a) A non-host player's browser shows `sheriff-run` while in SIGNUP.
    //   (b) Clicking it round-trips through STOMP and the same browser
    //       sees `sheriff-withdraw` (proves signup registered + state
    //       broadcast back to the originating browser).
    //   (c) Bot campaigns submitted via the REST script appear in the
    //       decision counter (cross-browser STOMP fan-out).
    //
    // Earlier versions wrapped (b) in `if (await runBtn.isVisible())` and
    // (c) in `try { ... } catch {}`, so the test passed silently even when
    // the signup feature was completely broken. Same anti-pattern as
    // `test.skip()` — replaced with positive assertions.
    //
    // The browser used for DOM signup MUST be non-host. Earlier this test
    // hardcoded `ctx.pages.get('SEER')`, but setupGame maps host's role to
    // hostPage (multi-browser.ts:469-470) — so when the random role
    // assignment puts the host into SEER, the seer-browser click became a
    // host signup, leaving the host in the candidate list. Tests 4-5 then
    // failed because `sheriff-abstain` is replaced by a disabled
    // "Candidates can't vote" button for candidates (SheriffElection.vue
    // :286-305). Picking the first browser-page role that is not the
    // host's role guarantees a bot's browser and removes that edge case
    // entirely.
    const candidateRole = (['SEER', 'WITCH', 'GUARD', 'WEREWOLF', 'VILLAGER'] as const).find(
        (r) => r !== ctx.hostRole && ctx.pages.has(r),
    )
    if (!candidateRole) {
      throw new Error(
          `No non-host browser available for DOM signup. ` +
          `hostRole=${ctx.hostRole}, pages=${Array.from(ctx.pages.keys()).join(',')}`,
      )
    }
    const candidatePage = ctx.pages.get(candidateRole)!
    const candidateBot = (ctx.roleMap[candidateRole] ?? []).find((b) => b.nick !== 'Host')
    if (!candidateBot) {
      throw new Error(
          `roleMap[${candidateRole}] has no non-host bot — host pinning is wrong`,
      )
    }
    test2BrowserCandidateNick = candidateBot.nick

    // Wait for SHERIFF_ELECTION/SIGNUP — only sub-phase where `sheriff-run`
    // renders. Backend may take a moment after role-reveal-end to enter it.
    await waitForCondition(
        async () => {
          const state = await candidatePage.evaluate(async (id: string) => {
            const token = localStorage.getItem('jwt')
            const res = await fetch(`/api/game/${id}/state`, {
              headers: { Authorization: `Bearer ${token}` },
            })
            return res.ok ? res.json() : null
          }, ctx.gameId)
          return state?.sheriffElection?.subPhase === 'SIGNUP'
        },
        'sheriffElection.subPhase to reach SIGNUP',
        15_000,
    )

    // (a) sheriff-run must render. If it doesn't, that's a regression in
    //     SheriffElection.vue's signup template (or an aliveness bug).
    const runBtn = candidatePage.getByTestId('sheriff-run')
    await expect(runBtn).toBeVisible({ timeout: 10_000 })

    // (b) Click → button toggles to "Withdraw" (signup confirmed).
    await runBtn.click()
    await expect(candidatePage.getByTestId('sheriff-withdraw')).toBeVisible({
      timeout: 10_000,
    })

    // (c) Drive 3 bot campaigns via script and assert the decision counter
    //     reflects them. 1 self-signup + 3 bots = 4 decisions. Filter Host
    //     out of the bot list (we never want host in the candidate set —
    //     see test 4's host-abstain step). Also filter the bot we just
    //     signed up via DOM (no duplicate signup).
    const wolfBots = ctx.roleMap.WEREWOLF ?? []
    const villagerBots = ctx.roleMap.VILLAGER ?? []
    const campaigners = [...wolfBots.slice(0, 1), ...villagerBots.slice(0, 2)].filter(
        (b) => b.nick !== 'Host' && b.userId !== candidateBot.userId,
    )
    expect(campaigners.length, 'need at least one non-host bot to campaign').toBeGreaterThan(0)
    for (const bot of campaigners) {
      sheriff('campaign', { player: actName(bot), room: ctx.roomCode })
    }

    // 2026-05-11 behaviour: SIGNUP no longer renders per-candidate rows
    // (identities are hidden). The observable signal that the bot fan-out
    // landed is the decision-progress counter on the candidate's UI: it must
    // reflect the count of decided alive players. The candidate signed up
    // via (b) above, so the expected `decided` is 1 + campaigners.length.
    await expect(candidatePage.getByTestId('sheriff-decision-progress')).toContainText(
        new RegExp(`${1 + campaigners.length}\\s*/`),
        { timeout: 10_000 },
    )

    // Speaking order is random (server-side shuffle) — the host has no toggle.
    await expect(ctx.hostPage.getByTestId('speech-order-desc')).toHaveCount(0)

    // Record campaigner userIds so test 3 can leave them alone when driving
    // remaining alive players to pass.
    test2CampaignerUserIds = new Set<string>([
      candidateBot.userId,
      ...campaigners.map((b) => b.userId),
    ])

    await captureSnapshot(ctx.pages, testInfo, 'sheriff-02-signup-done')
  })

  // Helper: read the sheriff election sub-phase from /api/game/{id}/state.
  // Returns null if the response shape is missing the field (e.g. the
  // election already wrapped). Used to gate every host-only action so the
  // backend isn't spammed with "Not in <X> sub-phase" rejections.
  const readSheriffSubPhase = async (page: Page, gameId: string): Promise<string | null> =>
      page.evaluate(async (id: string) => {
        const token = localStorage.getItem('jwt')
        const res = await fetch(`/api/game/${id}/state`, {
          headers: { Authorization: `Bearer ${token}` },
        })
        return res.ok ? ((await res.json())?.sheriffElection?.subPhase ?? null) : null
      }, gameId)

  // ── Test 3: Speeches — host advances, speaker shown ────────────────────

  test('3. Sheriff speeches — host advances, current speaker updates', async ({}, testInfo) => {
    // 2026-05-11: SIGNUP→SPEECH is now backend-auto-triggered when every
    // alive player has decided (signed up or passed). The host's manual
    // `sheriff-start-campaign` button is gone. Drive every remaining
    // undecided alive player to pass via sheriff.sh, using test 2's
    // recorded campaigner list as ground truth (the SIGNUP state response
    // hides other candidates' identities, so we can't recover the set from
    // a state poll).
    await waitForCondition(
        async () => (await readSheriffSubPhase(ctx.hostPage, ctx.gameId)) === 'SIGNUP',
        'sheriff election to reach SIGNUP before driving remaining passes',
        15_000,
    )
    expect(
        test2CampaignerUserIds.size,
        'test 2 must have populated test2CampaignerUserIds before test 3 runs',
    ).toBeGreaterThan(0)

    const hostUserId = await ctx.hostPage.evaluate(() => localStorage.getItem('userId'))
    const aliveIds = await ctx.hostPage.evaluate(async (id: string) => {
      const token = localStorage.getItem('jwt')
      const res = await fetch(`/api/game/${id}/state`, {
        headers: { Authorization: `Bearer ${token}` },
      })
      if (!res.ok) return [] as string[]
      const state = await res.json()
      return ((state?.players ?? []) as Array<{ isAlive: boolean; userId: string }>)
          .filter((p) => p.isAlive)
          .map((p) => p.userId)
    }, ctx.gameId)
    const allBots = Object.values(ctx.roleMap).flatMap((b) => b ?? [])
    for (const userId of aliveIds) {
      if (test2CampaignerUserIds.has(userId)) continue // campaigner — leave RUNNING
      const selector =
          userId === hostUserId ? 'HOST' : allBots.find((b) => b.userId === userId)?.nick
      if (!selector) continue
      try {
        sheriff('pass', { player: selector, room: ctx.roomCode })
      } catch (e) {
        // eslint-disable-next-line no-console
        console.warn(`[sheriff] pass ${selector} threw: ${(e as Error).message}`)
      }
    }

    // Backend auto-transitions SIGNUP → SPEECH once all alive players have decided.
    await waitForCondition(
        async () => (await readSheriffSubPhase(ctx.hostPage, ctx.gameId)) === 'SPEECH',
        'sheriff election to auto-transition to SPEECH after every alive player decides',
        15_000,
    )

    // Nobody speaks until the host draws a first speaker and picks a direction.
    const drawnSeat = await setSheriffSpeechOrderViaDom(ctx.hostPage, ctx.gameId, 'COUNTER_CLOCKWISE')
    expect(drawnSeat, 'host draws the first speaker (2+ campaigners)').not.toBeNull()

    // Read order + seats in one state fetch: every entry maps to a seated player,
    // the order starts at the drawn seat and goes down the seats, wrapping round.
    const { orderSeats } = await ctx.hostPage.evaluate(async (id: string) => {
      const token = localStorage.getItem('jwt')
      const res = await fetch(`/api/game/${id}/state`, {
        headers: { Authorization: `Bearer ${token}` },
      })
      const state = await res.json()
      const seatByUserId = new Map(
          ((state?.players ?? []) as Array<{ userId: string; seatIndex: number }>).map((p) => [
            p.userId,
            p.seatIndex,
          ]),
      )
      const order = (state?.sheriffElection?.speakingOrder ?? []) as string[]
      return { orderSeats: order.map((uid) => seatByUserId.get(uid) ?? -1) }
    }, ctx.gameId)
    expect(orderSeats.length, 'speaking order must not be empty').toBeGreaterThan(1)
    expect(orderSeats, 'no unmapped userIds in speaking order').not.toContain(-1)
    expect(new Set(orderSeats).size, 'no duplicate speakers').toBe(orderSeats.length)
    const down = [...orderSeats].sort((a, b) => b - a)
    const at = down.indexOf(drawnSeat as number)
    expect(orderSeats, 'counter-clockwise from the drawn seat').toEqual([
      ...down.slice(at),
      ...down.slice(0, at),
    ])

    // And the first current speaker shown must be the head of the order.
    const firstSpeakerSeat = await ctx.hostPage.evaluate(async (id: string) => {
      const token = localStorage.getItem('jwt')
      const res = await fetch(`/api/game/${id}/state`, {
        headers: { Authorization: `Bearer ${token}` },
      })
      const state = await res.json()
      const cur = state?.sheriffElection?.currentSpeakerId as string | undefined
      const players = (state?.players ?? []) as Array<{ userId: string; seatIndex: number }>
      return players.find((p) => p.userId === cur)?.seatIndex ?? -1
    }, ctx.gameId)
    expect(firstSpeakerSeat).toBe(orderSeats[0])

    // Verify all browsers show the speech UI.
    for (const [, page] of Array.from(ctx.pages.entries())) {
      await expect(page.locator('.sheriff-wrap')).toBeVisible({ timeout: 10_000 })
    }

    // Everyone sees the same speech card: the current speaker and the order strip.
    const firstSpeakerCard = ctx.hostPage.getByTestId('speech-current-speaker')
    await expect(firstSpeakerCard).toHaveAttribute('data-seat', String(orderSeats[0]))
    for (const [, page] of Array.from(ctx.pages.entries())) {
      await expect(page.getByTestId('speech-card')).toHaveAttribute('data-stage', 'SHERIFF')
      await expect(page.getByTestId('sheriff-advance-speech')).toHaveCount(0)
    }

    // The host ends every speech on the card (start, then force-end). The backend moves
    // to VOTING by itself after the last speaker — NOT a fixed iteration count.
    await advanceAllSheriffSpeeches(ctx.hostPage, ctx.gameId)

    // After all speeches, backend should be in VOTING. Assert it — if not,
    // the test fails loudly instead of silently leaving the phase wrong.
    await waitForCondition(
        async () => (await readSheriffSubPhase(ctx.hostPage, ctx.gameId)) === 'VOTING',
        'sheriff election to reach VOTING after last speaker',
        15_000,
    )

    await captureSnapshot(ctx.pages, testInfo, 'sheriff-03-speeches')
  })

  // ── Test 4: Voting + result ────────────────────────────────────────────

  test('4. Sheriff voting — bots vote, result revealed on all browsers', async ({}, testInfo) => {
    // Test 3 left us in VOTING. Assert that explicitly.
    await waitForCondition(
        async () => (await readSheriffSubPhase(ctx.hostPage, ctx.gameId)) === 'VOTING',
        'sheriff election VOTING sub-phase reached after test 3',
        15_000,
    )

    // All non-host non-candidate bots vote for the bot that signed up via
    // DOM in test 2 (recorded in test2BrowserCandidateNick). Candidates
    // can't vote for themselves (SheriffService.kt:385), so they abstain
    // instead.
    const targetNick = test2BrowserCandidateNick
    expect(
        targetNick,
        'test 2 must have recorded the DOM-signup candidate nick before test 4',
    ).toBeTruthy()
    sheriff('vote', { target: targetNick!, room: ctx.roomCode })
    sheriff('abstain', { player: targetNick!, room: ctx.roomCode })

    // Vote status for all: every page (the candidate's too) shows who has voted; only the host has not.
    const st = await readVoteStatus(ctx.hostPage, ctx.gameId)
    expect(st.votedSeats.length, 'every voter but the host has voted').toBe(st.voterCount - 1)
    const everyPage = [ctx.hostPage, ...ctx.pages.values()]
    const seatOn = (page: Page, seat: number) =>
        page.getByTestId('vote-status-grid').locator(`[data-seat="${seat}"]`)
    for (const page of everyPage) {
      await expect(seatOn(page, st.hostSeat)).toHaveClass(/slot-alive/)
      await expect(seatOn(page, st.candidateSeats[0]!)).toHaveClass(/slot-waiting/)
      await expect(seatOn(page, st.votedSeats[0]!)).toHaveClass(/slot-ready/)
      await expect(page.getByTestId('vote-count'))
          .toHaveText(new RegExp(`${st.voterCount - 1}\\s*/\\s*${st.voterCount}`))
    }

    // Host abstains via DOM so allVoted flips true (host is never a
    // candidate; sheriff.sh's bot fan-out doesn't include the host).
    const abstainBtn = ctx.hostPage.getByTestId('sheriff-abstain')
    await abstainBtn.waitFor({ state: 'visible', timeout: 10_000 })
    await abstainBtn.click()
    // An abstention looks exactly like a vote, and no page is sent a target before the reveal.
    for (const page of everyPage) await expect(seatOn(page, st.hostSeat)).toHaveClass(/slot-ready/)
    const seen = await readVoteStatus([...ctx.pages.values()][0]!, ctx.gameId)
    expect(seen.votedSeats).toContain(st.hostSeat)
    expect(seen.result, 'no tally before the reveal').toBeNull()

    // Host reveals result via DOM. Wait for the button to enable so we
    // never click before the backend's allVoted gate flips.
    const revealBtn = ctx.hostPage.getByTestId('sheriff-reveal-result')
    await revealBtn.waitFor({ state: 'visible', timeout: 10_000 })
    await expect(revealBtn).toBeEnabled({ timeout: 15_000 })
    await revealBtn.click()

    // Every voter backed one candidate: one leader → RESULT. (A tie would open round 2.)
    await waitForCondition(
        async () => (await readSheriffSubPhase(ctx.hostPage, ctx.gameId)) === 'RESULT',
        'sheriff election RESULT reached after sheriff-reveal-result',
        15_000,
    )

    await captureSnapshot(ctx.pages, testInfo, 'sheriff-04-result')
  })

  // ── Test 5: Sheriff result → host clicks 顯示結果 → DAY_DISCUSSION/RESULT_HIDDEN ──

  test('5. Sheriff result → host clicks 顯示結果 → DAY_DISCUSSION/RESULT_HIDDEN', async ({}, testInfo) => {
    // Variant B (correct order): after sheriff RESULT the host has the camera
    // and decides when to dismiss the screen. The 顯示結果 button (testid
    // "sheriff-end-result") fires SHERIFF_END_RESULT, transitioning the game
    // to DAY_DISCUSSION/RESULT_HIDDEN. The host then clicks REVEAL_NIGHT_RESULT
    // separately to apply pending kills and flip to RESULT_REVEALED.
    //
    // Replaces the old 60s auto-timer (SheriffService.scheduleAutoAdvance...)
    // — that timer was removed so the host stays in control of pacing.
    const endBtn = ctx.hostPage.getByTestId('sheriff-end-result')
    await endBtn.waitFor({ state: 'visible', timeout: 10_000 })
    await expect(endBtn).toBeEnabled({ timeout: 10_000 })
    await endBtn.click()

    await waitForCondition(
        async () => {
          const state = await ctx.hostPage.evaluate(async (id: string) => {
            const token = localStorage.getItem('jwt')
            const res = await fetch(`/api/game/${id}/state`, {
              headers: { Authorization: `Bearer ${token}` },
            })
            return res.ok ? await res.json() : null
          }, ctx.gameId)
          return state?.phase === 'DAY_DISCUSSION' && state?.subPhase === 'RESULT_HIDDEN'
        },
        'SHERIFF_END_RESULT click landed on DAY_DISCUSSION/RESULT_HIDDEN',
        15_000,
    )

    // All browsers transition to DAY (PHASE_DATA_VALUES maps "DAY" to
    // {DAY_PENDING, DAY_DISCUSSION} on the data-phase attribute).
    await verifyAllBrowsersPhase(ctx.pages, 'DAY', 15_000)

    await captureSnapshot(ctx.pages, testInfo, 'sheriff-05-day-discussion')
  })
})

// ── Round 2: a tied election re-votes, as the exile vote does ─────────────────
// One game per case. Three bots without a browser run; the five other bots vote by
// script, the host abstains on the page. Round 1 ties A and B (C gets nothing): the
// tied speak again, then only A and B can be voted for.

interface Election {
  subPhase?: string
  pkCandidates?: string[] | null
  currentSpeakerId?: string
}

async function readElection(page: Page, gameId: string): Promise<{ election: Election | null; sheriffId: string | null }> {
  return page.evaluate(async (id: string) => {
    const token = localStorage.getItem('jwt')
    const res = await fetch(`/api/game/${id}/state`, { headers: { Authorization: `Bearer ${token}` } })
    if (!res.ok) return { election: null, sheriffId: null }
    const state = await res.json()
    const sheriff = ((state?.players ?? []) as Array<{ userId: string; isSheriff: boolean }>).find((p) => p.isSheriff)
    return { election: state?.sheriffElection ?? null, sheriffId: sheriff?.userId ?? null }
  }, gameId)
}

/** Host abstains on the page, then reveals once every voter is in. */
async function hostAbstainsAndReveals(game: GameContext): Promise<void> {
  const abstain = game.hostPage.getByTestId('sheriff-abstain')
  await abstain.waitFor({ state: 'visible', timeout: 10_000 })
  await abstain.click()
  const reveal = game.hostPage.getByTestId('sheriff-reveal-result')
  await expect(reveal).toBeEnabled({ timeout: 15_000 })
  await reveal.click()
}

/** voters[0..1] → a, voters[2..3] → b, voters[4] abstains (by script). */
function splitVotes(voters: BotInfo[], a: BotInfo, b: BotInfo, room: string): void {
  voters.slice(0, 2).forEach((v) => sheriff('vote', { player: actName(v), target: a.nick, room }))
  voters.slice(2, 4).forEach((v) => sheriff('vote', { player: actName(v), target: b.nick, room }))
  voters.slice(4).forEach((v) => sheriff('abstain', { player: actName(v), room }))
}

for (const outcome of ['elected', 'appointed'] as const) {
  test.describe(`Sheriff tie round 2 — ${outcome}`, () => {
    test.describe.configure({ mode: 'serial' })
    test.setTimeout(process.env.CI ? 600_000 : 300_000)
    let game: GameContext

    test.beforeAll(async ({ browser }, testInfo) => {
      testInfo.setTimeout(120_000)
      game = await setupGame(browser, {
        totalPlayers: 9,
        hasSheriff: true,
        sheriffSpeechOrder: 'HOST_DRAW',
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GUARD'] as RoleName[],
        browserRoles: ['WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'] as RoleName[],
      })
    })

    test.afterAll(async () => {
      await game?.cleanup()
    })

    test.afterEach(async ({}, testInfo) => {
      if (testInfo.status === 'failed' && game?.pages) await attachCompositeOnFailure(game.pages, testInfo)
    })

    test(
      outcome === 'elected' ? 'tie → tie speeches → re-vote → elected' : 'tie → re-vote tie → host appoints',
      async ({}, testInfo) => {
        const wolfTargetSeat = (game.roleMap.VILLAGER ?? []).filter((b) => b.nick !== 'Host')[0]?.seat
        expect(wolfTargetSeat, 'kit has a non-host villager').toBeDefined()
        await driveMinimalNight1ViaDom(game, { wolfTargetSeat: wolfTargetSeat! })
        await waitForCondition(
            async () => (await readElection(game.hostPage, game.gameId)).election?.subPhase === 'SIGNUP',
            'sheriff SIGNUP',
            20_000,
        )

        // Candidates: three bots with no browser. Voters: the five other bots + the host.
        const pageBotIds = new Set(Array.from(game.bots.values()).map((b) => b.userId))
        const bots = game.allBots.filter((b) => b.nick !== 'Host')
        const [a, b, c] = bots.filter((x) => !pageBotIds.has(x.userId)).sort((x, y) => x.seat - y.seat)
        expect(c, 'three bots without a browser to run').toBeDefined()
        const voters = bots.filter((x) => ![a, b, c].includes(x))
        expect(voters).toHaveLength(5)
        for (const cand of [a!, b!, c!]) sheriff('campaign', { player: actName(cand), room: game.roomCode })
        for (const v of voters) sheriff('pass', { player: actName(v), room: game.roomCode })
        sheriff('pass', { player: 'HOST', room: game.roomCode })
        await waitForCondition(
            async () => (await readElection(game.hostPage, game.gameId)).election?.subPhase === 'SPEECH',
            'sheriff SPEECH',
            15_000,
        )
        await advanceAllSheriffSpeeches(game.hostPage, game.gameId)
        await waitForCondition(
            async () => (await readElection(game.hostPage, game.gameId)).election?.subPhase === 'VOTING',
            'round 1 vote opened',
            15_000,
        )

        // Round 1: A 2, B 2, C 0 → a tie. Nobody is elected; A and B speak again.
        splitVotes(voters, a!, b!, game.roomCode)
        await hostAbstainsAndReveals(game)
        await waitForCondition(
            async () => {
              const { election } = await readElection(game.hostPage, game.gameId)
              return election?.subPhase === 'SPEECH' && (election.pkCandidates ?? []).length === 2
            },
            'round 2 tie speeches opened',
            15_000,
        )
        const { election: r2, sheriffId: none } = await readElection(game.hostPage, game.gameId)
        expect(r2?.pkCandidates).toEqual([a!.userId, b!.userId])
        expect(r2?.currentSpeakerId).toBe(a!.userId)
        expect(none).toBeNull()
        for (const [, page] of Array.from(game.pages.entries())) {
          await expect(page.getByTestId('sheriff-round2-banner')).toBeVisible({ timeout: 10_000 })
        }
        await expect(game.hostPage.getByTestId('sheriff-pk-speech-hint')).toBeVisible()
        await captureSnapshot(game.pages, testInfo, `sheriff-tie-${outcome}-01-tie-speeches`)

        // The tie speeches end; the re-vote opens by itself with only A and B on the ballot.
        await advanceAllSheriffSpeeches(game.hostPage, game.gameId)
        await waitForCondition(
            async () => (await readElection(game.hostPage, game.gameId)).election?.subPhase === 'VOTING',
            'round 2 re-vote opened',
            15_000,
        )
        const voterPage = Array.from(game.bots.entries())
            .filter(([role, bot]) => bot.nick !== 'Host' && game.pages.get(role) !== game.hostPage)
            .map(([role]) => game.pages.get(role)!)[0]!
        await expect(voterPage.getByTestId('sheriff-vote-row')).toHaveCount(2)

        if (outcome === 'elected') {
          voters.forEach((v) => sheriff('vote', { player: actName(v), target: b!.nick, room: game.roomCode }))
          await hostAbstainsAndReveals(game)
          await waitForCondition(
              async () => (await readElection(game.hostPage, game.gameId)).election?.subPhase === 'RESULT',
              're-vote elected one',
              15_000,
          )
          expect((await readElection(game.hostPage, game.gameId)).sheriffId).toBe(b!.userId)
        } else {
          splitVotes(voters, a!, b!, game.roomCode)
          await hostAbstainsAndReveals(game)
          await waitForCondition(
              async () => (await readElection(game.hostPage, game.gameId)).election?.subPhase === 'TIED',
              're-vote tied again → host appoints',
              15_000,
          )
          // Only A and B (tied in the re-vote) can be appointed.
          const rows = game.hostPage.getByTestId('sheriff-appoint-row')
          await expect(rows).toHaveCount(2)
          await rows.nth(1).click()
          await game.hostPage.getByTestId('sheriff-appoint').click()
          await waitForCondition(
              async () => (await readElection(game.hostPage, game.gameId)).election?.subPhase === 'RESULT',
              'host appointed the sheriff',
              15_000,
          )
          expect([a!.userId, b!.userId]).toContain((await readElection(game.hostPage, game.gameId)).sheriffId)
        }
        await expect(game.hostPage.getByTestId('sheriff-end-result')).toBeVisible({ timeout: 10_000 })
        await captureSnapshot(game.pages, testInfo, `sheriff-tie-${outcome}-02-result`)

        // 遊戲記錄 keeps both rounds: round 1's votes are not lost when the re-vote opens.
        await game.hostPage.getByTestId('sheriff-end-result').click()
        await game.hostPage.getByTestId('day-reveal-result').click({ timeout: 15_000 })
        await game.hostPage.getByTestId('log-fab').click({ timeout: 15_000 })
        const rounds = game.hostPage.getByTestId('log-sheriff-round')
        await expect(rounds).toHaveCount(2, { timeout: 10_000 })
        await expect(rounds.nth(0)).toContainText('第1輪')
        await expect(rounds.nth(0)).toContainText('平票，進入第二輪')
        await expect(rounds.nth(1)).toContainText('第2輪')
        await captureSnapshot(game.pages, testInfo, `sheriff-tie-${outcome}-03-game-log`)
      },
    )
  })
}
