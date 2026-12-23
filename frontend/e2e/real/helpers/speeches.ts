/**
 * Speech helpers for specs whose subject is NOT the speeches.
 *
 * The host cannot start the vote until every day speech is done, and a tied vote opens
 * PK speeches before the re-vote. These helpers get a game past both, with the host's own
 * token and the real action endpoint: set the order, then start and force-end each speech.
 * The speech rules themselves are covered by host-countdown.spec.ts (through the UI) and by
 * the backend's SpeechServiceTest / SpeechFlowIntegrationTest.
 *
 * No fixed sleeps: each helper polls the backend state until the stage is over.
 */
import { expect, type Page } from '@playwright/test'

const scale = (ms: number): number => (process.env.CI ? ms * 2 : ms)

type Outcome = 'DONE' | 'NO_SPEECHES' | 'NOT_YET'

/** One pass, inside the host's page. Returns where the speeches stand afterwards. */
function driveSpeeches(hostPage: Page, stage: 'DAY' | 'PK'): Promise<Outcome> {
  return hostPage.evaluate(async (stage): Promise<Outcome> => {
    const gameId = location.pathname.split('/').filter(Boolean).pop()
    const token = localStorage.getItem('jwt')
    if (!gameId || !token) return 'NOT_YET'
    const headers = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }
    const state = async () => (await fetch(`/api/game/${gameId}/state`, { headers })).json()
    const act = (actionType: string, targetUserId?: string, payload?: Record<string, unknown>) =>
      fetch('/api/game/action', {
        method: 'POST',
        headers,
        body: JSON.stringify({ gameId: Number(gameId), actionType, targetUserId, payload }),
      })

    let s = await state()
    if (stage === 'PK') {
      // Decisive tally, a second tie (the game left DAY_VOTING) or the re-vote already open.
      if (s.phase !== 'DAY_VOTING' || s.votingPhase?.subPhase !== 'PK_SPEECH') return 'NO_SPEECHES'
    } else {
      if (s.phase !== 'DAY_DISCUSSION' || s.daySkipVoting) return 'NO_SPEECHES'
      if (s.dayPhase?.subPhase !== 'RESULT_REVEALED') return 'NOT_YET'
    }
    if (s.speech?.status === 'CHOOSING') {
      // The backend says which orders are on offer today (from last night's dead and the
      // sheriff): take the first, by its side and who speaks first.
      const option = s.speech.orderChoice?.options?.[0] as
        | { side: string; firstUserId: string }
        | undefined
      if (!option) return 'NOT_YET'
      await act('DAY_SET_SPEECH_ORDER', option.firstUserId, { side: option.side })
      s = await state()
    }
    for (let i = 0; i < 40 && s.speech && s.speech.status !== 'DONE'; i++) {
      if (s.speech.status === 'WAITING')
        await act('SPEECH_START', undefined, { durationSeconds: s.timerPresetsSeconds[0] })
      await act('SPEECH_END')
      s = await state()
    }
    // PK: the card is gone once the re-vote is open. DAY: the card stays, marked DONE.
    if (stage === 'PK') return s.speech ? 'NOT_YET' : 'DONE'
    return s.speech?.status === 'DONE' ? 'DONE' : 'NOT_YET'
  }, stage)
}

/**
 * Ends every day speech so the host's "start vote" button becomes usable. Does nothing on
 * a day with no vote (自爆, a winning duel) or outside DAY_DISCUSSION.
 */
export async function finishDaySpeeches(hostPage: Page): Promise<void> {
  const last: { outcome: Outcome } = { outcome: 'NOT_YET' }
  await expect
    .poll(async () => (last.outcome = await driveSpeeches(hostPage, 'DAY')), {
      timeout: scale(30_000),
    })
    .not.toBe('NOT_YET')
  if (last.outcome === 'DONE')
    await expect(hostPage.getByTestId('day-start-vote')).toBeEnabled({ timeout: scale(10_000) })
}

/**
 * After a tally: if it was a tie, ends the PK speeches so the re-vote (RE_VOTING) opens.
 * Call it once the tally outcome is in the backend state (the sub-phase left VOTING);
 * it returns at once when there is no PK stage.
 */
export async function finishPkSpeeches(hostPage: Page): Promise<void> {
  await expect
    .poll(() => driveSpeeches(hostPage, 'PK'), { timeout: scale(30_000) })
    .not.toBe('NOT_YET')
}

/**
 * The host ends the current speech through the speech card, as a host does in a real
 * game: start the countdown if it has not started, then force-end with its two taps.
 * The caller waits for what it expects next (the next speaker, or the stage ending).
 */
export async function endSpeechViaDom(hostPage: Page): Promise<void> {
  const card = hostPage.getByTestId('speech-card')
  await expect(card).toHaveAttribute('data-status', /WAITING|RUNNING|PAUSED/, {
    timeout: scale(10_000),
  })
  // Retried as a whole: when the card was still showing the previous speaker's stopped
  // clock, the first tap on "end" only arms a button that then goes away with that
  // speaker. Nothing was sent, so the next pass starts and ends the right speech.
  await expect(async () => {
    if ((await card.getAttribute('data-status')) === 'WAITING') {
      await hostPage.locator('[data-testid^="speech-start-"]').first().click({ timeout: 5_000 })
      await expect(card).toHaveAttribute('data-status', 'RUNNING', { timeout: 5_000 })
    }
    if (!(await hostPage.getByTestId('speech-end-confirm').count()))
      await hostPage.getByTestId('speech-end').click({ timeout: 5_000 })
    await hostPage.getByTestId('speech-end-confirm').click({ timeout: 5_000 })
  }).toPass({ timeout: scale(30_000) })
}

/**
 * The chooser (the sheriff, or the host when there is none) sets the day speech order
 * through the UI: tap a seat first when the page asks for one (deaths apart or a night with
 * no death, and no sheriff), pick the side, confirm. Which orders are on offer is the
 * backend's decision. Returns the seat that speaks first.
 */
export async function setDayOrderViaDom(
  chooserPage: Page,
  side: 'left' | 'right' = 'left',
): Promise<number> {
  const sideButton = chooserPage.getByTestId(`day-order-${side}`)
  await sideButton.waitFor({ state: 'visible', timeout: scale(10_000) })
  // Shut until a seat is tapped: the footer is on screen, so this reads a settled state.
  if (await sideButton.isDisabled()) await chooserPage.locator('.seat-pickable').first().click()
  await sideButton.click()
  const first = chooserPage.getByTestId('speech-order-preview').locator('.speech-n').first()
  await expect(first).toBeVisible()
  const seat = Number(await first.innerText())
  await chooserPage.getByTestId('day-order-confirm').click()
  await expect(chooserPage.getByTestId('speech-card')).toHaveAttribute('data-status', 'WAITING', {
    timeout: scale(10_000),
  })
  return seat
}

/**
 * What the host's footer shows on an ordinary revealed day: the order picker while the host
 * must set the speech order (no sheriff), otherwise the "start vote" button.
 */
export const hostDayFooter = (hostPage: Page) =>
  hostPage.getByTestId('day-start-vote').or(hostPage.getByTestId('day-order-confirm'))
