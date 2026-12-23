// Mock-mode stand-in for the backend's SpeechService: the speech card state, the countdown
// and the day order. Dev preview, mocked E2E and the /help screenshots use it. It follows
// the real rules closely enough to show every screen; the backend stays the authority.
import type {
  GameState,
  OrderChoice,
  OrderOption,
  OrderSide,
  SpeechSeat,
  SpeechState,
  TimerState,
} from '@/types'
import { MOCK_LOGIN } from './data'

type Preset = 'CHOOSING' | 'WAITING' | 'RUNNING' | 'DONE'

// The mock's own config: werewolf.host-timer.presets-seconds / vip-presets-seconds, and the price of 本局VIP.
const PRESETS = [75, 180]
const VIP_PRESETS = [180]
const VIP_PRICE = 150

/** [isVip]: the mock player (u1, "me") bought 本局VIP; nobody else in the mock is a VIP. */
export function createMockSpeech(
  get: () => GameState,
  set: (s: GameState) => void,
  push: () => void,
  isVip: () => boolean = () => false,
) {
  let dayOrder: string[] | null = null
  let idx = 0
  let timer: TimerState = { remainingMs: 0, durationMs: 0, running: false, paused: false }
  let startedAt = 0
  let expiry = 0
  let pkCanVote = true

  const seat = (id: string): SpeechSeat => {
    const p = get().players.find((x) => x.userId === id)
    return {
      userId: id,
      seatIndex: p?.seatIndex ?? 0,
      nickname: p?.nickname ?? id,
      out: p ? !p.isAlive : false,
    }
  }

  /** Where speeches are happening now, with the order and the current index. */
  function current():
    | { stage: SpeechState['stage']; order: SpeechSeat[]; idx: number }
    | 'CHOOSING'
    | null {
    const s = get()
    const e = s.sheriffElection
    if (s.phase === 'SHERIFF_ELECTION' && e?.subPhase === 'SPEECH' && e.currentSpeakerId) {
      const quit = new Set(e.candidates.filter((c) => c.status === 'QUIT').map((c) => c.userId))
      // Round 2 after a tie: only the tied speak (as SheriffElection.currentSpeechOrder).
      const ids = e.pkCandidates ?? e.speakingOrder
      const order = ids.map((id) => ({ ...seat(id), out: quit.has(id) }))
      return { stage: 'SHERIFF', order, idx: ids.indexOf(e.currentSpeakerId) }
    }
    if (
      s.phase === 'DAY_DISCUSSION' &&
      s.dayPhase?.subPhase === 'RESULT_REVEALED' &&
      !s.daySkipVoting
    ) {
      return dayOrder ? { stage: 'DAY', order: dayOrder.map(seat), idx } : 'CHOOSING'
    }
    if (s.phase === 'DAY_VOTING' && s.votingPhase?.subPhase === 'PK_SPEECH' && dayOrder) {
      return { stage: 'PK', order: dayOrder.map(seat), idx }
    }
    return null
  }

  function chooser(): string {
    const s = get()
    const sheriff = s.players.find((p) => p.userId === s.sheriffUserId && p.isAlive)
    return sheriff?.userId ?? s.hostId ?? ''
  }

  /**
   * The orders on offer, as the backend's dayOrderChoice (game/speech/DayOrder.kt) works them out.
   * In the mock, last night's dead are the night result's dead (nobody shoots at dawn here).
   */
  function orderChoice(): OrderChoice {
    const s = get()
    const ring = [...s.players].sort((a, b) => a.seatIndex - b.seatIndex)
    const living = ring.filter((p) => p.isAlive).map((p) => p.userId)
    const killed = new Set(s.dayPhase?.nightResult?.killedPlayers?.map((k) => k.killedPlayerId))
    const dead = ring.filter((p) => !p.isAlive && killed.has(p.userId)).map((p) => p.userId)
    const sheriff = ring.find((p) => p.userId === s.sheriffUserId && p.isAlive)?.userId
    const seatOf = (id: string) => ring.find((p) => p.userId === id)?.seatIndex ?? 0
    const beside = (id: string, side: OrderSide) => {
      const at = ring.findIndex((p) => p.userId === id)
      for (let i = 1; i < ring.length; i++) {
        const p = ring[(at + (side === 'RIGHT' ? i : -i) + ring.length * i) % ring.length]
        if (p?.isAlive) return p.userId
      }
      return null
    }
    const option = (start: string, side: OrderSide, anchorUserId: string | null): OrderOption => {
      const seats = side === 'RIGHT' ? living : [...living].reverse()
      const i = seats.indexOf(start)
      const round = [...seats.slice(i), ...seats.slice(0, i)]
      const order = sheriff ? [...round.filter((id) => id !== sheriff), sheriff] : round
      return { side, anchorUserId, firstUserId: order[0] ?? start, seats: order.map(seatOf) }
    }
    const sides: OrderSide[] = ['LEFT', 'RIGHT']
    const besideOptions = (anchor: string, tap: boolean) =>
      sides.flatMap((side) => {
        const start = beside(anchor, side)
        return start ? [option(start, side, tap ? anchor : null)] : []
      })
    const blocks = new Set(dead.map((d) => `${beside(d, 'LEFT')}|${beside(d, 'RIGHT')}`))
    if (sheriff && dead.length !== 1)
      return { kind: 'SHERIFF', lastNightDead: dead, options: besideOptions(sheriff, false) }
    if (blocks.size === 1 && dead[0])
      return { kind: 'DEAD', lastNightDead: dead, options: besideOptions(dead[0], false) }
    if (blocks.size === 0)
      return {
        kind: 'PICK_PLAYER',
        lastNightDead: dead,
        options: living.flatMap((p) => sides.map((side) => option(p, side, p))),
      }
    return {
      kind: 'PICK_DEAD',
      lastNightDead: dead,
      options: dead.flatMap((d) => besideOptions(d, true)),
    }
  }

  function liveTimer(): TimerState {
    if (!timer.running) return timer
    return { ...timer, remainingMs: Math.max(0, timer.remainingMs - (Date.now() - startedAt)) }
  }

  function clearTimer() {
    if (expiry) clearTimeout(expiry)
    expiry = 0
    timer = { remainingMs: 0, durationMs: timer.durationMs, running: false, paused: false }
  }

  function run(remainingMs: number, durationMs: number) {
    if (expiry) clearTimeout(expiry)
    timer = { remainingMs, durationMs, running: true, paused: false }
    startedAt = Date.now()
    expiry = window.setTimeout(() => {
      advance()
      push()
    }, remainingMs)
  }

  /** The turn passes to the next speaker who is not out; after the last one the stage ends. */
  function advance() {
    clearTimer()
    const c = current()
    if (!c || c === 'CHOOSING') return
    let next = c.idx + 1
    while (next < c.order.length && c.order[next]?.out) next++
    const s = get()
    if (c.stage === 'SHERIFF' && s.sheriffElection) {
      const e = s.sheriffElection
      set({
        ...s,
        sheriffElection:
          next >= c.order.length
            ? {
                ...e,
                subPhase: 'VOTING',
                currentSpeakerId: undefined,
                // who spoke (ran or quit in the speech) does not vote
                votedPlayerIds: [],
                voterIds: s.players
                  .filter((p) => p.isAlive && !e.speakingOrder.includes(p.userId))
                  .map((p) => p.userId),
              }
            : { ...e, currentSpeakerId: c.order[next]?.userId },
      })
      return
    }
    idx = next
    if (c.stage === 'PK' && next >= c.order.length && s.votingPhase) {
      const voterIds = s.players
        .filter(
          (p) => p.isAlive && p.canVote !== false && !c.order.some((o) => o.userId === p.userId),
        )
        .map((p) => p.userId)
      set({
        ...s,
        votingPhase: { ...s.votingPhase, subPhase: 'RE_VOTING', canVote: pkCanVote, voterIds },
      })
    }
  }

  return {
    /** The game state with the speech card and the countdown added. */
    decorate(s: GameState): GameState {
      const c = current()
      let speech: SpeechState | null = null
      if (c === 'CHOOSING') {
        speech = {
          stage: 'DAY',
          status: 'CHOOSING',
          order: [],
          currentIdx: 0,
          chooserUserId: chooser(),
          orderChoice: orderChoice(),
        }
      } else if (c) {
        const done = c.idx >= c.order.length
        speech = {
          stage: c.stage,
          status: done ? 'DONE' : timer.running ? 'RUNNING' : timer.paused ? 'PAUSED' : 'WAITING',
          order: c.order,
          currentIdx: c.idx,
          currentSpeakerId: done ? null : (c.order[c.idx]?.userId ?? null),
        }
      }
      // Like SpeechService: the VIP lengths only for a VIP speaker, told only to that speaker and
      // the host; the lock only to a speaker who is not a VIP.
      const me = 'u1'
      const speaker = speech?.currentSpeakerId ?? null
      const mayStart = speaker !== null && (speaker === me || s.hostId === me)
      const speakerVip = speaker === me && isVip()
      const everyone = PRESETS.filter((p) => !VIP_PRESETS.includes(p))
      return {
        ...s,
        speech,
        timer: liveTimer(),
        timerPresetsSeconds: mayStart && speakerVip ? PRESETS : everyone,
        timerVipLock:
          speaker === me && !isVip() ? { seconds: VIP_PRESETS, price: VIP_PRICE } : null,
      }
    },

    /** Handles a speech action; returns false when [actionType] is not one. */
    handle(actionType: string, targetId?: string, payload?: Record<string, unknown>): boolean {
      switch (actionType) {
        case 'DAY_SET_SPEECH_ORDER': {
          // Like the backend: only an order that is on offer (the side and who speaks first) is set.
          const chosen = orderChoice().options.find(
            (o) => o.side === payload?.side && o.firstUserId === targetId,
          )
          if (!chosen) break
          const bySeat = new Map(get().players.map((p) => [p.seatIndex, p.userId]))
          dayOrder = chosen.seats.map((n) => bySeat.get(n) ?? '')
          idx = 0
          break
        }
        case 'SPEECH_START':
          run(
            Number(payload?.durationSeconds ?? 75) * 1000,
            Number(payload?.durationSeconds ?? 75) * 1000,
          )
          break
        case 'SPEECH_PAUSE': {
          const left = liveTimer().remainingMs
          if (expiry) clearTimeout(expiry)
          expiry = 0
          timer = { remainingMs: left, durationMs: timer.durationMs, running: false, paused: true }
          break
        }
        case 'SPEECH_RESUME':
          run(timer.remainingMs, timer.durationMs)
          break
        case 'SPEECH_END':
          advance()
          break
        default:
          return false
      }
      push()
      return true
    },

    /** A tied vote: the tied players speak in seat order before the re-vote. */
    openPk(pkCandidates: string[]) {
      clearTimer()
      const s = get()
      dayOrder = [...pkCandidates].sort((a, b) => seat(a).seatIndex - seat(b).seatIndex)
      idx = 0
      // Like the server: a PK candidate does not vote in the re-vote.
      pkCanVote = (s.votingPhase?.canVote ?? true) && !pkCandidates.includes(MOCK_LOGIN.user.userId)
      if (s.votingPhase)
        // Like the server: the first round's votes are gone, nothing is tallied yet.
        set({
          ...s,
          votingPhase: {
            ...s.votingPhase,
            subPhase: 'PK_SPEECH',
            pkCandidates,
            canVote: false,
            tally: undefined,
            tallyRevealed: false,
            votedPlayerIds: [],
            votesSubmitted: 0,
            myVote: undefined,
            myVoteSkipped: false,
          },
        })
    },

    /** Forget the day order and the countdown (a new day, a new scenario). */
    reset() {
      clearTimer()
      dayOrder = null
      idx = 0
    },

    /** Debug: put the day speeches in a given state without tapping through them. */
    preset(p: Preset) {
      clearTimer()
      if (p === 'CHOOSING') {
        dayOrder = null
        idx = 0
        return
      }
      const s = get()
      const alive = s.players.filter((x) => x.isAlive).sort((a, b) => a.seatIndex - b.seatIndex)
      const sheriff = alive.find((x) => x.userId === s.sheriffUserId)?.userId
      const ids = alive.map((x) => x.userId)
      dayOrder = sheriff ? [...ids.filter((id) => id !== sheriff), sheriff] : ids
      idx = p === 'DONE' ? dayOrder.length : Math.min(2, dayOrder.length - 1)
      if (p === 'RUNNING') run(52_000, 75_000)
    },
  }
}
