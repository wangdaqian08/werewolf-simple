/**
 * 混血兒 (MIXED_BLOOD) — real-backend evidence for docs/superpowers/specs/2026-11-29-mixed-blood-design.md
 * (Acceptance row "Real-backend E2E", anti-goal "A leak of the pick").
 *
 *  12 seats: 4 wolves, seer, witch, hunter, idiot, 混血兒, 3 villagers; no sheriff; 空刀 allowed.
 *
 *  N1: the 混血兒's turn opens the night: its own seat is greyed, there is no skip; it picks wolf A.
 *      The pack passes; the witch poisons wolf A (the 榜樣 dies, the camp stays wolf: M3).
 *  D1: the 混血兒's role sheet shows its 榜樣. Wolf B is voted out.
 *  N2: no 混血兒 step, the night opens with the wolves. D2: wolf C is voted out.
 *  N3: the pack passes. D3: wolf D is voted out → good wins, so the wolf-side 混血兒 loses.
 *  Result: 「你的結果」 matches the server's mixedBlood.won; the reveal card shows "→ A號" to all.
 *  Review: the night-1 line names the 榜樣.
 *
 *
 * CI-vs-local design (memory feedback_e2e_ci_vs_local):
 *  - the 混血兒 acts through its own browser (DOM testids); every other role acts via act.sh
 *    (as HOST when the host rolled it). Any host role works: no knife is ever fired, and the host
 *    page runs the day even when a vote or the poison took the host out;
 *  - every action is gated on the backend sub-phase, never on a sleep;
 *  - timeouts scale 2× under CI; the backend log must show no REJECTED action.
 *
 * Leak scan (before game over): no page but the 混血兒's sees whom it picked.
 */
import { expect, type Page, test } from '@playwright/test'
import { type GameContext, setupGame } from './helpers/multi-browser'
import { actName, type BotInfo, type RoleName } from './helpers/shell-runner'
import { assertNonNull, completeDay, tryAct, waitForSubPhase } from './helpers/flow-drivers'
import {
  fetchGameState,
  waitForCondition,
  waitForPhase,
  waitForUiSubPhase,
} from './helpers/state-polling'
import { hostStartsNight } from './helpers/night-driver'
import { readBackendLogLineCount, readBackendLogSince } from './helpers/backend-log'
import { findNightOrderViolations } from './helpers/audio-manifest'
import { assertNoBrowserErrors } from './helpers/error-sentinel'
import { attachCompositeOnFailure, captureSnapshot } from './helpers/composite-screenshot'
import { cleanupRoomData } from './helpers/test-support'
import {
  assertNoMentorLeak,
  findRoleLeaks,
  type PayloadLog,
  recordPayloads,
} from './helpers/role-leak'

// WITCH must stay in the list (setupGame role-toggle trap, see memory).
const ROLES: RoleName[] = [
  'WEREWOLF',
  'VILLAGER',
  'SEER',
  'WITCH',
  'HUNTER',
  'IDIOT',
  'MIXED_BLOOD',
]

const scale = (ms: number): number => (process.env.CI ? ms * 2 : ms)

/** "N號" not preceded by another digit (so 1號 never matches 11號). */
const seatRe = (seat: number) => new RegExp(`(?<!\\d)${seat}號`)

type MyReview = {
  reward: { total: number; items: { reason: string }[] } | null
  mixedBlood?: { wolfSide: boolean; won: boolean | null } | null
}

/** The page owner's 玩家視角復盤 (GET /review/me): its settled coins and their working. */
async function myReview(page: Page, gameId: string): Promise<MyReview | null> {
  return page.evaluate(async (id: string) => {
    const res = await fetch(`/api/game/${id}/review/me`, {
      headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` },
    })
    return res.ok ? res.json() : null
  }, gameId)
}

/**
 * The settlement paid the 混血兒 for the camp it followed: WIN when that camp won, else the
 * loser base of that camp (a wolf side lives on WOLF_SURVIVAL, a good side on PARTICIPATION).
 * The result page's coins equal the ledger total in the review.
 */
async function expectPaidAs(page: Page, gameId: string, wolfSide: boolean, won: boolean) {
  const review = await myReview(page, gameId)
  expect(review?.mixedBlood, 'personal review: side and result').toEqual({ wolfSide, won })
  const reasons = review?.reward?.items.map((i) => i.reason) ?? []
  const base = won ? 'WIN' : wolfSide ? 'WOLF_SURVIVAL' : 'PARTICIPATION'
  expect(reasons, `paid base ${base}`).toContain(base)
  expect(
    reasons.filter((r) => ['WIN', 'WOLF_SURVIVAL', 'PARTICIPATION'].includes(r)),
    'exactly one base',
  ).toEqual([base])
  // A wolf-side 混血兒 never earns the wolf-vote bonus (it is not a good voter).
  if (wolfSide) expect(reasons).not.toContain('WOLF_VOTE')
  const state = await fetchGameState(page, gameId)
  expect(state?.settlement?.myEarned, 'result-page coins = review total').toBe(
    review?.reward?.total,
  )
}

function only(ctx: GameContext, role: RoleName): BotInfo {
  const holder = (ctx.roleMap[role] ?? [])[0]
  assertNonNull(holder, `board must have a ${role}`)
  return holder
}

async function reach(ctx: GameContext, subPhase: string): Promise<void> {
  expect(
    await waitForSubPhase(ctx.hostPage, ctx.gameId, subPhase, 25_000),
    `night sub-phase ${subPhase} reached`,
  ).toBe(true)
}

function bot(
  ctx: GameContext,
  action: string,
  actor: BotInfo,
  opts: { target?: number; payload?: string } = {},
) {
  const ok = tryAct(action, actName(actor), {
    target: opts.target === undefined ? undefined : String(opts.target),
    payload: opts.payload,
    room: ctx.roomCode,
  })
  expect(ok, `${action} by ${actor.nick} accepted`).toBe(true)
}

interface NightPlan {
  poison?: BotInfo
  seerChecks: BotInfo
  /** The seer checks from its own page and the result card must show this alignment. */
  seerPage?: { page: Page; expect: 'wolf' | 'village' }
}

/** The pack passes (the last wolf lives to the end), the witch acts, the seer checks; then the day. */
async function playNight(
  game: GameContext,
  cast: { seer: BotInfo; witch: BotInfo; lastWolf: BotInfo },
  plan: NightPlan,
): Promise<void> {
  await reach(game, 'WEREWOLF_PICK')
  bot(game, 'WOLF_SKIP', cast.lastWolf)
  await reach(game, 'WITCH_ACT')
  bot(game, 'WITCH_ACT', cast.witch, {
    payload: JSON.stringify(
      plan.poison
        ? { useAntidote: false, poisonTargetUserId: plan.poison.userId }
        : { useAntidote: false },
    ),
  })
  await reach(game, 'SEER_PICK')
  if (plan.seerPage) {
    const page = plan.seerPage.page
    await waitForUiSubPhase(page, 'SEER_PICK')
    await page.locator(`.player-grid [data-seat="${plan.seerChecks.seat}"]`).click()
    await page.getByTestId('seer-check').click()
    await reach(game, 'SEER_RESULT')
    const card = page.getByTestId('seer-result-card')
    await expect(card).toHaveAttribute('data-checked-seat', String(plan.seerChecks.seat), {
      timeout: scale(10_000),
    })
    await expect(card).toHaveAttribute('data-alignment', plan.seerPage.expect)
    await page.getByTestId('seer-done').click()
  } else {
    bot(game, 'SEER_CHECK', cast.seer, { target: plan.seerChecks.seat })
    await reach(game, 'SEER_RESULT')
    bot(game, 'SEER_CONFIRM', cast.seer)
  }
  expect(await waitForPhase(game.hostPage, game.gameId, 'DAY_DISCUSSION', 30_000)).toBe(true)
}

test.describe('Mixed blood (real backend)', () => {
  let ctx: GameContext | undefined

  // Each test plays its own game: clean it up after each one.
  // eslint-disable-next-line no-empty-pattern
  test.afterEach(async ({}, testInfo) => {
    const game = ctx
    ctx = undefined
    if (!game) return
    if (testInfo.status === 'failed') await attachCompositeOnFailure(game.pages, testInfo)
    await cleanupRoomData(game.hostPage, game.roomCode)
    await game.cleanup()
  })

  test('混血兒 picks a role model on night 1 and its result follows it', async ({
    browser,
  }, testInfo) => {
    test.setTimeout(process.env.CI ? 720_000 : 360_000)

    const payloads = new Map<string, PayloadLog>()
    const pageOf = new Map<string, Page>()
    ctx = await setupGame(browser, {
      totalPlayers: 12,
      hasSheriff: false,
      noKillAllowed: true,
      roles: ROLES,
      browserRoles: ['MIXED_BLOOD', 'SEER'],
      onPage: (label, p) => {
        payloads.set(label, recordPayloads(p))
        pageOf.set(label, p)
      },
    })
    const game = ctx
    const logStart = readBackendLogLineCount()
    game.markBackendLogPosition()

    const mbPageOrNone = game.pages.get('MIXED_BLOOD')
    const seerPageOrNone = game.pages.get('SEER')
    assertNonNull(mbPageOrNone, 'MIXED_BLOOD browser page required')
    assertNonNull(seerPageOrNone, 'SEER browser page required')
    const mbPage: Page = mbPageOrNone
    const seerPage: Page = seerPageOrNone
    const logOf = (page: Page): PayloadLog => {
      const label = [...pageOf].find(([, p]) => p === page)?.[0]
      const log = label === undefined ? undefined : payloads.get(label)
      assertNonNull(log, 'payload log of the page')
      return log
    }
    const seerLog = logOf(seerPage)

    const mb = only(game, 'MIXED_BLOOD')
    const seer = only(game, 'SEER')
    const witch = only(game, 'WITCH')
    const [mentor, wolfB, wolfC, wolfD] = game.roleMap.WEREWOLF ?? []
    assertNonNull(mentor, 'wolf A')
    assertNonNull(wolfB, 'wolf B')
    assertNonNull(wolfC, 'wolf C')
    assertNonNull(wolfD, 'wolf D')
    console.warn(
      `[mixed-blood] game=${game.gameId} host=${game.hostRole} mb=${mb.seat} mentor=${mentor.seat} ` +
        `wolves=${wolfB.seat},${wolfC.seat},${wolfD.seat} seer=${seer.seat} witch=${witch.seat}`,
    )

    const night = (plan: NightPlan) => playNight(game, { seer, witch, lastWolf: wolfD }, plan)

    await test.step('mixed blood picks its role model on night 1', async () => {
      await hostStartsNight(game)
      await reach(game, 'MIXED_BLOOD_PICK')
      await expect(mbPage.getByTestId('mixed-blood-turn')).toBeVisible({ timeout: scale(10_000) })
      await expect(
        seerPage.getByTestId('mixed-blood-turn'),
        'only the 混血兒 sees the turn',
      ).toHaveCount(0)
      await expect(mbPage.getByTestId(`mixed-blood-target-${mb.seat}`), 'no self').toBeDisabled()
      await expect(mbPage.getByTestId('mixed-blood-skip'), 'no skip').toHaveCount(0)
      await mbPage.getByTestId(`mixed-blood-target-${mentor.seat}`).click()
      await mbPage.getByTestId('mixed-blood-confirm').click()
      await expect(mbPage.getByTestId('mixed-blood-picked')).toContainText(seatRe(mentor.seat), {
        timeout: scale(10_000),
      })
      await captureSnapshot(game.pages, testInfo, 'n1-mixed-blood-picked')
      await assertNoMentorLeak(seerPage, game.gameId, mb.userId)
      // The 榜樣 dies this night: the camp stays wolf (M3, checked at the result).
      await night({ poison: mentor, seerChecks: wolfB })
    })

    await test.step('role sheet shows the role model', async () => {
      await waitForUiSubPhase(mbPage, 'RESULT_HIDDEN')
      await mbPage.getByTestId('my-role-chip').click({ timeout: scale(5_000) })
      const sheet = mbPage.getByTestId('role-card-sheet')
      await expect(sheet.getByTestId('rc-mentor')).toContainText(seatRe(mentor.seat))
      await captureSnapshot(game.pages, testInfo, 'd1-role-sheet-mentor')
      await mbPage.getByTestId('role-card-close').click()
      // The seer's own sheet has no 榜樣 section.
      await waitForUiSubPhase(seerPage, 'RESULT_HIDDEN')
      await seerPage.getByTestId('my-role-chip').click({ timeout: scale(5_000) })
      await expect(seerPage.getByTestId('role-card-sheet')).toBeVisible()
      await expect(seerPage.getByTestId('rc-mentor')).toHaveCount(0)
      await seerPage.getByTestId('role-card-close').click()
    })

    await test.step('night 2 opens with the wolves, no 混血兒 step', async () => {
      const dayOneEnd = seerLog.bodies.length
      expect(
        seerLog.bodies.slice(0, dayOneEnd).some((b) => b.body.includes('"MIXED_BLOOD_PICK"')),
        'night 1 had the 混血兒 step (the scan sees sub-phase frames)',
      ).toBe(true)
      expect(await completeDay(game, testInfo, { targetSeat: wolfB.seat, label: 'mb-d1' })).toBe(
        'NIGHT',
      )
      await reach(game, 'WEREWOLF_PICK')
      await waitForCondition(
        async () => seerLog.bodies.slice(dayOneEnd).some((b) => b.body.includes('"WEREWOLF_PICK"')),
        'the seer page saw night 2 reach WEREWOLF_PICK',
        scale(10_000),
      )
      expect(
        seerLog.bodies
          .slice(dayOneEnd)
          .filter((b) => b.body.includes('"MIXED_BLOOD_PICK"'))
          .map((b) => b.src),
        'no MIXED_BLOOD_PICK on night 2',
      ).toEqual([])
      await night({ seerChecks: wolfC })
      expect(await completeDay(game, testInfo, { targetSeat: wolfC.seat, label: 'mb-d2' })).toBe(
        'NIGHT',
      )
      await night({ seerChecks: wolfD })
    })

    // ── Leak scan before game over (it reveals every role and the pick) ──
    for (const [label, log] of payloads) {
      const page = pageOf.get(label)
      assertNonNull(page, `${label} page`)
      const role = label === 'HOST' ? game.hostRole : label
      assertNonNull(role, 'host role known')
      const me = await page.evaluate(() => localStorage.getItem('userId'))
      assertNonNull(me, `${label} userId`)
      expect(log.bodies.length, `${label} recorded payloads`).toBeGreaterThan(0)
      expect(findRoleLeaks(log, me, role), `${label} (${role}) got a role`).toEqual([])
      const carriers = log.bodies.filter((b) =>
        ['"mixedBlood":{', '"mentorSeatIndex"', '"MENTOR"'].some((m) => b.body.includes(m)),
      )
      if (page === mbPage) {
        expect(carriers.length, 'the 混血兒 received its pick').toBeGreaterThan(0)
      } else {
        expect(
          carriers.map((b) => b.src),
          `${label} (${role}) must never see the pick`,
        ).toEqual([])
        await assertNoMentorLeak(page, game.gameId, mb.userId)
      }
      console.log(
        `[mixed-blood] leak-scan ${label}=${role} scanned=${log.bodies.length} carriers=${carriers.length}`,
      )
    }

    await test.step('result follows the role model', async () => {
      await completeDay(game, testInfo, { targetSeat: wolfD.seat, label: 'mb-d3' })
      expect(await waitForPhase(game.hostPage, game.gameId, 'GAME_OVER', 30_000), 'game over').toBe(
        true,
      )
      const mine = await fetchGameState(mbPage, game.gameId)
      expect(mine?.winner, 'every wolf is out').toBe('VILLAGER')
      expect(mine?.mixedBlood?.mentor?.seatIndex).toBe(mentor.seat)
      expect(mine?.mixedBlood?.wolfSide, 'M3: still wolf side after its 榜樣 died').toBe(true)
      const won = mine?.mixedBlood?.won
      expect(won, 'a wolf-side 混血兒 loses when good wins').toBe(false)
      await expectPaidAs(mbPage, game.gameId, true, false)
      for (const page of [mbPage, seerPage]) {
        await page.waitForURL(/\/result\//, { timeout: scale(15_000) })
        await expect(page.getByTestId(`reveal-mentor-${mb.seat}`)).toContainText(
          new RegExp(`→\\s*${mentor.seat}號`),
        )
      }
      await expect(mbPage.getByTestId('my-mixed-blood-result')).toContainText(
        `你的結果：${won ? '勝利' : '失敗'}`,
      )
      await expect(seerPage.getByTestId('my-mixed-blood-result')).toHaveCount(0)
      await captureSnapshot(game.pages, testInfo, 'result')
    })

    await test.step('review shows the pick', async () => {
      await mbPage.getByTestId('open-review').click()
      const review = mbPage.getByTestId('game-review')
      await expect(review).toBeVisible({ timeout: scale(10_000) })
      // M10: 「🧬 混血兒 N號 選擇 M號（〈身份〉）為榜樣」
      await expect(review).toContainText(
        new RegExp(
          `🧬\\s*混血兒\\s*(?<!\\d)${mb.seat}號\\s*選擇\\s*(?<!\\d)${mentor.seat}號（狼人）為榜樣`,
        ),
      )
      await captureSnapshot(game.pages, testInfo, 'review')
    })

    // ── Backend evidence ──
    const lines = readBackendLogSince(logStart)
    const gameTag = new RegExp(`game=${game.gameId}(?=[\\s:,])`)
    expect(
      lines.filter((l) => l.includes('-> REJECTED') && gameTag.test(l)),
      'no action was rejected',
    ).toEqual([])
    // The 混血兒's cues open night 1 only; nights 2 and 3 start with the wolves.
    expect(
      findNightOrderViolations(lines, game.gameId, 3, { mixedBlood: true, guard: false }),
    ).toEqual([])
    await assertNoBrowserErrors(game.errors, testInfo)
    await game.assertNoBackendErrors(testInfo)
  })

  test('a 混血兒 who follows a villager wins with the good side; the seer sees it as good', async ({
    browser,
  }, testInfo) => {
    test.setTimeout(process.env.CI ? 720_000 : 360_000)

    ctx = await setupGame(browser, {
      totalPlayers: 12,
      hasSheriff: false,
      noKillAllowed: true,
      roles: ROLES,
      browserRoles: ['MIXED_BLOOD', 'SEER'],
    })
    const game = ctx
    const logStart = readBackendLogLineCount()
    game.markBackendLogPosition()

    const mbPage = game.pages.get('MIXED_BLOOD')
    const seerPage = game.pages.get('SEER')
    assertNonNull(mbPage, 'MIXED_BLOOD browser page required')
    assertNonNull(seerPage, 'SEER browser page required')
    const mb = only(game, 'MIXED_BLOOD')
    const seer = only(game, 'SEER')
    const witch = only(game, 'WITCH')
    const mentor = only(game, 'VILLAGER')
    const [wolfA, wolfB, wolfC, wolfD] = game.roleMap.WEREWOLF ?? []
    assertNonNull(wolfA, 'wolf A')
    assertNonNull(wolfB, 'wolf B')
    assertNonNull(wolfC, 'wolf C')
    assertNonNull(wolfD, 'wolf D')
    console.warn(
      `[mixed-blood-good] game=${game.gameId} host=${game.hostRole} mb=${mb.seat} mentor=${mentor.seat} ` +
        `wolves=${wolfA.seat},${wolfB.seat},${wolfC.seat},${wolfD.seat} seer=${seer.seat}`,
    )
    const night = (plan: NightPlan) => playNight(game, { seer, witch, lastWolf: wolfD }, plan)

    await test.step('night 1: picks a villager; the seer checks the 混血兒 and sees good', async () => {
      await hostStartsNight(game)
      await reach(game, 'MIXED_BLOOD_PICK')
      await mbPage
        .getByTestId(`mixed-blood-target-${mentor.seat}`)
        .click({ timeout: scale(10_000) })
      await mbPage.getByTestId('mixed-blood-confirm').click()
      await expect(mbPage.getByTestId('mixed-blood-picked')).toContainText(seatRe(mentor.seat), {
        timeout: scale(10_000),
      })
      // M5: the seer reads the 混血兒 as good, whoever its 榜樣 is.
      await night({
        poison: wolfA,
        seerChecks: mb,
        seerPage: { page: seerPage, expect: 'village' },
      })
      const mine = await fetchGameState(mbPage, game.gameId)
      expect(mine?.mixedBlood?.mentor?.seatIndex, 'the pick is stored').toBe(mentor.seat)
      await captureSnapshot(game.pages, testInfo, 'good-n1')
    })

    await test.step('days 1–3 vote out the other wolves', async () => {
      expect(await completeDay(game, testInfo, { targetSeat: wolfB.seat, label: 'mbg-d1' })).toBe(
        'NIGHT',
      )
      await night({ seerChecks: wolfC })
      expect(await completeDay(game, testInfo, { targetSeat: wolfC.seat, label: 'mbg-d2' })).toBe(
        'NIGHT',
      )
      await night({ seerChecks: wolfD })
      await completeDay(game, testInfo, { targetSeat: wolfD.seat, label: 'mbg-d3' })
      expect(await waitForPhase(game.hostPage, game.gameId, 'GAME_OVER', 30_000), 'game over').toBe(
        true,
      )
    })

    await test.step('result: good side, and the 混血兒 wins', async () => {
      const mine = await fetchGameState(mbPage, game.gameId)
      expect(mine?.winner, 'every wolf is out').toBe('VILLAGER')
      expect(mine?.mixedBlood?.wolfSide, 'a villager 榜樣 puts it on the good side').toBe(false)
      expect(mine?.mixedBlood?.won, 'a good-side 混血兒 wins when good wins').toBe(true)
      await expectPaidAs(mbPage, game.gameId, false, true)
      for (const page of [mbPage, seerPage]) {
        await page.waitForURL(/\/result\//, { timeout: scale(15_000) })
        await expect(page.getByTestId(`reveal-mentor-${mb.seat}`)).toContainText(
          new RegExp(`→\\s*${mentor.seat}號`),
        )
      }
      await expect(mbPage.getByTestId('my-mixed-blood-result')).toContainText('你的結果：勝利')
      await captureSnapshot(game.pages, testInfo, 'good-result')
    })

    const lines = readBackendLogSince(logStart)
    const gameTag = new RegExp(`game=${game.gameId}(?=[\\s:,])`)
    expect(
      lines.filter((l) => l.includes('-> REJECTED') && gameTag.test(l)),
      'no action was rejected',
    ).toEqual([])
    await assertNoBrowserErrors(game.errors, testInfo)
    await game.assertNoBackendErrors(testInfo)
  })
})
