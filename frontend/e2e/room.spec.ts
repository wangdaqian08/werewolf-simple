import {expect, test} from '@playwright/test'

async function goToLobby(page: import('@playwright/test').Page) {
    await page.goto('/')
    await page.evaluate(() => localStorage.clear())
    await page.goto('/')
}

// Lobby → fill nickname → "Create Room" → config screen → "Create Room" → waiting room
async function createRoom(page: import('@playwright/test').Page) {
    await goToLobby(page)
    await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('TestHost')
    await page.getByRole('button', {name: /創建房間|Create Room/i}).first().click()
    await expect(page).toHaveURL(/\/create-room/)
    await page.getByRole('button', {name: /創建房間|Create Room/i}).click()
    await page.getByTestId('room-setup-done').click() // players & roles: keep the default board
    await expect(page.getByTestId('room-code')).toBeVisible() // panel closed, ?setup dropped
}

// Lobby → nickname → "Create Room" → game settings → "Create Room" → players & roles panel
async function openSetup(page: import('@playwright/test').Page) {
    await goToLobby(page)
    await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('TestHost')
    await page.getByRole('button', {name: /創建房間|Create Room/i}).first().click()
    await expect(page).toHaveURL(/\/create-room/)
    await page.getByRole('button', {name: /創建房間|Create Room/i}).click()
    await expect(page.getByTestId('room-setup-panel')).toBeVisible()
}

// … → players & roles: increment to 12 → Done → room
async function createRoomWith12Players(page: import('@playwright/test').Page) {
    await openSetup(page)
    for (let i = 0; i < 3; i++) await page.getByTestId('player-count-increment').click()
    await page.getByTestId('room-setup-done').click()
    await expect(page.getByTestId('room-code')).toBeVisible()
}

async function joinRoom(page: import('@playwright/test').Page) {
    await goToLobby(page)
    await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('TestGuest')
    await page.getByPlaceholder(/房間號|Room code/).fill('789')
    await page.getByRole('button', {name: /加入|Join/i}).click()
    await expect(page).toHaveURL(/\/room\//)
}

// Clicks the first available (selectable) seat in the grid
async function pickFirstSeat(page: import('@playwright/test').Page) {
    await page.locator('.player-grid .slot-selectable').first().click()
}

// ── Config screen ─────────────────────────────────────────────────────────────

test('Create Room navigates to config screen', async ({page}) => {
    await goToLobby(page)
    await page.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('TestHost')
    await page.getByRole('button', {name: /創建房間|Create Room/i}).first().click()
    await expect(page).toHaveURL(/\/create-room/)
})

test('players & roles shows the player count stepper defaulting to 9', async ({page}) => {
    await openSetup(page)
    await expect(page.getByTestId('player-count-value')).toHaveText('9')
})

test('increment button increases player count', async ({page}) => {
    await openSetup(page)
    await page.getByTestId('player-count-increment').click()
    await expect(page.getByTestId('player-count-value')).toHaveText('10')
})

// The mock room already has 9 members (host + 8 guests), so 9 is the floor.
test('cannot go below the players who already joined', async ({page}) => {
    await openSetup(page)
    await expect(page.getByTestId('setup-joined-count')).toContainText('9')
    await expect(page.getByTestId('player-count-decrement')).toBeDisabled()
    await page.getByTestId('player-count-increment').click()
    await page.getByTestId('player-count-decrement').click()
    await expect(page.getByTestId('player-count-value')).toHaveText('9')
})

test('increment is disabled at maximum (15)', async ({page}) => {
    await openSetup(page)
    for (let i = 0; i < 6; i++) await page.getByTestId('player-count-increment').click()
    await expect(page.getByTestId('player-count-value')).toHaveText('15')
    await expect(page.getByTestId('player-count-increment')).toBeDisabled()
})

test('choose roles shows Werewolf as REQUIRED and the villagers left', async ({page}) => {
    await openSetup(page)
    await page.getByTestId('open-role-select').click()
    await expect(page.getByTestId('role-hint-WEREWOLF')).toHaveText(/必選|REQUIRED/)
    await expect(page.getByTestId('role-hint-VILLAGER')).toBeVisible()
})

test('choose roles: a tap turns a role on, a second tap turns it off', async ({page}) => {
    await openSetup(page)
    await page.getByTestId('open-role-select').click()
    const guard = page.getByTestId('role-toggle-GUARD')
    await expect(guard).toHaveAttribute('aria-pressed', 'false')
    await guard.click()
    await expect(guard).toHaveAttribute('aria-pressed', 'true')
    await guard.click()
    await expect(guard).toHaveAttribute('aria-pressed', 'false')
    await page.getByTestId('role-select-done').click()
    await expect(page.getByTestId('room-setup-done')).toBeVisible()
})

test('the host reopens players & roles from the room', async ({page}) => {
    await openSetup(page)
    await page.getByTestId('room-setup-done').click()
    await page.getByTestId('edit-board-btn').click()
    await expect(page.getByTestId('room-setup-panel')).toBeVisible()
})

// 机械狼 and 骑士 come from different boards, so one blocks the other (spec D4).
test('the mechanical wolf and the knight block each other in choose roles', async ({page}, testInfo) => {
    await openSetup(page)
    await page.getByTestId('open-role-select').click()
    const mech = page.getByTestId('role-toggle-MECHANICAL_WOLF')
    const knight = page.getByTestId('role-toggle-KNIGHT')
    const excluded = /⛓ (互斥|Excluded)/

    await knight.click()
    await expect(mech).toBeDisabled() // aria-disabled
    await expect(page.getByTestId('role-hint-MECHANICAL_WOLF')).toHaveText(excluded)
    // The card still takes the tap, to say why (force: Playwright never clicks a disabled element).
    await mech.click({force: true})
    await expect(page.getByRole('alert')).toContainText(/請先關閉騎士|Turn Knight off first/)
    await expect(mech).toHaveAttribute('aria-pressed', 'false')
    await page.screenshot({path: testInfo.outputPath('knight-blocks-mech.png'), fullPage: true, animations: 'disabled'})

    await knight.click() // off again: the mechanical wolf is free
    await expect(mech).toBeEnabled()
    await mech.click()
    await expect(knight).toBeDisabled()
    await expect(page.getByTestId('role-hint-KNIGHT')).toHaveText(excluded)
    await page.screenshot({path: testInfo.outputPath('mech-blocks-knight.png'), fullPage: true, animations: 'disabled'})
})

// ── Host waiting room ─────────────────────────────────────────────────────────

test('waiting room shows room code', async ({page}) => {
    await createRoom(page)
    await expect(page.getByText('123')).toBeVisible()
})

test('waiting room shows player count', async ({page}) => {
    await createRoom(page)
    // Mock 9-player room: 8 guests (seats 1-8), host has no seat yet → 7 ready / 9 total
    // (host not counted until they pick a seat; Bob is NOT_READY)
    await expect(page.locator('.player-count').getByText(/7\s*\/\s*9/)).toBeVisible()
})

test('host view shows Start Game button', async ({page}) => {
    await createRoom(page)
    await expect(page.getByRole('button', {name: /開始遊戲|Start Game/i})).toBeVisible()
})

test('Start Game is disabled when guests are NOT_READY', async ({page}) => {
    await createRoom(page)
    await expect(page.getByRole('button', {name: /開始遊戲|Start Game/i})).toBeDisabled()
})

test('Start Game enables after host picks a seat and all guests become ready via debug panel', async ({page}) => {
    // Default 9-player room: host picks a seat, then use debug panel to ready up Bob (only NOT_READY guest)
    await createRoom(page)
    await page.locator('.player-grid .slot-selectable').first().click() // host picks seat
    await page.getByTestId('role-pick-NONE').click() // host must choose a role card too
    // Bob is the only NOT_READY guest — click his Ready button in the debug panel
    const bobRow = page.locator('.debug-row', {hasText: 'Bob'})
    await bobRow.getByRole('button', {name: /準備|Ready/}).click()
    await expect(page.getByRole('button', {name: /開始遊戲|Start Game/i})).toBeEnabled()
})

// 準備: the mock player owns cards, so the choose sheet opens; confirm its default.
async function readyUp(page: import('@playwright/test').Page) {
    await page.getByTestId('ready-btn').click()
    await page.getByTestId('perk-sheet-confirm').click()
    await page.getByTestId('perk-sheet').waitFor({state: 'detached'})
}

// ── Guest waiting room ────────────────────────────────────────────────────────

test('join room does NOT show Start Game button', async ({page}) => {
    await joinRoom(page)
    await expect(page.getByRole('button', {name: /開始遊戲|Start Game/i})).not.toBeVisible()
})

test('join room shows room code', async ({page}) => {
    await joinRoom(page)
    await expect(page.getByText('789')).toBeVisible()
})

test('join room shows Ready button', async ({page}) => {
    await joinRoom(page)
    await expect(page.getByTestId('ready-btn')).toBeVisible()
})

// ── Seat selection ────────────────────────────────────────────────────────────

test('Ready button is disabled until a seat number is picked', async ({page}) => {
    await joinRoom(page)
    await expect(page.getByTestId('ready-btn')).toBeDisabled()
})

test('empty seats show selectable numbers in the grid', async ({page}) => {
    await joinRoom(page)
    await expect(page.locator('.player-grid .slot-selectable').first()).toBeVisible()
})

test('clicking an empty seat enables the Ready button', async ({page}) => {
    await joinRoom(page)
    await pickFirstSeat(page)
    await page.getByTestId('role-pick-NONE').click()
    await expect(page.getByTestId('ready-btn')).toBeEnabled()
})

test('picked seat shows the player nickname', async ({page}) => {
    await joinRoom(page)
    await pickFirstSeat(page)
    // Mock returns nickname "You" for the logged-in user regardless of what was typed
    await expect(page.locator('.player-grid').getByText('You')).toBeVisible()
})

test('occupied slots always show the seat number alongside the player', async ({page}) => {
    await joinRoom(page)
    await pickFirstSeat(page)
    // The slot that now shows TestGuest should also contain a seat index label
    const mySlot = page.locator('.player-grid .slot-me')
    await expect(mySlot.locator('.slot-index')).toBeVisible()
})

test('player can change to a different empty seat before ready', async ({page}) => {
    await joinRoom(page)
    const grid = page.locator('.player-grid')

    // Pick the first available seat
    const firstSelectable = grid.locator('.slot-selectable').first()
    await firstSelectable.click()
    await expect(grid.getByText('You')).toBeVisible()

    // Pick a second different seat — should move there
    await grid.locator('.slot-selectable').first().click()
    // Player still appears in the grid (now in new slot)
    await expect(grid.getByText('You')).toBeVisible()
    // My slot is still present
    await expect(grid.locator('.slot-me')).toBeVisible()
})

test('after clicking Ready, empty slots are no longer selectable', async ({page}) => {
    await joinRoom(page)
    await pickFirstSeat(page)
    await page.getByTestId('role-pick-NONE').click()
    await readyUp(page)
    await expect(page.locator('.player-grid .slot-selectable')).toHaveCount(0)
})

test('after Undo Ready, empty slots become selectable again', async ({page}) => {
    await joinRoom(page)
    await pickFirstSeat(page)
    await page.getByTestId('role-pick-NONE').click()
    await readyUp(page)
    await page.getByRole('button', {name: /取消準備|Undo Ready/i}).click()
    await expect(page.locator('.player-grid .slot-selectable').first()).toBeVisible()
})

// ── Ready toggle ──────────────────────────────────────────────────────────────

test('clicking Ready shows Undo Ready button', async ({page}) => {
    await joinRoom(page)
    await pickFirstSeat(page)
    await page.getByTestId('role-pick-NONE').click()
    await readyUp(page)
    await expect(page.getByRole('button', {name: /取消準備|Undo Ready/i})).toBeVisible()
})

test('clicking Undo Ready switches back to Ready button', async ({page}) => {
    await joinRoom(page)
    await pickFirstSeat(page)
    await page.getByTestId('role-pick-NONE').click()
    await readyUp(page)
    await page.getByRole('button', {name: /取消準備|Undo Ready/i}).click()
    await expect(page.getByTestId('ready-btn')).toBeVisible()
})

// ── Host seat selection ───────────────────────────────────────────────────────
// Uses 12-player room: 8 guests at seats 1–8, seats 9–12 empty.
// Host (seatIndex null) has 4 empty seats to freely pick and change between.

test('host sees selectable seats in the grid before picking a number', async ({page}) => {
    await createRoomWith12Players(page)
    await expect(page.locator('.player-grid .slot-selectable').first()).toBeVisible()
})

test('host can pick a seat number', async ({page}) => {
    await createRoomWith12Players(page)
    await pickFirstSeat(page)
    await expect(page.locator('.player-grid .slot-me-ready').getByText('You')).toBeVisible()
})

test('host can change to a different seat', async ({page}) => {
    await createRoomWith12Players(page)
    const grid = page.locator('.player-grid')

    // Pick first available seat (one of seats 9–12)
    await grid.locator('.slot-selectable').first().click()
    await expect(grid.getByText('You')).toBeVisible()

    // Change to the next empty seat — previous slot freed, host moves
    await grid.locator('.slot-selectable').first().click()
    await expect(grid.getByText('You')).toBeVisible()
    // Host occupies exactly one slot
    await expect(grid.locator('.slot-me-ready')).toHaveCount(1)
})

test('host seat remains changeable (no ready button locks it)', async ({page}) => {
    await createRoomWith12Players(page)
    await pickFirstSeat(page)

    // Host controls Start Game, not Ready — seat stays changeable until game starts
    await expect(page.locator('.player-grid .slot-selectable').first()).toBeVisible()
})

// ── Session persistence ───────────────────────────────────────────────────────

test('after create room, refresh still shows host view', async ({page}) => {
    await createRoom(page)
    const url = page.url()
    await page.reload()
    await expect(page).toHaveURL(url)
    await expect(page.getByRole('button', {name: /開始遊戲|Start Game/i})).toBeVisible()
})
