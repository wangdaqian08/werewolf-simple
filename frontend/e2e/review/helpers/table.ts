/**
 * A "real table": one browser page per player, every day action through the DOM.
 * Nights go through the existing API night driver. `inSync` is the stuck check.
 */
import { type Browser, type BrowserContext, expect, type Page } from '@playwright/test'
import { type GameContext } from '../../real/helpers/multi-browser'
import { getConsoleLogin } from '../../real/helpers/shell-runner'
import { fetchGameState, waitForCondition } from '../../real/helpers/state-polling'
import { endSpeechViaDom } from '../../real/helpers/speeches'
import { BASE_URL } from '../../real/helpers/e2e-env'


export interface Table {
  ctx: GameContext
  /** userId → page (host included) */
  pages: Map<string, Page>
  hostId: string
  extraContexts: BrowserContext[]
  log: string[]
}

export type S = Record<string, any>

export async function openTable(browser: Browser, ctx: GameContext): Promise<Table> {
  const hostId = (await ctx.hostPage.evaluate(() => localStorage.getItem('userId'))) ?? ''
  const pages = new Map<string, Page>([[hostId, ctx.hostPage]])
  ctx.hostPage.on('console', (m) => {
    if (m.text().includes('Action failed')) console.warn(`[table HOST toast] ${m.text()}`)
  })
  const extraContexts: BrowserContext[] = []
  for (const bot of ctx.allBots) {
    if (bot.nick === 'Host' || bot.userId === hostId) continue
    const creds = getConsoleLogin(bot.nick, ctx.roomCode)
    const c = await browser.newContext()
    extraContexts.push(c)
    const p = await c.newPage()
    p.on('pageerror', (e) => console.warn(`[pageerror ${bot.nick}] ${e.message}`))
    p.on('console', (m) => {
      if (m.text().includes('Action failed')) console.warn(`[table ${bot.nick} toast] ${m.text()}`)
    })
    await p.goto(`${BASE_URL}/`)
    await p.evaluate(
      ({ jwt, nickname, userId }) => {
        localStorage.setItem('jwt', jwt)
        localStorage.setItem('nickname', nickname)
        localStorage.setItem('userId', userId)
      },
      { jwt: creds.jwt, nickname: creds.nickname, userId: creds.userId },
    )
    await p.goto(`${BASE_URL}/game/${ctx.gameId}`)
    pages.set(bot.userId, p)
  }
  return { ctx, pages, hostId, extraContexts, log: [] }
}

export async function closeTable(t: Table | undefined) {
  if (!t) return
  for (const c of t.extraContexts) await c.close().catch(() => {})
}

export const st = async (t: Table): Promise<S> =>
  (await fetchGameState(t.ctx.hostPage, t.ctx.gameId)) as S

export const subOf = (s: S): string =>
  s?.nightPhase?.subPhase ??
  s?.votingPhase?.subPhase ??
  s?.dayPhase?.subPhase ??
  s?.sheriffElection?.subPhase ??
  ''

export const seatOf = (s: S, userId: string): number =>
  (s.players as S[]).find((p) => p.userId === userId)?.seatIndex
export const idAt = (s: S, seat: number): string =>
  (s.players as S[]).find((p) => p.seatIndex === seat)?.userId
export const alive = (s: S): S[] => (s.players as S[]).filter((p) => p.isAlive)
export const pageAt = (t: Table, s: S, seat: number): Page => {
  const p = t.pages.get(idAt(s, seat))
  if (!p) throw new Error(`no page for seat ${seat}`)
  return p
}

/**
 * The stuck check: every page renders the backend's phase + sub-phase within 10 s.
 * On GAME_OVER every page must be on /result.
 * The backend is read again on every poll: a sub-phase that ends by itself (NIGHT/WAITING)
 * may be gone before the last page is checked; the page must then show the new one.
 */
export async function inSync(t: Table, label: string, timeout = 10_000): Promise<S> {
  let s = await st(t)
  for (const [uid, page] of t.pages) {
    if (s.phase === 'GAME_OVER') {
      await expect(page, `${label}: ${uid} on result`).toHaveURL(/\/result\//, { timeout })
      continue
    }
    await expect
      .poll(
        async () => {
          const w = page.getByTestId('game-wrap').first()
          const shown = (await w.count())
            ? `${await w.getAttribute('data-phase')}/${await w.getAttribute('data-phase-sub')}`
            : `no game-wrap (${page.url()})`
          s = await st(t)
          const want = `${s.phase}/${subOf(s)}`
          return shown === want || s.phase === 'GAME_OVER' ? 'in step' : `page ${shown}, backend ${want}`
        },
        { timeout, message: `${label}: page of ${uid} shows the backend phase` },
      )
      .toBe('in step')
    if (s.phase === 'GAME_OVER') {
      await expect(page, `${label}: ${uid} on result`).toHaveURL(/\/result\//, { timeout })
    }
  }
  const want = `${s.phase}/${subOf(s)}`
  t.log.push(`[sync] ${label} ${want} day=${s.dayNumber} alive=${alive(s).length}`)
  console.warn(`[table] ${label} → ${want} day=${s.dayNumber} alive=${alive(s).map((p) => p.seatIndex).join(',')}`)
  return s
}

export async function waitState(t: Table, pred: (s: S) => boolean, what: string, timeout = 30_000) {
  let last: S = {}
  await waitForCondition(
    async () => {
      last = await st(t)
      return pred(last)
    },
    what,
    timeout,
    250,
  ).catch((e) => {
    throw new Error(`${(e as Error).message} — last backend ${last.phase}/${subOf(last)}`)
  })
  return last
}

// ── Sheriff election, through the DOM ─────────────────────────────────────────
export async function sheriffSignupDom(t: Table, runSeats: number[]) {
  const s = await waitState(t, (x) => x.sheriffElection?.subPhase === 'SIGNUP', 'sheriff SIGNUP')
  for (const p of alive(s)) {
    const page = t.pages.get(p.userId)!
    const btn = page.getByTestId(runSeats.includes(p.seatIndex) ? 'sheriff-run' : 'sheriff-pass')
    await btn.click({ timeout: 10_000 })
  }
  // click() does not wait for the request: done means the server has closed the signup.
  await waitState(t, (x) => x.sheriffElection?.subPhase !== 'SIGNUP', 'sheriff signup closed')
}

/** hostDraw: the room is HOST_DRAW, so the host must draw the order (no order set by itself). */
export async function sheriffSpeechesDom(t: Table, opts: { letExpire?: boolean; hostDraw?: boolean } = {}) {
  let first = true
  for (let i = 0; i < 20; i++) {
    const s = await st(t)
    if (s.sheriffElection?.subPhase !== 'SPEECH') return
    const speaker = s.sheriffElection?.currentSpeakerId
    if (i === 0 && opts.hostDraw) expect(speaker, 'HOST_DRAW: no speaker until the host draws').toBeFalsy()
    if (!speaker) {
      // HOST_DRAW: host spins and picks a direction
      const spin = t.ctx.hostPage.getByTestId('sheriff-order-spin')
      if (opts.hostDraw) await expect(spin, 'HOST_DRAW: the host draw shows').toBeVisible({ timeout: 15_000 })
      // Gate: either the host draw shows, or the backend set the order itself (RANDOM).
      else
        await expect
          .poll(async () => (await spin.isVisible()) || !!(await st(t)).sheriffElection?.currentSpeakerId, {
            timeout: 15_000,
            message: 'sheriff order: host draw shown or order set',
          })
          .toBe(true)
      if (await spin.isVisible()) {
        await spin.click()
        await spin.click()
        await t.ctx.hostPage.getByTestId('sheriff-order-clockwise').click()
      }
      await waitState(t, (x) => !!x.sheriffElection?.currentSpeakerId || x.sheriffElection?.subPhase !== 'SPEECH', 'sheriff order set')
      continue
    }
    const sp = t.pages.get(speaker)!
    // The speaker starts their own clock
    await expect(sp.getByTestId('speech-card')).toHaveAttribute('data-status', 'WAITING', { timeout: 10_000 })
    await sp.locator('[data-testid^="speech-start-"]').first().click()
    await expect(t.ctx.hostPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING', { timeout: 10_000 })
    if (first && opts.letExpire) {
      // Let the countdown run out (75 s): the turn must pass by itself
      await waitState(t, (x) => x.sheriffElection?.currentSpeakerId !== speaker || x.sheriffElection?.subPhase !== 'SPEECH', 'sheriff speech expiry', 100_000)
    } else {
      await endSpeechViaDom(t.ctx.hostPage)
      await waitState(t, (x) => x.sheriffElection?.currentSpeakerId !== speaker || x.sheriffElection?.subPhase !== 'SPEECH', 'sheriff speech ended')
    }
    first = false
  }
}

export async function sheriffVoteDom(t: Table, forSeat: number | null) {
  const s = await waitState(t, (x) => x.sheriffElection?.subPhase === 'VOTING', 'sheriff VOTING')
  for (const [, page] of t.pages) {
    await waitForUi(page, 'VOTING')
    const vote = page.getByTestId('sheriff-vote')
    await vote.or(page.getByTestId('sheriff-candidate-no-vote')).or(page.getByTestId('sheriff-vote-forfeited')).first().waitFor({ timeout: 10_000 })
    if (!(await vote.count())) continue
    if (forSeat == null) {
      await page.getByTestId('sheriff-abstain').click()
      continue
    }
    const rows = page.getByTestId('sheriff-vote-row')
    const row = rows.and(page.locator(`[data-seat="${forSeat}"]`))
    await expect(row, `sheriff candidate row for seat ${forSeat}`).toHaveCount(1)
    await row.click()
    await vote.click()
  }
  void s
  const reveal = t.ctx.hostPage.getByTestId('sheriff-reveal-result')
  await expect(reveal).toBeEnabled({ timeout: 15_000 })
  await reveal.click()
  await waitState(t, (x) => x.phase !== 'SHERIFF_ELECTION' || ['RESULT', 'TIED'].includes(x.sheriffElection?.subPhase), 'sheriff tally')
}

// ── Day, through the DOM ──────────────────────────────────────────────────────
export async function revealDayDom(t: Table, opts: { doubleTap?: boolean } = {}) {
  const btn = t.ctx.hostPage.getByTestId('day-reveal-result')
  await btn.waitFor({ state: 'visible', timeout: 30_000 })
  if (opts.doubleTap) await btn.dblclick()
  else await btn.click()
  return waitState(t, (x) => x.phase !== 'DAY_DISCUSSION' || x.dayPhase?.subPhase !== 'RESULT_HIDDEN', 'day revealed')
}

/** The chooser sets the day order; each speaker starts their own clock; the host ends it. */
export async function daySpeechesDom(t: Table, opts: { expireIdx?: number; pauseIdx?: number } = {}) {
  let s = await waitState(t, (x) => !!x.speech || x.phase !== 'DAY_DISCUSSION', 'speech card')
  if (s.speech?.status === 'CHOOSING') {
    const chooser = t.pages.get(s.speech.chooserUserId) ?? t.ctx.hostPage
    const firstSeat = chooser.locator('[data-testid^="day-slot-"][data-pickable]').first()
    await firstSeat.waitFor({ state: 'visible', timeout: 10_000 })
    await firstSeat.click()
    await chooser.getByTestId('day-order-confirm').click()
    s = await waitState(t, (x) => x.speech?.status !== 'CHOOSING', 'day order set')
  }
  await runSpeechTurns(t, 'DAY', opts)
}

export async function runSpeechTurns(t: Table, stage: 'DAY' | 'PK', opts: { expireIdx?: number; pauseIdx?: number } = {}) {
  for (let i = 0; i < 20; i++) {
    const s = await st(t)
    if (!s.speech || s.speech.stage !== stage || s.speech.status === 'DONE') return
    const speaker = s.speech.currentSpeakerId as string
    const sp = t.pages.get(speaker)!
    await expect(sp.getByTestId('speech-card')).toHaveAttribute('data-status', 'WAITING', { timeout: 10_000 })
    await sp.locator('[data-testid^="speech-start-"]').first().click()
    await expect(t.ctx.hostPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING', { timeout: 10_000 })
    if (i === opts.pauseIdx) {
      await sp.getByTestId('speech-pause').click()
      await expect(t.ctx.hostPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'PAUSED', { timeout: 10_000 })
      await sp.getByTestId('speech-resume').click()
      await expect(t.ctx.hostPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING', { timeout: 10_000 })
    }
    const moved = (x: S) => !x.speech || x.speech.stage !== stage || x.speech.currentSpeakerId !== speaker || x.speech.status === 'DONE'
    if (i === opts.expireIdx) {
      await waitState(t, moved, `${stage} speech ${i} expiry`, 100_000)
    } else {
      await endSpeechViaDom(t.ctx.hostPage)
      await waitState(t, moved, `${stage} speech ${i} ended`)
    }
  }
}

export async function startVoteDom(t: Table, opts: { doubleTap?: boolean } = {}) {
  const btn = t.ctx.hostPage.getByTestId('day-start-vote')
  await expect(btn).toBeEnabled({ timeout: 15_000 })
  if (opts.doubleTap) await btn.dblclick()
  else await btn.click()
  return waitState(t, (x) => x.phase === 'DAY_VOTING', 'vote open')
}

/** votes: seat → target seat (null = abstain). Unlisted alive voters abstain. */
export async function voteRoundDom(t: Table, votes: Record<number, number | null>, opts: { doubleTapReveal?: boolean } = {}) {
  const s = await waitState(t, (x) => ['VOTING', 'RE_VOTING'].includes(x.votingPhase?.subPhase), 'voting open')
  const sub = s.votingPhase.subPhase
  for (const p of alive(s)) {
    const page = t.pages.get(p.userId)!
    await waitForUi(page, sub)
    const target = votes[p.seatIndex] ?? null
    const voteBtn = page.getByTestId('voting-vote')
    if (!(await voteBtn.count())) continue // PK candidate / no vote right
    // A PK candidate has no vote in the re-vote.
    if (await page.getByTestId('pk-stage-note').count()) continue
    if (target == null) {
      await page.getByTestId('voting-skip').click()
    } else {
      await page.getByTestId(`seat-${target}`).first().click()
      await expect(voteBtn).toBeEnabled({ timeout: 5_000 })
      await voteBtn.click()
    }
    await expect(page.getByTestId('voting-unvote')).toBeVisible({ timeout: 10_000 })
  }
  const reveal = t.ctx.hostPage.getByTestId('voting-reveal')
  await expect(reveal).toBeEnabled({ timeout: 15_000 })
  if (opts.doubleTapReveal) await reveal.dblclick()
  else await reveal.click()
  return waitState(t, (x) => x.phase !== 'DAY_VOTING' || x.votingPhase?.subPhase !== sub, 'tally revealed')
}

export async function waitForUi(page: Page, sub: string) {
  await page.locator(`[data-testid="game-wrap"][data-phase-sub="${sub}"]`).first().waitFor({ state: 'visible', timeout: 10_000 })
}

export async function continueToNightDom(t: Table, opts: { doubleTap?: boolean } = {}) {
  const btn = t.ctx.hostPage.getByTestId('voting-continue')
  await btn.waitFor({ state: 'visible', timeout: 15_000 })
  if (opts.doubleTap) await btn.dblclick()
  else await btn.click()
  return waitState(t, (x) => x.phase !== 'DAY_VOTING', 'left voting')
}
