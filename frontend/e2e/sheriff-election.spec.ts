import { expect, test } from '@playwright/test'

// ── Helpers ───────────────────────────────────────────────────────────────────

async function goToSheriffSignup(page: import('@playwright/test').Page) {
  await page.goto('/')
  await page.evaluate(() => localStorage.clear())
  await page.goto('/')
  await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('TestHost')
  await page
    .getByRole('button', { name: /創建房間|Create Room/i })
    .first()
    .click()
  await page.waitForURL(/\/create-room/, { timeout: 5000 })
  await page.getByRole('button', { name: /創建房間|Create Room/i }).click()
  await page.getByTestId('room-setup-done').click() // players & roles: keep the default board
  await page.waitForURL(/\/room\//, { timeout: 5000 })
  await page.getByRole('button', { name: /Debug: Launch Game/i }).waitFor({ state: 'visible' })
  // Start game with sheriff enabled (default)
  await page.evaluate(() => (window as any).__debug.gameStart())
  await page.waitForURL(/\/game\//, { timeout: 5000 })
  await page
    .getByRole('button', { name: /揭示我的身份|Reveal Role/i })
    .waitFor({ state: 'visible', timeout: 3000 })
  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).click()
  // Navigate to sheriff SIGNUP phase
  await page.getByRole('button', { name: 'Skip → Sheriff' }).click()
  await expect(page.getByTestId('sheriff-decision-progress')).toBeVisible()
}

// ── Test 1: run → withdraw toggles between Run/Pass and Withdraw buttons ─────
//
// 2026-05-11 behaviour change: SIGNUP no longer renders per-candidate rows.
// The visible state we can assert is the action button affordance.

test('run then withdraw toggles the action buttons', async ({ page }) => {
  await goToSheriffSignup(page)

  // Initial state: Run + Pass visible, Withdraw hidden
  await expect(page.getByRole('button', { name: /(?:參選|Run for Sheriff)/i })).toBeVisible()
  await expect(page.getByRole('button', { name: /(?:撤回|Withdraw)/i })).not.toBeVisible()

  // Run for sheriff → Withdraw appears, Run hides
  await page.getByRole('button', { name: /(?:參選|Run for Sheriff)/i }).click()
  await expect(page.getByRole('button', { name: /(?:撤回|Withdraw)/i })).toBeVisible()
  await expect(page.getByRole('button', { name: /(?:參選|Run for Sheriff)/i })).not.toBeVisible()

  // Click Withdraw → Run reappears (treated as pass — Pass button stays hidden
  // since hasPassed=true).
  await page.getByRole('button', { name: /(?:撤回|Withdraw)/i }).click()
  await expect(page.getByRole('button', { name: /(?:參選|Run for Sheriff)/i })).toBeVisible()
  await expect(page.getByRole('button', { name: /(?:撤回|Withdraw)/i })).not.toBeVisible()
})

// ── Test 2: pass button changes to Passed state ───────────────────────────────

test('pass button changes to Passed state', async ({ page }) => {
  await goToSheriffSignup(page)

  // Both Run for Sheriff and Pass should be visible initially
  await expect(page.getByRole('button', { name: /(?:參選|Run for Sheriff)/i })).toBeVisible()
  await expect(page.getByRole('button', { name: /放棄|Pass/, exact: true })).toBeVisible()

  // Click "放棄 / Pass"
  await page.getByRole('button', { name: /放棄|Pass/, exact: true }).click()
  await expect(page.getByTestId('sheriff-decision-progress')).toContainText(/6\s*\/\s*8/)

  // The "Pass" button disappears after clicking it
  await expect(page.getByRole('button', { name: /放棄|Pass/, exact: true })).not.toBeVisible()
  // "Run for Sheriff" stays visible — player can still change their mind
  await expect(page.getByRole('button', { name: /(?:參選|Run for Sheriff)/i })).toBeVisible()
})

// ── Test 3: the host is the current speaker: the speech card, no "next speaker" ──

test('host speaking: the speech card with start buttons, no Next Speaker', async ({ page }) => {
  await goToSheriffSignup(page)

  // Use the debug helper to jump to SPEECH_CANDIDATE preset where currentSpeakerId === u1 (the host/You)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('SPEECH_CANDIDATE'))

  // The speech card shows it is my turn (currentSpeakerId === myUserId) and waits for a start
  await expect(page.getByTestId('speech-card')).toHaveAttribute('data-status', 'WAITING')
  await expect(page.getByTestId('speech-current-speaker')).toHaveAttribute('data-seat', '1')
  await expect(page.getByTestId('speech-start-75')).toBeVisible()
  // 3:00 is for a VIP (本局VIP) only: locked until I buy it here, in two taps.
  await expect(page.getByTestId('speech-start-180')).toHaveCount(0)
  await page.getByTestId('speech-vip-lock').click()
  await expect(page.getByTestId('speech-vip-gives')).toBeVisible()
  await page.getByTestId('speech-vip-lock').click()
  await expect(page.getByTestId('speech-vip-now')).toBeVisible()
  // I am the host here: my own page already shows 3:00, so no "the host must reload" line.
  await expect(page.getByTestId('speech-vip-host-reload')).toHaveCount(0)
  await expect(page.getByTestId('speech-start-180')).toBeVisible()
  await expect(page.getByTestId('speech-vip-lock')).toHaveCount(0)
  await expect(page.getByTestId('speech-card')).toHaveAttribute('data-status', 'WAITING')

  // "退出競選 / Quit Campaign" button should be visible
  await expect(page.getByTestId('sheriff-quit')).toBeVisible()

  // No "下一位 / Next Speaker": the turn passes on time-up or the host's force-end
  await expect(page.getByTestId('sheriff-advance-speech')).toHaveCount(0)
  await page.getByTestId('speech-start-75').click()
  await expect(page.getByTestId('speech-card')).toHaveAttribute('data-status', 'RUNNING')
  await page.getByTestId('speech-end').click()
  await page.getByTestId('speech-end-confirm').click()
  await expect(page.getByTestId('speech-current-speaker')).not.toHaveAttribute('data-seat', '1')
})

// ── Host draws the first speaker, picks a direction, the order appears ──────

test('host draws a first speaker and picks counter-clockwise; speeches start from that seat', async ({
  page,
}) => {
  await goToSheriffSignup(page)
  // SPEECH with 3 campaigners and no speaker yet; the host (u1) is not running
  await page.evaluate(() => (window as any).__debug.sheriffPhase('SPEECH_ORDER'))

  const spin = page.getByTestId('sheriff-order-spin')
  const ccw = page.getByTestId('sheriff-order-counter_clockwise')
  await expect(page.getByTestId('sheriff-order-number')).toHaveText('?')
  await expect(ccw).toBeDisabled()
  await expect(page.getByTestId('sheriff-quit')).toHaveCount(0) // host is not a candidate

  await spin.click() // start
  await expect(ccw).toBeDisabled()
  await spin.click() // stop
  await expect(ccw).toBeEnabled()
  const seat = (await page.getByTestId('sheriff-order-number').textContent())?.trim()

  await ccw.click()

  await expect(spin).toHaveCount(0)
  // The speech card replaces the draw: the drawn seat speaks first, three seats in the order.
  await expect(page.getByTestId('speech-current-speaker')).toHaveAttribute('data-seat', `${seat}`)
  await expect(page.getByTestId('speech-order').locator('[data-state]')).toHaveCount(3)
  await expect(page.getByTestId(`speech-order-seat-${seat}`)).toHaveAttribute(
    'data-state',
    'current',
  )
  await expect(page.getByTestId('sheriff-advance-speech')).toHaveCount(0) // no "next speaker" button
})

// ── Test 4: Reveal Result stays visible (disabled) when host quit campaign ────
// Bug: when host was a candidate but quit during speech, Reveal Result disappeared
// because the button was hidden behind v-if="allVoted" and host can't vote.
// Fix: always show to host, just disable when !allVoted.

test('Reveal Result stays visible disabled when host quit campaign and others not voted', async ({
  page,
}) => {
  await goToSheriffSignup(page)

  // Jump to VOTING state where host (u1) quit campaign — canVote=false, allVoted=false
  await page.evaluate(() => (window as any).__debug.sheriffPhase('VOTING_HOST_QUIT'))

  // Host sees "已放棄投票 / Vote forfeited" (can't vote)
  await expect(page.getByRole('button', { name: /(?:已放棄投票|Vote forfeited)/i })).toBeVisible()

  // Reveal Result must be visible (not hidden) even though allVoted=false
  const revealBtn = page.getByRole('button', { name: /(?:揭曉結果|Reveal Result)/i })
  await expect(revealBtn).toBeVisible()
  // It should be disabled because not everyone has voted yet
  await expect(revealBtn).toBeDisabled()
})

// ── Test 5: vote progress shows and Reveal Result enables after abstaining ────
// Bug: "Give Up Vote" had no UI effect; vote count wasn't shown; allVoted never true.
// Fix: backend counts abstained as voted; voteProgress shown; locked state after abstain.

test('vote count shows and Reveal Result enables after Give Up Vote', async ({ page }) => {
  await goToSheriffSignup(page)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('VOTING'))

  // The shared vote count shows "x / y 已投票" (the same chip as the day vote)
  await expect(page.getByTestId('vote-count')).toHaveText(/2\s*\/\s*6/)

  // Reveal Result is visible but disabled (not all voted)
  const revealBtn = page.getByRole('button', { name: /(?:揭曉結果|Reveal Result)/i })
  await expect(revealBtn).toBeVisible()
  await expect(revealBtn).toBeDisabled()

  // Click "Give Up Vote"
  await page.getByRole('button', { name: /(?:放棄投票|Give Up Vote)/i }).click()

  // Locked state: "已棄票 / Abstained" shown, vote buttons gone
  await expect(page.getByText(/(?:已棄票|Abstained)/i)).toBeVisible()
  await expect(page.getByRole('button', { name: /(?:放棄投票|Give Up Vote)/i })).not.toBeVisible()

  // Reveal Result is now enabled
  await expect(revealBtn).toBeEnabled()
})

// ── Vote status for all: who has voted, who has not, who does not vote ───────
// Mock VOTING: u2 quit in the speech, u6 runs, u4 is dead; u3 and u7 have voted.

test('every player sees who has voted in the sheriff vote; an abstention looks like a vote', async ({
  page,
}) => {
  await goToSheriffSignup(page)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('VOTING'))

  const seat = (n: number) => page.getByTestId('vote-status-grid').locator(`[data-seat="${n}"]`)
  await expect(seat(3)).toHaveClass(/slot-ready/)
  await expect(seat(7)).toHaveClass(/slot-ready/)
  await expect(seat(1)).toHaveClass(/slot-alive/)
  await expect(seat(2)).toHaveClass(/slot-waiting/) // quit in the speech: no vote
  await expect(seat(6)).toHaveClass(/slot-waiting/) // candidate: no vote
  await expect(seat(4)).toHaveClass(/slot-dead/)

  await page.getByTestId('sheriff-abstain').click()
  await expect(seat(1)).toHaveClass(/slot-ready/)
  await expect(page.getByTestId('vote-count')).toHaveText(/6\s*\/\s*6/)
})

// ── Test 6: abstaining clears previously selected candidate ──────────────────
// Bug: after clicking Give Up Vote, the previously selected row stayed highlighted
// because election.myVote is undefined → (myVote ?? selectedId) still resolved to selectedId.

test('abstaining clears previously selected candidate highlight', async ({ page }) => {
  await goToSheriffSignup(page)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('VOTING'))

  // Select a candidate (Tom, u6)
  await page.locator('.vote-row').filter({ hasText: 'Tom' }).click()

  // Verify Tom row is selected
  await expect(page.locator('.vote-row-selected')).toBeVisible()

  // Click Give Up Vote
  await page.getByRole('button', { name: /(?:放棄投票|Give Up Vote)/i }).click()

  // Locked abstain badge shown
  await expect(page.getByText(/(?:已棄票|Abstained)/i)).toBeVisible()
  // No row should be selected anymore
  await expect(page.locator('.vote-row-selected')).not.toBeVisible()
})

// ── Test 7: cannot select self when voting as a candidate ────────────────────
// Bug: player could vote for themselves.
// Fix: self-row has vote-row-self class (cursor: not-allowed); click does nothing.

test('cannot select self when voting as a candidate', async ({ page }) => {
  await goToSheriffSignup(page)

  // Jump to VOTING state where u1 (host/me) is a running candidate
  await page.evaluate(() => (window as any).__debug.sheriffPhase('VOTING_WITH_HOST_CANDIDATE'))

  // u1's row (nickname '我') should have .vote-row-self class
  const selfRow = page.locator('.vote-row-self')
  await expect(selfRow).toBeVisible()

  // Clicking the self row should NOT select it
  await selfRow.click()

  // No selection state on the self row
  await expect(selfRow).not.toHaveClass(/vote-row-selected/)
  // Confirm Vote button stays disabled (nothing selected)
  await expect(page.getByRole('button', { name: /(?:確認投票|Confirm Vote)/i })).toBeDisabled()
})

// ── Test 8: quit candidates must NOT appear in final result columns ────────────
// Bug: buildResult() iterates ALL candidates including QUIT ones, so speech-quitters
// appear in the result tally with 0 votes.
// Fix: filter to status === RUNNING before building tally.

test('quit candidate does not appear as a vote column in result', async ({ page }) => {
  await goToSheriffSignup(page)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('RESULT'))

  // RESULT screen should be shown
  await expect(page.getByText(/警長當選/i)).toBeVisible()

  // Running candidates (Tom, Alice, Bob) appear as their own vote columns
  await expect(page.locator('.vote-col-name', { hasText: 'Tom' })).toBeVisible()
  await expect(page.locator('.vote-col-name', { hasText: 'Alice' })).toBeVisible()
  await expect(page.locator('.vote-col-name', { hasText: 'Bob' })).toBeVisible()

  // Eve quit during SPEECH — she must NOT appear as a vote column of her own,
  // but IS shown inside the "退出競選" quit column
  await expect(page.locator('.vote-col-name', { hasText: 'Eve' })).not.toBeVisible()
  await expect(page.locator('.vote-col-quit')).toBeVisible()
  await expect(page.locator('.vote-col-quit').getByText('Eve')).toBeVisible()
})

// ── Test 9: row click immediately highlights candidate (no server call needed) ─
// Bug: clicking Confirm Vote had no visible feedback because the old design went
// straight to a server call with no local UI state. The Confirm Vote button stayed
// disabled and no row was highlighted.
// Fix: row click sets local `selectedId` ref for instant visual selection;
// only Confirm Vote sends the server call.

test('selecting a candidate immediately highlights the row and enables Confirm Vote', async ({
  page,
}) => {
  await goToSheriffSignup(page)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('VOTING'))

  // Before any selection: no row highlighted, Confirm Vote disabled
  await expect(page.locator('.vote-row-selected')).not.toBeVisible()
  await expect(page.getByRole('button', { name: /(?:確認投票|Confirm Vote)/i })).toBeDisabled()

  // Click Tom's candidate row
  await page.locator('.vote-row').filter({ hasText: 'Tom' }).click()

  // Row is immediately highlighted — no server roundtrip needed
  await expect(page.locator('.vote-row-selected')).toBeVisible()
  // Confirm Vote is now enabled
  await expect(page.getByRole('button', { name: /(?:確認投票|Confirm Vote)/i })).toBeEnabled()
})

// ── Test 10: Confirm Vote transitions to locked voted state ───────────────────
// Bug: after clicking Confirm Vote the UI showed no change — locked "已投票" state
// was never shown because there was no `myVote` field update fed back from the mock.
// Fix: SHERIFF_VOTE action returns updated state with myVote set; component renders
// the locked voted badge showing the confirmed candidate's name.

test('Confirm Vote shows locked voted badge with candidate name', async ({ page }) => {
  await goToSheriffSignup(page)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('VOTING'))

  // Select Tom
  await page.locator('.vote-row').filter({ hasText: 'Tom' }).click()

  // Confirm the vote
  await page.getByRole('button', { name: /(?:確認投票|Confirm Vote)/i }).click()

  // Locked state: "已投票 — Tom" badge visible
  await expect(page.locator('.voted-badge')).toBeVisible()
  await expect(page.locator('.voted-badge')).toContainText('已投票')
  await expect(page.locator('.voted-badge')).toContainText('Tom')

  // Vote action buttons are gone
  await expect(page.getByRole('button', { name: /(?:確認投票|Confirm Vote)/i })).not.toBeVisible()
  await expect(page.getByRole('button', { name: /(?:放棄投票|Give Up Vote)/i })).not.toBeVisible()
})

// ── Test 11: result tally columns are sorted from high votes to low ───────────
// Improvement: the vote result screen should rank candidates by votes descending
// so the winner column is always first and comparison is natural.
// Fix: sortedTally computed property sorts result.tally by votes descending.

test('result tally columns are sorted highest votes first', async ({ page }) => {
  await goToSheriffSignup(page)
  await page.evaluate(() => (window as any).__debug.sheriffPhase('RESULT'))

  await expect(page.getByText(/警長當選/i)).toBeVisible()

  // Collect vote count numbers from tally columns in DOM order.
  // The mock result has Tom(5), Alice(3), Bob(2) — winner first.
  const countTexts = await page.locator('.vote-col-count').allInnerTexts()
  const numericCounts = countTexts.map((t) => parseInt(t.trim(), 10)).filter((n) => !isNaN(n))

  // Must be in descending order
  for (let i = 0; i < numericCounts.length - 1; i++) {
    expect(numericCounts[i]).toBeGreaterThanOrEqual(numericCounts[i + 1])
  }

  // Sanity: we got at least 2 numeric counts from the mock (Tom, Alice, Bob)
  expect(numericCounts.length).toBeGreaterThanOrEqual(2)
})

// ── Debug panel: Voting / Tied buttons reach their sub-phases ─────────────────
// The Voting button used to send the unknown preset 'DAY_VOTING' (the mock
// replied 400 and the screen silently stayed put), and TIED had no preset.

test('debug panel Voting and Tied buttons open those sheriff sub-phases', async ({ page }) => {
  await goToSheriffSignup(page)
  const wrap = page.locator('.game-wrap')

  await page.getByTestId('debug-sheriff-voting').click()
  await expect(wrap).toHaveAttribute('data-phase-sub', 'VOTING')
  await expect(page.getByTestId('sheriff-reveal-result')).toBeVisible()
  await expect(page.getByTestId('vote-count')).toHaveText(/2\s*\/\s*6/)

  await page.getByTestId('debug-sheriff-tied').click()
  await expect(wrap).toHaveAttribute('data-phase-sub', 'TIED')
  await expect(page.getByTestId('sheriff-appoint')).toBeVisible()
})

// ── Round 2 after a tie: the tied candidates speak again, then the re-vote ─────
// The backend sends pkCandidates; the screen shows the round-2 banner and lets a
// voter pick only a tied candidate.

test('round 2: tie speeches show the banner and the tie-break hint, the re-vote lists only the tied', async ({
  page,
}) => {
  await goToSheriffSignup(page)
  const wrap = page.locator('.game-wrap')

  await page.getByTestId('debug-sheriff-revote-speech').click()
  await expect(wrap).toHaveAttribute('data-phase-sub', 'SPEECH')
  await expect(page.getByTestId('sheriff-round2-banner')).toBeVisible()
  await expect(page.getByTestId('sheriff-pk-speech-hint')).toBeVisible()
  await expect(page.getByTestId('sheriff-quit')).toHaveCount(0)

  await page.getByTestId('debug-sheriff-revote').click()
  await expect(wrap).toHaveAttribute('data-phase-sub', 'VOTING')
  await expect(page.getByTestId('sheriff-round2-banner')).toBeVisible()
  await expect(page.getByTestId('sheriff-vote-row')).toHaveCount(2)
  await page.getByTestId('sheriff-vote-row').first().click()
  await expect(page.getByTestId('sheriff-vote')).toBeEnabled()
})
