import {expect, test} from '@playwright/test'

// Navigate to game view with a specific day phase scenario loaded
async function loadScenario(
  page: import('@playwright/test').Page,
  scenario: string,
) {
  await page.goto('/')
  await page.evaluate(() => localStorage.clear())
  await page.goto('/')
  await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('TestHost')
  await page.getByRole('button', { name: /創建房間|Create Room/i }).first().click()
  await page.waitForURL(/\/create-room/, { timeout: 5000 })
  await page.getByRole('button', { name: /創建房間|Create Room/i }).click()
  await page.getByTestId('room-setup-done').click() // players & roles: keep the default board

  // Wait for room view and STOMP subscription to be ready
  await page.waitForURL(/\/room\//, { timeout: 5000 })
  await page.getByRole('button', { name: /Debug: Launch Game/i }).waitFor({ state: 'visible' })

  // Start game via debug button (uses mocked axios, not raw fetch)
  await page.getByRole('button', { name: /Debug: Launch Game/i }).click()
  await page.waitForURL(/\/game\//, { timeout: 5000 })

  // Wait for role reveal card to appear (mock delay 50ms + STOMP 100ms internal delay)
  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).waitFor({ state: 'visible', timeout: 3000 })

  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).click()

  // Load the scenario via debug panel button — STOMP subscription is now ready
  await page.getByRole('button', { name: scenarioLabel(scenario), exact: true }).click()
  await expect(page.locator('.day-wrap')).toBeVisible()
}

function scenarioLabel(scenario: string): string {
  const labels: Record<string, string> = {
    HOST_HIDDEN: 'Host·Hidden',
    HOST_REVEALED: 'Host·Revealed',
    DEAD: 'Dead',
    ALIVE_HIDDEN: 'Alive·Hidden',
    ALIVE_REVEALED: 'Alive·Revealed',
    GUEST: 'Guest',
  }
  return labels[scenario] ?? scenario
}

// ── HOST view ─────────────────────────────────────────────────────────────────

test('host sees 顯示結果 button when result is hidden', async ({ page }) => {
  await loadScenario(page, 'HOST_HIDDEN')
  await expect(page.getByRole('button', { name: /顯示結果/ })).toBeVisible()
})

test('host does not see kill banner before revealing result', async ({ page }) => {
  await loadScenario(page, 'HOST_HIDDEN')
  await expect(page.locator('.banner-kill')).not.toBeVisible()
})

test('host sees kill banner after revealing result', async ({ page }) => {
  await loadScenario(page, 'HOST_REVEALED')
  await expect(page.locator('.banner-kill')).toBeVisible()
})

/** Mock shortcut: every day speech is done (the real flow is driven in e2e/real). */
const finishSpeeches = (page: import('@playwright/test').Page) =>
  page.evaluate(() => (window as unknown as { __debug: { daySpeech: (p: string) => void } }).__debug.daySpeech('DONE'))

test('host first sets the speech order; 開始投票 is usable once every speech is done', async ({ page }) => {
  await loadScenario(page, 'HOST_REVEALED')
  // No sheriff in this mock game: the host chooses. The footer holds the order picker.
  await expect(page.getByTestId('speech-card')).toHaveAttribute('data-status', 'CHOOSING')
  await expect(page.getByTestId('day-order-confirm')).toBeDisabled()
  await expect(page.getByTestId('day-start-vote')).toHaveCount(0)

  await page.locator('.seat-pickable').first().click()
  await page.getByTestId('day-order-confirm').click()
  await expect(page.getByTestId('speech-card')).toHaveAttribute('data-status', 'WAITING')
  await expect(page.getByTestId('day-start-vote')).toBeDisabled() // speeches still open

  await finishSpeeches(page)
  await expect(page.getByTestId('day-start-vote')).toBeEnabled()
})

test('host does not see vote or 棄權 buttons in day phase', async ({ page }) => {
  await loadScenario(page, 'HOST_REVEALED')
  await expect(page.getByRole('button', { name: /^(?:投票|Vote)$/ })).not.toBeVisible()
  await expect(page.getByRole('button', { name: /^棄權$/ })).not.toBeVisible()
})

test('clicking 開始投票 transitions all players to voting screen with 投票 and 棄權 buttons', async ({
  page,
}) => {
  await loadScenario(page, 'HOST_REVEALED')
  await finishSpeeches(page)
  await page.getByTestId('day-start-vote').click()

  await expect(page.getByRole('button', { name: /^(?:投票|Vote)$/i })).toBeVisible()
  await expect(page.getByRole('button', { name: /棄權/i })).toBeVisible()
})

// ── DEAD view ─────────────────────────────────────────────────────────────────

test('dead player sees elimination banner', async ({ page }) => {
  await loadScenario(page, 'DEAD')
  await expect(page.locator('.banner-info')).toBeVisible()
})

test('dead player sees kill banner after result is revealed', async ({ page }) => {
  await loadScenario(page, 'DEAD')
  await expect(page.locator('.banner-kill')).toBeVisible()
})

test('dead player sees voting disabled button', async ({ page }) => {
  await loadScenario(page, 'DEAD')
  await expect(page.getByRole('button', { name: /投票已禁用/ })).toBeDisabled()
})

// ── ALIVE view ────────────────────────────────────────────────────────────────

test('alive player sees waiting hint before result is revealed', async ({ page }) => {
  await loadScenario(page, 'ALIVE_HIDDEN')
  await expect(page.getByText(/等待房主公佈結果/)).toBeVisible()
  await expect(page.getByRole('button', { name: /投票/ })).not.toBeVisible()
})

test('alive player sees kill banner after result is revealed', async ({ page }) => {
  await loadScenario(page, 'ALIVE_REVEALED')
  await expect(page.locator('.banner-kill')).toBeVisible()
})

test('alive player sees waiting hint after result is revealed', async ({ page }) => {
  await loadScenario(page, 'ALIVE_REVEALED')
  // While the order is awaited the card says who decides.
  await expect(page.getByTestId('speech-wait-chooser')).toBeVisible()
  await finishSpeeches(page)
  // Vote buttons are now in VotingPhase — DayPhase shows waiting hint
  await expect(page.getByText(/等待房主開始投票/)).toBeVisible()
  await expect(page.getByRole('button', { name: /投票/ })).not.toBeVisible()
})

// ── REGRESSION: guest joining via room join should not see host UI ─────────────

async function joinAsGuestAndStartGame(page: import('@playwright/test').Page) {
  await page.goto('/')
  await page.evaluate(() => localStorage.clear())
  await page.goto('/')
  await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('GuestUser')
  await page.getByPlaceholder(/房間號|Room code/).fill('789')
  await page.getByRole('button', { name: /加入|Join/i }).click()

  await page.waitForURL(/\/room\//, { timeout: 5000 })
  await page.getByRole('button', { name: /Debug: Launch Game/i }).waitFor({ state: 'visible' })

  await page.getByRole('button', { name: /Debug: Launch Game/i }).click()
  await page.waitForURL(/\/game\//, { timeout: 5000 })
  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).waitFor({ state: 'visible', timeout: 3000 })

  await page.getByRole('button', { name: /揭示我的身份|Reveal Role/i }).click()
}

test('guest joined via room join does not see 顯示結果 on day hidden', async ({ page }) => {
  await joinAsGuestAndStartGame(page)
  await page.getByRole('button', { name: /^Hidden$/ }).click()
  await expect(page.locator('.day-wrap')).toBeVisible()
  await expect(page.getByRole('button', { name: /顯示結果/ })).not.toBeVisible()
  await expect(page.getByText(/等待房主公佈結果/)).toBeVisible()
})

test('guest joined via room join does not see 顯示結果 on day revealed', async ({ page }) => {
  await joinAsGuestAndStartGame(page)
  await page.locator('[data-testid="debug-day-btns"]').getByRole('button', { name: 'Revealed' }).click()
  await expect(page.locator('.day-wrap')).toBeVisible()
  await expect(page.getByRole('button', { name: /顯示結果/ })).not.toBeVisible()
  // Vote buttons are now in VotingPhase — DayPhase shows waiting hint for non-host
  await finishSpeeches(page)
  await expect(page.getByText(/等待房主開始投票/)).toBeVisible()
})

// ── GUEST view ────────────────────────────────────────────────────────────────

test('guest sees waiting hint', async ({ page }) => {
  await loadScenario(page, 'GUEST')
  await expect(page.getByText(/等待房主公佈結果/)).toBeVisible()
})

test('guest sees no action buttons', async ({ page }) => {
  await loadScenario(page, 'GUEST')
  await expect(page.getByRole('button', { name: /投票/ })).not.toBeVisible()
  await expect(page.getByRole('button', { name: /顯示結果/ })).not.toBeVisible()
})
