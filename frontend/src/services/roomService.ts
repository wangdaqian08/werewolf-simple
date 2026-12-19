import http from './http'
import type {
  CreateRoomRequest,
  JoinRoomRequest,
  Perk,
  PerkInventory,
  Room,
  RolePickChoice,
  RolePickView,
} from '@/types'

// A card buy gives up early (owner 2026-12-19): the room resends once with the same id, then says
// it is unconfirmed, so a lost answer shows within 30 s instead of 120 s (the default is 60 s).
const BUY_TIMEOUT_MS = 15_000

export const roomService = {
  async createRoom(req: CreateRoomRequest): Promise<Room> {
    const { data } = await http.post<Room>('/room/create', req)
    return data
  },

  async joinRoom(req: JoinRoomRequest): Promise<Room> {
    const { data } = await http.post<Room>('/room/join', req)
    return data
  },

  async leaveRoom(roomId: string): Promise<void> {
    await http.post('/room/leave', { roomId: Number(roomId) })
  },

  async getRoom(roomId: string): Promise<Room> {
    const { data } = await http.get<Room>(`/room/${roomId}`)
    return data
  },

  /**
   * The active room the current user belongs to (for quick rejoin after closing
   * the app), or null if none. Backend returns 204 No Content when there is no
   * active room.
   */
  async getActiveRoom(): Promise<Room | null> {
    const { data, status } = await http.get<Room>('/room/active', {
      validateStatus: (s) => s === 200 || s === 204,
    })
    return status === 204 ? null : data
  },

  async setReady(ready: boolean, roomId: string): Promise<void> {
    await http.post('/room/ready', { ready, roomId: Number(roomId) })
  },

  async claimSeat(seatIndex: number, roomId: string): Promise<void> {
    await http.post('/room/seat', { seatIndex, roomId: Number(roomId) })
  },

  /** Host changes seats / wolves / roles of a WAITING room; returns the updated room. */
  async updateBoard(
    roomId: string,
    board: { totalPlayers: number; wolfCount: number; roles: string[] },
  ): Promise<Room> {
    const { data } = await http.post<Room>('/room/board', { roomId: Number(roomId), ...board })
    return data
  },

  async kickPlayer(roomId: string, targetUserId: string): Promise<void> {
    await http.post('/room/kick', { roomId: Number(roomId), targetUserId })
  },

  async getPerks(): Promise<Perk[]> {
    const { data } = await http.get<Perk[]>('/perks')
    return data
  },

  /** My cards; with [roomId], also the kinds I chose for that room. */
  async getPerkInventory(roomId?: string): Promise<PerkInventory> {
    const { data } = await http.get<PerkInventory>('/perks/inventory', {
      params: roomId ? { roomId: Number(roomId) } : {},
    })
    return data
  },

  /** Buys one card (charged now); returns my cards after the buy. */
  async buyPerk(roomId: string, perkCode: string, requestId: string): Promise<PerkInventory> {
    const { data } = await http.post<PerkInventory>(
      '/room/perk/buy',
      { roomId: Number(roomId), perkCode, requestId },
      { timeout: BUY_TIMEOUT_MS },
    )
    return data
  },

  /** Chooses this game's cards (replaces an earlier choice); returns my cards after it. */
  async choosePerks(roomId: string, perkCodes: string[]): Promise<PerkInventory> {
    const { data } = await http.post<PerkInventory>('/room/perk/choose', {
      roomId: Number(roomId),
      perkCodes,
    })
    return data
  },

  async getRolePick(roomId: string): Promise<RolePickView> {
    const { data } = await http.get<RolePickView>(`/room/${roomId}/role-pick`)
    return data
  },

  async chooseRolePick(roomId: string, choice: RolePickChoice): Promise<RolePickView> {
    const { data } = await http.post<RolePickView>('/room/role-pick', {
      roomId: Number(roomId),
      choice,
    })
    return data
  },
}
