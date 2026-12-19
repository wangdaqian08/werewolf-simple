/**
 * Multi-browser game fixture.
 *
 * Creates a real game via the browser UI + shell scripts, discovers role
 * assignments, and opens an isolated browser context per unique role.
 *
 * Usage in tests:
 *   const ctx = await setupGame(browser, { totalPlayers: 9, hasSheriff: false })
 *   // ctx.pages.get('WEREWOLF') — wolf's browser page
 *   // ctx.pages.get('SEER')     — seer's browser page
 *   // ctx.hostPage              — host's browser page
 */
import { readFileSync, rmSync, writeFileSync } from 'fs'
import {
  type Browser,
  type BrowserContext,
  expect,
  type Page,
  type TestInfo,
} from '@playwright/test'
import {
  act,
  type BotInfo,
  getConsoleLogin,
  getRoles,
  joinBots,
  readStateFile,
  type RoleMap,
  type RoleName,
} from './shell-runner'
import { attachErrorListeners, type BrowserError, resetBrowserErrors } from './error-sentinel'
import { assertNoBackendErrorsSince, readBackendLogLineCount } from './backend-log'
import { waitForCondition } from './state-polling'
import { API_BASE, BASE_URL, stateFilePath } from './e2e-env'
import { grantCredits } from './test-support'


// ── Types ────────────────────────────────────────────────────────────────────

export interface GameContext {
  roomCode: string
  gameId: string
  hostPage: Page
  hostContext: BrowserContext
  /** One page per role (WEREWOLF, SEER, WITCH, GUARD, VILLAGER, etc.) */
  pages: Map<string, Page>
  /** Corresponding BotInfo per role */
  bots: Map<string, BotInfo>
  /** All bots from the state file */
  allBots: BotInfo[]
  /** Role map from roles.sh (includes host) */
  roleMap: RoleMap
  /** The role assigned to the host player */
  hostRole: RoleName | null
  /** Roles where the host IS the player (use browser, not scripts) */
  isHostRole: (role: RoleName) => boolean
  /**
   * Per-test browser-error buffer. Populated by the page sentinels on
   * `pageerror` and `response` (5xx). Reset between tests via `resetErrors()`;
   * asserted in afterEach via `assertNoBrowserErrors()`.
   */
  errors: BrowserError[]
  /** Clear the errors buffer; call in beforeEach for a clean test window. */
  resetErrors: () => void
  /**
   * Snapshot the current backend-log line count so the next
   * `assertNoBackendErrors` call only inspects lines added during the
   * test. Call in beforeEach.
   */
  markBackendLogPosition: () => void
  /**
   * Fail the test if any ERROR/FATAL line appeared in the backend log
   * since the most recent `markBackendLogPosition`. Call in afterEach
   * after any failure-only attachments.
   */
  assertNoBackendErrors: (testInfo: TestInfo) => Promise<void>
  /** Clean up all browser contexts */
  cleanup: () => Promise<void>
}

export interface GameSetupOptions {
  totalPlayers?: number
  hasSheriff?: boolean
  /** Custom roles to include in the game. If not provided, uses default configuration. */
  roles?: RoleName[]
  /** Which roles to open browsers for. Defaults to all special roles + 1 villager. */
  browserRoles?: RoleName[]
  /** Win condition mode. Defaults to 'CLASSIC'; pass 'HARD_MODE' to flip the
   *  CreateRoom DOM toggle before submission. */
  winCondition?: 'CLASSIC' | 'HARD_MODE'
  /** 女巫自救 toggle. Defaults to true (room default); pass false to flip the
   *  CreateRoom DOM toggle so the witch cannot self-save. */
  witchSelfSaveAllowed?: boolean
  /** 空刀 toggle. Defaults to false (room default); pass true to flip the
   *  CreateRoom DOM toggle so the wolves may skip the kill. */
  noKillAllowed?: boolean
  guardSkipAllowed?: boolean
  /** 警長發言順序. Defaults to RANDOM (room default); HOST_DRAW flips the CreateRoom
   *  toggle so the host draws the first speaker. Needs hasSheriff: true. */
  sheriffSpeechOrder?: 'RANDOM' | 'HOST_DRAW'
  /**
   * Optional BGM track filename (e.g. 'suspicion.mp3'). When set, the host
   * picks the matching option from the BGM dropdown on the CreateRoom page
   * before submitting. The filename must exist under
   * backend/src/main/resources/static/audio/bgm/. If unset, no BGM is selected
   * and no `<audio src*="/audio/bgm/">` element will be created during NIGHT.
   */
  bgmTrack?: string
  /** Called on every page setupGame opens ('HOST' or the role), before its first goto. */
  onPage?: (label: string, page: Page) => void
  /** The host's 点将卡, chosen on the room panel. Default NONE. */
  hostRolePick?: RolePick
  /** Bot index (join order, 0-based) → 点将卡; the bot un-readies, picks and re-readies via the API. */
  botRolePicks?: Record<number, RolePick>
  /** Coins granted to the host and to each picking bot before any pick.
   *  Default: 100 when a pick is set, else none. */
  credits?: number
  /** Runs after the coins are granted, before any pick. */
  afterGrant?: (hostPage: Page) => Promise<void>
  /** Runs after the picks, right before the host taps Start (buy cards here). */
  beforeStart?: (hostPage: Page, roomCode: string) => Promise<void>
  /** What the host takes in the card sheet Start opens when the host owns 道具 cards.
   *  Default: no card — kept cards of the shared 'Host' user must not change other specs. */
  hostPerkChoice?: { night: string | null; check: boolean }
}

export type RolePick = 'NONE' | 'WOLF' | 'GOD' | 'VILLAGER' | 'MIXED_BLOOD'

// ── Setup ────────────────────────────────────────────────────────────────────

/** Pick the first-night cards in the sheet that 準備 / Start opens, then confirm it. */
export async function choosePerksInSheet(
  page: Page,
  choice: { night: string | null; check: boolean },
): Promise<void> {
  const sheet = page.getByTestId('perk-sheet')
  await sheet.waitFor({ state: 'visible', timeout: 10_000 })
  // A kind the player does not own has no option: nothing to tap.
  const night = page.getByTestId(`perk-opt-${choice.night ?? 'none'}`)
  if (await night.count()) await night.click()
  const check = page.getByTestId('perk-opt-NIGHT1_CHECK_IMMUNITY')
  if ((await check.count()) && ((await check.getAttribute('aria-checked')) === 'true') !== choice.check) {
    await check.click()
  }
  await page.getByTestId('perk-sheet-confirm').click()
  await sheet.waitFor({ state: 'hidden', timeout: 10_000 })
}

/**
 * The host taps Start Game in the room and lands in the game; returns the game id.
 * A host who owns 道具 cards gets the card sheet first: it takes [choice] (default: no card).
 * Every `setupGame` host is the shared guest `Host`, so its kept cards depend on earlier specs.
 */
export async function startGameAsHost(
  hostPage: Page,
  choice: { night: string | null; check: boolean } = { night: null, check: false },
): Promise<string> {
  // By test id: the card sheet's own button is also 開始遊戲.
  const startBtn = hostPage.getByTestId('start-game-btn')
  await expect(startBtn).toBeEnabled({ timeout: 15_000 })
  await startBtn.click()
  const opened = await Promise.race([
    hostPage.getByTestId('perk-sheet').waitFor({ state: 'visible', timeout: 15_000 }).then(() => true),
    hostPage.waitForURL(/\/game\//, { timeout: 15_000 }).then(() => false),
  ])
  if (opened) await choosePerksInSheet(hostPage, choice)
  await hostPage.waitForURL(/\/game\//, { timeout: 15_000 })
  const gameId = hostPage.url().match(/\/game\/(\d+)/)?.[1]
  if (!gameId) throw new Error(`Could not extract gameId from URL: ${hostPage.url()}`)
  return gameId
}

/**
 * Set up a complete game with multi-browser contexts.
 *
 * 1. Host logs in + creates room via browser UI
 * 2. Bots join + ready via shell scripts
 * 3. Host clicks "Start Game"
 * 4. All bots confirm roles via shell scripts
 * 5. Wait for STMP synchronization
 * 6. Discovers roles via roles.sh
 * 7. Opens a browser context per desired role
 */
export async function setupGame(
    browser: Browser,
    opts: GameSetupOptions = {},
): Promise<GameContext> {
  const totalPlayers = opts.totalPlayers ?? 9
  const hasSheriff = opts.hasSheriff ?? false
  const contexts: BrowserContext[] = []

  // ── Step 1: Host logs in and creates room ──────────────────────────────

  const errors: BrowserError[] = []

  const hostContext = await browser.newContext()
  contexts.push(hostContext)
  const hostPage = await hostContext.newPage()
  attachErrorListeners('HOST', hostPage, errors)
  opts.onPage?.('HOST', hostPage)

  await hostPage.goto(`${BASE_URL}/`)
  await hostPage.evaluate(() => localStorage.clear())
  await hostPage.goto(`${BASE_URL}/`)

  // Depending on the backend's configured OAuth providers, the lobby may show
  // the guest nickname directly OR collapse it behind a "Continue as guest"
  // toggle. Reveal it if present (no-op when already shown) so the fill below
  // doesn't hang.
  const guestToggle = hostPage.getByRole('button', { name: /Continue as guest|繼續以訪客/i })
  if (await guestToggle.count())
    await guestToggle
        .first()
        .click()
        .catch(() => {})

  // Login
  await hostPage.getByPlaceholder(/輸入暱稱|Enter your nickname/).fill('Host')
  await hostPage
      .getByRole('button', { name: /創建房間|Create Room/i })
      .first()
      .click()
  // Bump from 10s → 30s: CI-3 flaked repeatedly here on 2026-04-24 /
  // 2026-04-25 because the initial '/' → '/create-room' navigation after a
  // cold Vite start plus Spring Tomcat warmup sometimes exceeds 10 s. The
  // sibling /game/ and /room/ waits are 15 s; the FIRST post-click wait is
  // the warm-up-sensitive one, so give it the most slack.
  await hostPage.waitForURL(/\/create-room/, { timeout: 30_000 })

  // Toggle sheriff if needed (default is on, we may want to turn it off)
  if (!hasSheriff) {
    // Find the row containing "Sheriff Election" and click its toggle button
    const sheriffRow = hostPage.locator('.role-row').filter({ hasText: /Sheriff|警長競選/ })
    const toggle = sheriffRow.locator('.toggle-on')
    if ((await toggle.count()) > 0) {
      await toggle.click()
      await expect(sheriffRow.locator('.toggle-on')).toHaveCount(0, { timeout: 5_000 })
    }
  }

  // Flip the 女巫自救 toggle when self-save is explicitly disabled. Default is
  // allowed (true), so only `false` needs a click. Assert via the dedicated
  // data attribute — the row shares .role-row markup with the WITCH role row,
  // so testid targeting avoids the text-filter ambiguity.
  if (opts.witchSelfSaveAllowed === false) {
    const selfSaveToggle = hostPage.getByTestId('witchSelfSave-toggle')
    await selfSaveToggle.waitFor({ state: 'visible', timeout: 5_000 })
    const current = await selfSaveToggle.getAttribute('data-witch-self-save')
    if (current !== 'false') {
      await selfSaveToggle.click()
      await expect(selfSaveToggle).toHaveAttribute('data-witch-self-save', 'false', {
        timeout: 5_000,
      })
    }
  }

  // Flip the 空刀 toggle when no-kill is explicitly enabled (default disabled).
  if (opts.noKillAllowed === true) {
    const noKillToggle = hostPage.getByTestId('noKill-toggle')
    await noKillToggle.waitFor({ state: 'visible', timeout: 5_000 })
    if ((await noKillToggle.getAttribute('data-no-kill')) !== 'true') {
      await noKillToggle.click()
      await expect(noKillToggle).toHaveAttribute('data-no-kill', 'true', { timeout: 5_000 })
    }
  }

  if (opts.guardSkipAllowed === true) {
    const guardSkipToggle = hostPage.getByTestId('guardSkip-toggle')
    await guardSkipToggle.waitFor({ state: 'visible', timeout: 5_000 })
    if ((await guardSkipToggle.getAttribute('data-guard-skip')) !== 'true') {
      await guardSkipToggle.click()
      await expect(guardSkipToggle).toHaveAttribute('data-guard-skip', 'true', { timeout: 5_000 })
    }
  }

  if (opts.sheriffSpeechOrder === 'HOST_DRAW') {
    const speechOrderToggle = hostPage.getByTestId('speechOrder-toggle')
    await speechOrderToggle.waitFor({ state: 'visible', timeout: 5_000 })
    if ((await speechOrderToggle.getAttribute('data-speech-order')) !== 'HOST_DRAW') {
      await speechOrderToggle.click()
      await expect(speechOrderToggle).toHaveAttribute('data-speech-order', 'HOST_DRAW', {
        timeout: 5_000,
      })
    }
  }

  // Flip win-condition toggle if HARD_MODE requested. Default is CLASSIC, so
  // CLASSIC requests need no click.
  if (opts.winCondition === 'HARD_MODE') {
    const winToggle = hostPage.getByTestId('winCondition-toggle')
    await winToggle.waitFor({ state: 'visible', timeout: 5_000 })
    const current = await winToggle.getAttribute('data-win-condition')
    if (current !== 'HARD_MODE') {
      await winToggle.click()
      await expect(winToggle).toHaveAttribute('data-win-condition', 'HARD_MODE', {
        timeout: 5_000,
      })
    }
  }

  // Select BGM track if requested. The custom dropdown is populated
  // asynchronously from GET /api/audio/tracks; we wait for the option to
  // appear before clicking. (Native <select> rendered its menu at a
  // browser-controlled position that broke in mobile-emulation viewports,
  // so the form uses a custom popover instead — interaction is click-trigger
  // then click-option, not selectOption().)
  if (opts.bgmTrack) {
    const trigger = hostPage.getByTestId('bgm-track-select')
    await expect(trigger, 'BGM dropdown must be present on CreateRoomView').toBeVisible({
      timeout: 5_000,
    })
    await trigger.click()
    const option = hostPage.locator(`.bgm-select-option[data-filename="${opts.bgmTrack}"]`)
    await expect
        .poll(async () => option.count(), {
          timeout: 5_000,
          message: `BGM track ${opts.bgmTrack} must appear in the dropdown options`,
        })
        .toBeGreaterThan(0)
    await option.first().click()
    await expect(trigger).toHaveAttribute('data-value', opts.bgmTrack, { timeout: 2_000 })
  }

  // Create the room (page 1 = game settings above). It opens the players &
  // roles panel in the room (/room/:id?setup=1), where the board is set.
  await hostPage.getByRole('button', { name: /創建房間|Create Room/i }).click()
  // Bump from 10s → 15s: matches the other setup navigation waits in this
  // helper (game-view redirect is 15s on line 209). POST /api/room/create
  // hits the DB; under heavy CI load the initial insert can block briefly.
  await hostPage.waitForURL(/\/room\//, { timeout: 15_000 })
  await hostPage.getByTestId('room-setup-panel').waitFor({ state: 'visible', timeout: 15_000 })

  // Configure room: set player count
  // The stepper shows the current total. Default is 9. Use the player-count
  // testids — there is now a second stepper for wolf count, so raw
  // .stepper-num / .stepper-btn would match both.
  const currentCount = await hostPage.getByTestId('player-count-value').textContent()
  const current = parseInt(currentCount ?? '9', 10)
  if (totalPlayers > current) {
    for (let i = 0; i < totalPlayers - current; i++) {
      await hostPage.getByTestId('player-count-increment').click()
    }
  } else if (totalPlayers < current) {
    for (let i = 0; i < current - totalPlayers; i++) {
      await hostPage.getByTestId('player-count-decrement').click()
    }
  }

  // Configure custom roles if provided
  if (opts.roles && opts.roles.length > 0) {
    const allOptionalRoles = [
      'SEER',
      'WITCH',
      'HUNTER',
      'GUARD',
      'IDIOT',
      'WHITE_WOLF_KING',
      'BLACK_WOLF_KING',
      'MECHANICAL_WOLF',
      'MEDIUM',
      'KNIGHT',
      'GRAVEKEEPER',
      'GARGOYLE',
      'WOLF_BEAUTY',
      'MIXED_BLOOD',
    ]

    // For each optional role, toggle to match desired state. Retry up to
    // 3 times if the click didn't register — on slow CI the first click
    // is occasionally swallowed and the role ends up in the wrong state,
    // which then causes the backend to skip that role during game-start
    // assignment (observed failure: "IDIOT bots not found" across all
    // idiot-flow tests when the IDIOT toggle stayed off).
    //
    // Roles live on their own page (選擇角色): one card per role, tap = on/off,
    // aria-pressed = on, aria-disabled = cannot change right now.
    await hostPage.getByTestId('open-role-select').click()
    await hostPage.getByTestId('role-select-page').waitFor({ state: 'visible' })

    // The screen enforces board limits (gods within wolves ± 1), so a card
    // can be locked until another one moves first — e.g. 獵人 off only after
    // 守衛 on. Make passes, skipping locked cards, until nothing changes.
    for (let pass = 0; pass < allOptionalRoles.length; pass++) {
      let changed = false
      for (const role of allOptionalRoles) {
        const shouldBeEnabled = opts.roles.includes(role as RoleName)
        const roleCard = hostPage.getByTestId(`role-toggle-${role}`)

        for (let attempt = 0; attempt < 3; attempt++) {
          const isEnabled = (await roleCard.getAttribute('aria-pressed')) === 'true'
          if (isEnabled === shouldBeEnabled) break
          if ((await roleCard.getAttribute('aria-disabled')) === 'true') break

          await roleCard.click()
          changed = true
          // The card may legitimately refuse (a limit moved): the attempt loop
          // re-reads it either way.
          await expect(roleCard)
            .toHaveAttribute('aria-pressed', String(shouldBeEnabled), { timeout: 3_000 })
            .catch(() => {})
        }
      }
      if (!changed) break
    }
    await hostPage.getByTestId('role-select-done').click()
  }

  // Save the board; the panel closes onto the seat grid.
  await hostPage.getByTestId('room-setup-done').click()
  await hostPage.getByTestId('room-code').waitFor({ state: 'visible', timeout: 15_000 })

  // Get room code
  const roomCode = (await hostPage.locator('[data-testid="room-code"]').textContent()) ?? ''
  if (!roomCode.match(/^[0-9]{3}$/)) {
    throw new Error(`Invalid room code: ${roomCode}`)
  }

  // Read host JWT/userId NOW, while the room view is freshly stable. Doing
  // this AFTER joinBots used to race the STOMP-driven re-render storm that
  // bot-joining triggers — page.evaluate intermittently saw "Execution
  // context was destroyed, most likely because of a navigation" because
  // a re-render happened mid-CDP-call. Capturing here, before joinBots,
  // moves the read to a quiescent window. (Reproduced locally on this
  // branch: flow-12p-sheriff.spec.ts CLASSIC failed at multi-browser.ts:230
  // before any sheriff code path was reached.)
  const hostJwt = await hostPage.evaluate(() => localStorage.getItem('jwt'))
  const hostUserId = await hostPage.evaluate(() => localStorage.getItem('userId'))

  // ── Step 2: Bots join + ready ──────────────────────────────────────────

  // Room codes recycle and join-room.sh MERGES into an existing state file, so a
  // stale file from an earlier room with this code would leak its bots in.
  rmSync(stateFilePath(roomCode), { force: true })
  joinBots(roomCode, totalPlayers - 1, true)

  // Inject host into state file so scripts (roles.sh) and getRoles() can discover the host's role.
  // Uses the JWT/userId captured BEFORE joinBots — see comment above.
  if (hostJwt) {
    const statePath = stateFilePath(roomCode)
    const stateData = JSON.parse(readFileSync(statePath, 'utf-8'))
    stateData.hostToken = hostJwt
    stateData.hostNick = 'Host'
    stateData.hostUserId = hostUserId
    // Add host to users array so getRoles() includes the host
    if (!stateData.users) stateData.users = []
    stateData.users.push({
      nick: 'Host',
      token: hostJwt,
      seat: 0, // placeholder; updated below after game starts
      userId: hostUserId,
    })
    writeFileSync(statePath, JSON.stringify(stateData, null, 2))
  }

  // The room reflects all bots once exactly one seat (the host's) is still free.
  await expect(hostPage.locator('.slot-selectable')).toHaveCount(1, { timeout: 15_000 })

  // ── Step 3: Host claims a seat + starts game ───────────────────────────

  // The host needs to click on an empty seat to claim it.
  // After bots fill seats 1..(N-1), the last seat should be selectable.
  const emptySlot = hostPage.locator('.slot-selectable').first()
  await emptySlot.click()

  const credits = opts.credits ?? (opts.hostRolePick || opts.botRolePicks ? 100 : 0)
  if (credits > 0) {
    const roomId = Number(hostPage.url().match(/\/room\/(\d+)/)?.[1])
    if (hostUserId) await grantCredits(hostPage, hostUserId, credits)
    const bots = readStateFile(roomCode).bots
    for (const [idx, choice] of Object.entries(opts.botRolePicks ?? {})) {
      const bot = bots[Number(idx)]
      if (!bot) throw new Error(`[setupGame] no bot #${idx} for a role pick`)
      await grantCredits(hostPage, bot.userId, credits)
      for (const [p, body] of [
        ['/room/ready', { ready: false, roomId }],
        ['/room/role-pick', { roomId, choice }],
        ['/room/ready', { ready: true, roomId }],
      ] as const) {
        const r = await fetch(`${API_BASE}${p}`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${bot.token}` },
          body: JSON.stringify(body),
        })
        if (!r.ok) throw new Error(`[setupGame] bot ${bot.nick} ${p} -> ${r.status} ${await r.text()}`)
      }
    }
    // The room view loads the balance on mount: reload so the panel shows the coins.
    await hostPage.reload()
    await hostPage.getByTestId('role-pick-panel').waitFor({ state: 'visible', timeout: 15_000 })
    if (opts.afterGrant) await opts.afterGrant(hostPage)
  }

  // 点将卡: Start stays disabled until the host has chosen a card (bots chose NONE in join-room.sh).
  const hostPick = hostPage.getByTestId(`role-pick-${opts.hostRolePick ?? 'NONE'}`)
  await hostPick.click()
  await expect(hostPick).toHaveClass(/rp-sel/, { timeout: 15_000 })
  if (opts.beforeStart) await opts.beforeStart(hostPage, roomCode)

  // Host has no Ready button (only guests do). Claiming the seat auto-readies the host.
  const gameId = await startGameAsHost(hostPage, opts.hostPerkChoice)

  // ── Step 5: All bots confirm roles ─────────────────────────────────────
  // Note: this confirms ALL users in the state file, including the host.
  // The game logic relies on STOMP synchronization to handle state transitions.
  //
  // BEFORE the act() call, write gameId to the state file. Without this,
  // act.sh's first call hits the no-cache path (act.sh:287-330) and scans
  // games 1..10000 looking for one whose `players` set contains all our
  // bot userIds. On CI that scan races with the game's DB commit: the
  // host's URL redirect to /game/N happens as soon as the backend assigns
  // the gameId, but the game.players row write may lag a few hundred ms.
  // The scan iterates IDs faster than that, fails to find a match, and
  // exits with "Could not find active game for room <CODE>". Fix: write
  // the gameId we already extracted from the URL into the state file —
  // act.sh's cache hit path (act.sh:268-281) just probes /game/N/state
  // and uses it, which is far more tolerant of commit lag.
  {
    const statePath = stateFilePath(roomCode)
    const stateData = JSON.parse(readFileSync(statePath, 'utf-8'))
    stateData.gameId = Number(gameId)
    writeFileSync(statePath, JSON.stringify(stateData, null, 2))
  }

  act('CONFIRM_ROLE', undefined, { room: roomCode })

  // ── Step 5.5: Update host's seat in state file from backend ─────────────
  //
  // The earlier injection at Step 2 wrote seat=0 as a placeholder because
  // the host hadn't claimed a slot yet. The backend now has the host's
  // actual seat — fetch it once so roles.sh emits the right seat for the
  // host (used by ctx.roleMap, which downstream tests use to drive role
  // actions on the correct DOM player tile).
  //
  // No retry: act('CONFIRM_ROLE') just succeeded for every bot, which is
  // only possible if every player row (including host) is already
  // committed in the backend. So the next read-back from /game/{gid}/state
  // is guaranteed to include the host with a real seat.
  //
  // Without this fix, ctx.roleMap.WEREWOLF[0]?.seat is a stale `0` when
  // host rolls WEREWOLF — flow-12p-sheriff.spec.ts then asks the seer to
  // check seat 0, which doesn't exist in the DOM grid → "seer check seat
  // 0 must render" timeout (reproduced locally on the post-#89 main).
  if (hostJwt && hostUserId) {
    const statePath = stateFilePath(roomCode)
    const res = await fetch(`${API_BASE}/game/${gameId}/state`, {
      headers: { Authorization: `Bearer ${hostJwt}` },
    })
    if (!res.ok) {
      throw new Error(
          `[setupGame] /api/game/${gameId}/state returned ${res.status} after CONFIRM_ROLE — backend should have full player rows by now`,
      )
    }
    // GameStateDto.players[].seatIndex — NOT `seat`. (Verified by reading
    // the response: every entry has `seatIndex` populated post-CONFIRM_ROLE.)
    const data = (await res.json()) as {
      players?: Array<{ userId: string; seatIndex?: number }>
    }
    const hostPlayer = data.players?.find((p) => p.userId === hostUserId)
    if (hostPlayer?.seatIndex == null) {
      throw new Error(
          `[setupGame] host (userId=${hostUserId}) seatIndex missing in /game/${gameId}/state — host present? ${data.players?.some((p) => p.userId === hostUserId)} players=${JSON.stringify(data.players)}`,
      )
    }
    const stateData = JSON.parse(readFileSync(statePath, 'utf-8'))
    const hostUser = (stateData.users ?? []).find(
        (u: { userId: string; seat: number }) => u.userId === hostUserId,
    )
    if (hostUser) {
      hostUser.seat = hostPlayer.seatIndex
      writeFileSync(statePath, JSON.stringify(stateData, null, 2))
    }
  }

  // ── Step 6: Host confirms role in browser (if still on reveal screen) ──
  // The script confirms roles via API, but we need to ensure the browser state
  // is synchronized. For hosts with hasSheriff=false, the browser should show
  // the role reveal screen until all players are confirmed.

  // The game view lands on either the un-revealed role card or (if the host's
  // confirm already went through) the waiting screen — wait for one of them.
  const revealBtn = hostPage.getByTestId('reveal-role-btn')
  await hostPage
    .locator('[data-testid="reveal-role-btn"], .waiting-screen')
    .first()
    .waitFor({ state: 'visible', timeout: 15_000 })

  if (await revealBtn.isVisible().catch(() => false)) {
    // Still on role reveal screen - need to complete the browser confirm flow
    await revealBtn.click()
    const confirmBtn = hostPage.getByTestId('confirm-role-btn')
    try {
      await confirmBtn.waitFor({ state: 'visible', timeout: 5_000 })
      await confirmBtn.click()
    } catch {
      // Confirm button not found - page likely transitioned, which is acceptable
      console.log('Confirm button not found (page may have transitioned), continuing...')
    }
  }

  // ── Step 7: Discover roles ─────────────────────────────────────────────

  // Role assignment is async on the backend — on loaded CI runners roles.sh
  // can return an empty or partial mapping right after start. Poll up to
  // 10 s; exit early on the first complete result. Fixes observed flake
  // where roleMap.IDIOT was undefined even though IDIOT was requested.
  let roleMap = getRoles(roomCode)
  const expectedRoles = (opts.roles ?? []) as RoleName[]
  const haveAllRequested = (): boolean =>
      Object.keys(roleMap).length > 0 &&
      (expectedRoles.length === 0 || expectedRoles.every((r) => (roleMap[r]?.length ?? 0) > 0))
  if (!haveAllRequested()) {
    await waitForCondition(
        async () => {
          roleMap = getRoles(roomCode)
          return haveAllRequested()
        },
        'roles.sh reports every requested role',
        10_000,
        500,
    ).catch(() => {}) // the spec's own role lookups report what is missing
  }
  const state = readStateFile(roomCode)

  // Detect the host's role from the roleMap
  let hostRole: RoleName | null = null
  for (const [role, bots] of Object.entries(roleMap) as [RoleName, BotInfo[]][]) {
    const hostBot = bots.find((b) => b.nick === 'Host')
    if (hostBot) {
      hostRole = role
      break
    }
  }

  // ── Step 8: Open browser contexts per role ─────────────────────────────

  // Determine which roles to open browsers for
  const desiredRoles =
      opts.browserRoles ?? (['WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'] as RoleName[])

  const pages = new Map<string, Page>()
  const botsByRole = new Map<string, BotInfo>()

  // Always include host page
  pages.set('HOST', hostPage)

  // If the host has a desired role, map that role to the host's page
  if (hostRole && desiredRoles.includes(hostRole)) {
    pages.set(hostRole, hostPage)
  }

  for (const role of desiredRoles) {
    // Skip if already mapped (host has this role)
    if (pages.has(role)) continue

    const botsForRole = roleMap[role]
    if (!botsForRole || botsForRole.length === 0) continue

    // Pick the first non-host bot for this role
    const bot = botsForRole.find((b) => b.nick !== 'Host') ?? botsForRole[0]
    if (bot.nick === 'Host') continue // host is already mapped above

    const creds = getConsoleLogin(bot.nick, roomCode)

    const ctx = await browser.newContext()
    contexts.push(ctx)
    const page = await ctx.newPage()
    attachErrorListeners(role, page, errors)
    opts.onPage?.(role, page)

    // Login by setting localStorage directly
    await page.goto(`${BASE_URL}/`)
    await page.evaluate(
        ({ jwt, nickname, userId }) => {
          localStorage.setItem('jwt', jwt)
          localStorage.setItem('nickname', nickname)
          localStorage.setItem('userId', userId)
        },
        { jwt: creds.jwt, nickname: creds.nickname, userId: creds.userId },
    )

    // Navigate to game
    await page.goto(`${BASE_URL}/game/${gameId}`)

    // Wait for game view to load (any phase component)
    await page.locator('.game-wrap').waitFor({ state: 'visible', timeout: 15_000 })

    pages.set(role, page)
    botsByRole.set(role, bot)
  }

  const isHostRole = (role: RoleName) => hostRole === role

  let backendLogStartLine = readBackendLogLineCount()

  return {
    roomCode,
    gameId,
    hostPage,
    hostContext,
    pages,
    bots: botsByRole,
    allBots: state.bots,
    roleMap,
    hostRole,
    isHostRole,
    errors,
    resetErrors: () => resetBrowserErrors(errors),
    markBackendLogPosition: () => {
      backendLogStartLine = readBackendLogLineCount()
    },
    assertNoBackendErrors: (testInfo) => assertNoBackendErrorsSince(backendLogStartLine, testInfo),
    cleanup: async () => {
      for (const ctx of contexts) {
        try {
          await ctx.close()
        } catch {
          // ignore close errors
        }
      }
    },
  }
}
