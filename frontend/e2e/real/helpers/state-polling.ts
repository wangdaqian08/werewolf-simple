/**
 * Backend-state polling helpers for real E2E tests.
 *
 * Why this exists: `scripts/act.sh` exits 0 even when the backend rejects the
 * bot action (e.g. "Not in SEER_PICK sub-phase" when a SEER_CHECK is fired
 * while the Kotlin role-loop coroutine is still in WEREWOLF_PICK). Under slow
 * CI those rejections are silent and the game stalls on the sub-phase that was
 * "already handled" from the bot's POV. Memory ref: `e2e-ci-vs-local-env-
 * differences` item 1, and the live reproduction session where a 1s delay
 * between WOLF_KILL and SEER_CHECK deterministically produced a stuck game.
 *
 * Every spec that drives bot night-actions must gate each action on the
 * backend's current sub-phase using these helpers before firing. Local hosts
 * are typically fast enough to skate past this, but CI GH ubuntu-latest runs
 * ~2× slower and reliably trips the race.
 */
import type { Page } from '@playwright/test'

type GameStateMinimal = {
  phase?: string
  subPhase?: string
  daySkipVoting?: boolean
  nightPhase?: { subPhase?: string } | null
  votingPhase?: { subPhase?: string } | null
  dayPhase?: { subPhase?: string } | null
  sheriffElection?: { subPhase?: string } | null
  players?: {
    userId?: string
    seatIndex?: number
    isAlive?: boolean
    mentorSeatIndex?: number | null
  }[]
  timer?: { remainingMs?: number; durationMs?: number; running?: boolean }
  /** The speech card: whose turn it is, and while the day order is awaited what may be chosen. */
  speech?: {
    status?: string
    currentSpeakerId?: string | null
    orderChoice?: {
      kind: string
      lastNightDead: string[]
      options: {
        side: string
        anchorUserId?: string | null
        firstUserId: string
        seats: number[]
      }[]
    } | null
  } | null
  /** To the current speaker who is not a VIP: the VIP lengths and the price of 本局VIP. */
  timerVipLock?: { seconds: number[]; price: number } | null
  myRole?: string | null
  wolfTeammates?: string[]
  myRolePick?: { choice: string; tookEffect: boolean; noSeats: boolean; price: number } | null
  winner?: string | null
  /** Only the 混血兒's own view has a value; camp and result only at GAME_OVER. */
  mixedBlood?: {
    mentor: { userId: string; seatIndex: number; nickname: string } | null
    mentorRole: string | null
    wolfSide: boolean | null
    won: boolean | null
  } | null
  /** Game-end coins, once settled at GAME_OVER. */
  settlement?: { myEarned?: number | null } | null
}

export async function fetchGameState(
  hostPage: Page,
  gameId: string,
): Promise<GameStateMinimal | null> {
  return hostPage.evaluate(async (id: string) => {
    const token = localStorage.getItem('jwt')
    if (!token) return null
    const res = await fetch(`/api/game/${id}/state`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    if (!res.ok) return null
    return res.json()
  }, gameId)
}

const scale = (ms: number): number => (process.env.CI ? ms * 2 : ms)

/**
 * Poll `state.nightPhase.subPhase` until it matches `target`. Use before every
 * bot act() that expects a specific NIGHT sub-phase (WEREWOLF_PICK, SEER_PICK,
 * SEER_RESULT, WITCH_ACT, GUARD_PICK).
 *
 * Returns true when the target sub-phase is reached; false on timeout OR if the
 * game left NIGHT before hitting the target (caller can decide whether that's
 * fatal for their spec).
 *
 * `timeoutMs` is scaled 2× automatically on CI.
 */
export async function waitForNightSubPhase(
  hostPage: Page,
  gameId: string,
  target: string,
  timeoutMs = 15_000,
): Promise<boolean> {
  let leftNight = false
  return waitForCondition(
    async () => {
      const state = await fetchGameState(hostPage, gameId)
      if (state?.nightPhase?.subPhase === target) return true
      // Stop early once the game has left NIGHT (dead role, skipped turn).
      leftNight = !!state?.phase && state.phase !== 'NIGHT' && target !== state.phase
      return leftNight
    },
    `night sub-phase ${target}`,
    timeoutMs,
    300,
  ).then(
    () => !leftNight,
    () => false,
  )
}

/**
 * Poll `state.phase` until it matches `target`. Use for top-level phase
 * transitions (NIGHT → DAY_DISCUSSION → DAY_VOTING → NIGHT, etc.).
 */
export async function waitForPhase(
  hostPage: Page,
  gameId: string,
  target: string,
  timeoutMs = 15_000,
): Promise<boolean> {
  return waitForCondition(
    async () => (await fetchGameState(hostPage, gameId))?.phase === target,
    `phase ${target}`,
    timeoutMs,
    300,
  ).then(
    () => true,
    () => false,
  )
}

/**
 * Poll `state.dayPhase.subPhase` until it matches `target` (e.g. RESULT_HIDDEN,
 * RESULT_REVEALED). The DAY sub-phase lives under `dayPhase`, not top-level.
 */
export async function waitForDaySubPhase(
  hostPage: Page,
  gameId: string,
  target: string,
  timeoutMs = 15_000,
): Promise<boolean> {
  return waitForCondition(
    async () => (await fetchGameState(hostPage, gameId))?.dayPhase?.subPhase === target,
    `day sub-phase ${target}`,
    timeoutMs,
    300,
  ).then(
    () => true,
    () => false,
  )
}

/** Poll the top-level `state.daySkipVoting` flag until it becomes true. */
export async function waitForDaySkipVoting(
  hostPage: Page,
  gameId: string,
  timeoutMs = 10_000,
): Promise<boolean> {
  return waitForCondition(
    async () => (await fetchGameState(hostPage, gameId))?.daySkipVoting === true,
    'daySkipVoting flag',
    timeoutMs,
    300,
  ).then(
    () => true,
    () => false,
  )
}

/**
 * Poll `state.votingPhase.subPhase` until it matches `target` (e.g. VOTING,
 * VOTE_RESULT). Same semantics as waitForNightSubPhase but for the voting leg.
 */
export async function waitForVotingSubPhase(
  hostPage: Page,
  gameId: string,
  target: string,
  timeoutMs = 15_000,
): Promise<boolean> {
  return waitForCondition(
    async () => (await fetchGameState(hostPage, gameId))?.votingPhase?.subPhase === target,
    `voting sub-phase ${target}`,
    timeoutMs,
    300,
  ).then(
    () => true,
    () => false,
  )
}

/**
 * Return the userIds of all currently-alive players in the game.
 *
 * Use this to pre-filter role bots BEFORE firing `act()`: a dead bot returns
 * `rejected: Actor is dead` and the for-loop wastes time iterating through
 * known-dead entries. `roleMap` is populated at game start and never updates
 * when players die, so without this filter every night re-tries the full
 * original role-bot list.
 */
export async function readAlivePlayerIds(hostPage: Page, gameId: string): Promise<Set<string>> {
  const ids = await hostPage.evaluate(async (id: string) => {
    const token = localStorage.getItem('jwt')
    if (!token) return [] as string[]
    const res = await fetch(`/api/game/${id}/state`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    if (!res.ok) return [] as string[]
    const state = await res.json()
    return ((state?.players ?? []) as Array<{ isAlive: boolean; userId: string }>)
      .filter((p) => p.isAlive)
      .map((p) => p.userId)
  }, gameId)
  return new Set(ids)
}

/**
 * Return the userIds of alive players who have NOT yet voted in the current
 * voting round. Combines `state.players[*].isAlive` with
 * `state.votingPhase.votedPlayerIds` (the backend's per-round voter set).
 *
 * Use this to pre-filter bots BEFORE firing `act('SUBMIT_VOTE', ...)`: without
 * this filter, the retry loop inside `act()` sees the fan-out call's mixed
 * rejection output ("Already voted this round" / "Dead players cannot vote")
 * and retries all players up to 3 times — wasting ~6s per redundant call.
 *
 * Returns an empty Set when no voting round is active (phase ≠ DAY_VOTING
 * or state fetch failed) — callers should interpret that as "no candidate
 * voters" and skip the fan-out entirely.
 */
export async function readUnvotedAlivePlayerIds(
  hostPage: Page,
  gameId: string,
): Promise<Set<string>> {
  const ids = await hostPage.evaluate(async (id: string) => {
    const token = localStorage.getItem('jwt')
    if (!token) return [] as string[]
    const res = await fetch(`/api/game/${id}/state`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    if (!res.ok) return [] as string[]
    const state = await res.json()
    // Only return candidates when a voting round is actually open. Outside
    // DAY_VOTING the backend rejects SUBMIT_VOTE with "Not in voting phase";
    // returning alive players here would feed the fan-out and burn retries.
    if (state?.phase !== 'DAY_VOTING') return [] as string[]
    const subPhase = state?.votingPhase?.subPhase
    if (subPhase !== 'VOTING' && subPhase !== 'RE_VOTING') return [] as string[]
    const voted = new Set<string>(state?.votingPhase?.votedPlayerIds ?? [])
    // canVote=false: a revealed idiot stays alive but never votes again.
    return (
      (state?.players ?? []) as Array<{ isAlive: boolean; userId: string; canVote?: boolean }>
    )
      .filter((p) => p.isAlive && p.canVote !== false && !voted.has(p.userId))
      .map((p) => p.userId)
  }, gameId)
  return new Set(ids)
}

/**
 * Return the host's userId — read from localStorage on the host page. Use
 * this together with `readAlivePlayerIds` / `readUnvotedAlivePlayerIds` to
 * exclude the host from bulk bot-action fan-outs, since the host's JWT is
 * stored in the browser (not the shell state file) and host-only actions
 * (START_NIGHT, DAY_ADVANCE, VOTING_REVEAL_TALLY, VOTING_CONTINUE) must be
 * driven either through the UI or via a dedicated host-token `act.sh` call
 * rather than through the default "all bots" fan-out.
 */
export async function readHostUserId(hostPage: Page): Promise<string | null> {
  return hostPage.evaluate(() => localStorage.getItem('userId'))
}

/**
 * Return the host's seat number from the live game state (or null if the
 * host has not yet claimed a seat / the API rejects). The seat is read from
 * `state.players[*]` matching the host's userId — `setupGame` writes the
 * host into `state.users` with `seat: 0` until the seat-claim click lands,
 * so the shell state file is unreliable for this; the API is authoritative.
 *
 * Use when a spec needs to vote for / target the host's seat — e.g. the
 * idiot-flow host-IDIOT branch where the IDIOT player is the host and
 * `roleMap.IDIOT` is empty, or the 12p-sheriff host=SEER/WITCH/GUARD case
 * where the kill plan targets the host's seat.
 */
export async function readHostSeat(hostPage: Page, gameId: string): Promise<number | null> {
  return hostPage.evaluate(async (id: string) => {
    const token = localStorage.getItem('jwt')
    const userId = localStorage.getItem('userId')
    if (!token || !userId) return null
    const res = await fetch(`/api/game/${id}/state`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    if (!res.ok) return null
    const state = await res.json()
    const me = (
      (state?.players ?? []) as Array<{ userId: string; seatIndex?: number; seat?: number }>
    ).find((p) => p.userId === userId)
    if (!me) return null
    // The state DTO uses `seatIndex` in some places and `seat` in others —
    // accept either to stay forward-compatible with the GamePlayerDto shape.
    return (me.seatIndex ?? me.seat ?? null) as number | null
  }, gameId)
}

/**
 * Generic effect-poll helper. Calls `predicate()` every `pollMs` until it
 * resolves true OR the deadline expires. Throws on timeout with the
 * supplied `description` so the failure log says what we were waiting on.
 *
 * Use this in place of `page.waitForTimeout(N)` whenever the wait is for
 * a backend-state effect that has no DOM-locator equivalent — e.g.
 * "until userId X is in votedPlayerIds", "until the action_log row for
 * SEER_CHECK has been written".
 *
 * `timeoutMs` is scaled 2× automatically on CI.
 */
export async function waitForCondition(
  predicate: () => Promise<boolean>,
  description: string,
  timeoutMs = 10_000,
  pollMs = 200,
): Promise<void> {
  const deadline = Date.now() + scale(timeoutMs)
  let lastErr: unknown = undefined
  while (Date.now() < deadline) {
    try {
      if (await predicate()) return
    } catch (e) {
      lastErr = e
    }
    // The one poll interval of the suite: every other wait builds on this.
    // eslint-disable-next-line no-restricted-syntax
    await new Promise((r) => setTimeout(r, pollMs))
  }
  const tail = lastErr ? ` (last predicate error: ${(lastErr as Error).message})` : ''
  throw new Error(`waitForCondition timed out after ${scale(timeoutMs)}ms: ${description}${tail}`)
}

/**
 * Block until userId `userId` has registered a vote in the current voting
 * round. Used after a single-player vote click to confirm the backend
 * received it before the next action fires. Fails after `timeoutMs`.
 */
export async function waitForVoteRegistered(
  hostPage: Page,
  gameId: string,
  userId: string,
  timeoutMs = 5_000,
): Promise<void> {
  await waitForCondition(
    async () => {
      const unvoted = await readUnvotedAlivePlayerIds(hostPage, gameId)
      // userId not in `unvoted` ⇒ they have voted (or are not eligible)
      return !unvoted.has(userId)
    },
    `vote registered for userId=${userId}`,
    timeoutMs,
  )
}

/**
 * Block until every userId in `expectedVoters` has registered a vote.
 * Used after a SUBMIT_VOTE fan-out so the test does not race the
 * voting-reveal step.
 */
export async function waitForAllVotesRegistered(
  hostPage: Page,
  gameId: string,
  expectedVoters: string[],
  timeoutMs = 10_000,
): Promise<void> {
  const expected = new Set(expectedVoters)
  await waitForCondition(
    async () => {
      const unvoted = await readUnvotedAlivePlayerIds(hostPage, gameId)
      for (const id of expected) {
        if (unvoted.has(id)) return false
      }
      return true
    },
    `all ${expectedVoters.length} expected voters have voted`,
    timeoutMs,
  )
}

/**
 * Poll `state.phase` until it is one of `targets` and return the phase
 * reached. Use after a night/day driver when the game may either go on or
 * end — e.g. `['DAY_DISCUSSION', 'GAME_OVER']` after a night, or
 * `['NIGHT', 'GAME_OVER']` after a vote — instead of sleeping and then
 * sniffing the URL. Throws on timeout (scaled 2× on CI).
 */
export async function waitForPhaseIn(
  hostPage: Page,
  gameId: string,
  targets: readonly string[],
  timeoutMs = 30_000,
): Promise<string> {
  let reached = ''
  await waitForCondition(
    async () => {
      const phase = (await fetchGameState(hostPage, gameId))?.phase
      if (phase && targets.includes(phase)) {
        reached = phase
        return true
      }
      return false
    },
    `phase ∈ {${targets.join(', ')}}`,
    timeoutMs,
    300,
  )
  return reached
}

/**
 * After the host clicks 顯示結果: wait until the day result is revealed
 * (RESULT_HIDDEN → RESULT_REVEALED / BADGE_HANDOVER) or the reveal ended
 * the game. Returns the phase the game is in afterwards.
 */
export async function waitForDayRevealed(
  hostPage: Page,
  gameId: string,
  timeoutMs = 15_000,
): Promise<string> {
  let phase = ''
  await waitForCondition(
    async () => {
      const state = await fetchGameState(hostPage, gameId)
      if (!state?.phase) return false
      phase = state.phase
      return state.phase !== 'DAY_DISCUSSION' || state.dayPhase?.subPhase !== 'RESULT_HIDDEN'
    },
    'day result revealed',
    timeoutMs,
    300,
  )
  return phase
}

/**
 * Wait until a browser RENDERS the given sub-phase: GameView writes the
 * authoritative `data-phase-sub` (night / voting / day / election sub-phase)
 * onto `.game-wrap`, so this proves the STOMP update reached this page and
 * the UI moved — the backend-state polls above only prove the server did.
 */
export async function waitForUiSubPhase(
  page: Page,
  subPhase: string,
  timeoutMs = 15_000,
): Promise<void> {
  await page
    .locator(`.game-wrap[data-phase-sub="${subPhase}"]`)
    .first()
    .waitFor({ state: 'visible', timeout: scale(timeoutMs) })
}

/**
 * Block until the night sub-phase is anything OTHER than `fromSubPhase`
 * (or the game has left NIGHT entirely). Use after firing a role-action
 * to confirm the role-loop coroutine advanced. Returns the new sub-phase
 * (or `null` if the phase changed).
 */
export async function waitForNightSubPhaseChange(
  hostPage: Page,
  gameId: string,
  fromSubPhase: string,
  timeoutMs = 8_000,
): Promise<string | null> {
  let result: string | null = null
  await waitForCondition(
    async () => {
      const state = await fetchGameState(hostPage, gameId)
      if (!state) return false
      if (state.phase !== 'NIGHT') {
        result = null
        return true
      }
      const sp = state.nightPhase?.subPhase ?? ''
      if (sp && sp !== fromSubPhase) {
        result = sp
        return true
      }
      return false
    },
    `night sub-phase to advance past ${fromSubPhase}`,
    timeoutMs,
  )
  return result
}
