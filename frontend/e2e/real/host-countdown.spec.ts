/**
 * Real-backend E2E: day speech order + per-speaker countdown, through the UI.
 *
 * Flows:
 * A. Day order and the countdown: the host (no sheriff) sets the order; start, pause,
 *    resume and force-end reach every client; the turn passes to the next speaker.
 * C. Reconnect mid-countdown recovers the correct remaining time and the same speaker.
 * D. The vote gate: "start vote" is shut while speeches are open (a 3-minute speech, bought
 *    with 本局VIP on the speaker's own card), and leaving DAY_DISCUSSION clears the countdown.
 *
 * The sheriff campaign's speeches are covered by sheriff-flow.spec.ts, the PK speeches by
 * pk-revote-flow.spec.ts (through the API only), and every single rule by the backend's SpeechServiceTest.
 */
import { expect, type Page, test } from '@playwright/test'
import { type GameContext, setupGame } from './helpers/multi-browser'
import { type RoleName } from './helpers/shell-runner'
import { fetchGameState, waitForCondition, waitForPhase } from './helpers/state-polling'
import { verifyAllBrowsersPhase } from './helpers/assertions'
import { attachCompositeOnFailure } from './helpers/composite-screenshot'
import { driveMinimalNight1ViaDom } from './helpers/night-driver'
import { endSpeechViaDom, finishDaySpeeches, setDayOrderViaDom } from './helpers/speeches'
import { grantCredits } from './helpers/test-support'

// ── Helpers ──────────────────────────────────────────────────────────────────

const everyPage = (ctx: GameContext): Page[] => [ctx.hostPage, ...ctx.pages.values()]

/** Wait until all provided pages show [data-testid="phase-countdown"] with
 *  data-remaining-ms within [minMs, maxMs]. */
async function waitForTimerOnAllPages(
  pages: Page[],
  minMs: number,
  maxMs: number,
  timeoutMs = 5_000,
) {
  await Promise.all(
    pages.map((page, idx) =>
      waitForCondition(
        async () => {
          const raw = await page
            .getByTestId('phase-countdown')
            .getAttribute('data-remaining-ms')
            .catch(() => null)
          if (raw === null) return false
          const ms = Number(raw)
          return ms >= minMs && ms <= maxMs
        },
        `page[${idx}] phase-countdown remainingMs in [${minMs},${maxMs}]`,
        timeoutMs,
        200,
      ),
    ),
  )
}

/** Return the data-remaining-ms attribute value from all pages. */
async function getRemainingMsAll(pages: Page[]): Promise<number[]> {
  return Promise.all(
    pages.map(async (p) =>
      Number((await p.getByTestId('phase-countdown').getAttribute('data-remaining-ms')) ?? 0),
    ),
  )
}

/** Every page shows the speech card in [status]. */
async function expectStatusOnAllPages(pages: Page[], status: string) {
  for (const page of pages)
    await expect(page.getByTestId('speech-card')).toHaveAttribute('data-status', status, {
      timeout: 10_000,
    })
}

/** The seat whose turn it is, as the host's card shows it. */
const currentSeat = (page: Page) =>
  page.getByTestId('speech-current-speaker').getAttribute('data-seat')

/** Drive the game from ROLE_REVEAL through Night 1 to the revealed day: the order is awaited. */
async function driveToDay(ctx: GameContext) {
  await driveMinimalNight1ViaDom(ctx, { wolfTargetSeat: 4 })
  await waitForPhase(ctx.hostPage, ctx.gameId, 'DAY_DISCUSSION', 30_000)
  await ctx.hostPage.getByTestId('day-reveal-result').click()
  await expect(ctx.hostPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'CHOOSING', {
    timeout: 10_000,
  })
}

/**
 * The host sets the order, then ends speeches until it is the turn of a browser player who is
 * not the host. Returns that player's page and userId (they can then act on their own speech
 * card). Who speaks first is not the host's free choice any more: it follows last night's dead.
 */
async function browserPlayerSpeaks(ctx: GameContext): Promise<{ page: Page; userId: string }> {
  await setDayOrderViaDom(ctx.hostPage)
  const pageOf = new Map<string, Page>()
  for (const page of new Set(ctx.pages.values())) {
    if (page === ctx.hostPage) continue
    pageOf.set(await page.evaluate(() => localStorage.getItem('userId') ?? ''), page)
  }
  for (let turn = 0; turn < 6; turn++) {
    const state = await fetchGameState(ctx.hostPage, ctx.gameId)
    const userId = state?.speech?.currentSpeakerId
    if (!userId) break
    const seat = state?.players?.find((p) => p.userId === userId)?.seatIndex
    const page = pageOf.get(userId)
    if (page) {
      await expect(page.getByTestId('speech-current-speaker')).toHaveAttribute(
        'data-seat',
        String(seat),
        { timeout: 10_000 },
      )
      return { page, userId }
    }
    await endSpeechViaDom(ctx.hostPage)
    await expect(ctx.hostPage.getByTestId('speech-current-speaker')).not.toHaveAttribute(
      'data-seat',
      String(seat),
      { timeout: 10_000 },
    )
  }
  throw new Error('no living browser player besides the host got a turn to speak')
}

/** Drive to the day and set the order: the first speaker waits to start. */
async function driveToFirstSpeaker(ctx: GameContext) {
  await driveToDay(ctx)
  await setDayOrderViaDom(ctx.hostPage)
}

function describeGame(title: string, body: (get: () => GameContext) => void) {
  test.describe(title, () => {
    // One game per describe: a later test needs the earlier ones, so a retry must
    // replay the group from its first test, not resume mid-game after beforeAll.
    test.describe.configure({ mode: 'serial' })

    let ctx: GameContext

    test.setTimeout(180_000)

    test.beforeAll(async ({ browser }, testInfo) => {
      testInfo.setTimeout(120_000)
      ctx = await setupGame(browser, {
        totalPlayers: 6,
        hasSheriff: false,
        roles: ['WEREWOLF', 'SEER', 'WITCH'] as RoleName[],
        browserRoles: ['WEREWOLF', 'SEER', 'WITCH', 'VILLAGER'] as RoleName[],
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

    body(() => ctx)
  })
}

// ─────────────────────────────────────────────────────────────────────────────
// Flow A: the order, then start / pause / resume / force-end on every client
// ─────────────────────────────────────────────────────────────────────────────

describeGame('Flow A — day order and countdown sync to all clients', (get) => {
  test('A.1 after the reveal the order is awaited: only the host can pick, the vote is shut', async () => {
    const ctx = get()
    await driveToDay(ctx)

    await expectStatusOnAllPages(everyPage(ctx), 'CHOOSING')
    // No sheriff in this game: the host sets the order. Nobody else can pick a seat.
    await expect(ctx.hostPage.locator('.seat-pickable').first()).toBeVisible()
    for (const page of ctx.pages.values()) {
      if (page === ctx.hostPage) continue // ctx.pages also holds the host, under its role
      await expect(page.locator('.seat-pickable')).toHaveCount(0)
      await expect(page.getByTestId('day-order-confirm')).toHaveCount(0)
    }
    // Seat 4 died last night and there is no sheriff: the backend offers 死左 and 死右 beside it.
    const choice = (await fetchGameState(ctx.hostPage, ctx.gameId))?.speech?.orderChoice
    expect(choice?.kind).toBe('DEAD')
    await expect(ctx.hostPage.getByTestId('seat-mark-4')).toBeVisible()
    for (const option of choice?.options ?? [])
      await expect(ctx.hostPage.getByTestId(`seat-mark-${option.seats[0]}`)).toBeVisible()
    await expect(ctx.hostPage.locator('.seat-pickable')).toHaveCount(2)
    // The host's footer holds the picker; the confirm button waits for a side.
    await expect(ctx.hostPage.getByTestId('day-order-confirm')).toBeDisabled()
    await expect(ctx.hostPage.getByTestId('day-order-left')).toBeEnabled()
    await expect(ctx.hostPage.getByTestId('day-order-right')).toBeEnabled()
  })

  test('A.2 the host sets the order — every client shows the same order and first speaker', async () => {
    const ctx = get()
    const firstSeat = await setDayOrderViaDom(ctx.hostPage)

    await expectStatusOnAllPages(everyPage(ctx), 'WAITING')
    const hostOrder = await ctx.hostPage.getByTestId('speech-order').innerText()
    for (const page of everyPage(ctx)) {
      await expect(page.getByTestId('speech-current-speaker')).toHaveAttribute(
        'data-seat',
        String(firstSeat),
      )
      expect(await page.getByTestId('speech-order').innerText()).toBe(hostOrder)
      await expect(page.getByTestId(`speech-order-seat-${firstSeat}`)).toHaveAttribute(
        'data-state',
        'current',
      )
    }
    // The vote stays shut while speeches are open.
    await expect(ctx.hostPage.getByTestId('day-start-vote')).toBeDisabled()
  })

  test('A.3 nothing starts by itself; the host starts 75s — all clients see ≈ 75s', async () => {
    const ctx = get()
    // Only the speaker and the host have start buttons: at most one non-host page.
    let pagesWithStart = 0
    // ctx.pages holds the host page too (under HOST and under its role): leave it out.
    for (const page of new Set(ctx.pages.values())) {
      if (page === ctx.hostPage) continue
      pagesWithStart += (await page.locator('[data-testid^="speech-start-"]').count()) > 0 ? 1 : 0
    }
    expect(pagesWithStart).toBeLessThanOrEqual(1)

    await ctx.hostPage.getByTestId('speech-start-75').click()

    await expectStatusOnAllPages(everyPage(ctx), 'RUNNING')
    await waitForTimerOnAllPages(everyPage(ctx), 70_000, 75_500)
  })

  test('A.4 wait 3s — data-remaining-ms decrements by 2500-4000 on every client', async () => {
    const ctx = get()
    const allPages = everyPage(ctx)
    const before = await getRemainingMsAll(allPages)

    // Let the host's own clock run ≥ 3 s (no fixed sleep), then read everyone.
    await expect
      .poll(async () => before[0] - (await getRemainingMsAll([ctx.hostPage]))[0], {
        intervals: [100],
        timeout: 8_000,
      })
      .toBeGreaterThanOrEqual(3_000)

    const after = await getRemainingMsAll(allPages)
    for (let i = 0; i < allPages.length; i++) {
      const delta = before[i] - after[i]
      expect(delta).toBeGreaterThanOrEqual(2_500)
      expect(delta).toBeLessThanOrEqual(4_000)
    }
  })

  test('A.5 pause freezes the countdown everywhere; resume continues from what was left', async () => {
    const ctx = get()
    const allPages = everyPage(ctx)

    await ctx.hostPage.getByTestId('speech-pause').click()
    await expectStatusOnAllPages(allPages, 'PAUSED')
    const frozen = await getRemainingMsAll(allPages)
    for (const ms of frozen) {
      expect(ms).toBeGreaterThan(55_000)
      expect(Math.abs(ms - frozen[0])).toBeLessThanOrEqual(500)
    }
    // Paused: resume replaces pause (two commands, not a toggle).
    await expect(ctx.hostPage.getByTestId('speech-pause')).toHaveCount(0)

    await ctx.hostPage.getByTestId('speech-resume').click()
    await expectStatusOnAllPages(allPages, 'RUNNING')
    await waitForTimerOnAllPages(allPages, frozen[0] - 5_000, frozen[0] + 500)
  })

  test('A.6 the host force-ends with two taps — the turn passes on, the next speaker waits', async () => {
    const ctx = get()
    const allPages = everyPage(ctx)
    const before = await currentSeat(ctx.hostPage)

    // The first tap only asks; the speech goes on.
    await ctx.hostPage.getByTestId('speech-end').click()
    await expect(ctx.hostPage.getByTestId('speech-end-confirm')).toBeVisible()
    await expect(ctx.hostPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING')

    await ctx.hostPage.getByTestId('speech-end-confirm').click()

    await expectStatusOnAllPages(allPages, 'WAITING')
    // The clock stops by its own event; the next speaker comes with the state refetch after it.
    await expect(ctx.hostPage.getByTestId('speech-current-speaker')).not.toHaveAttribute(
      'data-seat',
      String(before),
    )
    const next = await currentSeat(ctx.hostPage)
    for (const page of allPages) {
      await expect(page.getByTestId('speech-current-speaker')).toHaveAttribute(
        'data-seat',
        String(next),
      )
      await expect(page.getByTestId(`speech-order-seat-${before}`)).toHaveAttribute(
        'data-state',
        'done',
      )
    }
    const state = await fetchGameState(ctx.hostPage, ctx.gameId)
    expect(state?.timer).toMatchObject({ running: false, remainingMs: 0 })
  })
})

// ─────────────────────────────────────────────────────────────────────────────
// Flow C: Reconnect mid-countdown recovers correct remaining
// ─────────────────────────────────────────────────────────────────────────────

describeGame('Flow C — reconnect mid-timer recovers correct remaining', (get) => {
  test('C.1 drive to the first speaker and start 75s timer', async () => {
    const ctx = get()
    await driveToFirstSpeaker(ctx)
    await ctx.hostPage.getByTestId('speech-start-75').click()
    await waitForTimerOnAllPages([ctx.hostPage], 70_000, 75_500)
  })

  test('C.2 wait 5s, one player reloads — recovers 65-71s remaining and the same speaker', async () => {
    const ctx = get()
    // Let ≥ 5 s of the 75 s timer run on the host's clock before the reload.
    await expect
      .poll(async () => (await getRemainingMsAll([ctx.hostPage]))[0], {
        intervals: [100],
        timeout: 10_000,
      })
      .toBeLessThanOrEqual(70_000)

    // Pick any non-host page to reload
    const playerPage = [...ctx.pages.values()].find((p) => p !== ctx.hostPage)
    if (!playerPage) throw new Error('no non-host page')
    await playerPage.reload()
    await expect(playerPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING', {
      timeout: 15_000,
    })

    const ms = (await getRemainingMsAll([playerPage]))[0]
    expect(ms).toBeGreaterThanOrEqual(65_000)
    expect(ms).toBeLessThanOrEqual(71_000)
    expect(await currentSeat(playerPage)).toBe(await currentSeat(ctx.hostPage))
  })
})

// ─────────────────────────────────────────────────────────────────────────────
// Flow D: the vote gate, and leaving DAY_DISCUSSION clears the countdown
// ─────────────────────────────────────────────────────────────────────────────

describeGame('Flow D — DAY_DISCUSSION exit cancels timer', (get) => {
  test('D.1 the speaker buys 本局VIP on the card and starts 3 minutes — the host cannot start the vote', async () => {
    const ctx = get()
    await driveToDay(ctx)
    const speaker = await browserPlayerSpeaks(ctx)

    // Not a VIP: 3:00 is locked on the speaker's card and absent from the host's.
    await expect(speaker.page.getByTestId('speech-vip-lock')).toBeVisible()
    await expect(speaker.page.getByTestId('speech-start-180')).toHaveCount(0)
    await expect(ctx.hostPage.getByTestId('speech-start-75')).toBeVisible()
    await expect(ctx.hostPage.getByTestId('speech-start-180')).toHaveCount(0)
    await expect(ctx.hostPage.getByTestId('speech-vip-lock')).toHaveCount(0)

    // Two taps buy it; 3:00 unlocks with no reload, and nothing starts by itself.
    const price = (await fetchGameState(speaker.page, ctx.gameId))?.timerVipLock?.price
    if (!price) throw new Error('the speaker who is not a VIP got no lock with a price')
    await grantCredits(speaker.page, speaker.userId, price)
    await speaker.page.getByTestId('speech-vip-lock').click()
    await expect(speaker.page.getByTestId('speech-vip-gives')).toBeVisible()
    await speaker.page.getByTestId('speech-vip-lock').click()
    await expect(speaker.page.getByTestId('speech-vip-now')).toBeVisible()
    await expect(speaker.page.getByTestId('speech-card')).toHaveAttribute('data-status', 'WAITING')

    // The backend tells the host nothing: the host's card offers 3:00 only after a reload,
    // and the speaker's card says so.
    await expect(speaker.page.getByTestId('speech-vip-host-reload')).toBeVisible()
    await expect(ctx.hostPage.getByTestId('speech-start-180')).toHaveCount(0)
    await ctx.hostPage.reload()
    await expect(ctx.hostPage.getByTestId('speech-start-180')).toBeVisible()

    await speaker.page.getByTestId('speech-start-180').click()
    await waitForTimerOnAllPages([ctx.hostPage, speaker.page], 175_000, 180_500)
    await expect(ctx.hostPage.getByTestId('day-start-vote')).toBeDisabled()
  })

  test('D.2 speeches done, host starts vote — no countdown is left on any client', async () => {
    const ctx = get()
    const allPages = new Map([['HOST', ctx.hostPage], ...ctx.pages])

    await finishDaySpeeches(ctx.hostPage)
    await expectStatusOnAllPages(everyPage(ctx), 'DONE')
    await ctx.hostPage.getByTestId('day-start-vote').click()

    // The speech card lives on the day screen; the voting screen has no countdown at
    // all. The backend snapshot proves the clock stopped.
    await verifyAllBrowsersPhase(allPages, 'VOTING', 10_000)
    for (const page of allPages.values()) {
      await expect(page.getByTestId('phase-countdown')).toHaveCount(0)
      await expect(page.getByTestId('speech-card')).toHaveCount(0)
    }
    const state = await fetchGameState(ctx.hostPage, ctx.gameId)
    expect(state?.timer).toMatchObject({ running: false, remainingMs: 0 })
  })
})
