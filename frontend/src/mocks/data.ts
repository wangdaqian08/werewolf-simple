/**
 * ─────────────────────────────────────────────────────────────────────────────
 * MOCK DATA — single source of truth for all fake API responses.
 *
 * When the backend is ready, delete this file and remove the mock setup from
 * main.ts (the `if (import.meta.env.VITE_MOCK)` block).
 * ─────────────────────────────────────────────────────────────────────────────
 */

import type { CreditProduct } from '@/services/paymentService'
import type {
  ActionLogEntry,
  DayPhaseState,
  GameReview,
  GameState,
  HelpFacts,
  KnownCamp,
  LoginResponse,
  MyPerkActivation,
  Perk,
  NightPhaseState,
  PaymentOrderSummary,
  PlayerReview,
  PlayerRole,
  PlayerSeat,
  RewardRule,
  ReviewPlayer,
  RoleRevealState,
  Room,
  SheriffElectionState,
  VoteRoundHistory,
  VoteTally,
  VoteVoter,
  VotingState,
  UserStats,
  Wallet,
} from '@/types'

// ── Auth ──────────────────────────────────────────────────────────────────────

// JWT-shaped fixture so userStore.isTokenExpired() can decode the payload.
// The store treats undecodable tokens as expired and purges them on init,
// which would log mock-mode E2E specs out and trip the router auth guard.
// Payload: { "exp": 4070908800 } → 2099-01-01.
export const MOCK_JWT = 'eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJleHAiOjQwNzA5MDg4MDB9.mock-sig'

export const MOCK_LOGIN: LoginResponse = {
  token: MOCK_JWT,
  user: { userId: 'u1', nickname: 'You' },
}

// ── Room (as host) ────────────────────────────────────────────────────────────
// u1 is the logged-in user (host), seatIndex null — must pick like everyone else.
// 8 guests occupy seats 1–8; host + guests exactly fill a 9-player room.

export const MOCK_ROOM_AS_HOST: Room = {
  roomId: 'room-001',
  roomCode: '123',
  hostId: 'u1',
  status: 'WAITING',
  config: {
    totalPlayers: 12,
    roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER'],
  },
  players: [
    {
      userId: 'u1',
      nickname: 'You',
      seatIndex: null,
      status: 'NOT_READY',
      isHost: true,
      avatar: '⭐',
    },
    { userId: 'u2', nickname: 'Alice', seatIndex: 1, status: 'READY', isHost: false, avatar: '😊' },
    {
      userId: 'u3',
      nickname: 'Bob',
      seatIndex: 2,
      status: 'NOT_READY',
      isHost: false,
      avatar: '🎭',
    },
    { userId: 'u4', nickname: 'Carol', seatIndex: 3, status: 'READY', isHost: false, avatar: '🌙' },
    { userId: 'u5', nickname: 'Dave', seatIndex: 4, status: 'READY', isHost: false, avatar: '🌸' },
    { userId: 'u6', nickname: 'Tom', seatIndex: 5, status: 'READY', isHost: false, avatar: '🐯' },
    { userId: 'u7', nickname: '阿强', seatIndex: 6, status: 'READY', isHost: false, avatar: '🎸' },
    { userId: 'u8', nickname: '波波', seatIndex: 7, status: 'READY', isHost: false, avatar: '🌊' },
    { userId: 'u9', nickname: '小花', seatIndex: 8, status: 'READY', isHost: false, avatar: '🌺' },
  ],
}

// ── Room (as guest) ───────────────────────────────────────────────────────────
// u2 is host, u1 (You) is a guest. 8 of 12 seats filled.

export const MOCK_ROOM_AS_GUEST: Room = {
  roomId: 'room-002',
  roomCode: '789',
  hostId: 'u2',
  status: 'WAITING',
  config: {
    totalPlayers: 9,
    roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER'],
  },
  players: [
    {
      userId: 'u2',
      nickname: 'Alice',
      seatIndex: 1,
      status: 'NOT_READY',
      isHost: true,
      avatar: '⭐',
    },
    {
      userId: 'u1',
      nickname: 'You',
      seatIndex: null, // guest must pick a number before readying up
      status: 'NOT_READY',
      isHost: false,
      avatar: '🎸',
    },
    { userId: 'u3', nickname: 'Bob', seatIndex: 3, status: 'READY', isHost: false, avatar: '🎭' },
    {
      userId: 'u4',
      nickname: 'Carol',
      seatIndex: 4,
      status: 'NOT_READY',
      isHost: false,
      avatar: '🌙',
    },
    { userId: 'u5', nickname: 'Dave', seatIndex: 5, status: 'READY', isHost: false, avatar: '🌸' },
    { userId: 'u6', nickname: 'Tom', seatIndex: 6, status: 'READY', isHost: false, avatar: '🐯' },
    { userId: 'u7', nickname: '小明', seatIndex: 7, status: 'READY', isHost: false, avatar: '😊' },
    { userId: 'u8', nickname: '波波', seatIndex: 8, status: 'READY', isHost: false, avatar: '🌊' },
  ],
}

// ── Game state ────────────────────────────────────────────────────────────────

export const MOCK_GAME_STATE: GameState = {
  gameId: 'game-001',
  phase: 'DAY_DISCUSSION',
  dayNumber: 1,
  myRole: 'SEER',
  sheriff: 'u2',
  hostId: 'u1',
  hasSheriff: true,
  gameSettings: {
    roomCode: '358',
    totalPlayers: 6,
    wolfCount: 2,
    roles: ['WEREWOLF', 'WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'],
    hasSheriff: true,
    witchSelfSaveAllowed: true,
    noKillAllowed: false,
    guardSkipAllowed: false,
    winCondition: 'CLASSIC',
  },
  players: [
    { userId: 'u1', nickname: 'You', seatIndex: 1, isAlive: true, isSheriff: false, avatar: '⭐' },
    { userId: 'u2', nickname: 'Alice', seatIndex: 2, isAlive: true, isSheriff: true, avatar: '😊' },
    { userId: 'u3', nickname: 'Bob', seatIndex: 3, isAlive: true, isSheriff: false, avatar: '🎭' },
    {
      userId: 'u4',
      nickname: 'Carol',
      seatIndex: 4,
      isAlive: false,
      isSheriff: false,
      avatar: '🌙',
    },
    { userId: 'u5', nickname: 'Dave', seatIndex: 5, isAlive: true, isSheriff: false, avatar: '🌸' },
    { userId: 'u6', nickname: 'Eve', seatIndex: 6, isAlive: true, isSheriff: false, avatar: '🦊' },
    {
      userId: 'u7',
      nickname: 'Frank',
      seatIndex: 7,
      isAlive: true,
      isSheriff: false,
      avatar: '🎸',
    },
    {
      userId: 'u8',
      nickname: 'Grace',
      seatIndex: 8,
      isAlive: true,
      isSheriff: false,
      avatar: '🌺',
    },
    { userId: 'u9', nickname: 'Hank', seatIndex: 9, isAlive: true, isSheriff: false, avatar: '🐯' },
  ],
  events: [
    {
      type: 'NIGHT_RESULT',
      message: '☀️ Day 1 begins. Carol was killed last night.',
      timestamp: Date.now() - 5000,
    },
    { type: 'ROLE_INFO', message: '🔮 Your role: Seer', timestamp: Date.now() - 4000 },
  ],
}

// ── Role assignments (userId → PlayerRole) ────────────────────────────────────
export const MOCK_ROLE_ASSIGNMENTS: Record<string, PlayerRole> = {
  u1: 'SEER',
  u2: 'WEREWOLF',
  u3: 'VILLAGER',
  u4: 'VILLAGER',
  u5: 'WITCH',
  u6: 'WEREWOLF',
  u7: 'HUNTER',
  u8: 'VILLAGER',
  u9: 'GUARD',
}

// ── Result (game over) ────────────────────────────────────────────────────────

// Casualties for the demo result screen. u4 (Carol) was killed N1 (matches
// MOCK_GAME_STATE); we add a couple more so the GAME_OVER grey-out is visible:
// u2 (Alice, wolf) and u7 (Frank, hunter) died during day votes/shots.
const RESULT_DEAD_IDS = new Set(['u4', 'u2', 'u7'])

export const MOCK_GAME_RESULT = {
  ...MOCK_GAME_STATE,
  phase: 'GAME_OVER' as const,
  winner: 'VILLAGER' as const,
  players: MOCK_GAME_STATE.players.map((p) => ({
    ...p,
    isAlive: !RESULT_DEAD_IDS.has(p.userId),
    role: MOCK_ROLE_ASSIGNMENTS[p.userId] ?? 'VILLAGER',
  })),
}

export const MOCK_GAME_RESULT_WOLVES = {
  ...MOCK_GAME_STATE,
  phase: 'GAME_OVER' as const,
  winner: 'WEREWOLF' as const,
  players: MOCK_GAME_STATE.players.map((p) => ({
    ...p,
    isAlive: !RESULT_DEAD_IDS.has(p.userId),
    role: MOCK_ROLE_ASSIGNMENTS[p.userId] ?? 'VILLAGER',
  })),
}

// 混血兒 (u1) game over; the 榜樣 is Alice (u2, a wolf). Wolves win → won true; village wins → won false.
function makeMixedBloodOver(winner: 'WEREWOLF' | 'VILLAGER'): GameState {
  const base = winner === 'WEREWOLF' ? MOCK_GAME_RESULT_WOLVES : MOCK_GAME_RESULT
  return {
    ...base,
    myRole: 'MIXED_BLOOD',
    players: base.players.map((p) =>
      p.userId === 'u1' ? { ...p, role: 'MIXED_BLOOD', mentorSeatIndex: 2 } : p,
    ),
    mixedBlood: {
      mentor: MIXED_BLOOD_MENTOR_SEAT,
      mentorRole: 'WEREWOLF',
      wolfSide: true,
      won: winner === 'WEREWOLF',
    },
  }
}
export const MOCK_MIXED_BLOOD_OVER_WIN = (): GameState => makeMixedBloodOver('WEREWOLF')
export const MOCK_MIXED_BLOOD_OVER_LOSS = (): GameState => makeMixedBloodOver('VILLAGER')

export function makeRoleRevealState(totalCount: number, teammates?: string[]): RoleRevealState {
  return { confirmedCount: 0, confirmedUserIds: [], totalCount, teammates }
}

// ── Day Phase mock states ─────────────────────────────────────────────────────
// Carol (u4, seat 4) was killed last night.

const NIGHT_RESULT = {
  killedPlayers: [
    {
      killedPlayerId: 'u4',
      killedNickname: 'Carol',
      killedSeatIndex: 4,
      killedAvatar: '🌙',
    },
  ],
}

// Factory functions so each debug trigger gets a fresh deadline relative to now.
export function makeDayHidden(): DayPhaseState {
  const totalMs = 10_000 // 10s for local testing
  return {
    subPhase: 'RESULT_HIDDEN',
    dayNumber: 1,
    phaseStarted: Date.now(),
    phaseDeadline: Date.now() + totalMs,
    nightResult: NIGHT_RESULT,
    canVote: false,
  }
}

export function makeDayRevealed(): DayPhaseState {
  const totalMs = 10_000 // 10s for local testing
  return {
    subPhase: 'RESULT_REVEALED',
    dayNumber: 1,
    phaseStarted: Date.now(),
    phaseDeadline: Date.now() + totalMs,
    nightResult: NIGHT_RESULT,
    canVote: true,
  }
}

// ── Day Phase scenarios (u1 = logged-in user in different roles) ──────────────

const BASE_PLAYERS = MOCK_GAME_STATE.players

// u1 is dead; u2 is host
const PLAYERS_AS_DEAD = BASE_PLAYERS.map((p) => (p.userId === 'u1' ? { ...p, isAlive: false } : p))

// u1 is alive but u2 is host (just remove host flag from u1)
const PLAYERS_AS_ALIVE = BASE_PLAYERS.map((p) => (p.userId === 'u1' ? { ...p, isAlive: true } : p))

// u1 is not in the game (guest/spectator)
const PLAYERS_AS_GUEST = BASE_PLAYERS.filter((p) => p.userId !== 'u1')

export function makeDayScenario(
  variant:
    | 'HOST_HIDDEN'
    | 'HOST_REVEALED'
    | 'DEAD'
    | 'ALIVE_HIDDEN'
    | 'ALIVE_REVEALED'
    | 'GUEST'
    | 'MIXED_BLOOD',
): GameState {
  switch (variant) {
    case 'MIXED_BLOOD':
      // The 混血兒's day: my role sheet shows 「我的榜樣」.
      return {
        ...makeDayScenario('ALIVE_REVEALED'),
        myRole: 'MIXED_BLOOD',
        mixedBlood: MIXED_BLOOD_MENTOR,
      }
    case 'HOST_HIDDEN':
      return { ...MOCK_GAME_STATE, phase: 'DAY_DISCUSSION', dayPhase: makeDayHidden() }
    case 'HOST_REVEALED':
      return { ...MOCK_GAME_STATE, phase: 'DAY_DISCUSSION', dayPhase: makeDayRevealed() }
    case 'DEAD':
      return {
        ...MOCK_GAME_STATE,
        hostId: 'u2',
        phase: 'DAY_DISCUSSION',
        players: PLAYERS_AS_DEAD,
        dayPhase: makeDayRevealed(),
      }
    case 'ALIVE_HIDDEN':
      return {
        ...MOCK_GAME_STATE,
        hostId: 'u2',
        phase: 'DAY_DISCUSSION',
        players: PLAYERS_AS_ALIVE,
        dayPhase: makeDayHidden(),
      }
    case 'ALIVE_REVEALED':
      return {
        ...MOCK_GAME_STATE,
        hostId: 'u2',
        phase: 'DAY_DISCUSSION',
        players: PLAYERS_AS_ALIVE,
        dayPhase: makeDayRevealed(),
      }
    case 'GUEST':
      return {
        ...MOCK_GAME_STATE,
        hostId: 'u2',
        phase: 'DAY_DISCUSSION',
        players: PLAYERS_AS_GUEST,
        dayPhase: makeDayHidden(),
      }
  }
}

// Static exports retained for E2E tests (deadlines are set at import time, fine for short-lived tests)
export const MOCK_DAY_SCENARIO_HOST_HIDDEN: GameState = makeDayScenario('HOST_HIDDEN')
export const MOCK_DAY_SCENARIO_HOST_REVEALED: GameState = makeDayScenario('HOST_REVEALED')
export const MOCK_DAY_SCENARIO_DEAD: GameState = makeDayScenario('DEAD')
export const MOCK_DAY_SCENARIO_ALIVE_HIDDEN: GameState = makeDayScenario('ALIVE_HIDDEN')
export const MOCK_DAY_SCENARIO_ALIVE_REVEALED: GameState = makeDayScenario('ALIVE_REVEALED')
export const MOCK_DAY_SCENARIO_GUEST: GameState = makeDayScenario('GUEST')

// ── Sheriff Election mock states ──────────────────────────────────────────────
// u1 = You (logged-in user), u2 = Alice, u6 = Tom

// During SIGNUP, the backend hides other candidates' identities — the state
// only includes the viewer's own row (if they decided) plus decision progress.
// Mirroring that contract here keeps the dev UI honest. u1 (You) has not yet
// decided, so the candidates list is empty.
export const MOCK_SHERIFF_SIGNUP: SheriffElectionState = {
  subPhase: 'SIGNUP',
  timeRemaining: 48,
  candidates: [],
  decisionProgress: { decided: 5, total: 8 },
  speakingOrder: [],
  canVote: true,
}

export const MOCK_SHERIFF_SPEECH_CANDIDATE: SheriffElectionState = {
  subPhase: 'SPEECH',
  timeRemaining: 38,
  candidates: [
    { userId: 'u1', nickname: '我', avatar: '⭐', status: 'RUNNING' },
    { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' },
    { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
  ],
  speakingOrder: ['u1', 'u2', 'u6'],
  currentSpeakerId: 'u1',
  canVote: true,
}

// SPEECH before the host has drawn the first speaker: seat order, nobody speaking.
export const MOCK_SHERIFF_SPEECH_ORDER: SheriffElectionState = {
  subPhase: 'SPEECH',
  timeRemaining: 0,
  candidates: [
    { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' },
    { userId: 'u4', nickname: 'Carol', avatar: '🌙', status: 'RUNNING' },
    { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
  ],
  speakingOrder: ['u2', 'u4', 'u6'],
  canVote: true,
}

export const MOCK_SHERIFF_SPEECH_AUDIENCE: SheriffElectionState = {
  subPhase: 'SPEECH',
  timeRemaining: 22,
  candidates: [
    { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'QUIT' },
    { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
  ],
  speakingOrder: ['u2', 'u6'],
  currentSpeakerId: 'u6',
  canVote: true,
}

export const MOCK_SHERIFF_VOTING: SheriffElectionState = {
  subPhase: 'VOTING',
  timeRemaining: 45,
  candidates: [
    { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'QUIT' },
    { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
  ],
  speakingOrder: ['u2', 'u6'],
  canVote: true,
  allVoted: false,
  voteProgress: { voted: 4, total: 8 },
  // u2 quit in the speech, u6 runs, u4 is dead: six voters, two have voted
  votedPlayerIds: ['u3', 'u7'],
  voterIds: ['u1', 'u3', 'u5', 'u7', 'u8', 'u9'],
}

// Host (u1) quit campaign during SPEECH — canVote=false, allVoted=false
// Tests that Reveal Result stays visible (disabled) even when host can't vote
export const MOCK_SHERIFF_VOTING_HOST_QUIT: SheriffElectionState = {
  subPhase: 'VOTING',
  timeRemaining: 45,
  candidates: [
    { userId: 'u1', nickname: '我', avatar: '⭐', status: 'QUIT' },
    { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' },
    { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
  ],
  speakingOrder: ['u1', 'u2', 'u6'],
  canVote: false,
  allVoted: false,
  voteProgress: { voted: 4, total: 8 },
  votedPlayerIds: ['u3'],
  voterIds: ['u3', 'u5', 'u7', 'u8', 'u9'],
}

// u1 (host) is a running candidate in VOTING — tests self-vote prevention
export const MOCK_SHERIFF_VOTING_WITH_HOST_CANDIDATE: SheriffElectionState = {
  subPhase: 'VOTING',
  timeRemaining: 45,
  candidates: [
    { userId: 'u1', nickname: '我', avatar: '⭐', status: 'RUNNING' },
    { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
  ],
  speakingOrder: ['u1', 'u6'],
  canVote: true,
  allVoted: false,
  voteProgress: { voted: 2, total: 8 },
  votedPlayerIds: [],
  voterIds: ['u2', 'u3', 'u5', 'u7', 'u8', 'u9'],
}

export const MOCK_SHERIFF_RESULT: SheriffElectionState = {
  subPhase: 'RESULT',
  timeRemaining: 0,
  candidates: [
    { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' },
    { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
    { userId: 'u3', nickname: 'Bob', avatar: '🎭', status: 'RUNNING' },
    // Eve quit during SPEECH — she is in candidates but must NOT appear in result tally
    { userId: 'u5', nickname: 'Eve', avatar: '🌸', status: 'QUIT' },
  ],
  speakingOrder: ['u2', 'u6', 'u3', 'u5'],
  result: {
    sheriffId: 'u6',
    sheriffNickname: 'Tom',
    sheriffAvatar: '🐯',
    tally: [
      {
        candidateId: 'u6',
        nickname: 'Tom',
        seatIndex: 5,
        votes: 5,
        voters: [
          { userId: 'u1', nickname: 'You', avatar: '⭐', seatIndex: 1 },
          { userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 2 },
          { userId: 'u4', nickname: 'Carol', avatar: '🌙', seatIndex: 3 },
          { userId: 'u5', nickname: 'Dave', avatar: '🌸', seatIndex: 4 },
          { userId: 'u7', nickname: '阿强', avatar: '🎸', seatIndex: 6 },
        ],
      },
      {
        candidateId: 'u2',
        nickname: 'Alice',
        seatIndex: 1,
        votes: 3,
        voters: [
          { userId: 'u8', nickname: '波波', avatar: '🌊', seatIndex: 7 },
          { userId: 'u9', nickname: '小花', avatar: '🌺', seatIndex: 8 },
          { userId: 'u10', nickname: 'Iris', avatar: '🌷', seatIndex: 9 },
        ],
      },
      {
        candidateId: 'u3',
        nickname: 'Bob',
        seatIndex: 2,
        votes: 2,
        voters: [
          { userId: 'u13', nickname: 'Zara', avatar: '🦋', seatIndex: 12 },
          { userId: 'u14', nickname: '小龙', avatar: '🐉', seatIndex: 3 },
        ],
      },
    ],
    abstainCount: 2,
    abstainVoters: [
      { userId: 'u11', nickname: 'Jack', avatar: '🦊', seatIndex: 10 },
      { userId: 'u12', nickname: 'Lily', avatar: '🌻', seatIndex: 11 },
    ],
  },
}

// TIED: Tom and Alice both on 4 votes, so no sheriff yet — the host appoints one.
export const MOCK_SHERIFF_TIED: SheriffElectionState = {
  ...MOCK_SHERIFF_RESULT,
  subPhase: 'TIED',
  result: {
    ...MOCK_SHERIFF_RESULT.result!,
    sheriffId: '',
    sheriffNickname: '',
    sheriffAvatar: undefined,
    tally: MOCK_SHERIFF_RESULT.result!.tally.map((t, i) => (i < 2 ? { ...t, votes: 4 } : t)),
  },
}

// Round 2 after a tie: Alice (u2) and Tom (u6) tied, Bob (u3) ran but is out of the tie.
const REVOTE_CANDIDATES: SheriffElectionState['candidates'] = [
  { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' },
  { userId: 'u3', nickname: 'Bob', avatar: '🎭', status: 'RUNNING' },
  { userId: 'u6', nickname: 'Tom', avatar: '🐯', status: 'RUNNING' },
]

export const MOCK_SHERIFF_REVOTE_SPEECH: SheriffElectionState = {
  subPhase: 'SPEECH',
  timeRemaining: 0,
  candidates: REVOTE_CANDIDATES,
  speakingOrder: ['u2', 'u3', 'u6'],
  pkCandidates: ['u2', 'u6'],
  currentSpeakerId: 'u2',
  canVote: true,
}

export const MOCK_SHERIFF_REVOTE: SheriffElectionState = {
  subPhase: 'VOTING',
  timeRemaining: 0,
  candidates: REVOTE_CANDIDATES,
  speakingOrder: ['u2', 'u3', 'u6'],
  pkCandidates: ['u2', 'u6'],
  canVote: true,
  allVoted: false,
  voteProgress: { voted: 3, total: 8 },
  // u2, u3, u6 still run, u4 is dead: five voters, none has voted yet
  votedPlayerIds: [],
  voterIds: ['u1', 'u5', 'u7', 'u8', 'u9'],
}

// 混血兒 (u1) with Alice (u2, a wolf) as 榜樣.
const MIXED_BLOOD_MENTOR_SEAT = { userId: 'u2', seatIndex: 2, nickname: 'Alice' }
const MIXED_BLOOD_NO_MENTOR: NonNullable<GameState['mixedBlood']> = {
  mentor: null,
  mentorRole: null,
  wolfSide: null,
  won: null,
}
const MIXED_BLOOD_MENTOR: NonNullable<GameState['mixedBlood']> = {
  ...MIXED_BLOOD_NO_MENTOR,
  mentor: MIXED_BLOOD_MENTOR_SEAT,
}

// ── Night Phase mock states ───────────────────────────────────────────────────
// All night scenarios use MOCK_GAME_STATE players; u4 (Carol, seat 4) is dead.

export function makeNightScenario(
  variant:
    | 'WEREWOLF'
    | 'SEER_PICK'
    | 'SEER_RESULT'
    | 'WITCH'
    | 'GUARD'
    | 'WAITING'
    | 'SEER_IDLE'
    | 'DEAD'
    | 'MIXED_BLOOD_PICK'
    | 'MIXED_BLOOD_PICKED',
): GameState {
  const base: GameState = { ...MOCK_GAME_STATE, phase: 'NIGHT' }
  switch (variant) {
    case 'WEREWOLF':
      return {
        ...base,
        myRole: 'WEREWOLF',
        nightPhase: {
          subPhase: 'WEREWOLF_PICK',
          dayNumber: 2,
          teammates: ['2·Alice', '6·Eve'], // backend shape "seat·nick"; u2=Alice, u6=Eve
          teammateUserIds: ['u2', 'u6'],
          wolfKiller: true,
        } satisfies NightPhaseState,
      }
    case 'SEER_PICK':
      return {
        ...base,
        myRole: 'SEER',
        nightPhase: { subPhase: 'SEER_PICK', dayNumber: 2 } satisfies NightPhaseState,
      }
    case 'SEER_RESULT':
      return {
        ...base,
        myRole: 'SEER',
        nightPhase: {
          subPhase: 'SEER_RESULT',
          dayNumber: 2,
          seerResult: {
            checkedPlayerId: 'u6',
            checkedNickname: 'Tom',
            checkedSeatIndex: 6,
            isWerewolf: true,
            history: [
              { round: 1, nickname: '小明', isWerewolf: false },
              { round: 2, nickname: 'Tom', isWerewolf: true },
            ],
          },
        } satisfies NightPhaseState,
      }
    case 'WITCH':
      return {
        ...base,
        myRole: 'WITCH',
        nightPhase: {
          subPhase: 'WITCH_ACT',
          dayNumber: 2,
          attackedPlayerId: 'u6',
          attackedNickname: 'Tom',
          attackedSeatIndex: 6,
          hasAntidote: true,
          hasPoison: true,
        } satisfies NightPhaseState,
      }
    case 'GUARD':
      return {
        ...base,
        myRole: 'GUARD',
        nightPhase: {
          subPhase: 'GUARD_PICK',
          dayNumber: 2,
          previousGuardTargetId: 'u5', // Dave (seat 5) — cannot protect again
        } satisfies NightPhaseState,
      }
    case 'WAITING':
      return {
        ...base,
        myRole: 'VILLAGER',
        nightPhase: { subPhase: 'WAITING', dayNumber: 2 } satisfies NightPhaseState,
      }
    case 'SEER_IDLE':
      // SEER player during WEREWOLF_PICK — not their turn, should see sleep screen
      return {
        ...base,
        myRole: 'SEER',
        nightPhase: { subPhase: 'WEREWOLF_PICK', dayNumber: 1 } satisfies NightPhaseState,
      }
    case 'MIXED_BLOOD_PICK':
      // 混血兒 (u1) on night 1: choose a 榜樣, no skip.
      return {
        ...base,
        dayNumber: 1,
        myRole: 'MIXED_BLOOD',
        mixedBlood: MIXED_BLOOD_NO_MENTOR,
        nightPhase: { subPhase: 'MIXED_BLOOD_PICK', dayNumber: 1 } satisfies NightPhaseState,
      }
    case 'MIXED_BLOOD_PICKED':
      // After the pick: the confirm card stays for the rest of night 1.
      return {
        ...base,
        dayNumber: 1,
        myRole: 'MIXED_BLOOD',
        mixedBlood: MIXED_BLOOD_MENTOR,
        nightPhase: { subPhase: 'WEREWOLF_PICK', dayNumber: 1 } satisfies NightPhaseState,
      }
    case 'DEAD':
      // Dead player (u1) during WEREWOLF_PICK — should see elimination banner and sleep screen
      return {
        ...base,
        myRole: 'VILLAGER',
        players: base.players.map((p) => (p.userId === 'u1' ? { ...p, isAlive: false } : p)),
        nightPhase: { subPhase: 'WEREWOLF_PICK', dayNumber: 2 } satisfies NightPhaseState,
      }
  }
}

// ── Vote History mock data ────────────────────────────────────────────────────
// Simulates a completed Day 1 vote to show in Day 2 voting history panel.

export const MOCK_VOTE_HISTORY: VoteRoundHistory[] = [
  {
    // Day 1 — 6 candidates: forces horizontal scroll in history panel
    dayNumber: 1,
    eliminatedPlayerId: 'u5',
    eliminatedNickname: 'Dave',
    eliminatedSeatIndex: 5,
    eliminatedAvatar: '🌸',
    eliminatedRole: 'VILLAGER',
    hunterShotPlayerId: 'u2',
    hunterShotNickname: 'Alice',
    hunterShotSeatIndex: 2,
    hunterShotAvatar: '😊',
    hunterShotRole: 'WEREWOLF',
    tally: [
      {
        playerId: 'u5',
        nickname: 'Dave',
        seatIndex: 5,
        avatar: '🌸',
        votes: 4,
        voters: [
          { userId: 'u2', nickname: 'Alice', avatar: '😊', seatIndex: 2 } satisfies VoteVoter,
          { userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 3 } satisfies VoteVoter,
          { userId: 'u6', nickname: 'Eve', avatar: '🦊', seatIndex: 6 } satisfies VoteVoter,
          { userId: 'u7', nickname: 'Frank', avatar: '🎸', seatIndex: 7 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u2',
        nickname: 'Alice',
        seatIndex: 2,
        avatar: '😊',
        votes: 3,
        voters: [
          { userId: 'u1', nickname: 'You', avatar: '⭐', seatIndex: 1 } satisfies VoteVoter,
          { userId: 'u5', nickname: 'Dave', avatar: '🌸', seatIndex: 5 } satisfies VoteVoter,
          { userId: 'u9', nickname: 'Hank', avatar: '🐯', seatIndex: 9 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u9',
        nickname: 'Hank',
        seatIndex: 9,
        avatar: '🐯',
        votes: 2,
        voters: [
          { userId: 'u8', nickname: 'Grace', avatar: '🌺', seatIndex: 8 } satisfies VoteVoter,
          { userId: 'u4', nickname: 'Carol', avatar: '🌙', seatIndex: 4 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u3',
        nickname: 'Bob',
        seatIndex: 3,
        avatar: '🎭',
        votes: 2,
        voters: [
          { userId: 'u6', nickname: 'Eve', avatar: '🦊', seatIndex: 6 } satisfies VoteVoter,
          { userId: 'u7', nickname: 'Frank', avatar: '🎸', seatIndex: 7 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u8',
        nickname: 'Grace',
        seatIndex: 8,
        avatar: '🌺',
        votes: 1,
        voters: [
          { userId: 'u9', nickname: 'Hank', avatar: '🐯', seatIndex: 9 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u4',
        nickname: 'Carol',
        seatIndex: 4,
        avatar: '🌙',
        votes: 1,
        voters: [
          { userId: 'u2', nickname: 'Alice', avatar: '😊', seatIndex: 2 } satisfies VoteVoter,
        ],
      },
    ],
  },
  {
    // Day 2 — 5 candidates
    dayNumber: 2,
    eliminatedPlayerId: 'u7',
    eliminatedNickname: 'Frank',
    eliminatedSeatIndex: 7,
    eliminatedAvatar: '🎸',
    eliminatedRole: 'HUNTER',
    hunterShotPlayerId: 'u8',
    hunterShotNickname: 'Grace',
    hunterShotSeatIndex: 8,
    hunterShotAvatar: '🌺',
    hunterShotRole: 'VILLAGER',
    tally: [
      {
        playerId: 'u7',
        nickname: 'Frank',
        seatIndex: 7,
        avatar: '🎸',
        votes: 5,
        voters: [
          { userId: 'u1', nickname: 'You', avatar: '⭐', seatIndex: 1 } satisfies VoteVoter,
          { userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 3 } satisfies VoteVoter,
          { userId: 'u6', nickname: 'Eve', avatar: '🦊', seatIndex: 6 } satisfies VoteVoter,
          { userId: 'u8', nickname: 'Grace', avatar: '🌺', seatIndex: 8 } satisfies VoteVoter,
          { userId: 'u9', nickname: 'Hank', avatar: '🐯', seatIndex: 9 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u3',
        nickname: 'Bob',
        seatIndex: 3,
        avatar: '🎭',
        votes: 2,
        voters: [
          { userId: 'u7', nickname: 'Frank', avatar: '🎸', seatIndex: 7 } satisfies VoteVoter,
          { userId: 'u4', nickname: 'Carol', avatar: '🌙', seatIndex: 4 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u1',
        nickname: 'You',
        seatIndex: 1,
        avatar: '⭐',
        votes: 1,
        voters: [
          { userId: 'u5', nickname: 'Dave', avatar: '🌸', seatIndex: 5 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u9',
        nickname: 'Hank',
        seatIndex: 9,
        avatar: '🐯',
        votes: 1,
        voters: [
          { userId: 'u2', nickname: 'Alice', avatar: '😊', seatIndex: 2 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u4',
        nickname: 'Carol',
        seatIndex: 4,
        avatar: '🌙',
        votes: 1,
        voters: [{ userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 3 } satisfies VoteVoter],
      },
    ],
  },
  {
    // Day 3 — 5 candidates
    dayNumber: 3,
    eliminatedPlayerId: 'u6',
    eliminatedNickname: 'Eve',
    eliminatedSeatIndex: 6,
    eliminatedAvatar: '🦊',
    eliminatedRole: 'WEREWOLF',
    tally: [
      {
        playerId: 'u6',
        nickname: 'Eve',
        seatIndex: 6,
        avatar: '🦊',
        votes: 4,
        voters: [
          { userId: 'u1', nickname: 'You', avatar: '⭐', seatIndex: 1 } satisfies VoteVoter,
          { userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 3 } satisfies VoteVoter,
          { userId: 'u4', nickname: 'Carol', avatar: '🌙', seatIndex: 4 } satisfies VoteVoter,
          { userId: 'u9', nickname: 'Hank', avatar: '🐯', seatIndex: 9 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u1',
        nickname: 'You',
        seatIndex: 1,
        avatar: '⭐',
        votes: 2,
        voters: [
          { userId: 'u6', nickname: 'Eve', avatar: '🦊', seatIndex: 6 } satisfies VoteVoter,
          { userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 3 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u9',
        nickname: 'Hank',
        seatIndex: 9,
        avatar: '🐯',
        votes: 1,
        voters: [
          { userId: 'u7', nickname: 'Frank', avatar: '🎸', seatIndex: 7 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u3',
        nickname: 'Bob',
        seatIndex: 3,
        avatar: '🎭',
        votes: 1,
        voters: [
          { userId: 'u8', nickname: 'Grace', avatar: '🌺', seatIndex: 8 } satisfies VoteVoter,
        ],
      },
      {
        playerId: 'u4',
        nickname: 'Carol',
        seatIndex: 4,
        avatar: '🌙',
        votes: 1,
        voters: [
          { userId: 'u2', nickname: 'Alice', avatar: '😊', seatIndex: 2 } satisfies VoteVoter,
        ],
      },
    ],
  },
]

// ── Voting Phase mock states ──────────────────────────────────────────────────
// Tom (u6, seat 6) is eliminated in all voting scenarios.

const MOCK_VOTE_TALLY: VoteTally[] = [
  {
    playerId: 'u6',
    nickname: 'Tom',
    seatIndex: 6,
    avatar: '🐯',
    votes: 5,
    voters: [
      { userId: 'u1', nickname: 'You', avatar: '⭐', seatIndex: 1 } satisfies VoteVoter,
      { userId: 'u5', nickname: 'Dave', avatar: '🌸', seatIndex: 5 } satisfies VoteVoter,
      { userId: 'u7', nickname: 'Frank', avatar: '🎸', seatIndex: 7 } satisfies VoteVoter,
      { userId: 'u8', nickname: 'Grace', avatar: '🌺', seatIndex: 8 } satisfies VoteVoter,
      { userId: 'u9', nickname: 'Hank', avatar: '🐯', seatIndex: 9 } satisfies VoteVoter,
    ],
  },
  {
    playerId: 'u2',
    nickname: 'Alice',
    seatIndex: 2,
    avatar: '😊',
    votes: 3,
    voters: [
      { userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 3 } satisfies VoteVoter,
      { userId: 'u4', nickname: 'Carol', avatar: '🌙', seatIndex: 4 } satisfies VoteVoter,
      { userId: 'u6', nickname: 'Eve', avatar: '🦊', seatIndex: 6 } satisfies VoteVoter,
    ],
  },
  {
    playerId: 'u3',
    nickname: 'Bob',
    seatIndex: 3,
    avatar: '🎭',
    votes: 2,
    voters: [
      { userId: 'u2', nickname: 'Alice', avatar: '😊', seatIndex: 2 } satisfies VoteVoter,
      { userId: 'u9', nickname: 'Hank', avatar: '🐯', seatIndex: 9 } satisfies VoteVoter,
    ],
  },
]

export function makeVotingScenario(
  scenario:
    | 'DAY_VOTING'
    | 'VOTING_VOTED'
    | 'VOTING_REVEALED'
    | 'HUNTER_SHOOT'
    | 'BADGE_HANDOVER'
    | 'BADGE_SHERIFF'
    | 'BADGE_BURNED'
    | 'VOTING_NO_HISTORY'
    | 'VOTING_NO_DATA'
    | 'IDIOT_REVEAL'
    | 'RE_VOTING',
): GameState {
  const now = Date.now()
  const base: GameState = {
    ...MOCK_GAME_STATE,
    phase: 'DAY_VOTING',
    dayNumber: 2,
    dayPhase: undefined,
    voteHistory: MOCK_VOTE_HISTORY,
  }
  const eliminated = {
    eliminatedPlayerId: 'u6',
    eliminatedNickname: 'Tom',
    eliminatedSeatIndex: 6,
    eliminatedAvatar: '🐯',
  }
  const commonTiming = {
    dayNumber: 2,
    phaseDeadline: now + 60_000,
    phaseStarted: now,
  }
  switch (scenario) {
    case 'DAY_VOTING':
      return {
        ...base,
        votingPhase: {
          subPhase: 'VOTING',
          ...commonTiming,
          canVote: true,
          votedPlayerIds: ['u3', 'u5', 'u7'],
          votesSubmitted: 3,
          totalVoters: 8,
          voterIds: ['u1', 'u2', 'u3', 'u5', 'u6', 'u7', 'u8', 'u9'],
          tally: MOCK_VOTE_TALLY,
        } satisfies VotingState,
      }
    case 'VOTING_VOTED':
      return {
        ...base,
        votingPhase: {
          subPhase: 'VOTING',
          ...commonTiming,
          canVote: false,
          myVote: 'u6',
          votedPlayerIds: ['u1', 'u3', 'u5', 'u6', 'u7'],
          votesSubmitted: 5,
          totalVoters: 8,
          tally: MOCK_VOTE_TALLY,
        } satisfies VotingState,
      }
    case 'VOTING_REVEALED':
      return {
        ...base,
        votingPhase: {
          subPhase: 'VOTING',
          ...commonTiming,
          canVote: false,
          myVote: 'u6',
          votedPlayerIds: ['u1', 'u2', 'u3', 'u5', 'u6', 'u7', 'u8', 'u9'],
          votesSubmitted: 8,
          totalVoters: 8,
          tally: MOCK_VOTE_TALLY,
          tallyRevealed: true,
          revealDeadline: now + 30_000,
          ...eliminated,
        } satisfies VotingState,
      }
    case 'HUNTER_SHOOT':
      // A voted-out shooter's shot is private: the mock viewer (not the
      // shooter) sees the ordinary vote result.
      return {
        ...base,
        votingPhase: {
          subPhase: 'VOTE_RESULT',
          ...commonTiming,
          ...eliminated,
          tallyRevealed: true,
          canShoot: false,
        } satisfies VotingState,
      }
    case 'BADGE_HANDOVER':
      return {
        ...base,
        sheriff: 'u6',
        votingPhase: {
          subPhase: 'BADGE_HANDOVER',
          ...commonTiming,
          ...eliminated,
        } satisfies VotingState,
      }
    case 'BADGE_SHERIFF':
      // Badge passed — new sheriff (Alice u2) shown with star; waiting for host to continue
      return {
        ...base,
        sheriff: 'u2',
        players: base.players.map((p) => {
          if (p.userId === 'u2') return { ...p, sheriff: true }
          if (p.userId === 'u6') return { ...p, sheriff: false, isAlive: false }
          return p
        }),
        votingPhase: {
          subPhase: 'BADGE_HANDOVER',
          ...commonTiming,
          ...eliminated,
        } satisfies VotingState,
      }
    case 'BADGE_BURNED':
      // Badge destroyed — message shown; waiting for host to continue
      return {
        ...base,
        sheriff: 'u6',
        votingPhase: {
          subPhase: 'BADGE_HANDOVER',
          ...commonTiming,
          ...eliminated,
          badgeDestroyed: true,
        } satisfies VotingState,
      }
    case 'VOTING_NO_HISTORY':
      // myRole set (chip visible) but no vote history (history button hidden)
      return {
        ...base,
        myRole: 'SEER',
        voteHistory: [],
        votingPhase: {
          subPhase: 'VOTING',
          ...commonTiming,
          canVote: true,
          votedPlayerIds: [],
          votesSubmitted: 0,
          totalVoters: 8,
        } satisfies VotingState,
      }
    case 'VOTING_NO_DATA':
      // Neither myRole nor voteHistory — role-history row must be absent
      return {
        ...base,
        myRole: undefined,
        voteHistory: undefined,
        votingPhase: {
          subPhase: 'VOTING',
          ...commonTiming,
          canVote: true,
          votedPlayerIds: [],
          votesSubmitted: 0,
          totalVoters: 8,
        } satisfies VotingState,
      }
    case 'IDIOT_REVEAL':
      // You (u1) are the Idiot — revealed, alive but permanently lost voting right.
      // u1 received highest votes and triggered idiot reveal.
      return {
        ...base,
        myRole: 'IDIOT' as PlayerRole,
        players: base.players.map((p) => {
          if (p.userId === 'u1') return { ...p, canVote: false, idiotRevealed: true }
          return p
        }),
        votingPhase: {
          subPhase: 'VOTE_RESULT',
          ...commonTiming,
          canVote: false,
          votedPlayerIds: ['u2', 'u3', 'u4', 'u5', 'u6', 'u7', 'u8', 'u9'],
          votesSubmitted: 8,
          totalVoters: 8,
          tallyRevealed: true,
          idiotRevealedId: 'u1',
          idiotRevealedNickname: 'You',
          idiotRevealedSeatIndex: 1,
          tally: [
            {
              playerId: 'u1',
              nickname: 'You',
              seatIndex: 1,
              avatar: '⭐',
              votes: 5,
              voters: [
                { userId: 'u2', nickname: 'Alice', avatar: '😊', seatIndex: 2 } satisfies VoteVoter,
                { userId: 'u3', nickname: 'Bob', avatar: '🎭', seatIndex: 3 } satisfies VoteVoter,
                { userId: 'u4', nickname: 'Carol', avatar: '🌙', seatIndex: 4 } satisfies VoteVoter,
                { userId: 'u5', nickname: 'Dave', avatar: '🌸', seatIndex: 5 } satisfies VoteVoter,
                { userId: 'u6', nickname: 'Eve', avatar: '🦊', seatIndex: 6 } satisfies VoteVoter,
              ],
            },
            {
              playerId: 'u2',
              nickname: 'Alice',
              seatIndex: 2,
              avatar: '😊',
              votes: 2,
              voters: [
                { userId: 'u7', nickname: 'Frank', avatar: '🎸', seatIndex: 7 } satisfies VoteVoter,
                { userId: 'u8', nickname: 'Grace', avatar: '🌺', seatIndex: 8 } satisfies VoteVoter,
              ],
            },
            {
              playerId: 'u3',
              nickname: 'Bob',
              seatIndex: 3,
              avatar: '🎭',
              votes: 1,
              voters: [
                { userId: 'u9', nickname: 'Hank', avatar: '🐯', seatIndex: 9 } satisfies VoteVoter,
              ],
            },
          ],
        } satisfies VotingState,
      }
    case 'RE_VOTING':
      // Vote tied → second round open to all living candidates
      return {
        ...base,
        votingPhase: {
          subPhase: 'RE_VOTING',
          ...commonTiming,
          canVote: true,
          votedPlayerIds: [],
          votesSubmitted: 0,
          totalVoters: 8,
        } satisfies VotingState,
      }
  }
}

// ── Simulated STOMP events (pushed after a delay in mock mode) ────────────────
// These are the payloads that would normally come from the backend via WebSocket.

export const MOCK_STOMP_EVENTS = {
  // Simulate a vote event 5s into the game
  gameVoteEvent: {
    delayMs: 5000,
    topic: (gameId: string) => `/topic/game/${gameId}`,
    payload: {
      type: 'GAME_EVENT',
      payload: {
        type: 'VOTE_CAST',
        message: '🗳️ Alice voted for Frank.',
        timestamp: Date.now(),
      },
    },
  },
}

// ── Action Log ────────────────────────────────────────────────────────────────

export const MOCK_ACTION_LOG: ActionLogEntry[] = [
  {
    id: 0,
    eventType: 'SHERIFF_RESULT',
    message: JSON.stringify({
      dayNumber: 1,
      tally: [
        {
          userId: 'u2',
          nickname: 'Bob',
          seatIndex: 2,
          votes: 4,
          voters: [
            { userId: 'u1', nickname: 'You', seatIndex: 1 },
            { userId: 'u3', nickname: 'Charlie', seatIndex: 3 },
            { userId: 'u5', nickname: 'Eve', seatIndex: 5 },
            { userId: 'u6', nickname: 'Frank', seatIndex: 6 },
          ],
        },
        {
          userId: 'u4',
          nickname: 'Dave',
          seatIndex: 4,
          votes: 2,
          voters: [
            { userId: 'u2', nickname: 'Bob', seatIndex: 2 },
            { userId: 'u4', nickname: 'Dave', seatIndex: 4 },
          ],
        },
      ],
      winnerUserId: 'u2',
      winnerNickname: 'Bob',
      winnerSeatIndex: 2,
      abstainCount: 1,
      abstainVoters: [{ userId: 'u7', nickname: 'Grace', seatIndex: 7 }],
    }),
    targetUserId: 'u2',
    createdAt: '2023-12-31T23:59:00Z',
  },
  {
    id: 1,
    eventType: 'NIGHT_DEATH',
    message: JSON.stringify({ dayNumber: 1, userId: 'u3', nickname: 'Charlie', seatIndex: 3 }),
    targetUserId: 'u3',
    createdAt: '2024-01-01T00:00:00Z',
  },
  {
    id: 2,
    eventType: 'VOTE_RESULT',
    message: JSON.stringify({
      dayNumber: 1,
      tally: [
        {
          userId: 'u5',
          nickname: 'Eve',
          seatIndex: 5,
          votes: 3,
          voters: [
            { userId: 'u1', nickname: 'You', seatIndex: 1 },
            { userId: 'u2', nickname: 'Bob', seatIndex: 2 },
            { userId: 'u4', nickname: 'Dave', seatIndex: 4 },
          ],
        },
      ],
      eliminatedUserId: 'u5',
      eliminatedNickname: 'Eve',
      eliminatedSeatIndex: 5,
      abstainCount: 2,
      abstainVoters: [
        { userId: 'u6', nickname: 'Frank', seatIndex: 6 },
        { userId: 'u8', nickname: 'Henry', seatIndex: 8 },
      ],
    }),
    targetUserId: 'u5',
    createdAt: '2024-01-01T12:00:00Z',
  },
  // Day 2: a tie, then the PK re-vote — the drawer shows both rounds.
  {
    id: 3,
    eventType: 'VOTE_RESULT',
    message: JSON.stringify({
      dayNumber: 2,
      tally: [
        {
          userId: 'u4',
          nickname: 'Dave',
          seatIndex: 4,
          votes: 2,
          voters: [
            { userId: 'u1', nickname: 'You', seatIndex: 1 },
            { userId: 'u2', nickname: 'Bob', seatIndex: 2 },
          ],
        },
        {
          userId: 'u6',
          nickname: 'Frank',
          seatIndex: 6,
          votes: 2,
          voters: [
            { userId: 'u4', nickname: 'Dave', seatIndex: 4 },
            { userId: 'u7', nickname: 'Grace', seatIndex: 7 },
          ],
        },
      ],
      eliminatedUserId: null,
      eliminatedNickname: null,
      eliminatedSeatIndex: null,
      abstainCount: 0,
      abstainVoters: [],
      revote: true,
    }),
    targetUserId: null,
    createdAt: '2024-01-02T12:00:00Z',
  },
  {
    id: 4,
    eventType: 'VOTE_RESULT',
    message: JSON.stringify({
      dayNumber: 2,
      tally: [
        {
          userId: 'u6',
          nickname: 'Frank',
          seatIndex: 6,
          votes: 3,
          voters: [
            { userId: 'u1', nickname: 'You', seatIndex: 1 },
            { userId: 'u2', nickname: 'Bob', seatIndex: 2 },
            { userId: 'u7', nickname: 'Grace', seatIndex: 7 },
          ],
        },
      ],
      eliminatedUserId: 'u6',
      eliminatedNickname: 'Frank',
      eliminatedSeatIndex: 6,
      abstainCount: 0,
      abstainVoters: [],
    }),
    targetUserId: 'u6',
    createdAt: '2024-01-02T12:05:00Z',
  },
]

// ── Wallet / Perks / Payments (account page) ──────────────────────────────────

export const MOCK_WALLET: Wallet = {
  balance: 250,
  recent: [
    {
      type: 'REFUND',
      amount: 30,
      balanceAfter: 250,
      note: 'NIGHT1_IMMUNITY',
      createdAt: '2026-06-10T21:30:00',
    },
    {
      type: 'PERK_SPEND',
      amount: -30,
      balanceAfter: 220,
      note: 'NIGHT1_IMMUNITY',
      createdAt: '2026-06-10T20:00:00',
    },
    {
      type: 'GAME_REWARD',
      amount: 20,
      balanceAfter: 250,
      note: null,
      createdAt: '2026-06-09T22:15:00',
    },
    {
      type: 'PURCHASE',
      amount: 100,
      balanceAfter: 230,
      note: 'starter',
      createdAt: '2026-06-08T18:00:00',
    },
  ],
}

// Covers every status the account page shows, so the account e2e spec can assert each badge.
export const MOCK_MY_PERKS: MyPerkActivation[] = [
  {
    perkCode: 'NIGHT1_IMMUNITY',
    perkName: '首夜免死',
    status: 'ACTIVE',
    pricePaid: 50,
    roomId: 1,
    gameId: 101,
    createdAt: '2026-06-10T20:00:00',
    settledAt: null,
  },
  {
    perkCode: 'NIGHT1_KNIFE_IMMUNITY',
    perkName: '首夜免刀',
    status: 'CONSUMED',
    pricePaid: 30,
    roomId: 2,
    gameId: 99,
    createdAt: '2026-06-09T20:00:00',
    settledAt: '2026-06-09T22:00:00',
  },
  {
    perkCode: 'NIGHT1_POISON_IMMUNITY',
    perkName: '首夜免毒',
    status: 'RETURNED',
    pricePaid: 20,
    roomId: 3,
    gameId: 98,
    createdAt: '2026-06-08T20:00:00',
    settledAt: '2026-06-08T22:00:00',
  },
  {
    perkCode: 'NIGHT1_POISON_IMMUNITY',
    perkName: '首夜免毒',
    status: 'OWNED',
    pricePaid: 0,
    roomId: null,
    gameId: null,
    createdAt: '2026-06-08T22:00:00',
    settledAt: null,
  },
  {
    perkCode: 'ROLE_PICK_WOLF',
    perkName: '点将卡·狼人',
    status: 'REFUNDED',
    pricePaid: 30,
    roomId: 4,
    gameId: 97,
    createdAt: '2026-06-07T20:00:00',
    settledAt: '2026-06-07T22:30:00',
  },
]

// GET /perks: the room catalog, strongest first-night card first, 本局VIP last (V52 / V55 descriptions).
export const MOCK_PERK_CATALOG: Perk[] = [
  {
    perkCode: 'NIGHT1_IMMUNITY',
    name: '首夜免死',
    description: '第一夜狼人的刀和女巫的毒都杀不死你（与被救无法区分）。没用上的道具留到下一局。',
    priceCredits: 50,
  },
  {
    perkCode: 'NIGHT1_KNIFE_IMMUNITY',
    name: '首夜免刀',
    description: '第一夜狼人的刀杀不死你（与被救无法区分）。没用上的道具留到下一局。',
    priceCredits: 30,
  },
  {
    perkCode: 'NIGHT1_POISON_IMMUNITY',
    name: '首夜免毒',
    description: '第一夜女巫的毒杀不死你。没用上的道具留到下一局。',
    priceCredits: 20,
  },
  {
    perkCode: 'NIGHT1_CHECK_IMMUNITY',
    name: '首夜免查',
    description:
      '第一夜预言家查验你时，只会看到"无法查验"。拿到狼人也有效。通灵师、石像鬼的查验和机械狼的学习不受影响。没用上的道具留到下一局。',
    priceCredits: 20,
  },
  {
    perkCode: 'VOTE_INSIGHT',
    name: '本局VIP',
    description: '这一局成为VIP：对局倾向 ＋ 超长发言时长。',
    priceCredits: 150,
  },
]

// Newest-first, mirroring one page of the real endpoint (PaymentService.listOrders).
// Active production packs only (V19 + V42: the 1.99 starter pack is retired; V46 halves the credits).
export const MOCK_PRODUCTS: CreditProduct[] = [
  {
    productKey: 'value',
    name: '超值包',
    credits: 150,
    bonusCredits: 15,
    priceCents: 499,
    currency: 'aud',
  },
  {
    productKey: 'big',
    name: '豪华包',
    credits: 350,
    bonusCredits: 50,
    priceCents: 999,
    currency: 'aud',
  },
]

export const MOCK_PAYMENT_ORDERS: PaymentOrderSummary[] = [
  {
    orderNo: 'WW20260610001',
    productKey: 'big',
    productName: '豪华包',
    credits: 800,
    amountCents: 999,
    currency: 'aud',
    status: 'COMPLETED',
    receiptUrl: 'https://pay.stripe.com/receipts/mock',
    refund: { eligible: true },
    createdAt: '2026-06-10T19:55:00',
  },
]

// ── Game review (上帝视角复盘) ─────────────────────────────────────────────────

// A 12-player 狼王守卫 + 白痴 game that shows every review line: guard / witch
// save, poison, seer checks, sheriff vote, tie → PK, night-killed sheriff's
// badge handover, idiot reveal, the hunter → 黑狼王 chain shot and a 自爆.
const RP = (seatIndex: number, nickname: string, role: PlayerRole): ReviewPlayer => ({
  userId: `u${seatIndex}`,
  nickname,
  seatIndex,
  role,
})
const R1 = RP(1, 'Alice', 'WEREWOLF')
const R2 = RP(2, 'Bob', 'SEER')
const R3 = RP(3, 'Cat', 'VILLAGER')
const R4 = RP(4, 'Dan', 'BLACK_WOLF_KING')
const R5 = RP(5, 'Eve', 'WITCH')
const R6 = RP(6, 'Fay', 'VILLAGER')
const R7 = RP(7, 'Gus', 'GUARD')
const R8 = RP(8, 'Hal', 'HUNTER')
const R9 = RP(9, 'Ivy', 'WEREWOLF')
const R10 = RP(10, 'Jay', 'VILLAGER')
const R11 = RP(11, 'Kim', 'WEREWOLF')
const R12 = RP(12, 'Lia', 'IDIOT')

export const MOCK_GAME_REVIEW: GameReview = {
  winner: 'VILLAGER',
  rolePicks: [],
  players: [R1, R2, R3, R4, R5, R6, R7, R8, R9, R10, R11, R12],
  // 好人胜: every surviving villager-side player takes the win bonus, and each losing
  // wolf 4 per day they lasted — Ivy exiled day 1, Kim poisoned night 2.
  rewards: [
    { player: R1, amount: 12 },
    { player: R2, amount: 20 },
    { player: R3, amount: 20 },
    { player: R4, amount: 12 },
    { player: R5, amount: 20 },
    { player: R6, amount: 20 },
    { player: R7, amount: 20 },
    { player: R8, amount: 20 },
    { player: R9, amount: 4 },
    { player: R10, amount: 20 },
    { player: R11, amount: 8 },
    { player: R12, amount: 20 },
  ],
  rounds: [
    {
      day: 1,
      night: {
        wolf: { actors: [R1, R4, R9, R11], action: 'KILL', target: R3 },
        seer: { actor: R2, dead: false, target: R9, isWerewolf: true },
        witch: { actor: R5, dead: false, antidote: R3, poison: null },
        guard: { actor: R7, dead: false, target: R2 },
        mech: null,
        medium: null,
        gravekeeper: null,
        gargoyle: null,
        wolfBeauty: null,
        dawn: { deaths: [], saved: { player: R3, by: 'ANTIDOTE' } },
      },
      events: [
        {
          type: 'VOTE',
          kind: 'SHERIFF',
          round: 1,
          tally: [
            { target: R2, votes: 6, voters: [R3, R5, R6, R7, R8, R10] },
            { target: R9, votes: 3, voters: [R1, R4, R11] },
          ],
          abstain: [R12],
          result: R2,
          appointed: false,
          wolfPlay: null,
        },
        {
          type: 'VOTE',
          kind: 'EXILE',
          round: 1,
          tally: [
            { target: R9, votes: 4, voters: [R5, R6, R7, R10] },
            { target: R3, votes: 4, voters: [R1, R4, R11, R12] },
          ],
          abstain: [R2, R3, R8, R9],
          result: null,
          appointed: false,
          wolfPlay: 'PUSH',
        },
        {
          type: 'VOTE',
          kind: 'EXILE',
          round: 2,
          tally: [
            { target: R9, votes: 6.5, voters: [R2, R5, R6, R7, R8, R10] },
            { target: R3, votes: 4, voters: [R1, R4, R11, R12] },
          ],
          abstain: [],
          result: R9,
          appointed: false,
          wolfPlay: 'PUSH',
        },
      ],
    },
    {
      day: 2,
      night: {
        wolf: { actors: [R1, R4, R11], action: 'KILL', target: R2 },
        seer: { actor: R2, dead: false, target: R12, isWerewolf: false },
        witch: { actor: R5, dead: false, antidote: null, poison: R11 },
        guard: { actor: R7, dead: false, target: R8 },
        mech: null,
        medium: null,
        gravekeeper: null,
        gargoyle: null,
        wolfBeauty: null,
        dawn: {
          deaths: [
            { player: R2, cause: 'WOLF' },
            { player: R11, cause: 'POISON' },
          ],
          saved: null,
        },
      },
      events: [
        { type: 'BADGE_HANDOVER', from: R2, to: R7 },
        {
          type: 'VOTE',
          kind: 'EXILE',
          round: 1,
          tally: [
            { target: R12, votes: 5, voters: [R1, R3, R4, R6, R10] },
            { target: R1, votes: 2.5, voters: [R7, R8] },
          ],
          abstain: [R5, R12],
          result: R12,
          appointed: false,
          wolfPlay: 'PUSH',
        },
        { type: 'IDIOT_REVEAL', player: R12 },
      ],
    },
    {
      day: 3,
      night: {
        wolf: { actors: [R1, R4], action: 'KILL', target: R8 },
        seer: { actor: R2, dead: true, target: null, isWerewolf: false },
        witch: { actor: R5, dead: false, antidote: null, poison: null },
        guard: { actor: R7, dead: false, target: R10 },
        mech: null,
        medium: null,
        gravekeeper: null,
        gargoyle: null,
        wolfBeauty: null,
        dawn: { deaths: [{ player: R8, cause: 'WOLF' }], saved: null },
      },
      events: [
        { type: 'HUNTER_SHOT', hunter: R8, target: R4 },
        { type: 'HUNTER_SHOT', hunter: R4, target: R6 },
        { type: 'SELF_DESTRUCT', player: R1, taken: null },
      ],
    },
  ],
}

// ── Player review (玩家视角复盘) ───────────────────────────────────────────────

// The same 12-player game as MOCK_GAME_REVIEW, seen from seat 2 (Bob, 预言家):
// his own checks, dawns that name the dead without the cause, and a replay that
// stops at the night-2 dawn he died in — day 2 was never his to hear.
const PS = (
  seatIndex: number,
  nickname: string,
  role: PlayerRole | null = null,
  camp: KnownCamp | null = null,
): PlayerSeat => ({ userId: `u${seatIndex}`, nickname, seatIndex, role, camp })
const P1 = PS(1, 'Alice')
const P2 = PS(2, 'Bob', 'SEER')
const P3 = PS(3, 'Cat')
const P4 = PS(4, 'Dan')
const P5 = PS(5, 'Eve')
const P6 = PS(6, 'Fay')
const P7 = PS(7, 'Gus')
const P8 = PS(8, 'Hal')
const P9 = PS(9, 'Ivy', null, 'WOLF')
const P10 = PS(10, 'Jay')
const P11 = PS(11, 'Kim')
const P12 = PS(12, 'Lia', null, 'GOOD')

export const MOCK_PLAYER_REVIEW: PlayerReview = {
  winner: 'VILLAGER',
  me: P2,
  // Bob won with the village, wore the badge, and his day-1 PK vote found a wolf.
  reward: {
    total: 28,
    items: [
      { reason: 'WIN', amount: 20, count: null, each: null, days: null, perDay: null },
      { reason: 'SHERIFF', amount: 5, count: 1, each: 5, days: null, perDay: null },
      { reason: 'WOLF_VOTE', amount: 3, count: 1, each: 3, days: null, perDay: null },
    ],
  },
  seats: [P1, P2, P3, P4, P5, P6, P7, P8, P9, P10, P11, P12],
  rounds: [
    {
      day: 1,
      night: {
        action: { type: 'SEER', target: P9, isWerewolf: true },
        // A quiet night: the witch made the save, and Bob was never told of the attack.
        dawn: { deaths: [], saved: null },
      },
      events: [
        {
          type: 'VOTE',
          kind: 'SHERIFF',
          round: 1,
          tally: [
            { target: P2, votes: 6, voters: [P3, P5, P6, P7, P8, P10] },
            { target: P9, votes: 3, voters: [P1, P4, P11] },
          ],
          abstain: [P12],
          result: P2,
          appointed: false,
          points: 5,
        },
        {
          type: 'VOTE',
          kind: 'EXILE',
          round: 1,
          tally: [
            { target: P9, votes: 4, voters: [P5, P6, P7, P10] },
            { target: P3, votes: 4, voters: [P1, P4, P11, P12] },
          ],
          abstain: [P2, P3, P8, P9],
          result: null,
          appointed: false,
          points: null,
        },
        {
          type: 'VOTE',
          kind: 'EXILE',
          round: 2,
          tally: [
            { target: P9, votes: 6.5, voters: [P2, P5, P6, P7, P8, P10] },
            { target: P3, votes: 4, voters: [P1, P4, P11, P12] },
          ],
          abstain: [],
          result: P9,
          appointed: false,
          points: 3,
        },
      ],
    },
    {
      day: 2,
      night: {
        action: { type: 'SEER', target: P12, isWerewolf: false },
        dawn: { deaths: [P2, P11], saved: null },
      },
      // Bob died at this dawn, so day 2's badge handover, vote and idiot reveal are absent.
      events: [],
    },
  ],
  diedOnDay: 2,
}

// ── Scoring table (积分规则) ───────────────────────────────────────────────────

// Mirrors RewardBreakdown.catalog at its configured defaults. A penalty would be
// one more entry here with a negative amount.
export const MOCK_REWARD_RULES: RewardRule[] = [
  {
    reason: 'WIN',
    group: 'BASE',
    label: '胜利方奖励',
    detail: '本局获胜的阵营',
    amount: 20,
    unit: null,
  },
  {
    reason: 'PARTICIPATION',
    group: 'BASE',
    label: '参与奖励',
    detail: '失利的好人阵营',
    amount: 5,
    unit: null,
  },
  {
    reason: 'WOLF_SURVIVAL',
    group: 'BASE',
    label: '狼人存活',
    detail: '狼人失利时，活到第几天就算几天',
    amount: 4,
    unit: '天',
  },
  {
    reason: 'SHERIFF',
    group: 'BONUS',
    label: '当选／持有警徽',
    detail: '当选警长，或之后接过警徽',
    amount: 5,
    unit: null,
  },
  {
    reason: 'WOLF_VOTE',
    group: 'BONUS',
    label: '投出狼人',
    detail: '白天投票投中狼人，每天最多一次',
    amount: 3,
    unit: '次',
  },
]

// Public numbers for /help, at production values (perks table + application.yml).
export const MOCK_HELP_FACTS: HelpFacts = {
  perks: [
    { perkCode: 'NIGHT1_IMMUNITY', name: '首夜免死', priceCredits: 50 },
    { perkCode: 'NIGHT1_KNIFE_IMMUNITY', name: '首夜免刀', priceCredits: 30 },
    { perkCode: 'NIGHT1_POISON_IMMUNITY', name: '首夜免毒', priceCredits: 20 },
    { perkCode: 'ROLE_PICK_VILLAGER', name: '点将卡·村民', priceCredits: 10 },
    { perkCode: 'ROLE_PICK_GOD', name: '点将卡·神', priceCredits: 25 },
    { perkCode: 'ROLE_PICK_WOLF', name: '点将卡·狼人', priceCredits: 30 },
    { perkCode: 'ROLE_PICK_MIXED_BLOOD', name: '点将卡·混血儿', priceCredits: 30 },
    { perkCode: 'VOTE_INSIGHT', name: '本局VIP', priceCredits: 150 },
  ],
  rewards: MOCK_REWARD_RULES,
  refund: { days: 14, windowDays: 30, maxPerWindow: 1 },
}

export const MOCK_USER_STATS: UserStats = {
  games: 37,
  wins: 22,
  losses: 15,
  winRate: 59,
  wolf: { wins: 9, losses: 5 },
  good: { wins: 13, losses: 10 },
  recent: 'WWLWLLWWWLWLWWLLWLWW'.split('') as ('W' | 'L')[],
  percentile: 72,
  gamesToRank: 0,
  score: 486,
}

// ── 混血兒 reviews: the same games, with seat 3 (Cat) as the 混血兒 and Alice (a wolf) as 榜樣 ──
const MB = RP(3, 'Cat', 'MIXED_BLOOD')
export const MOCK_GAME_REVIEW_MIXED_BLOOD: GameReview = {
  ...MOCK_GAME_REVIEW,
  players: MOCK_GAME_REVIEW.players.map((p) => (p.seatIndex === 3 ? MB : p)),
  // Cat lost with the wolves: 4 per day lasted (to day 3), like Alice, not the win bonus.
  rewards: MOCK_GAME_REVIEW.rewards.map((r) =>
    r.player.seatIndex === 3 ? { player: MB, amount: 12 } : r,
  ),
  rounds: MOCK_GAME_REVIEW.rounds.map((r, i) =>
    i === 0 && r.night ? { ...r, night: { ...r.night, mixedBlood: { actor: MB, target: R1 } } } : r,
  ),
  mixedBloodResult: { player: MB, wolfSide: true, won: false },
}
export const MOCK_PLAYER_REVIEW_MIXED_BLOOD: PlayerReview = {
  ...MOCK_PLAYER_REVIEW,
  me: PS(3, 'Cat', 'MIXED_BLOOD'),
  rounds: MOCK_PLAYER_REVIEW.rounds.map((r, i) =>
    i === 0 && r.night
      ? {
          ...r,
          night: {
            ...r.night,
            action: { type: 'MIXED_BLOOD', target: PS(1, 'Alice', 'WEREWOLF') },
          },
          // Bob's badge and wolf-vote points are not Cat's.
          events: r.events.map((e) => (e.type === 'VOTE' ? { ...e, points: null } : e)),
        }
      : r,
  ),
  mixedBlood: { wolfSide: true, won: false },
  // Lost with the wolves and died on day 2: survival pay only, no win bonus.
  reward: {
    total: 8,
    items: [{ reason: 'WOLF_SURVIVAL', amount: 8, count: null, each: null, days: 2, perDay: 4 }],
  },
}
