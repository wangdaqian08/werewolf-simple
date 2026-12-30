// ── User ──────────────────────────────────────────────────────────────────────

export interface User {
  userId: string
  nickname: string
  avatarUrl?: string | null
}

export interface LoginResponse {
  token: string
  user: User
}

export interface ProvidersResponse {
  google: GoogleProvider | null
  wechat: WeChatProvider | null
  guest: boolean
}

export interface GoogleProvider {
  clientId: string
}

export interface WeChatProvider {
  appId: string
}

export type OAuthProvider = 'google' | 'wechat'

// ── Wallet / Credits ──────────────────────────────────────────────────────────

export type CreditTxType =
  | 'PURCHASE'
  | 'GAME_REWARD'
  | 'PERK_SPEND'
  | 'REFUND'
  | 'ADMIN_GRANT'
  | 'PURCHASE_REVERSAL'
  | 'DISPUTE_REVERSAL'
  | 'PURCHASE_REINSTATED'

/** A player as the admin grant page lists them (GET /api/admin/players). */
export interface AdminPlayer {
  userId: string
  nickname: string
  balance: number
}

/** Error codes POST /api/admin/grant answers with (body `code`). */
export type AdminErrorCode =
  | 'NOT_ADMIN'
  | 'PIN_NOT_CONFIGURED'
  | 'WRONG_PIN'
  | 'PIN_LOCKED'
  | 'INVALID_AMOUNT'
  | 'PLAYER_NOT_FOUND'

export interface CreditTransaction {
  type: CreditTxType
  amount: number // signed: positive = credit, negative = debit
  balanceAfter: number
  note?: string | null
  /** Set on rows linked to a top-up order (purchase, reversal, reinstatement). */
  orderNo?: string | null
  createdAt: string
}

export interface UserStats {
  games: number
  wins: number
  losses: number
  winRate: number
  wolf: { wins: number; losses: number }
  good: { wins: number; losses: number }
  recent: ('W' | 'L')[]
  percentile: number | null
  gamesToRank: number
  /** 战绩分: earned by play only — never bought, never spent. */
  score: number
}

export interface LeaderboardEntry {
  rank: number
  nickname: string
  score: number
  me: boolean
}

/** Top three by 戰績分; `me` is the viewer's own row, null while they have no score. */
export interface Leaderboard {
  top: LeaderboardEntry[]
  me: LeaderboardEntry | null
}

export interface Wallet {
  balance: number
  recent: CreditTransaction[]
}

/** Per-player credit reward granted at game end (GameState.settlement). */
export interface SettlementReward {
  userId: string
  nickname: string
  seatIndex: number
  amount: number
}

/** A 单局任务 code; names live in i18n task.name.<code>. */
export type TaskCode =
  | 'SURVIVE_TO_DAY3'
  | 'HOLD_BADGE'
  | 'VOTE_WOLF_TWICE'
  | 'VILLAGER_SURVIVE_WIN'
  | 'SEER_FIND_TWO_WOLVES'
  | 'WITCH_POISON_WOLF'
  | 'WITCH_SAVE_GOOD'
  | 'GUARD_BLOCK_KILL'
  | 'WOLF_NEVER_EXILED'
  | 'WOLF_WIN_ALIVE'
  | 'WOLF_FIRST_NIGHT_GOD'
  | 'SEER_WOLF_EVERY_NIGHT'
  | 'NEVER_VOTE_GOOD'
  | 'HUNTER_SHOOT_WOLF'
  | 'KNIGHT_DUEL_WOLF'
  | 'MEDIUM_FIND_WOLF'
  | 'WWK_TAKE_GOD'
  | 'BWK_SHOOT_GOD'
  | 'GARGOYLE_FIND_TWO_GODS'
  | 'IDIOT_REVEAL_WIN'
  | 'WOLF_BEAUTY_LINK_GOD'

/**
 * The viewer's own task: [done] and [earned] are null until the game is settled.
 * [score] is per night when [perNight]; [earned] is what the task actually paid.
 */
export interface MyTask {
  code: TaskCode
  score: number
  perNight?: boolean
  done: boolean | null
  earned?: number | null
}

export interface GameSettlement {
  rewards: SettlementReward[]
  myEarned?: number | null
  /** 戰績分 this game: the coin reward plus a done task's score. */
  myScore?: number | null
  myBalance?: number | null
}

// ── Perks ─────────────────────────────────────────────────────────────────────

export interface Perk {
  perkCode: string
  name: string
  description: string
  priceCredits: number
}

/** 点将卡 — pre-ready camp pick (private to the caller). */
export type RolePickChoice = 'NONE' | 'WOLF' | 'GOD' | 'VILLAGER' | 'MIXED_BLOOD'
export type PaidRolePick = Exclude<RolePickChoice, 'NONE'>
export interface RolePickView {
  choice: RolePickChoice | null
  frozenCredits: number
  prices: Partial<Record<PaidRolePick, number>>
  seats: Record<PaidRolePick, number>
}

/** My cards (GET /api/perks/inventory): unused cards per kind, and the kinds chosen for this room. */
export interface PerkInventory {
  owned: Record<string, number>
  chosen: string[]
}

/** OWNED = unused card; RETURNED = the game did not use it, so it came back. */
export type PerkActivationStatus = 'OWNED' | 'ACTIVE' | 'CONSUMED' | 'RETURNED' | 'REFUNDED'

/** One of the caller's own perk activations (GET /api/perks/my). */
export interface MyPerkActivation {
  perkCode: string
  perkName: string
  status: PerkActivationStatus
  pricePaid: number
  roomId?: number | null
  gameId?: number | null
  createdAt: string
  settledAt?: string | null
}

/** One of the caller's own payment orders (GET /api/payment/orders). */
export interface PaymentOrderSummary {
  orderNo: string
  productKey: string
  productName: string
  credits: number
  amountCents: number
  currency: string
  status: 'CREATED' | 'COMPLETED' | 'EXPIRED' | 'FAILED' | 'REFUNDED' | 'DISPUTED' | 'DISPUTE_LOST'
  receiptUrl?: string | null
  createdAt: string
  /** Present while the order is inside the self-refund window or its refund is in progress. */
  refund?: { eligible: boolean; reason?: 'SPENT' | 'IN_ROOM' | 'LIMIT' | 'PENDING' | null }
}

/** One page of GET /api/payment/orders, newest first. */
export interface PaymentOrderPage {
  orders: PaymentOrderSummary[]
  hasMore: boolean
}

// ── Room ──────────────────────────────────────────────────────────────────────

export type PlayerStatus = 'NOT_READY' | 'READY'
export type RoomStatus = 'WAITING' | 'STARTING' | 'IN_GAME'

export interface RoomPlayer {
  userId: string
  nickname: string
  seatIndex: number | null // null = player joined but hasn't picked a number yet
  status: PlayerStatus
  isHost: boolean
  avatar?: string // emoji shown in the waiting room grid
}

export type WinConditionMode = 'CLASSIC' | 'HARD_MODE'

export interface RoomConfig {
  totalPlayers: number
  wolfCount?: number
  roles: string[]
  hasSheriff?: boolean
  winCondition?: WinConditionMode
  bgmTrack?: string | null
  witchSelfSaveAllowed?: boolean
  /** Whether players may buy and use perk cards in this room (host fairness toggle). */
  perksAllowed?: boolean
  /** Whether the wolves may choose 空刀 (no kill) at night. Default false. */
  noKillAllowed?: boolean
  /** Whether the guard may choose 空守 (no protect) at night. Default false. */
  guardSkipAllowed?: boolean
  /** Sheriff speaking order: shuffled, or drawn by the host. Default RANDOM. */
  sheriffSpeechOrder?: 'RANDOM' | 'HOST_DRAW'
}

/**
 * Room code + game config surfaced on game state for the in-game info modal.
 * Backend: GameService.getGameState "gameSettings" — present only when the
 * requesting user is a player in the game.
 */
export interface GameSettings {
  roomCode: string
  totalPlayers: number
  wolfCount: number
  /** Full per-seat role multiset, PlayerRole names (e.g. ["WEREWOLF","WEREWOLF","SEER",...]). */
  roles: string[]
  hasSheriff: boolean
  witchSelfSaveAllowed: boolean
  noKillAllowed: boolean
  guardSkipAllowed: boolean
  winCondition: WinConditionMode
}

export interface Room {
  roomId: string
  roomCode: string
  hostId: string
  status: RoomStatus
  players: RoomPlayer[]
  config: RoomConfig
  activeGameId?: number
}

export interface CreateRoomRequest {
  config: RoomConfig
  /**
   * Optional per-room nickname override. When present, used as the host's
   * display name in this room only — does NOT change the User row's
   * nickname (which is auto-refreshed on every OAuth login).
   */
  nickname?: string
}

export interface JoinRoomRequest {
  roomCode: string
  /** Same semantics as CreateRoomRequest.nickname — guest's display name. */
  nickname?: string
}

// ── Audio ───────────────────────────────────────────────────────────────────────

export interface AudioSequence {
  id: string
  phase: GamePhase
  subPhase: string | null
  audioFiles: string[]
  priority: number
  timestamp: number
}

// ── Role history (role card "历史记录") ──────────────────────────────────────
// Backend: RoleHistoryBuilder via GameService.getGameState "roleHistory".
// Present only for the requesting player, while alive, for roles with night tools.

export interface RoleHistoryPlayer {
  userId: string
  nickname: string
  seatIndex: number
}

export interface RoleHistoryEntry {
  round: number
  action:
    | 'CHECK'
    | 'GUARD'
    | 'KILL'
    | 'ATTACKED'
    | 'ANTIDOTE'
    | 'POISON'
    | 'LEARN'
    | 'PROTECT'
    | 'GRAVE'
    | 'CHARM'
    | 'MENTOR'
  /** null = 空守 (guard) / 空刀 (wolf KILL, WITCH attacked) */
  target: RoleHistoryPlayer | null
  /** SEER, the mechanical wolf's learned alignment check, and GRAVE (the exiled player's camp); null = SEER night-1 check blocked by 首夜免查 */
  isWerewolf?: boolean | null
  /** MEDIUM / GARGOYLE / mechanical-wolf role check: the role told; LEARN: the role learned */
  role?: PlayerRole | null
}

export interface RoleHistory {
  role:
    | 'WITCH'
    | 'SEER'
    | 'GUARD'
    | 'WOLF'
    | 'MEDIUM'
    | 'MECHANICAL_WOLF'
    | 'GRAVEKEEPER'
    | 'GARGOYLE'
    | 'WOLF_BEAUTY'
    | 'MIXED_BLOOD'
  entries: RoleHistoryEntry[]
}
// ── Game review (上帝视角复盘) ────────────────────────────────────────────────

export interface ReviewPlayer {
  userId: string
  nickname: string
  seatIndex: number
  role: PlayerRole
}

export interface ReviewNight {
  wolf: {
    actors: ReviewPlayer[]
    action: 'KILL' | 'SKIP' | 'SELF_KILL'
    target: ReviewPlayer | null
  }
  /** seer / mech / medium / gravekeeper / gargoyle / wolfBeauty / witch / guard: null when the role is not in the game */
  seer: {
    actor: ReviewPlayer
    dead: boolean
    target: ReviewPlayer | null
    /** null with a target = the check was blocked by 首夜免查 */
    isWerewolf: boolean | null
  } | null
  mech: {
    actor: ReviewPlayer
    dead: boolean
    /** the player whose skill was learned this night, and that player's role */
    learned: ReviewPlayer | null
    learnedRole: PlayerRole | null
    check: ReviewPlayer | null
    poison: ReviewPlayer | null
    protect: ReviewPlayer | null
    /** what the check told it: a role under the learned role check, wolf-or-not under the alignment check */
    checkRole: PlayerRole | null
    checkIsWerewolf: boolean | null
  } | null
  medium: {
    actor: ReviewPlayer
    dead: boolean
    target: ReviewPlayer | null
    role: PlayerRole | null
  } | null
  /** exiled: the player voted out the day before, null when there was none (always on night 1) */
  gravekeeper: {
    actor: ReviewPlayer
    dead: boolean
    exiled: ReviewPlayer | null
    result: GravekeeperResult | null
  } | null
  /** target: the player checked (null = skipped); role: the exact role it was told */
  gargoyle: {
    actor: ReviewPlayer
    dead: boolean
    target: ReviewPlayer | null
    role: PlayerRole | null
  } | null
  /** target: the player charmed; null = no charm (night 1, a skip, or dead) */
  wolfBeauty: { actor: ReviewPlayer; dead: boolean; target: ReviewPlayer | null } | null
  /** night 1 only; target null = it never picked */
  mixedBlood?: { actor: ReviewPlayer; target: ReviewPlayer | null } | null
  witch: {
    actor: ReviewPlayer
    dead: boolean
    antidote: ReviewPlayer | null
    poison: ReviewPlayer | null
  } | null
  guard: { actor: ReviewPlayer; dead: boolean; target: ReviewPlayer | null } | null
  dawn: {
    /** CHARM = 殉情: taken along by the 狼美人 */
    deaths: { player: ReviewPlayer; cause: 'WOLF' | 'POISON' | 'BOTH_SAVES' | 'CHARM' }[]
    saved: { player: ReviewPlayer; by: 'GUARD' | 'ANTIDOTE' | 'PERK' } | null
    poisonSaved?: { player: ReviewPlayer; by: 'PERK' } | null
  }
}

export interface ReviewVote {
  type: 'VOTE'
  kind: 'SHERIFF' | 'EXILE'
  /** 2 = PK re-vote */
  round: number
  tally: { target: ReviewPlayer; votes: number; voters: ReviewPlayer[] }[]
  abstain: ReviewPlayer[]
  /** exiled player / elected sheriff; null = tie or no sheriff */
  result: ReviewPlayer | null
  /** sheriff only: the host picked the sheriff after a tie or a vote nobody won */
  appointed: boolean
  /** PUSH = 冲票, BUS = 倒钩 */
  wolfPlay: 'PUSH' | 'BUS' | null
}

export type ReviewDayEvent =
  | ReviewVote
  | { type: 'HUNTER_SHOT'; hunter: ReviewPlayer; target: ReviewPlayer }
  | { type: 'SELF_DESTRUCT'; player: ReviewPlayer; taken: ReviewPlayer | null }
  | { type: 'KNIGHT_DUEL'; knight: ReviewPlayer; target: ReviewPlayer; targetIsWolf: boolean }
  | { type: 'IDIOT_REVEAL'; player: ReviewPlayer }
  | { type: 'DECLARED_OUT'; player: ReviewPlayer }
  /** to = null: the badge was destroyed */
  | { type: 'BADGE_HANDOVER'; from: ReviewPlayer; to: ReviewPlayer | null }
  /** a day 殉情; a night one is a CHARM death at dawn instead */
  | { type: 'CHARM_DEATH'; beauty: ReviewPlayer; victim: ReviewPlayer }

export interface ReviewRound {
  day: number
  night: ReviewNight | null
  events: ReviewDayEvent[]
}

/** Credits a player earned from this game, read back from the ledger. */
export interface ReviewReward {
  player: ReviewPlayer
  amount: number
}

/** A 点将卡 bought for this game; [tookEffect] false = the deal did not give the player the camp. */
export interface ReviewRolePick {
  player: ReviewPlayer
  choice: 'WOLF' | 'GOD' | 'VILLAGER' | 'MIXED_BLOOD'
  tookEffect: boolean
}

export interface GameReview {
  winner: 'WEREWOLF' | 'VILLAGER' | null
  players: ReviewPlayer[]
  rounds: ReviewRound[]
  /** Empty when the game was never settled. */
  rewards: ReviewReward[]
  rolePicks: ReviewRolePick[]
  /** Every seat's task, by seat; seats dealt none are absent. */
  tasks?: ReviewTask[]
  /** The 混血兒's camp and result; null when the game had none. */
  mixedBloodResult?: { player: ReviewPlayer; wolfSide: boolean; won: boolean | null } | null
}

/** One seat's task in a review; [done] is null when the game was never settled. */
export interface ReviewTask {
  player: ReviewPlayer
  task: TaskCode
  score: number
  done: boolean | null
  perNight?: boolean
  earned?: number | null
}

// ── Player review (玩家视角复盘) ───────────────────────────────────────────────

/** WOLF covers every wolf-camp role: a seer check cannot tell them apart. */
export type KnownCamp = 'WOLF' | 'GOOD'

/**
 * One seat as the viewer came to know it. `role` is the exact role, set only where
 * they knew it; `camp` is the side alone, which is what a seer check gives. Both
 * null means the seat stayed a mystery to them.
 */
export interface PlayerSeat {
  userId: string
  nickname: string
  seatIndex: number
  role: PlayerRole | null
  camp: KnownCamp | null
}

/** The viewer's own night turn — only the variant matching their role is ever sent. */
export type MyNightAction =
  | { type: 'WOLF'; teammates: PlayerSeat[]; target: PlayerSeat | null; selfKill: boolean }
  /** the pack's turn as WOLF, plus its own charm (null = none) */
  | {
      type: 'WOLF_BEAUTY'
      teammates: PlayerSeat[]
      target: PlayerSeat | null
      selfKill: boolean
      charm: PlayerSeat | null
    }
  | { type: 'MIXED_BLOOD'; target: PlayerSeat | null }
  | { type: 'SEER'; target: PlayerSeat | null; isWerewolf: boolean | null }
  | {
      type: 'WITCH'
      attacked: PlayerSeat | null
      antidote: PlayerSeat | null
      poison: PlayerSeat | null
      poisonBlocked?: boolean
    }
  | { type: 'GUARD'; target: PlayerSeat | null }
  | { type: 'MEDIUM'; target: PlayerSeat | null; role: PlayerRole | null }
  | { type: 'GRAVEKEEPER'; exiled: PlayerSeat | null; result: GravekeeperResult | null }
  /** kill is set only on nights it was the lone wolf (G8) */
  | {
      type: 'GARGOYLE'
      target: PlayerSeat | null
      role: PlayerRole | null
      kill: PlayerSeat | null
    }
  /** checkRole is set only for a learned role check; an alignment check is read off check.camp */
  | {
      type: 'MECHANICAL_WOLF'
      learned: PlayerSeat | null
      learnedRole: PlayerRole | null
      check: PlayerSeat | null
      checkRole: PlayerRole | null
      poison: PlayerSeat | null
      protect: PlayerSeat | null
      kill: PlayerSeat | null
    }

export interface PlayerNight {
  /** null for the roles that sleep through the night */
  action: MyNightAction | null
  dawn: {
    /** who died — never why: a death is announced, its cause is not */
    deaths: PlayerSeat[]
    /** only set for the wolves and the witch, who alone were told an attack happened */
    saved: PlayerSeat | null
  }
}

export interface PlayerVote {
  type: 'VOTE'
  kind: 'SHERIFF' | 'EXILE'
  /** 2 = PK re-vote */
  round: number
  tally: { target: PlayerSeat; votes: number; voters: PlayerSeat[] }[]
  abstain: PlayerSeat[]
  result: PlayerSeat | null
  appointed: boolean
  /** credits this very vote earned the viewer */
  points: number | null
}

export type PlayerDayEvent =
  | PlayerVote
  | { type: 'HUNTER_SHOT'; hunter: PlayerSeat; target: PlayerSeat }
  | { type: 'SELF_DESTRUCT'; player: PlayerSeat; taken: PlayerSeat | null }
  | { type: 'KNIGHT_DUEL'; knight: PlayerSeat; target: PlayerSeat; targetIsWolf: boolean }
  | { type: 'IDIOT_REVEAL'; player: PlayerSeat }
  | { type: 'DECLARED_OUT'; player: PlayerSeat }
  /** to = null: the badge was destroyed; points is set when the viewer receives it */
  | { type: 'BADGE_HANDOVER'; from: PlayerSeat; to: PlayerSeat | null; points: number | null }
  /** a day 殉情, announced with the 狼美人 named */
  | { type: 'CHARM_DEATH'; beauty: PlayerSeat; victim: PlayerSeat }

export interface PlayerRound {
  day: number
  night: PlayerNight | null
  events: PlayerDayEvent[]
}

export interface PlayerReview {
  winner: 'WEREWOLF' | 'VILLAGER' | null
  me: PlayerSeat
  seats: PlayerSeat[]
  rounds: PlayerRound[]
  /** null = the viewer was still alive at the end, so the replay runs the whole game */
  diedOnDay: number | null
  /** null when the game was never settled */
  reward: MyReward | null
  /** My own task; absent or null when I was dealt none. */
  task?: ReviewTask | null
  /** My own camp and result when I was the 混血兒; won null = no winner. */
  mixedBlood?: { wolfSide: boolean; won: boolean | null } | null
}

/** Why the viewer earned what they did. */
export type RewardReason = 'WIN' | 'WOLF_SURVIVAL' | 'PARTICIPATION' | 'SHERIFF' | 'WOLF_VOTE'

/** BASE rules are one-of — a player gets exactly one; BONUS and PENALTY stack on top. */
export type RewardGroup = 'BASE' | 'BONUS' | 'PENALTY'

/**
 * One line of the scoring table players can read. A negative `amount` is a penalty.
 * `unit` is what `amount` is paid per — 天 for a rate per day, 次 per occurrence —
 * and null for the lines paid once a game.
 */
export interface RewardRule {
  reason: RewardReason
  group: RewardGroup
  label: string
  detail: string
  amount: number
  unit: string | null
}

/** A priced perk on the 功能介紹 page (role-pick cards included). */
export interface HelpPerk {
  perkCode: string
  name: string
  priceCredits: number
}

/** Self-refund limits: within `days` of payment, at most `maxPerWindow` per `windowDays`. */
export interface HelpRefund {
  days: number
  windowDays: number
  maxPerWindow: number
}

/** GET /api/help/facts — public numbers for the 功能介紹 page. */
export interface HelpFacts {
  perks: HelpPerk[]
  rewards: RewardRule[]
  refund: HelpRefund
}

/** One line of the total. `count`/`each` and `days`/`perDay` show the working where there is any. */
export interface RewardItem {
  reason: RewardReason
  amount: number
  count: number | null
  each: number | null
  days: number | null
  perDay: number | null
}

export interface MyReward {
  /** the settled amount from the ledger — always the truth */
  total: number
  /** the working; empty when it no longer adds up to `total` */
  items: RewardItem[]
}

// ── Timer ─────────────────────────────────────────────────────────────────────

export interface TimerState {
  remainingMs: number
  durationMs: number
  running: boolean
  /** True while the countdown is frozen; remainingMs is then what is left. */
  paused?: boolean
}

// ── Speeches (sheriff campaign, day discussion, PK) ───────────────────────────
// Mirrors SpeechService.buildState. The backend decides whose turn it is and who
// may press what; the client only draws this.
export type SpeechStage = 'SHERIFF' | 'DAY' | 'PK'
export type SpeechStatus = 'CHOOSING' | 'WAITING' | 'RUNNING' | 'PAUSED' | 'DONE'

export interface SpeechSeat {
  userId: string
  seatIndex: number
  nickname: string
  /** Quit the campaign or went out: shown with a red ✕ and skipped. */
  out: boolean
}

/** VIP-only countdown lengths a speaker who is not a VIP sees locked, and the price of 本局VIP. */
export interface VipLock {
  seconds: number[]
  price: number
}

/** Which way the speeches go round the seat grid: LEFT = seat numbers going down, RIGHT = going up. */
export type OrderSide = 'LEFT' | 'RIGHT'
/**
 * How the day order is chosen today: DEAD = 死左 / 死右 beside last night's dead, SHERIFF = 警左 / 警右,
 * PICK_DEAD = tap one of last night's dead first, PICK_PLAYER = tap who speaks first.
 */
export type OrderKind = 'DEAD' | 'SHERIFF' | 'PICK_DEAD' | 'PICK_PLAYER'
export interface OrderOption {
  side: OrderSide
  /** PICK kinds: the seat to tap before this option is offered. */
  anchorUserId?: string | null
  /** Who speaks first: sent back with the side to choose this option. */
  firstUserId: string
  /** The whole order, as seat numbers. */
  seats: number[]
}
/** The orders the backend offers today; the page shows these and nothing else. */
export interface OrderChoice {
  kind: OrderKind
  lastNightDead: string[]
  options: OrderOption[]
}

export interface SpeechState {
  stage: SpeechStage
  /** RUNNING / PAUSED follow the timer; read them through speechStatus(). */
  status: SpeechStatus
  order: SpeechSeat[]
  currentIdx: number
  currentSpeakerId?: string | null
  /** CHOOSING: who sets the day order (the host may always do it instead). */
  chooserUserId?: string | null
  /** CHOOSING: what may be chosen. */
  orderChoice?: OrderChoice | null
}

// ── Game ──────────────────────────────────────────────────────────────────────

export type GamePhase =
  | 'ROLE_REVEAL'
  | 'SHERIFF_ELECTION'
  | 'WAITING'
  | 'NIGHT'
  | 'DAY_PENDING'
  | 'DAY_DISCUSSION'
  | 'DAY_VOTING'
  | 'GAME_OVER'

export type PlayerRole =
  | 'WEREWOLF'
  | 'VILLAGER'
  | 'SEER'
  | 'WITCH'
  | 'HUNTER'
  | 'GUARD'
  | 'IDIOT'
  | 'WHITE_WOLF_KING'
  | 'BLACK_WOLF_KING'
  | 'MECHANICAL_WOLF'
  | 'MEDIUM'
  | 'KNIGHT'
  | 'GRAVEKEEPER'
  | 'GARGOYLE'
  | 'WOLF_BEAUTY'
  | 'MIXED_BLOOD'

export interface GamePlayer {
  userId: string
  nickname: string
  seatIndex: number
  isAlive: boolean
  isSheriff: boolean
  avatar?: string
  role?: PlayerRole // only revealed to self, or at game end
  canVote?: boolean // false if idiot was revealed; undefined/true = can vote
  idiotRevealed?: boolean // true after idiot self-reveals on first elimination
  removedByHost?: boolean // the host declared this player out (they left the game)
  mentorSeatIndex?: number | null // only on the 混血兒's entry at GAME_OVER: the 榜樣's seat
}

export interface RoleRevealState {
  confirmedCount: number
  confirmedUserIds?: string[] // who has confirmed (never their role)
  totalCount: number
  teammates?: string[] // werewolf only: teammate nicknames
  wolfBeautyUserId?: string | null // pack wolves only: which teammate is the 狼美人
}

export interface VoteRoundHistory {
  dayNumber: number
  tally: VoteTally[]
  eliminatedPlayerId?: string
  eliminatedNickname?: string
  eliminatedSeatIndex?: number
  eliminatedAvatar?: string
  eliminatedRole?: PlayerRole
  hunterShotPlayerId?: string
  hunterShotNickname?: string
  hunterShotSeatIndex?: number
  hunterShotAvatar?: string
  hunterShotRole?: PlayerRole
}

export interface GameState {
  gameId: string
  phase: GamePhase
  dayNumber: number
  players: GamePlayer[]
  myRole?: PlayerRole
  /** Requesting user's own role-pick card outcome; null/absent when none held. */
  myRolePick?: { choice: PaidRolePick; tookEffect: boolean; noSeats: boolean; price: number } | null
  /** Private, 混血兒 only: my 榜樣; the rest is set once the game is over. */
  mixedBlood?: {
    mentor: { userId: string; seatIndex: number; nickname: string } | null
    mentorRole: string | null
    wolfSide: boolean | null
    won: boolean | null
  } | null
  /** Private: my own 单局任务, null when I was dealt none. */
  myTask?: MyTask | null
  /** Other wolves' userIds — sent only to wolves (empty for everyone else). */
  wolfTeammates?: string[]
  // The backend response key is `sheriffUserId` (see GameService.getGameState).
  // The legacy `sheriff` field below was declared but never populated by the
  // wire — keep both in sync; `sheriffUserId` is the source of truth.
  sheriffUserId?: string | null
  sheriff?: string // legacy alias — DO NOT use; will be removed
  hostId?: string // userId of the room host
  hasSheriff?: boolean // whether sheriff election is enabled for this game
  // Track filename from Room.config.bgmTrack, surfaced on the game state so
  // useAudioService can start BGM after a mid-game page reload (when
  // roomStore is empty). Source of truth lives in roomStore for the lobby
  // flow; mirror here for the game flow.
  bgmTrack?: string | null
  /** Whether the witch may use her antidote to save herself (room config). */
  witchSelfSaveAllowed?: boolean
  knightDuelUsed?: boolean // the knight's one duel is spent (server state; survives a refresh)
  noKillAllowed?: boolean // room toggle: wolves may choose 空刀
  guardSkipAllowed?: boolean // room toggle: guard may choose 空守
  roleHistory?: RoleHistory | null
  /** Room code + config for the in-game info modal; null/absent for non-members. */
  gameSettings?: GameSettings | null
  winner?: 'WEREWOLF' | 'VILLAGER' // set by backend when phase is GAME_OVER
  /** Game-end credit rewards (present once settled when phase is GAME_OVER). */
  settlement?: GameSettlement | null
  /** True when a wolf self-destructed this day — host sees "进入夜晚" instead of voting. */
  daySkipVoting?: boolean
  events: GameEvent[]
  timer?: TimerState
  /** The countdown lengths I may start now (the VIP ones only for a VIP speaker, and only to that speaker and the host). */
  timerPresetsSeconds?: number[]
  /** To the current speaker who is not a VIP: the VIP lengths, locked, and the price of 本局VIP; else null. */
  timerVipLock?: VipLock | null
  /** The speech card; null/absent outside a speech stage. */
  speech?: SpeechState | null
  roleReveal?: RoleRevealState
  sheriffElection?: SheriffElectionState
  dayPhase?: DayPhaseState
  votingPhase?: VotingState
  nightPhase?: NightPhaseState
  voteHistory?: VoteRoundHistory[]
  audioSequence?: AudioSequence // 🎯 Backend-calculated audio sequence
  // Recent AudioSequence frames cached on the backend, surfaced in
  // getGameState responses so a STOMP-reconnect's refreshState() picks up
  // every cue missed during the disconnect window — not just the latest.
  // Frontend de-dupes by sequence id; live STOMP frames go through the
  // same gate, so polls do not double-fire audio for still-online clients.
  audioReplayBuffer?: AudioSequence[]
}

export interface GameEvent {
  type: string
  message: string
  timestamp: number
  targetId?: string
}

// ── New event-driven night phase events ──────────────────────────────────────
export interface OpenEyesEvent {
  type: 'OpenEyes'
  gameId: number
  role: string
  phase: string
  nightNumber: number
}

export interface CloseEyesEvent {
  type: 'CloseEyes'
  gameId: number
  role: string
  phase: string
  nightNumber: number
}

export interface RoleActionEvent {
  type: 'RoleAction'
  gameId: number
  userId: string
  role: string
  actionType: string
  targets: string[]
  canHeal?: boolean
  canPoison?: boolean
  timeoutMs: number
}

export interface GameActionRequest {
  gameId?: number
  actionType: string
  targetId?: string
  payload?: Record<string, unknown>
}

export interface GameActionResponse {
  success: boolean
  message?: string
  state?: Partial<GameState>
}

// ── Sheriff Election ──────────────────────────────────────────────────────────

export type SheriffSubPhase = 'SIGNUP' | 'SPEECH' | 'VOTING' | 'RESULT' | 'TIED'

export interface SheriffCandidate {
  userId: string
  nickname: string
  avatar?: string
  status: 'RUNNING' | 'QUIT'
}

export interface SheriffVoter {
  userId: string
  nickname: string
  avatar?: string
  seatIndex: number
}

export interface SheriffVoteTally {
  candidateId: string
  nickname: string
  seatIndex?: number
  votes: number
  voters: SheriffVoter[]
}

export interface SheriffElectionState {
  subPhase: SheriffSubPhase
  timeRemaining: number
  // During SIGNUP, identities are hidden from everyone except the requesting
  // player — `candidates` contains only the viewer's own row (if they decided)
  // so `iAmCandidate` / `hasPassed` keep working. Outside SIGNUP, the full
  // candidate list is exposed.
  candidates: SheriffCandidate[]
  /** Decision progress during SIGNUP — backs the "X / Y 已选择" indicator. */
  decisionProgress?: { decided: number; total: number }
  speakingOrder: string[] // userIds in order
  // Host-chosen speaking order direction (default ASC); set during SIGNUP
  currentSpeakerId?: string
  /** Round 2 after a tie: the only candidates still in the race (also the speech order). Null in round 1. */
  pkCandidates?: string[] | null
  hasPassed?: boolean // true if I chose to pass on signup
  myVote?: string // userId I voted for
  abstained?: boolean
  canVote?: boolean // false if I quit campaign
  allVoted?: boolean // true when every eligible player has voted (host uses this to show Reveal button)
  voteProgress?: { voted: number; total: number } // how many eligible players have voted so far
  /** VOTING only: who has voted or abstained (ids, never a target) and who may vote this round. */
  votedPlayerIds?: string[] | null
  voterIds?: string[] | null
  result?: {
    sheriffId: string
    sheriffNickname: string
    sheriffAvatar?: string
    tally: SheriffVoteTally[]
    abstainCount: number
    abstainVoters: SheriffVoter[]
  }
}

// ── Day Phase ─────────────────────────────────────────────────────────────────

export type DaySubPhase = 'RESULT_HIDDEN' | 'RESULT_REVEALED' | 'BADGE_HANDOVER'

export interface KilledPlayer {
  killedPlayerId: string
  killedNickname: string
  killedSeatIndex: number
  killedAvatar?: string
}

export interface NightResult {
  killedPlayers: KilledPlayer[]
}

// The wolf who self-destructed (自爆) this day, shown in the day death banner.
// Cleared at night-init, so it is only present for the day it happened.
export interface SelfDestructResult {
  seatIndex: number
  nickname: string
  // The player a White Wolf King took with it, if any.
  takenSeatIndex?: number | null
  takenNickname?: string | null
}

// The knight's duel (決鬥) this day, shown in the day banner. Cleared at night-init.
export interface KnightDuelResult {
  knightSeatIndex: number
  knightNickname: string
  targetSeatIndex: number
  targetNickname: string
  targetIsWolf: boolean
}

/** My private note on another player, one per player per day. */
export interface PlayerNote {
  targetUserId: string
  dayNumber: number
  text: string
}

export interface InsightVote {
  context: 'SHERIFF_ELECTION' | 'ELIMINATION'
  dayNumber: number
  /** null = abstained */
  targetUserId: string | null
  votedMe: boolean
  /** set only when that vote had two rounds (a tie, then a re-vote): 1 or 2 */
  round?: number | null
}

/** 對局傾向, the vote view of 本局VIP (paid): `votes` (voterUserId -> their public votes) is sent only after the caller has paid. */
export interface VoteInsight {
  available: boolean
  unlocked: boolean
  price: number | null
  /** How many public votes there are to look at; sent to everyone. */
  rounds: number
  votes: Record<string, InsightVote[]> | null
  /** voterUserId -> who voted with them most often */
  allies: Record<string, { userId: string; rounds: number }[]> | null
  /** who voted to exile me, most votes first */
  threats: { userId: string; count: number }[] | null
}

export interface DayPhaseState {
  subPhase: DaySubPhase
  dayNumber: number
  phaseDeadline: number // epoch ms when phase ends
  phaseStarted: number // epoch ms when phase started
  nightResult?: NightResult // always present for host; present for others only after RESULT_REVEALED
  selfDestruct?: SelfDestructResult | null // the wolf who self-destructed this day, if any
  knightDuel?: KnightDuelResult | null // the knight's duel this day, if any
  canVote: boolean
  myVote?: string
  selectedPlayerId?: string
  canShoot?: boolean // private: true only for the dead shooter whose shot is open now
  charmDeath?: CharmDeath | null // today's 殉情, if any
}

/** A day 殉情: the 狼美人 went out and took the victim along. */
export interface CharmDeath {
  beautySeatIndex: number
  beautyNickname: string
  victimSeatIndex: number
  victimNickname: string
}

// ── Voting Phase ──────────────────────────────────────────────────────────────

export type VotingSubPhase =
  | 'VOTING'
  | 'PK_SPEECH' // the tied players speak; RE_VOTING then starts by itself
  | 'RE_VOTING'
  | 'VOTE_RESULT'
  | 'BADGE_HANDOVER'
  | 'BADGE_RECEIVED'

export interface VoteVoter {
  userId: string
  nickname: string
  avatar?: string
  seatIndex: number
}

export interface VoteTally {
  playerId: string
  nickname: string
  seatIndex: number
  avatar?: string
  votes: number
  voters?: VoteVoter[]
}

export interface VotingState {
  subPhase: VotingSubPhase
  dayNumber: number
  phaseDeadline: number // always 0: phases are host-paced
  phaseStarted: number
  canVote?: boolean // backend: may I vote this round (false if dead, revealed idiot, PK candidate, PK speeches)
  myVote?: string // userId I voted for
  myVoteSkipped?: boolean
  selectedPlayerId?: string
  votedPlayerIds?: string[] // userIds of players who have cast a vote (public, no target revealed)
  votesSubmitted?: number // how many players have cast a vote (shown before reveal)
  totalVoters?: number // total players eligible to vote
  voterIds?: string[] | null // VOTING / RE_VOTING: who may vote this round (public); null when no vote is open
  pkCandidates?: string[] // RE_VOTING: the tied players; only they can be voted
  tally?: VoteTally[] // per-player vote counts — hidden until tallyRevealed
  abstainVoters?: VoteVoter[]
  tallyRevealed?: boolean // host has publicly revealed the tally
  revealDeadline?: number // epoch ms — 30s countdown after tally revealed
  // VOTE_RESULT / BADGE_HANDOVER
  eliminatedPlayerId?: string
  eliminatedNickname?: string
  eliminatedSeatIndex?: number
  eliminatedAvatar?: string
  // VOTE_RESULT — idiot survives (no elimination)
  idiotRevealedId?: string
  idiotRevealedNickname?: string
  idiotRevealedSeatIndex?: number
  // Private: true only for the dead shooter (HUNTER or BLACK_WOLF_KING: the
  // voted-out player, or a chained shooter they shot) whose shot is open now
  canShoot?: boolean
  hunterSelectedId?: string
  // BADGE_HANDOVER + BADGE_RECEIVED
  badgeTargetId?: string
  badgeDestroyed?: boolean // badge was destroyed instead of passed
  charmDeath?: CharmDeath | null // today's 殉情, if any
}

// ── Night Phase ───────────────────────────────────────────────────────────────

export type NightSubPhase =
  | 'WEREWOLF_PICK' // werewolves choosing attack target
  | 'SEER_PICK' // seer choosing a player to check
  | 'SEER_RESULT' // seer sees the check result
  | 'WITCH_ACT' // witch decides antidote / poison
  | 'GUARD_PICK' // guard chooses a player to protect
  | 'MECH_WOLF_PICK' // mechanical wolf learns / uses its learned skill
  | 'MECH_WOLF_RESULT' // mechanical wolf sees the outcome
  | 'MEDIUM_PICK' // medium chooses a player to check
  | 'MEDIUM_RESULT' // medium sees the exact role
  | 'GRAVEKEEPER_RESULT' // gravekeeper sees the camp of yesterday's exiled player
  | 'GARGOYLE_PICK' // gargoyle chooses a player to check, or skips
  | 'GARGOYLE_RESULT' // gargoyle sees the exact role
  | 'MIXED_BLOOD_PICK' // 混血兒 picks a 榜樣 (night 1 only, first in the night)
  | 'WOLF_BEAUTY_PICK' // 狼美人 charms a player, or skips (night 1: skip only)
  | 'WAITING' // villagers / hunters / dead — eyes closed

export interface SeerHistoryEntry {
  round: number
  nickname: string
  /** null = blocked by 首夜免查 */
  isWerewolf: boolean | null
}

export interface MediumHistoryEntry {
  round: number
  nickname: string
  role: PlayerRole
}

/** NONE: nobody was voted out the day before (always on night 1). */
export type GravekeeperResult = 'GOOD' | 'WOLF' | 'NONE'

export interface GravekeeperHistoryEntry {
  round: number
  nickname: string
  isWerewolf: boolean
}

export interface GargoyleHistoryEntry {
  round: number
  nickname: string
  seatIndex: number
  role: PlayerRole
}

export type GargoyleResult =
  | {
      kind: 'CHECK'
      targetPlayerId: string
      targetNickname: string
      targetSeatIndex: number
      role: PlayerRole
    }
  | { kind: 'SKIP' }

export interface WolfBeautyHistoryEntry {
  round: number
  nickname: string
  seatIndex: number
}

export type WolfBeautyResult =
  | { kind: 'CHARM'; targetPlayerId: string; targetNickname: string; targetSeatIndex: number }
  | { kind: 'SKIP' }

export type MechNightSkill =
  | 'LEARN'
  | 'CHECK_ROLE'
  | 'CHECK_ALIGNMENT'
  | 'POISON'
  | 'PROTECT'
  | 'NONE'

export interface MechWolfResult {
  kind: 'LEARN' | 'CHECK' | 'POISON' | 'PROTECT' | 'SKIP'
  targetPlayerId?: string
  targetNickname?: string
  targetSeatIndex?: number
  role?: PlayerRole // LEARN: the learned role; CHECK with CHECK_ROLE: the exact role
  isWerewolf?: boolean // CHECK with CHECK_ALIGNMENT
}

export interface NightPhaseState {
  subPhase: NightSubPhase
  dayNumber: number
  stalled?: boolean // the night loop gave up after its automatic restarts; the host restarts it
  // Werewolf
  teammates?: string[] // teammate "seat·nick" display strings (only sent to pack wolves)
  teammateUserIds?: string[] // same teammates by userId (the grid marks these seats)
  wolfKiller?: boolean // true when I kill in the WEREWOLF turn (the living pack only)
  loneKillPending?: boolean // mechanical wolf / gargoyle, last wolf alive, in its kill sub-phase (MECH_WOLF_PICK / GARGOYLE_RESULT): must kill before its turn ends
  selectedTargetId?: string // player I've tapped as my target
  wolfBeautyUserId?: string | null // pack wolves only: which teammate is the 狼美人
  // Seer result
  seerResult?: {
    checkedPlayerId: string
    checkedNickname: string
    checkedSeatIndex: number
    /** null = blocked by 首夜免查 */
    isWerewolf: boolean | null
    history: SeerHistoryEntry[]
  }
  // Medium result
  mediumResult?: {
    checkedPlayerId: string
    checkedNickname: string
    checkedSeatIndex: number
    role: PlayerRole
    history: MediumHistoryEntry[]
  }
  // Gravekeeper result (private; computed by the server at night-init)
  gravekeeperResult?: {
    result: GravekeeperResult
    exiledPlayerId: string | null
    exiledNickname: string | null
    exiledSeatIndex: number | null
    history: GravekeeperHistoryEntry[]
  }
  // Gargoyle (private). checkedPlayerIds: every earlier night's check plus tonight's.
  gargoyle?: {
    checkedPlayerIds: string[]
    result: GargoyleResult | null
    history: GargoyleHistoryEntry[]
  }
  // 狼美人 (private). canCharm is false on night 1; packUserIds: its pack, greyed in the picker.
  wolfBeauty?: {
    canCharm: boolean
    lastNightTargetUserId: string | null
    result: WolfBeautyResult | null
    history: WolfBeautyHistoryEntry[]
    packUserIds: string[]
  }
  // Mechanical wolf (private)
  mechWolf?: {
    learnedRole: PlayerRole | null
    learnedPlayerId: string | null
    skillTonight: MechNightSkill
    result: MechWolfResult | null
  }
  // Witch
  attackedPlayerId?: string // who the wolves attacked (shown to witch)
  attackedNickname?: string
  attackedSeatIndex?: number
  hasAntidote?: boolean
  hasPoison?: boolean
  selfSaveBlocked?: boolean // backend: the witch is the victim and may not save herself
  antidoteDecided?: boolean // true once witch made any antidote decision
  antidoteUsed?: boolean // true if she actually used it
  poisonDecided?: boolean // true once witch made any poison decision
  poisonUsed?: boolean // true if she actually used it
  // Guard
  previousGuardTargetId?: string // cannot protect the same player two nights in a row
}

// ── Action Log ───────────────────────────────────────────────────────────────

export interface ActionLogEntry {
  id: number
  eventType:
    | 'NIGHT_DEATH'
    | 'VOTE_RESULT'
    | 'HUNTER_SHOT'
    | 'IDIOT_REVEAL'
    | 'SHERIFF_RESULT'
    | 'SELF_DESTRUCT'
    | 'KNIGHT_DUEL'
    | 'BADGE_HANDOVER'
    | 'DECLARED_OUT'
    | 'SPEECH_ORDER' // the day's speech order: { dayNumber, seats }
    | 'CHARM_DEATH' // only a day 殉情 reaches the client; the server drops night ones (W11)
  message: string // raw JSON — parse per eventType
  targetUserId: string | null
  createdAt: string | null
}

export interface CharmDeathPayload extends CharmDeath {
  dayNumber: number
  wolfBeautyUserId: string
  victimUserId: string
}

export interface NightDeathPayload {
  dayNumber: number
  userId: string
  nickname: string
  seatIndex: number
}

export interface VoteResultVoter {
  userId: string
  nickname: string
  seatIndex: number
}

export interface VoteResultTallyEntry {
  userId: string
  nickname: string
  seatIndex: number
  votes: number
  voters: VoteResultVoter[]
}

export interface AbstainVoter {
  userId: string
  nickname: string
  seatIndex: number
}

export interface VoteResultPayload {
  dayNumber: number
  /** a re-vote followed this round (a tie or no votes) */
  revote?: boolean
  tally: VoteResultTallyEntry[]
  eliminatedUserId: string | null
  eliminatedNickname: string | null
  eliminatedSeatIndex: number | null
  abstainCount?: number
  abstainVoters?: AbstainVoter[]
}

export interface HunterShotPayload {
  dayNumber: number
  hunterUserId: string
  hunterNickname: string
  hunterSeatIndex: number
  targetUserId: string
  targetNickname: string
  targetSeatIndex: number
}

export interface IdiotRevealPayload {
  dayNumber: number
  userId: string
  nickname: string
  seatIndex: number
}

export interface SheriffResultPayload {
  dayNumber: number
  /** a re-vote followed this round (a tie or no votes) */
  revote?: boolean
  tally: VoteResultTallyEntry[]
  winnerUserId: string | null
  winnerNickname: string | null
  winnerSeatIndex: number | null
  abstainCount?: number
  abstainVoters?: AbstainVoter[]
}

export interface SelfDestructPayload {
  dayNumber: number
  userId: string
  nickname: string
  seatIndex: number
  takenUserId?: string
  takenNickname?: string
  takenSeatIndex?: number
}

export interface KnightDuelPayload {
  dayNumber: number
  knightUserId: string
  knightNickname: string
  knightSeatIndex: number
  targetUserId: string
  targetNickname: string
  targetSeatIndex: number
  targetIsWolf: boolean
}

// ── WebSocket STOMP ───────────────────────────────────────────────────────────

export interface StompMessage<T = unknown> {
  type: string
  payload: T
  timestamp: number
}
