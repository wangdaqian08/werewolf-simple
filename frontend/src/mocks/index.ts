import AxiosMockAdapter from 'axios-mock-adapter'
import http from '@/services/http'
import { isPackWolfRole } from '@/utils/roleDefinitions'
import {
  makeDayHidden,
  makeDayRevealed,
  makeDayScenario,
  makeNightScenario,
  makeRoleRevealState,
  makeVotingScenario,
  MOCK_ACTION_LOG,
  MOCK_DAY_SCENARIO_ALIVE_HIDDEN,
  MOCK_DAY_SCENARIO_ALIVE_REVEALED,
  MOCK_DAY_SCENARIO_DEAD,
  MOCK_DAY_SCENARIO_GUEST,
  MOCK_DAY_SCENARIO_HOST_HIDDEN,
  MOCK_DAY_SCENARIO_HOST_REVEALED,
  MOCK_GAME_RESULT,
  MOCK_GAME_RESULT_WOLVES,
  MOCK_GAME_REVIEW,
  MOCK_GAME_REVIEW_MIXED_BLOOD,
  MOCK_PLAYER_REVIEW_MIXED_BLOOD,
  MOCK_MIXED_BLOOD_OVER_WIN,
  MOCK_MIXED_BLOOD_OVER_LOSS,
  MOCK_GAME_STATE,
  MOCK_HELP_FACTS,
  MOCK_LOGIN,
  MOCK_MY_PERKS,
  MOCK_PERK_CATALOG,
  MOCK_PAYMENT_ORDERS,
  MOCK_PRODUCTS,
  MOCK_PLAYER_REVIEW,
  MOCK_REWARD_RULES,
  MOCK_ROLE_ASSIGNMENTS,
  MOCK_ROOM_AS_GUEST,
  MOCK_ROOM_AS_HOST,
  MOCK_SHERIFF_RESULT,
  MOCK_SHERIFF_TIED,
  MOCK_SHERIFF_REVOTE_SPEECH,
  MOCK_SHERIFF_REVOTE,
  MOCK_SHERIFF_SIGNUP,
  MOCK_SHERIFF_SPEECH_AUDIENCE,
  MOCK_SHERIFF_SPEECH_CANDIDATE,
  MOCK_SHERIFF_SPEECH_ORDER,
  MOCK_SHERIFF_VOTING,
  MOCK_SHERIFF_VOTING_HOST_QUIT,
  MOCK_SHERIFF_VOTING_WITH_HOST_CANDIDATE,
  MOCK_STOMP_EVENTS,
  MOCK_USER_STATS,
  MOCK_WALLET,
} from './data'
import { mockStompClient } from './mockStompClient'
import { createMockSpeech } from './speech'
import type {
  AudioSequence,
  DayPhaseState,
  GamePhase,
  GameState,
  PlayerNote,
  RoomPlayer,
  SheriffElectionState,
} from '@/types'

// ── Audio sequence helpers (mirrors backend AudioService logic) ───────────────

const OPEN_EYES: Record<string, string> = {
  WEREWOLF_PICK: 'wolf_open_eyes.mp3',
  SEER_PICK: 'seer_open_eyes.mp3',
  WITCH_ACT: 'witch_open_eyes.mp3',
  GUARD_PICK: 'guard_open_eyes.mp3',
}

const CLOSE_EYES: Record<string, string> = {
  WEREWOLF_PICK: 'wolf_close_eyes.mp3',
  SEER_PICK: 'seer_close_eyes.mp3',
  SEER_RESULT: 'seer_close_eyes.mp3',
  WITCH_ACT: 'witch_close_eyes.mp3',
  GUARD_PICK: 'guard_close_eyes.mp3',
}

let audioSeqCounter = 0

function makeAudioSequence(
  phase: GamePhase,
  subPhase: string | null,
  audioFiles: string[],
  priority = 5,
): AudioSequence {
  return {
    id: `mock-${++audioSeqCounter}-${phase}`,
    phase,
    subPhase,
    audioFiles,
    priority,
    timestamp: Date.now(),
  }
}

function phaseAudio(newPhase: GamePhase, subPhase?: string | null): AudioSequence {
  const files: string[] = []
  if (newPhase === 'NIGHT') files.push('goes_dark_close_eyes.mp3')
  if (newPhase === 'DAY_DISCUSSION') {
    files.push('rooster_crowing.mp3')
    files.push('day_time.mp3')
  }
  return makeAudioSequence(newPhase, subPhase ?? null, files, 10)
}

function nightSubPhaseAudio(oldSubPhase: string | null, newSubPhase: string): AudioSequence {
  const files: string[] = []
  // Skip close-eyes when entering SEER_RESULT (seer still awake viewing result)
  if (
    oldSubPhase &&
    oldSubPhase !== 'WAITING' &&
    newSubPhase !== 'SEER_RESULT' &&
    CLOSE_EYES[oldSubPhase]
  ) {
    files.push(CLOSE_EYES[oldSubPhase])
  }
  if (OPEN_EYES[newSubPhase]) {
    files.push(OPEN_EYES[newSubPhase])
  }
  return makeAudioSequence('NIGHT', newSubPhase, files)
}

// Mutable room state shared across mock endpoints so debug actions see current players.
let mockRoomId = MOCK_ROOM_AS_HOST.roomId
let mockHostId = MOCK_ROOM_AS_HOST.hostId
let mockPlayers: RoomPlayer[] = [...MOCK_ROOM_AS_HOST.players]
let mockTotalPlayers = MOCK_ROOM_AS_HOST.config.totalPlayers
let mockRoomConfig = MOCK_ROOM_AS_HOST.config

const EXTRA_PLAYERS: { userId: string; nickname: string; avatar: string }[] = [
  { userId: 'x1', nickname: '小龙', avatar: '🐉' },
  { userId: 'x2', nickname: 'Nina', avatar: '🦋' },
  { userId: 'x3', nickname: 'Zara', avatar: '🌷' },
  { userId: 'x4', nickname: 'Rex', avatar: '🦁' },
]

// Mutable game state for debug endpoints
let mockGameState: GameState = { ...MOCK_GAME_STATE }
let mockNotes: PlayerNote[] = []
let mockInsightUnlocked = false
let confirmedUserIds = new Set<string>()

const SHERIFF_PRESETS: Record<string, SheriffElectionState> = {
  SIGNUP: MOCK_SHERIFF_SIGNUP,
  SPEECH_CANDIDATE: MOCK_SHERIFF_SPEECH_CANDIDATE,
  SPEECH_AUDIENCE: MOCK_SHERIFF_SPEECH_AUDIENCE,
  SPEECH_ORDER: MOCK_SHERIFF_SPEECH_ORDER,
  VOTING: MOCK_SHERIFF_VOTING,
  VOTING_HOST_QUIT: MOCK_SHERIFF_VOTING_HOST_QUIT,
  VOTING_WITH_HOST_CANDIDATE: MOCK_SHERIFF_VOTING_WITH_HOST_CANDIDATE,
  RESULT: MOCK_SHERIFF_RESULT,
  TIED: MOCK_SHERIFF_TIED,
  REVOTE_SPEECH: MOCK_SHERIFF_REVOTE_SPEECH,
  REVOTE: MOCK_SHERIFF_REVOTE,
}

// The speech card and its countdown are added to every state that leaves the mock.
const mockSpeech = createMockSpeech(
  () => mockGameState,
  (s) => {
    mockGameState = s
  },
  () => pushGameStateUpdate(),
  () => mockInsightUnlocked,
)

function pushGameStateUpdate() {
  mockStompClient.fireNow(`/topic/game/${mockGameState.gameId}`, {
    type: 'GAME_STATE_UPDATE',
    payload: mockSpeech.decorate(mockGameState),
  })
}

function pushRoomUpdate() {
  mockStompClient.fireNow(`/topic/room/${mockRoomId}`, {
    type: 'ROOM_UPDATE',
    payload: { players: mockPlayers },
  })
}

export function setupMocks() {
  // Expose singleton so stompClient.ts can pick it up synchronously
  ;(globalThis as Record<string, unknown>).__mockStompClient = mockStompClient

  const mockDelay = import.meta.env.VITE_MOCK_FAST === 'true' ? 50 : 300
  const mock = new AxiosMockAdapter(http, { delayResponse: mockDelay })

  // ── User ──────────────────────────────────────────────────────────────────────
  mock.onPost('/user/login').reply(200, MOCK_LOGIN)
  mock.onGet('/user/profile').reply(200, MOCK_LOGIN.user)
  mock.onGet('/user/stats').reply(200, MOCK_USER_STATS)
  mock.onGet('/user/leaderboard').reply(200, {
    top: [
      { rank: 1, nickname: 'Alice', score: 1320, me: false },
      { rank: 2, nickname: 'Bob', score: 980, me: false },
      { rank: 3, nickname: 'Carol', score: 760, me: false },
    ],
    me: { rank: 12, nickname: MOCK_LOGIN.user.nickname, score: MOCK_USER_STATS.score, me: true },
  })
  mock.onPost('/user/logout').reply(200)

  // ── Wallet / Perks / Payments (account page) ──────────────────────────────────
  mock.onGet('/wallet').reply(200, MOCK_WALLET)
  mock.onGet('/perks/my').reply(200, MOCK_MY_PERKS)
  mock.onGet('/payment/products').reply(200, MOCK_PRODUCTS)
  mock.onGet('/payment/orders').reply(200, { orders: MOCK_PAYMENT_ORDERS, hasMore: false })

  // ── Admin credit grants (the mock user is the admin; mock PIN 1234) ─────────
  const mockAdminPlayers = [
    { userId: 'guest:alice', nickname: 'Alice', balance: 40 },
    { userId: 'guest:alina', nickname: 'Alina', balance: 0 },
    { userId: 'google:1093', nickname: 'Bob', balance: 125 },
  ]
  const MOCK_MAX_GRANT = 600 // same as werewolf.admin.max-grant
  mock.onGet('/admin/status').reply(200, { admin: true, maxGrant: MOCK_MAX_GRANT })
  mock.onGet('/admin/players').reply((config) => {
    const q = String(config.params?.q ?? '')
      .trim()
      .toLowerCase()
    return [200, q ? mockAdminPlayers.filter((p) => p.nickname.toLowerCase().includes(q)) : []]
  })
  mock.onPost('/admin/grant').reply((config) => {
    const { userId, amount, pin } = JSON.parse(config.data ?? '{}')
    if (pin !== '1234') return [403, { error: 'Wrong PIN', code: 'WRONG_PIN' }]
    if (!Number.isInteger(amount) || amount < 1 || amount > MOCK_MAX_GRANT)
      return [400, { error: 'Bad amount', code: 'INVALID_AMOUNT' }]
    const player = mockAdminPlayers.find((p) => p.userId === userId)
    if (!player) return [404, { error: 'Player not found', code: 'PLAYER_NOT_FOUND' }]
    player.balance += amount
    return [200, { ...player }]
  })

  // ── Room ──────────────────────────────────────────────────────────────────────
  const hostRoomWith = (roomConfig: typeof MOCK_ROOM_AS_HOST.config) => {
    // Host occupies 1 seat, so guests fill at most totalPlayers - 1 seats.
    const players = MOCK_ROOM_AS_HOST.players.filter(
      (p) => p.isHost || (p.seatIndex !== null && p.seatIndex <= roomConfig.totalPlayers - 1),
    )
    const room = { ...MOCK_ROOM_AS_HOST, config: roomConfig, players }
    mockRoomId = room.roomId
    mockHostId = room.hostId
    mockPlayers = [...players]
    mockTotalPlayers = roomConfig.totalPlayers
    mockRoomConfig = roomConfig
    return room
  }
  mock.onPost('/room/create').reply((config) => {
    const body = JSON.parse(config.data ?? '{}')
    return [200, hostRoomWith(body.config ?? MOCK_ROOM_AS_HOST.config)]
  })
  // Players & roles page: keep the game settings, swap in the new board.
  mock.onPost('/room/board').reply((config) => {
    const { totalPlayers, wolfCount, roles } = JSON.parse(config.data ?? '{}')
    return [200, hostRoomWith({ ...mockRoomConfig, totalPlayers, wolfCount, roles })]
  })
  mock.onPost('/room/join').reply((config) => {
    const body = JSON.parse(config.data ?? '{}')
    const code = (body.roomCode ?? '').toUpperCase()
    if (code !== MOCK_ROOM_AS_GUEST.roomCode && code !== MOCK_ROOM_AS_HOST.roomCode) {
      return [404, { message: 'Room not found' }]
    }
    mockRoomId = MOCK_ROOM_AS_GUEST.roomId
    mockHostId = MOCK_ROOM_AS_GUEST.hostId
    mockPlayers = [...MOCK_ROOM_AS_GUEST.players]
    mockTotalPlayers = MOCK_ROOM_AS_GUEST.config.totalPlayers
    mockRoomConfig = MOCK_ROOM_AS_GUEST.config
    return [200, MOCK_ROOM_AS_GUEST]
  })
  mock.onPost('/room/leave').reply(200)
  mock.onPost('/room/ready').reply(200)

  // 道具: my cards in memory; a buy adds one, a choice replaces the last (no wallet bookkeeping).
  const mockCards: { owned: Record<string, number>; chosen: string[] } = {
    owned: { NIGHT1_IMMUNITY: 1, NIGHT1_POISON_IMMUNITY: 2, NIGHT1_CHECK_IMMUNITY: 1 },
    chosen: [],
  }
  mock.onGet('/perks').reply(200, MOCK_PERK_CATALOG)
  mock.onGet('/perks/inventory').reply(() => [200, mockCards])
  mock.onPost('/room/perk/buy').reply((config) => {
    const code = JSON.parse(config.data ?? '{}').perkCode as string
    mockCards.owned = { ...mockCards.owned, [code]: (mockCards.owned[code] ?? 0) + 1 }
    return [200, mockCards]
  })
  mock.onPost('/room/perk/choose').reply((config) => {
    const codes = (JSON.parse(config.data ?? '{}').perkCodes ?? []) as string[]
    const owned = { ...mockCards.owned }
    for (const c of mockCards.chosen) owned[c] = (owned[c] ?? 0) + 1
    for (const c of codes) owned[c] = (owned[c] ?? 0) - 1
    mockCards.owned = owned
    mockCards.chosen = codes
    return [200, mockCards]
  })

  // 点将卡: keep the caller's pick in memory; paid picks need no wallet bookkeeping in the mock.
  let mockRolePick: string | null = null
  const rolePickView = () => ({
    choice: mockRolePick,
    frozenCredits: mockRolePick && mockRolePick !== 'NONE' ? 20 : 0,
    prices: { WOLF: 30, GOD: 25, VILLAGER: 10 },
    seats: { WOLF: 3, GOD: 3, VILLAGER: 3 },
  })
  mock.onGet(/\/room\/[^/]+\/role-pick$/).reply(() => [200, rolePickView()])
  mock.onPost('/room/role-pick').reply((config) => {
    mockRolePick = JSON.parse(config.data ?? '{}').choice ?? null
    return [200, rolePickView()]
  })
  mock.onPost('/room/seat').reply((config) => {
    const body = JSON.parse(config.data ?? '{}')
    mockPlayers = mockPlayers.map((p) =>
      p.userId === MOCK_LOGIN.user.userId ? { ...p, seatIndex: body.seatIndex } : p,
    )
    return [200]
  })
  // Like the backend: the room the player is in comes back as it is now (RoomView re-reads it on mount).
  for (const base of [MOCK_ROOM_AS_HOST, MOCK_ROOM_AS_GUEST]) {
    mock
      .onGet(`/room/${base.roomId}`)
      .reply(() => [
        200,
        base.roomId === mockRoomId
          ? { ...base, config: mockRoomConfig, players: mockPlayers }
          : base,
      ])
  }
  mock.onGet('/room/list').reply(200, [MOCK_ROOM_AS_HOST])

  // ── Debug: start game (fires GAME_STARTED on room topic, then ROLE_REVEAL) ───
  mock.onPost('/debug/game/start').reply(async (config) => {
    const body = JSON.parse(config.data ?? '{}')
    const hasSheriff = body.hasSheriff !== false // default true
    confirmedUserIds = new Set()
    mockGameState = {
      ...MOCK_GAME_STATE,
      hostId: mockHostId,
      hasSheriff,
      phase: 'ROLE_REVEAL',
      myRole: 'SEER',
      roleReveal: makeRoleRevealState(mockPlayers.length),
    }
    await mockStompClient.whenSubscribed(`/topic/room/${mockRoomId}`)
    mockStompClient.fireNow(`/topic/room/${mockRoomId}`, {
      type: 'GAME_STARTED',
      payload: { gameId: mockGameState.gameId },
    })
    // Small delay then push initial game state so GameView receives ROLE_REVEAL
    setTimeout(() => pushGameStateUpdate(), 100)
    return [200]
  })

  // ── Debug: skip role reveal → Sheriff Election ────────────────────────────────
  mock.onPost('/debug/role/skip').reply(() => {
    confirmedUserIds = new Set()
    mockGameState = {
      ...mockGameState,
      phase: 'SHERIFF_ELECTION',
      roleReveal: undefined,
      sheriffElection: { ...MOCK_SHERIFF_SIGNUP },
    }
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: mark all roles as confirmed (used to test no-sheriff Start Night button) ─
  mock.onPost('/debug/role/confirm-all').reply(() => {
    if (!mockGameState.roleReveal) return [400, { error: 'Not in ROLE_REVEAL phase' }]
    mockGameState = {
      ...mockGameState,
      roleReveal: {
        ...mockGameState.roleReveal,
        confirmedCount: mockGameState.roleReveal.totalCount,
        confirmedUserIds: mockGameState.players.map((p) => p.userId),
      },
    }
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: skip role reveal → Night WAITING (no-sheriff flow) ───────────────
  mock.onPost('/debug/role/skip-night').reply(() => {
    confirmedUserIds = new Set()
    mockGameState = {
      ...mockGameState,
      phase: 'NIGHT',
      roleReveal: undefined,
      nightPhase: { subPhase: 'WAITING', dayNumber: 1 },
      audioSequence: phaseAudio('NIGHT', 'WAITING'),
    }
    pushGameStateUpdate()
    // Simulate 5-second server timer → WEREWOLF_PICK
    setTimeout(() => {
      if (mockGameState.phase === 'NIGHT' && mockGameState.nightPhase?.subPhase === 'WAITING') {
        mockGameState = {
          ...mockGameState,
          nightPhase: {
            ...mockGameState.nightPhase!,
            subPhase: 'WEREWOLF_PICK',
            wolfKiller: isPackWolfRole(mockGameState.myRole),
          },
          audioSequence: nightSubPhaseAudio('WAITING', 'WEREWOLF_PICK'),
        }
        pushGameStateUpdate()
      }
    }, 5_000)
    return [200]
  })

  // ── Debug: switch sheriff election sub-phase ──────────────────────────────────
  mock.onPost('/debug/sheriff/phase').reply((config) => {
    const { preset } = JSON.parse(config.data ?? '{}')
    const election = SHERIFF_PRESETS[preset]
    if (!election) return [400, { error: 'Unknown preset' }]
    mockGameState = {
      ...mockGameState,
      phase: 'SHERIFF_ELECTION',
      sheriffElection: { ...election },
    }
    pushGameStateUpdate()
    return [200, mockGameState]
  })

  mock.onPost('/debug/sheriff/candidate').reply((config) => {
    if (!mockGameState.sheriffElection) return [400]
    const { userId, nickname, avatar, action } = JSON.parse(config.data ?? '{}')
    const e = mockGameState.sheriffElection
    if (action === 'RUN') {
      if (!e.candidates.some((c) => c.userId === userId)) {
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            candidates: [...e.candidates, { userId, nickname, avatar, status: 'RUNNING' as const }],
            // Treat the added player as a fresh decision so the SIGNUP
            // progress indicator advances visibly in dev tools.
            decisionProgress: e.decisionProgress
              ? { ...e.decisionProgress, decided: e.decisionProgress.decided + 1 }
              : undefined,
          },
        }
        pushGameStateUpdate()
      }
    } else if (action === 'REMOVE') {
      const exists = e.candidates.some((c) => c.userId === userId)
      if (exists) {
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            candidates: e.candidates.filter((c) => c.userId !== userId),
            decisionProgress: e.decisionProgress
              ? {
                  ...e.decisionProgress,
                  decided: Math.max(0, e.decisionProgress.decided - 1),
                }
              : undefined,
          },
        }
        pushGameStateUpdate()
      }
    }
    return [200]
  })

  mock.onPost('/debug/sheriff/exit').reply(() => {
    mockGameState = {
      ...mockGameState,
      phase: 'DAY_DISCUSSION',
      sheriffElection: undefined,
      dayPhase: makeDayHidden(),
    }
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: Day Phase scenario (switches mock user role for testing) ───────────
  // POST /debug/day/scenario { scenario: string }
  const DAY_SCENARIOS: Record<string, GameState> = {
    HOST_HIDDEN: MOCK_DAY_SCENARIO_HOST_HIDDEN,
    HOST_REVEALED: MOCK_DAY_SCENARIO_HOST_REVEALED,
    DEAD: MOCK_DAY_SCENARIO_DEAD,
    ALIVE_HIDDEN: MOCK_DAY_SCENARIO_ALIVE_HIDDEN,
    ALIVE_REVEALED: MOCK_DAY_SCENARIO_ALIVE_REVEALED,
    GUEST: MOCK_DAY_SCENARIO_GUEST,
    MIXED_BLOOD: makeDayScenario('MIXED_BLOOD'),
  }
  mock.onPost('/debug/day/scenario').reply((config) => {
    const { scenario } = JSON.parse(config.data ?? '{}')
    if (!DAY_SCENARIOS[scenario]) return [400, { error: 'Unknown scenario' }]
    // Use factory for fresh deadlines on each debug call
    mockGameState = makeDayScenario(scenario as Parameters<typeof makeDayScenario>[0])
    mockSpeech.reset()
    pushGameStateUpdate()
    return [200]
  })

  // POST /debug/day/order-case { dead: number[], sheriff: boolean }
  // The revealed day with those seats dead last night, the order still to choose. With [sheriff]
  // the logged-in player (the host) holds the badge. Shows every kind of order choice.
  mock.onPost('/debug/day/order-case').reply((config) => {
    const { dead = [], sheriff = false } = JSON.parse(config.data ?? '{}') as {
      dead?: number[]
      sheriff?: boolean
    }
    const base = makeDayScenario('HOST_REVEALED')
    const players = base.players.map((p) => ({
      ...p,
      isAlive: !dead.includes(p.seatIndex),
      isSheriff: sheriff && p.userId === MOCK_LOGIN.user.userId,
    }))
    const killedPlayers = players
      .filter((p) => !p.isAlive)
      .map((p) => ({
        killedPlayerId: p.userId,
        killedNickname: p.nickname,
        killedSeatIndex: p.seatIndex,
        killedAvatar: p.avatar,
      }))
    mockGameState = {
      ...base,
      players,
      sheriffUserId: sheriff ? MOCK_LOGIN.user.userId : null,
      dayPhase: base.dayPhase && {
        ...base.dayPhase,
        nightResult: killedPlayers.length ? { killedPlayers } : undefined,
      },
    }
    mockSpeech.reset()
    pushGameStateUpdate()
    return [200]
  })

  // POST /debug/day/speech { preset: 'CHOOSING' | 'WAITING' | 'RUNNING' | 'DONE' }
  // Puts the day speeches in that state without tapping through every speaker.
  mock.onPost('/debug/day/speech').reply((config) => {
    const { preset } = JSON.parse(config.data ?? '{}')
    mockSpeech.preset(preset)
    pushGameStateUpdate()
    return [200]
  })

  // POST /debug/voting/pk { pkCandidates: string[] } — a tied vote: PK speeches before the re-vote.
  mock.onPost('/debug/voting/pk').reply((config) => {
    const { pkCandidates } = JSON.parse(config.data ?? '{}')
    mockSpeech.openPk(pkCandidates)
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: Day Phase screens ──────────────────────────────────────────────────
  // POST /debug/day/phase { preset: 'HIDDEN' | 'REVEALED' }
  const DAY_PRESET_FACTORIES: Record<string, () => DayPhaseState> = {
    HIDDEN: makeDayHidden,
    REVEALED: makeDayRevealed,
  }
  mock.onPost('/debug/day/phase').reply((config) => {
    const { preset } = JSON.parse(config.data ?? '{}')
    const factory = DAY_PRESET_FACTORIES[preset]
    if (!factory) return [400, { error: 'Unknown preset' }]
    mockGameState = { ...mockGameState, phase: 'DAY_DISCUSSION', dayPhase: factory() }
    pushGameStateUpdate()
    return [200]
  })

  // POST /debug/day/reveal — host reveals result to all players
  mock.onPost('/debug/day/reveal').reply(() => {
    mockGameState = {
      ...mockGameState,
      phase: 'DAY_DISCUSSION',
      dayPhase: makeDayRevealed(),
    }
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: Night Phase scenario ──────────────────────────────────────────────
  // POST /debug/night/scenario { scenario: 'WEREWOLF' | 'SEER_PICK' | 'SEER_RESULT' | 'WITCH' | 'GUARD' | 'WAITING' | 'SEER_IDLE' }
  mock.onPost('/debug/night/scenario').reply((config) => {
    const { scenario } = JSON.parse(config.data ?? '{}')
    try {
      mockGameState = makeNightScenario(scenario as Parameters<typeof makeNightScenario>[0])
      // Attach audio sequence matching the loaded subPhase
      const sub = mockGameState.nightPhase?.subPhase ?? 'WAITING'
      mockGameState.audioSequence = nightSubPhaseAudio(null, sub)
    } catch {
      return [400, { error: 'Unknown scenario' }]
    }
    pushGameStateUpdate()
    return [200]
  })

  // POST /debug/night/advance — end night, transition to next Day phase
  mock.onPost('/debug/night/advance').reply(() => {
    const nextDay = (mockGameState.dayNumber ?? 1) + 1
    mockGameState = {
      ...mockGameState,
      phase: 'DAY_DISCUSSION',
      dayNumber: nextDay,
      nightPhase: undefined,
      dayPhase: makeDayHidden(),
      audioSequence: phaseAudio('DAY_DISCUSSION'),
    }
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: Voting Phase scenario ─────────────────────────────────────────────
  mock.onPost('/debug/voting/scenario').reply((config) => {
    const { scenario } = JSON.parse(config.data ?? '{}')
    const prevHostId = mockGameState.hostId
    const prevPlayers = mockGameState.players
    try {
      const scenarioState = makeVotingScenario(scenario as Parameters<typeof makeVotingScenario>[0])
      // Preserve hostId and alive/dead states from the prior day scenario,
      // but merge any per-player overrides from the scenario (e.g. canVote, idiotRevealed).
      const mergedPlayers = prevPlayers.map((p) => {
        const override = scenarioState.players.find((sp) => sp.userId === p.userId)
        // Preserve isAlive from prior scenario (e.g. Dead day scenario)
        return override ? { ...p, ...override, isAlive: p.isAlive } : p
      })
      mockGameState = { ...scenarioState, hostId: prevHostId, players: mergedPlayers }
    } catch {
      return [400, { error: 'Unknown scenario' }]
    }
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: Game Over ─────────────────────────────────────────────────────────
  mock.onPost('/debug/game/over').reply((config) => {
    const { winner } = JSON.parse(config.data ?? '{}')
    // MIXED_BLOOD_WIN / MIXED_BLOOD_LOSS: the 混血兒's own game over (榜樣 = a wolf)
    mockGameState =
      winner === 'MIXED_BLOOD_WIN'
        ? MOCK_MIXED_BLOOD_OVER_WIN()
        : winner === 'MIXED_BLOOD_LOSS'
          ? MOCK_MIXED_BLOOD_OVER_LOSS()
          : winner === 'WEREWOLF'
            ? { ...MOCK_GAME_RESULT_WOLVES }
            : { ...MOCK_GAME_RESULT }
    pushGameStateUpdate()
    mockStompClient.fireNow(`/topic/game/${mockGameState.gameId}`, { type: 'GAME_OVER' })
    return [200]
  })

  mock.onPost('/debug/voting/advance').reply(() => {
    const nextDay = (mockGameState.dayNumber ?? 1) + 1
    mockGameState = {
      ...mockGameState,
      phase: 'NIGHT',
      dayNumber: nextDay,
      votingPhase: undefined,
      nightPhase: { subPhase: 'WAITING', dayNumber: nextDay },
      audioSequence: phaseAudio('NIGHT', 'WAITING'),
    }
    pushGameStateUpdate()
    return [200]
  })

  // ── Debug: manually set a player's ready status ───────────────────────────────
  // POST /debug/ready  { userId: string, ready: boolean }
  // Fires a STOMP ROOM_UPDATE immediately so the UI reacts.
  mock.onPost('/debug/ready').reply((config) => {
    const { userId, ready } = JSON.parse(config.data ?? '{}')
    mockPlayers = mockPlayers.map((p) =>
      p.userId === userId ? { ...p, status: ready ? 'READY' : 'NOT_READY' } : p,
    )
    pushRoomUpdate()
    return [200, { players: mockPlayers }]
  })

  // ── Debug: add a fake player to the room ──────────────────────────────────────
  mock.onPost('/debug/room/add-player').reply(() => {
    const takenSeats = new Set(mockPlayers.map((p) => p.seatIndex).filter((s) => s !== null))
    const nextSeat = Array.from({ length: mockTotalPlayers }, (_, i) => i + 1).find(
      (s) => !takenSeats.has(s),
    )
    if (nextSeat === undefined) return [400, { error: 'Room is full' }]

    const extraIdx = mockPlayers.filter((p) => p.userId.startsWith('x')).length
    const extra = EXTRA_PLAYERS[extraIdx % EXTRA_PLAYERS.length]!
    mockPlayers = [
      ...mockPlayers,
      {
        userId: extra.userId,
        nickname: extra.nickname,
        avatar: extra.avatar,
        seatIndex: nextSeat,
        status: 'NOT_READY' as const,
        isHost: false,
      },
    ]
    pushRoomUpdate()
    return [200, { players: mockPlayers }]
  })

  // ── Game ──────────────────────────────────────────────────────────────────────
  mock.onGet(/\/game\/[^/]+\/state/).reply(() => [200, mockSpeech.decorate(mockGameState)])
  mock.onGet(/\/game\/result/).reply((_config) => [200, MOCK_GAME_RESULT])
  mock.onGet(/\/game\/[^/]+\/events/).reply(() => [200, MOCK_ACTION_LOG])
  mock.onGet(/\/game\/[^/]+\/notes$/).reply(() => [200, mockNotes])
  mock.onPut(/\/game\/[^/]+\/notes$/).reply((config) => {
    const { targetUserId, text, dayNumber } = JSON.parse(config.data)
    mockNotes = mockNotes.filter(
      (n) => !(n.targetUserId === targetUserId && n.dayNumber === dayNumber),
    )
    if (text.trim()) mockNotes.push({ targetUserId, dayNumber, text })
    return [200, { targetUserId, dayNumber, text }]
  })
  const mockInsight = () => ({
    available: true,
    unlocked: mockInsightUnlocked,
    price: 150,
    // shortcut: kept at 1 (the votes below have 3 rounds) so the /help shot of the locked view stays; fix it with the next help-screenshots run.
    rounds: 1,
    votes: mockInsightUnlocked
      ? Object.fromEntries(
          mockGameState.players.map((p, i) => [
            p.userId,
            [
              {
                context: 'ELIMINATION',
                dayNumber: 1,
                targetUserId: mockGameState.players[i % 3 === 0 ? 0 : 1]?.userId ?? null,
                votedMe: i % 3 === 0,
              },
              // Day 2 was a tie, then a PK re-vote: both rounds are kept.
              {
                context: 'ELIMINATION',
                dayNumber: 2,
                targetUserId: mockGameState.players[3]?.userId ?? null,
                votedMe: false,
                round: 1,
              },
              {
                context: 'ELIMINATION',
                dayNumber: 2,
                targetUserId: mockGameState.players[5]?.userId ?? null,
                votedMe: false,
                round: 2,
              },
            ],
          ]),
        )
      : null,
    allies: mockInsightUnlocked
      ? Object.fromEntries(
          mockGameState.players.map((p, i, all) => [
            p.userId,
            [{ userId: all[(i + 1) % all.length]?.userId ?? p.userId, rounds: 1 }],
          ]),
        )
      : null,
    threats: mockInsightUnlocked
      ? mockGameState.players.slice(2, 4).map((p, i) => ({ userId: p.userId, count: 2 - i }))
      : null,
  })
  mock.onGet(/\/game\/[^/]+\/vote-insight$/).reply(() => [200, mockInsight()])
  mock.onPost(/\/game\/[^/]+\/vote-insight\/unlock$/).reply(() => {
    mockInsightUnlocked = true
    return [200, mockInsight()]
  })
  mock.onGet('/rewards/rules').reply(() => [200, MOCK_REWARD_RULES])
  mock.onGet('/help/facts').reply(200, MOCK_HELP_FACTS)
  const asMixedBlood = () => mockGameState.myRole === 'MIXED_BLOOD'
  mock
    .onGet(/\/game\/[^/]+\/review\/me$/)
    .reply(() => [200, asMixedBlood() ? MOCK_PLAYER_REVIEW_MIXED_BLOOD : MOCK_PLAYER_REVIEW])
  mock
    .onGet(/\/game\/[^/]+\/review$/)
    .reply(() => [200, asMixedBlood() ? MOCK_GAME_REVIEW_MIXED_BLOOD : MOCK_GAME_REVIEW])
  mock.onPost('/game/action').reply((config) => {
    const { actionType, targetId, payload } = JSON.parse(config.data ?? '{}')
    if (mockSpeech.handle(actionType, targetId, payload)) return [200, { success: true }]
    if (actionType === 'MIXED_BLOOD_PICK') {
      // The real server keeps the pick private and shows it on the next state fetch.
      const t = mockGameState.players.find((p) => p.userId === targetId)
      if (t && mockGameState.mixedBlood) {
        mockGameState = {
          ...mockGameState,
          mixedBlood: {
            ...mockGameState.mixedBlood,
            mentor: { userId: t.userId, seatIndex: t.seatIndex, nickname: t.nickname },
          },
        }
      }
      return [200, { success: true }]
    }
    if (mockGameState.phase === 'ROLE_REVEAL') {
      if (actionType === 'START_NIGHT') {
        mockGameState = {
          ...mockGameState,
          phase: 'NIGHT',
          roleReveal: undefined,
          nightPhase: { subPhase: 'WAITING', dayNumber: 1 },
          audioSequence: phaseAudio('NIGHT', 'WAITING'),
        }
        pushGameStateUpdate()
        // Simulate the 5-second server-side timer → advance to WEREWOLF_PICK
        setTimeout(() => {
          if (mockGameState.phase === 'NIGHT' && mockGameState.nightPhase?.subPhase === 'WAITING') {
            mockGameState = {
              ...mockGameState,
              nightPhase: {
                ...mockGameState.nightPhase!,
                subPhase: 'WEREWOLF_PICK',
                wolfKiller: isPackWolfRole(mockGameState.myRole),
              },
              audioSequence: nightSubPhaseAudio('WAITING', 'WEREWOLF_PICK'),
            }
            pushGameStateUpdate()
          }
        }, 5_000)
      } else if (actionType === 'CONFIRM_ROLE') {
        const userId = MOCK_LOGIN.user.userId
        if (!confirmedUserIds.has(userId)) {
          confirmedUserIds.add(userId)
          const total = mockGameState.roleReveal?.totalCount ?? 1
          const confirmed = confirmedUserIds.size
          mockGameState = {
            ...mockGameState,
            roleReveal: {
              ...mockGameState.roleReveal!,
              confirmedCount: confirmed,
              confirmedUserIds: [...confirmedUserIds],
            },
          }
          if (confirmed >= total && mockGameState.hasSheriff !== false) {
            // All confirmed and sheriff enabled → advance to Sheriff Election
            mockGameState = {
              ...mockGameState,
              phase: 'SHERIFF_ELECTION',
              roleReveal: undefined,
              sheriffElection: { ...MOCK_SHERIFF_SIGNUP },
            }
          }
          // When hasSheriff=false: stay in ROLE_REVEAL — host will click "Start Night"
          pushGameStateUpdate()
        }
      }
    } else if (mockGameState.phase === 'SHERIFF_ELECTION' && mockGameState.sheriffElection) {
      const e = mockGameState.sheriffElection
      if (actionType === 'SHERIFF_CAMPAIGN') {
        const existing = e.candidates.find((c) => c.userId === MOCK_LOGIN.user.userId)
        const newDecided = existing
          ? (e.decisionProgress?.decided ?? 0)
          : (e.decisionProgress?.decided ?? 0) + 1
        const u1Row = {
          userId: 'u1',
          nickname: '我',
          avatar: '⭐',
          status: 'RUNNING' as const,
        }
        const newCandidates = existing
          ? e.candidates.map((c) => (c.userId === 'u1' ? u1Row : c))
          : [...e.candidates, u1Row]
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            candidates: newCandidates,
            decisionProgress: e.decisionProgress
              ? { ...e.decisionProgress, decided: newDecided }
              : undefined,
            hasPassed: false,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_PASS') {
        const existing = e.candidates.find((c) => c.userId === MOCK_LOGIN.user.userId)
        const newDecided = existing
          ? (e.decisionProgress?.decided ?? 0)
          : (e.decisionProgress?.decided ?? 0) + 1
        // Backend records the pass on a QUIT row so hasPassed can be derived;
        // mirror that here so the UI flips the Pass button off.
        const u1QuitRow = {
          userId: 'u1',
          nickname: '我',
          avatar: '⭐',
          status: 'QUIT' as const,
        }
        const newCandidates = existing
          ? e.candidates.map((c) => (c.userId === 'u1' ? u1QuitRow : c))
          : [...e.candidates, u1QuitRow]
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            candidates: newCandidates,
            decisionProgress: e.decisionProgress
              ? { ...e.decisionProgress, decided: newDecided }
              : undefined,
            hasPassed: true,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_QUIT') {
        // Withdraw flips RUNNING → QUIT in place; decision count is unchanged
        // since the player already had a row.
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            candidates: e.candidates.map((c) =>
              c.userId === 'u1' ? { ...c, status: 'QUIT' as const } : c,
            ),
            hasPassed: true,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_QUIT_CAMPAIGN') {
        const t = e.voteProgress?.total ?? 8
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            candidates: e.candidates.map((c) =>
              c.userId === 'u1' ? { ...c, status: 'QUIT' as const } : c,
            ),
            canVote: false,
            allVoted: true,
            voteProgress: { voted: t, total: t },
            voterIds: e.voterIds?.filter((id) => id !== 'u1'),
            votedPlayerIds: e.voterIds?.filter((id) => id !== 'u1'),
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_START_SPEECH') {
        const runningIds = e.candidates.filter((c) => c.status === 'RUNNING').map((c) => c.userId)
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            subPhase: 'SPEECH',
            speakingOrder: runningIds,
            currentSpeakerId: runningIds[0],
            hasPassed: false,
            timeRemaining: 60,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_SET_SPEECH_ORDER') {
        const seat = (id: string) =>
          mockGameState.players.find((p) => p.userId === id)?.seatIndex ?? 0
        const seats = [...(e.speakingOrder ?? [])].sort((a, b) => seat(a) - seat(b))
        const ring = payload?.direction === 'COUNTER_CLOCKWISE' ? seats.reverse() : seats
        const i = Math.max(0, ring.indexOf(targetId))
        const order = [...ring.slice(i), ...ring.slice(0, i)]
        mockGameState = {
          ...mockGameState,
          sheriffElection: { ...e, speakingOrder: order, currentSpeakerId: order[0] },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_VOTE') {
        const t = e.voteProgress?.total ?? 8
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            myVote: targetId,
            abstained: false,
            allVoted: true,
            voteProgress: { voted: t, total: t },
            votedPlayerIds: e.voterIds, // the mock lets everyone else vote at once
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_ABSTAIN') {
        const t = e.voteProgress?.total ?? 8
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            myVote: undefined,
            abstained: true,
            allVoted: true,
            voteProgress: { voted: t, total: t },
            votedPlayerIds: e.voterIds, // an abstention looks like a vote
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_REVEAL_RESULT') {
        mockGameState = {
          ...mockGameState,
          sheriffElection: { ...e, subPhase: 'RESULT', result: MOCK_SHERIFF_RESULT.result },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_APPOINT') {
        const appointed = e.candidates.find((c) => c.userId === targetId)
        mockGameState = {
          ...mockGameState,
          sheriffElection: {
            ...e,
            subPhase: 'RESULT',
            result: {
              ...MOCK_SHERIFF_RESULT.result!,
              sheriffId: targetId ?? '',
              sheriffNickname: appointed?.nickname ?? '',
              sheriffAvatar: appointed?.avatar,
            },
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SHERIFF_END_RESULT') {
        // Host dismisses the SHERIFF_ELECTION/RESULT screen → DAY_DISCUSSION/RESULT_HIDDEN.
        mockGameState = {
          ...mockGameState,
          phase: 'DAY_DISCUSSION',
          sheriffElection: undefined,
          dayPhase: {
            subPhase: 'RESULT_HIDDEN',
            dayNumber: mockGameState.dayNumber,
            phaseDeadline: Date.now() + 120_000,
            phaseStarted: Date.now(),
            canVote: false,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'START_NIGHT') {
        mockGameState = {
          ...mockGameState,
          phase: 'NIGHT',
          sheriffElection: undefined,
          nightPhase: { subPhase: 'WAITING', dayNumber: 1 },
          audioSequence: phaseAudio('NIGHT', 'WAITING'),
        }
        pushGameStateUpdate()
      }
    } else if (mockGameState.phase === 'NIGHT' && mockGameState.nightPhase) {
      const np = mockGameState.nightPhase
      if (actionType === 'NIGHT_SELECT' || actionType === 'WOLF_SELECT') {
        mockGameState = {
          ...mockGameState,
          nightPhase: { ...np, selectedTargetId: targetId },
        }
        pushGameStateUpdate()
      } else if (actionType === 'SEER_CHECK') {
        // Seer checks a player → show result (include current check in history)
        if (targetId) {
          const target = mockGameState.players.find((p) => p.userId === targetId)
          const isWerewolf = MOCK_ROLE_ASSIGNMENTS[targetId] === 'WEREWOLF'
          const prevHistory = np.seerResult?.history ?? []
          const currentEntry = {
            round: np.dayNumber,
            nickname: target?.nickname ?? '',
            isWerewolf,
          }
          mockGameState = {
            ...mockGameState,
            nightPhase: {
              ...np,
              subPhase: 'SEER_RESULT',
              selectedTargetId: undefined,
              seerResult: {
                checkedPlayerId: targetId,
                checkedNickname: target?.nickname ?? '',
                checkedSeatIndex: target?.seatIndex ?? 0,
                isWerewolf,
                history: [...prevHistory, currentEntry],
              },
            },
            audioSequence: nightSubPhaseAudio('SEER_PICK', 'SEER_RESULT'),
          }
          pushGameStateUpdate()
        }
      } else if (actionType === 'SEER_CONFIRM') {
        // Seer done — transition to WAITING
        mockGameState = {
          ...mockGameState,
          nightPhase: { ...np, subPhase: 'WAITING', selectedTargetId: undefined },
          audioSequence: nightSubPhaseAudio(np.subPhase, 'WAITING'),
        }
        pushGameStateUpdate()
      } else if (actionType === 'WOLF_KILL' || actionType === 'GUARD_PROTECT') {
        // Wolf attack or guard protect confirmed — switch to WAITING
        mockGameState = {
          ...mockGameState,
          nightPhase: { ...np, subPhase: 'WAITING', selectedTargetId: undefined },
          audioSequence: nightSubPhaseAudio(np.subPhase, 'WAITING'),
        }
        pushGameStateUpdate()
      } else if (actionType === 'NIGHT_CONFIRM') {
        // Legacy: kept for backward compatibility
        if (np.subPhase === 'SEER_PICK' && targetId) {
          const target = mockGameState.players.find((p) => p.userId === targetId)
          const isWerewolf = MOCK_ROLE_ASSIGNMENTS[targetId] === 'WEREWOLF'
          const prevHistory = np.seerResult?.history ?? []
          const currentEntry = {
            round: np.dayNumber,
            nickname: target?.nickname ?? '',
            isWerewolf,
          }
          mockGameState = {
            ...mockGameState,
            nightPhase: {
              ...np,
              subPhase: 'SEER_RESULT',
              selectedTargetId: undefined,
              seerResult: {
                checkedPlayerId: targetId,
                checkedNickname: target?.nickname ?? '',
                checkedSeatIndex: target?.seatIndex ?? 0,
                isWerewolf,
                history: [...prevHistory, currentEntry],
              },
            },
            audioSequence: nightSubPhaseAudio('SEER_PICK', 'SEER_RESULT'),
          }
        } else {
          mockGameState = {
            ...mockGameState,
            nightPhase: { ...np, subPhase: 'WAITING', selectedTargetId: undefined },
            audioSequence: nightSubPhaseAudio(np.subPhase, 'WAITING'),
          }
        }
        pushGameStateUpdate()
      } else if (actionType === 'WITCH_ACT') {
        // Unified witch action — each action submits immediately (one action per round)
        const useAntidote = payload?.useAntidote ?? false
        const poisonTargetUserId = payload?.poisonTargetUserId ?? null
        mockGameState = {
          ...mockGameState,
          nightPhase: {
            ...np,
            antidoteDecided: true,
            antidoteUsed: useAntidote,
            poisonDecided: true,
            poisonUsed: !!poisonTargetUserId,
            selectedTargetId: undefined,
            subPhase: 'WAITING',
          },
          audioSequence: nightSubPhaseAudio('WITCH_ACT', 'WAITING'),
        }
        pushGameStateUpdate()
      } else if (actionType === 'NIGHT_WITCH_USE_ANTIDOTE') {
        // Legacy: kept for backward compatibility
        mockGameState = {
          ...mockGameState,
          nightPhase: {
            ...np,
            antidoteDecided: true,
            antidoteUsed: true,
            poisonDecided: true,
            subPhase: 'WAITING',
          },
          audioSequence: nightSubPhaseAudio('WITCH_ACT', 'WAITING'),
        }
        pushGameStateUpdate()
      } else if (actionType === 'NIGHT_WITCH_PASS_ANTIDOTE') {
        const updated = { ...np, antidoteDecided: true, antidoteUsed: false }
        const goToWaiting = updated.poisonDecided
        mockGameState = {
          ...mockGameState,
          nightPhase: goToWaiting ? { ...updated, subPhase: 'WAITING' } : updated,
          ...(goToWaiting ? { audioSequence: nightSubPhaseAudio('WITCH_ACT', 'WAITING') } : {}),
        }
        pushGameStateUpdate()
      } else if (actionType === 'NIGHT_WITCH_USE_POISON') {
        mockGameState = {
          ...mockGameState,
          nightPhase: {
            ...np,
            poisonDecided: true,
            poisonUsed: true,
            antidoteDecided: true,
            selectedTargetId: undefined,
            subPhase: 'WAITING',
          },
          audioSequence: nightSubPhaseAudio('WITCH_ACT', 'WAITING'),
        }
        pushGameStateUpdate()
      } else if (actionType === 'NIGHT_WITCH_PASS_POISON') {
        const updated = { ...np, poisonDecided: true, poisonUsed: false }
        const goToWaiting = updated.antidoteDecided
        mockGameState = {
          ...mockGameState,
          nightPhase: goToWaiting ? { ...updated, subPhase: 'WAITING' } : updated,
          ...(goToWaiting ? { audioSequence: nightSubPhaseAudio('WITCH_ACT', 'WAITING') } : {}),
        }
        pushGameStateUpdate()
      }
    } else if (mockGameState.phase === 'DAY_DISCUSSION') {
      if (actionType === 'REVEAL_NIGHT_RESULT') {
        mockGameState = {
          ...mockGameState,
          dayPhase: makeDayRevealed(),
        }
        pushGameStateUpdate()
      } else if (actionType === 'DAY_ADVANCE') {
        const voting = makeVotingScenario('DAY_VOTING')
        mockGameState = {
          ...voting,
          hostId: mockGameState.hostId,
          players: mockGameState.players,
        }
        pushGameStateUpdate()
      }
    } else if (mockGameState.phase === 'DAY_VOTING' && mockGameState.votingPhase) {
      const vp = mockGameState.votingPhase
      if (actionType === 'VOTING_SELECT') {
        mockGameState = {
          ...mockGameState,
          votingPhase: { ...vp, selectedPlayerId: targetId },
        }
        pushGameStateUpdate()
      } else if (actionType === 'VOTING_VOTE') {
        const myId = MOCK_LOGIN.user.userId
        const alreadyIn = vp.votedPlayerIds?.includes(myId)
        mockGameState = {
          ...mockGameState,
          votingPhase: {
            ...vp,
            myVote: targetId,
            votedPlayerIds: alreadyIn ? vp.votedPlayerIds : [...(vp.votedPlayerIds ?? []), myId],
            votesSubmitted: alreadyIn ? vp.votesSubmitted : (vp.votesSubmitted ?? 0) + 1,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'VOTING_SKIP') {
        const myId = MOCK_LOGIN.user.userId
        const alreadyIn = vp.votedPlayerIds?.includes(myId)
        mockGameState = {
          ...mockGameState,
          votingPhase: {
            ...vp,
            myVoteSkipped: true,
            votedPlayerIds: alreadyIn ? vp.votedPlayerIds : [...(vp.votedPlayerIds ?? []), myId],
            votesSubmitted: alreadyIn ? vp.votesSubmitted : (vp.votesSubmitted ?? 0) + 1,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'VOTING_REVEAL_TALLY') {
        mockGameState = {
          ...mockGameState,
          votingPhase: {
            ...vp,
            tallyRevealed: true,
            revealDeadline: Date.now() + 30_000,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'VOTING_UNVOTE') {
        const myId = MOCK_LOGIN.user.userId
        mockGameState = {
          ...mockGameState,
          votingPhase: {
            ...vp,
            myVote: undefined,
            myVoteSkipped: undefined,
            canVote: true,
            votedPlayerIds: vp.votedPlayerIds?.filter((id) => id !== myId),
            votesSubmitted: Math.max(0, (vp.votesSubmitted ?? 1) - 1),
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'VOTING_CONTINUE') {
        if (vp.subPhase === 'BADGE_HANDOVER') {
          const eliminatedSheriff = mockGameState.players.find(
            (p) => p.userId === vp.eliminatedPlayerId,
          )
          const badgeDone =
            vp.badgeDestroyed || (eliminatedSheriff ? !eliminatedSheriff.isSheriff : false)
          if (badgeDone) {
            // Badge done — advance to NIGHT
            const nextDay = (mockGameState.dayNumber ?? 1) + 1
            mockGameState = {
              ...mockGameState,
              phase: 'NIGHT',
              dayNumber: nextDay,
              votingPhase: undefined,
              nightPhase: { subPhase: 'WAITING', dayNumber: nextDay },
            }
          }
        } else {
          // VOTING (tallyRevealed) → BADGE_HANDOVER or NIGHT (skip VOTE_RESULT).
          // A voted-out shooter's shot is private and the mock viewer is never it.
          if (vp.eliminatedPlayerId && vp.eliminatedPlayerId === mockGameState.sheriff) {
            mockGameState = {
              ...mockGameState,
              votingPhase: { ...vp, subPhase: 'BADGE_HANDOVER', selectedPlayerId: undefined },
            }
          } else {
            const nextDay = (mockGameState.dayNumber ?? 1) + 1
            mockGameState = {
              ...mockGameState,
              phase: 'NIGHT',
              dayNumber: nextDay,
              votingPhase: undefined,
              nightPhase: { subPhase: 'WAITING', dayNumber: nextDay },
            }
          }
        }
        pushGameStateUpdate()
      } else if (actionType === 'HUNTER_SHOOT' || actionType === 'HUNTER_PASS') {
        // After hunter acts, check if eliminated was also sheriff
        if (vp.eliminatedPlayerId && vp.eliminatedPlayerId === mockGameState.sheriff) {
          mockGameState = {
            ...mockGameState,
            votingPhase: { ...vp, subPhase: 'BADGE_HANDOVER', selectedPlayerId: undefined },
          }
        } else {
          const nextDay = (mockGameState.dayNumber ?? 1) + 1
          mockGameState = {
            ...mockGameState,
            phase: 'NIGHT',
            dayNumber: nextDay,
            votingPhase: undefined,
            nightPhase: { subPhase: 'WAITING', dayNumber: nextDay },
          }
        }
        pushGameStateUpdate()
      } else if (actionType === 'BADGE_PASS') {
        mockGameState = {
          ...mockGameState,
          sheriff: targetId,
          players: mockGameState.players.map((p) => {
            if (p.userId === targetId) return { ...p, sheriff: true }
            if (p.userId === vp.eliminatedPlayerId) return { ...p, sheriff: false }
            return p
          }),
          votingPhase: {
            ...vp,
            selectedPlayerId: undefined,
          },
        }
        pushGameStateUpdate()
      } else if (actionType === 'BADGE_DESTROY') {
        mockGameState = {
          ...mockGameState,
          sheriff: undefined,
          votingPhase: {
            ...vp,
            // Stay on BADGE_HANDOVER; badgeDestroyed triggers the "destroyed" UI
            badgeDestroyed: true,
            selectedPlayerId: undefined,
          },
        }
        pushGameStateUpdate()
      }
    }
    return [200, { success: true }]
  })

  // ── STOMP fake events ─────────────────────────────────────────────────────────
  const { gameVoteEvent } = MOCK_STOMP_EVENTS

  mockStompClient.scheduleEvent(
    gameVoteEvent.delayMs,
    gameVoteEvent.topic(MOCK_GAME_STATE.gameId),
    gameVoteEvent.payload,
  )

  // ── window.__debug console helper ────────────────────────────────────────────
  ;(globalThis as Record<string, unknown>).__debug = {
    // Room
    ready: (userId: string, ready = true) => http.post('/debug/ready', { userId, ready }),
    addPlayer: () => http.post('/debug/room/add-player'),

    // Game start
    gameStart: (opts?: { hasSheriff?: boolean }) => http.post('/debug/game/start', opts ?? {}),

    // Role Reveal
    roleSkip: () => http.post('/debug/role/skip'),
    roleSkipNight: () => http.post('/debug/role/skip-night'),

    // Sheriff Election
    sheriffPhase: (preset: string) => http.post('/debug/sheriff/phase', { preset }),
    sheriffCandidate: (userId: string, nickname: string, avatar: string) =>
      http.post('/debug/sheriff/candidate', { userId, nickname, avatar, action: 'RUN' }),
    sheriffRemove: (userId: string) =>
      http.post('/debug/sheriff/candidate', { userId, action: 'REMOVE' }),
    sheriffExit: () => http.post('/debug/sheriff/exit'),

    // Day Phase
    dayScenario: (scenario: string) => http.post('/debug/day/scenario', { scenario }),
    daySpeech: (preset: string) => http.post('/debug/day/speech', { preset }),
    dayOrderCase: (dead: number[], sheriff = false) =>
      http.post('/debug/day/order-case', { dead, sheriff }),
    votingPk: (pkCandidates: string[]) => http.post('/debug/voting/pk', { pkCandidates }),
    dayPhase: (preset: string) => http.post('/debug/day/phase', { preset }),
    dayReveal: () => http.post('/debug/day/reveal'),

    // Night Phase
    nightScenario: (scenario: string) => http.post('/debug/night/scenario', { scenario }),
    nightAdvance: () => http.post('/debug/night/advance'),

    // Voting Phase
    votingScenario: (scenario: string) => http.post('/debug/voting/scenario', { scenario }),
    votingAdvance: () => http.post('/debug/voting/advance'),
    votingUnvote: () => http.post('/game/action', { actionType: 'VOTING_UNVOTE' }),

    // Game Over
    gameOver: (winner: string) => http.post('/debug/game/over', { winner }),
  }

  console.warn('[mock] active — set VITE_MOCK=false in .env.development to use real backend')
  console.warn('[mock] __debug helper available — type __debug in the console to see all commands')
}

export { mockStompClient }
