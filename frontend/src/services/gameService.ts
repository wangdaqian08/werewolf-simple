import http from './http'
import type {
  ActionLogEntry,
  GameActionRequest,
  GameActionResponse,
  GameReview,
  GameState,
  PlayerNote,
  PlayerReview,
  VoteInsight,
} from '@/types'

// Each STOMP event triggers its own state fetch and responses can land out of order.
// Never hand back a state older than one already returned for the same game.
let issued = 0
let newest: { gameId: string; seq: number; state: GameState } | null = null

export const gameService = {
  async getState(gameId: string): Promise<GameState> {
    const seq = ++issued
    const { data } = await http.get<GameState>(`/game/${gameId}/state`)
    if (newest && newest.gameId === gameId && newest.seq > seq) return newest.state
    newest = { gameId, seq, state: data }
    return data
  },

  async submitAction(req: GameActionRequest): Promise<GameActionResponse> {
    try {
      const { data } = await http.post<GameActionResponse>('/game/action', req)
      return data
    } catch (err: unknown) {
      const axiosErr = err as {
        response?: { status?: number; data?: { success?: boolean; error?: string } }
      }
      if (axiosErr.response?.status === 400 && axiosErr.response.data) {
        return { success: false, message: axiosErr.response.data.error }
      }
      throw err
    }
  },

  async startGame(roomId: number): Promise<void> {
    await http.post('/game/start', { roomId })
  },

  async getActionLog(gameId: number): Promise<ActionLogEntry[]> {
    const { data } = await http.get<ActionLogEntry[]>(`/game/${gameId}/events`)
    return data
  },

  async getNotes(gameId: number): Promise<PlayerNote[]> {
    const { data } = await http.get<PlayerNote[]>(`/game/${gameId}/notes`)
    return data
  },

  /**
   * Writes the note of `dayNumber` on a player; blank text removes it. `dayNumber` is the day the
   * text was written on: a save sent as the day view closes can arrive after the night began.
   */
  async saveNote(
    gameId: number,
    targetUserId: string,
    text: string,
    dayNumber: number,
  ): Promise<void> {
    await http.put(`/game/${gameId}/notes`, { targetUserId, text, dayNumber })
  },

  async getVoteInsight(gameId: number): Promise<VoteInsight> {
    const { data } = await http.get<VoteInsight>(`/game/${gameId}/vote-insight`)
    return data
  },

  /** Buys 投票傾向 for this game. Rejects with a 400 `code` (e.g. INSUFFICIENT_CREDITS). */
  async unlockVoteInsight(gameId: number): Promise<VoteInsight> {
    const { data } = await http.post<VoteInsight>(`/game/${gameId}/vote-insight/unlock`)
    return data
  },

  async startTimer(gameId: number, durationSeconds: number): Promise<void> {
    await http.post(`/game/${gameId}/timer/start`, { durationSeconds })
  },

  async getReview(gameId: string): Promise<GameReview> {
    const { data } = await http.get<GameReview>(`/game/${gameId}/review`)
    return data
  },

  /** The same game as `getReview`, cut down to what the caller themselves knew. */
  async getPlayerReview(gameId: string): Promise<PlayerReview> {
    const { data } = await http.get<PlayerReview>(`/game/${gameId}/review/me`)
    return data
  },

  async stopTimer(gameId: number): Promise<void> {
    await http.post(`/game/${gameId}/timer/stop`)
  },
}
