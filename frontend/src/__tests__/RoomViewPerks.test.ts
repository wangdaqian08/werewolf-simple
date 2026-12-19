/**
 * Component tests for RoomView's perk panel and the choice before 準備:
 * counts from the server, 購買 with the too-few-coins path, the perks-off
 * note, and the sheet that opens on 準備 / 開始遊戲 when the player owns a card.
 */
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import RoomView from '@/views/RoomView.vue'
import { useRoomStore } from '@/stores/roomStore'
import { useUserStore } from '@/stores/userStore'
import { roomService } from '@/services/roomService'
import { gameService } from '@/services/gameService'
import type { Perk, PerkInventory, Room, RoomPlayer } from '@/types'
import zh from '@/i18n/locales/zh'
import en from '@/i18n/locales/en'
import { setLocale } from '@/i18n'

const h = vi.hoisted(() => {
  const fakeClient = {
    onConnect: null as null | (() => void),
    active: true,
    activate: vi.fn(),
    forceDisconnect: vi.fn(),
  }
  return {
    fakeClient,
    getPerksMock: vi.fn(),
    getInventoryMock: vi.fn(),
    buyPerkMock: vi.fn(),
    choosePerksMock: vi.fn(),
    getWalletMock: vi.fn(),
    getRolePickMock: vi.fn(),
  }
})

vi.mock('@/services/stompClient', () => ({
  createStompClient: vi.fn(() => h.fakeClient),
  subscribeToTopic: vi.fn(),
  getStompClient: () => h.fakeClient,
  disconnectStomp: vi.fn(),
}))
vi.mock('@/services/roomService', () => ({
  roomService: {
    getRoom: vi.fn(),
    claimSeat: vi.fn(),
    setReady: vi.fn(),
    leaveRoom: vi.fn(),
    kickPlayer: vi.fn(),
    getPerks: h.getPerksMock,
    getRolePick: h.getRolePickMock,
    getPerkInventory: h.getInventoryMock,
    buyPerk: h.buyPerkMock,
    choosePerks: h.choosePerksMock,
  },
}))
vi.mock('@/services/walletService', () => ({ walletService: { getWallet: h.getWalletMock } }))
vi.mock('@/services/gameService', () => ({ gameService: { startGame: vi.fn() } }))
vi.mock('@/services/http', () => ({ default: { post: vi.fn(), get: vi.fn() } }))
vi.mock('@/composables/useNavigationGuard', () => ({ useNavigationGuard: vi.fn() }))
vi.mock('@/composables/useConnectionLifecycle', () => ({ useConnectionLifecycle: vi.fn() }))

function makeJwt(expSecondsFromNow: number): string {
  const header = btoa(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))
  const payload = btoa(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + expSecondsFromNow }))
  return `${header}.${payload}.sig`
}

const IMM = 'NIGHT1_IMMUNITY'
const KNIFE = 'NIGHT1_KNIFE_IMMUNITY'
const POISON = 'NIGHT1_POISON_IMMUNITY'
const CHECK = 'NIGHT1_CHECK_IMMUNITY'
const VIP = 'VOTE_INSIGHT'

const CATALOG: Perk[] = [
  { perkCode: IMM, name: '首夜免死', description: 'knife and poison', priceCredits: 50 },
  { perkCode: KNIFE, name: '首夜免刀', description: 'knife', priceCredits: 30 },
  { perkCode: POISON, name: '首夜免毒', description: 'poison', priceCredits: 20 },
  { perkCode: CHECK, name: '首夜免查', description: 'check', priceCredits: 20 },
  { perkCode: VIP, name: '本局VIP', description: 'vip', priceCredits: 150 },
]

const inv = (owned: Record<string, number> = {}, chosen: string[] = []): PerkInventory => ({
  owned,
  chosen,
})

function rp(userId: string, seatIndex: number, opts: Partial<RoomPlayer> = {}): RoomPlayer {
  return { userId, nickname: userId, seatIndex, status: 'READY', isHost: false, ...opts }
}

function room(opts: { perksAllowed?: boolean; u2Ready?: boolean } = {}): Room {
  return {
    roomId: '1',
    roomCode: '123',
    hostId: 'u-host',
    status: 'WAITING',
    config: {
      totalPlayers: 4,
      wolfCount: 2,
      roles: ['WEREWOLF', 'VILLAGER'],
      perksAllowed: opts.perksAllowed,
    },
    players: [
      rp('u-host', 1, { nickname: 'Host', isHost: true }),
      rp('u2', 2, { nickname: 'Alice', status: opts.u2Ready === false ? 'NOT_READY' : 'READY' }),
      rp('u3', 3, { nickname: 'Bob' }),
      rp('u4', 4, { nickname: 'Carol' }),
    ],
  }
}

async function mountRoom(myUserId: string, r: Room = room()) {
  localStorage.setItem('jwt', makeJwt(3600))
  localStorage.setItem('userId', myUserId)
  localStorage.setItem('nickname', myUserId)
  const pinia = createPinia()
  setActivePinia(pinia)
  useRoomStore().setRoom(r)
  vi.mocked(roomService.getRoom).mockResolvedValue(r) // RoomView re-reads the room on mount
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: { template: '<div />' } },
      { path: '/room/:roomId', name: 'room', component: RoomView },
      { path: '/game/:gameId', name: 'game', component: { template: '<div />' } },
    ],
  })
  await router.push('/room/1')
  await router.isReady()
  const wrapper = mount(RoomView, {
    global: { plugins: [pinia, router], stubs: { BuyCreditsSheet: true } },
  })
  await flushPromises()
  return wrapper
}

/** A guest who is seated and not ready yet, so the 準備 button shows. */
const mountGuest = (r: Room = room({ u2Ready: false })) => mountRoom('u2', r)

function axiosError(status: number, error?: string, code?: string) {
  return Object.assign(new Error('request failed'), {
    isAxiosError: true,
    response: { status, data: error ? { error, ...(code ? { code } : {}) } : {} },
  })
}

// No answer at all (network down, timeout): axios gives no response.
const networkError = () => Object.assign(new Error('Network Error'), { isAxiosError: true })

const checked = (w: VueWrapper, code: string) =>
  w.get(`[data-testid="perk-opt-${code}"]`).attributes('aria-checked')

describe('RoomView perk panel', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    h.getPerksMock.mockReset().mockResolvedValue(CATALOG)
    h.getInventoryMock.mockReset().mockResolvedValue(inv())
    h.buyPerkMock.mockReset().mockResolvedValue(inv())
    h.choosePerksMock.mockReset().mockResolvedValue(inv())
    h.getRolePickMock.mockReset().mockResolvedValue({
      choice: 'NONE',
      frozenCredits: 0,
      prices: {},
      seats: { WOLF: 0, GOD: 0, VILLAGER: 0 },
    })
    h.getWalletMock.mockReset().mockResolvedValue({ balance: 100, recent: [] })
    vi.mocked(roomService.setReady).mockReset().mockResolvedValue(undefined)
    vi.mocked(gameService.startGame)
      .mockReset()
      .mockResolvedValue(undefined as never)
    h.fakeClient.onConnect = null
  })
  afterEach(() => vi.clearAllMocks())

  // ── counts and 購買 ────────────────────────────────────────────────────────

  it('each card shows how many I own and no holder', async () => {
    h.getInventoryMock.mockResolvedValue(inv({ [IMM]: 1, [POISON]: 2 }))
    const w = await mountGuest()
    const panel = w.get('[data-testid="perk-panel"]')
    expect(panel.text()).toContain('道具')
    expect(panel.text()).not.toContain('背包')
    expect(panel.text()).toContain('首夜免死 · ◈50')
    expect(w.get(`[data-testid="perk-count-${IMM}"]`).text()).toBe('×1')
    expect(w.get(`[data-testid="perk-count-${KNIFE}"]`).text()).toBe('×0')
    expect(w.get(`[data-testid="perk-count-${POISON}"]`).text()).toBe('×2')
    expect(w.find('.perk-holder').exists()).toBe(false)
    expect(w.find('[data-testid^="perk-badge-"]').exists()).toBe(false)
  })

  it('a buy that goes through says 購買成功, with the count from the server', async () => {
    const w = await mountGuest()
    h.buyPerkMock.mockResolvedValue(inv({ [KNIFE]: 3 }))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(h.buyPerkMock).toHaveBeenCalledWith('1', KNIFE, expect.any(String))
    expect(w.get(`[data-testid="perk-count-${KNIFE}"]`).text()).toBe('×3')
    expect(w.get('[data-testid="perk-success"]').text()).toBe('購買成功')
    expect(w.find('[data-testid="perk-error"]').exists()).toBe(false)
    expect(h.getWalletMock).toHaveBeenCalled() // balance chip refreshed
  })
  it('too few coins: says how many are missing from the server balance, and 去充值 opens the sheet for the price', async () => {
    h.buyPerkMock.mockRejectedValue(axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'))
    const w = await mountGuest() // the balance shown on mount is 100
    h.getWalletMock.mockResolvedValue({ balance: 5, recent: [] }) // the server knows better
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe('金幣不足，還差 ◈25')
    expect(w.findComponent({ name: 'BuyCreditsSheet' }).exists()).toBe(false)

    await w.get('[data-testid="perk-topup"]').trigger('click')
    const sheet = w.findComponent({ name: 'BuyCreditsSheet' })
    expect(sheet.props('need')).toBe(30)
    expect(sheet.props('inGame')).toBeFalsy()
  })

  it('too few coins, but the server balance now covers the price: the translated text, no 去充值', async () => {
    h.buyPerkMock.mockRejectedValue(axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'))
    const w = await mountGuest()
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe('金幣不足')
    expect(w.find('[data-testid="perk-topup"]').exists()).toBe(false)
  })

  it('too few coins, and the balance read fails: says so, with no number and no 去充值', async () => {
    h.buyPerkMock.mockRejectedValue(axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'))
    h.getWalletMock.mockResolvedValue({ balance: 10, recent: [] }) // read on mount, then out of date
    const w = await mountGuest()
    h.getWalletMock.mockRejectedValue(new Error('offline'))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe('金幣不足（暫時無法讀取餘額）')
    expect(w.find('[data-testid="perk-topup"]').exists()).toBe(false)
  })

  it('perks switched off clears the buy message', async () => {
    const turnPerksOff = async () => {
      const r = useRoomStore().room!
      useRoomStore().setRoom({ ...r, config: { ...r.config, perksAllowed: false } }) // the host's switch, via the room broadcast
      await flushPromises()
    }
    // a success message
    let w = await mountGuest()
    h.buyPerkMock.mockResolvedValueOnce(inv({ [KNIFE]: 1 }))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="perk-success"]').exists()).toBe(true)
    await turnPerksOff()
    expect(w.find('[data-testid="perk-success"]').exists()).toBe(false)
    w.unmount()

    // an error box with 去充值
    w = await mountGuest()
    h.buyPerkMock.mockRejectedValueOnce(
      axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'),
    )
    h.getWalletMock.mockResolvedValue({ balance: 5, recent: [] })
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="perk-error"]').exists()).toBe(true)
    expect(w.find('[data-testid="perk-topup"]').exists()).toBe(true)
    await turnPerksOff()
    expect(w.find('[data-testid="perk-error"]').exists()).toBe(false)
    expect(w.find('[data-testid="perk-topup"]').exists()).toBe(false)
  })

  it('no answer, then the resend with the same id goes through: 購買成功', async () => {
    const w = await mountGuest()
    h.buyPerkMock.mockRejectedValueOnce(networkError()).mockResolvedValueOnce(inv({ [KNIFE]: 1 }))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    const ids = h.buyPerkMock.mock.calls.map((c) => c[2])
    expect(ids).toHaveLength(2)
    expect(ids[1]).toBe(ids[0])
    expect(w.get(`[data-testid="perk-count-${KNIFE}"]`).text()).toBe('×1')
    expect(w.get('[data-testid="perk-success"]').text()).toBe('購買成功')
    expect(w.find('[data-testid="perk-error"]').exists()).toBe(false)
  })

  it('no answer, then the resend is refused: shows the reason', async () => {
    const w = await mountGuest()
    h.buyPerkMock
      .mockRejectedValueOnce(networkError())
      .mockRejectedValueOnce(axiosError(400, 'Perks are disabled in this room', 'PERKS_DISABLED'))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe(zh.room.perkErrors.PERKS_DISABLED)
    expect(w.find('[data-testid="perk-success"]').exists()).toBe(false)
  })

  it('no answer twice: says the purchase is unconfirmed, reads the cards again, and the next tap reuses the id', async () => {
    const w = await mountGuest()
    h.getWalletMock.mockClear()
    h.buyPerkMock
      .mockRejectedValueOnce(networkError())
      .mockRejectedValueOnce(networkError())
      .mockResolvedValueOnce(inv({ [KNIFE]: 1 }))
    h.getInventoryMock.mockResolvedValue(inv({ [KNIFE]: 1 })) // the buy went through; both answers were lost
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe(
      '網路不穩，無法確認是否購買成功。請重試，不會重複扣款。',
    )
    expect(w.find('[data-testid="perk-success"]').exists()).toBe(false)
    expect(w.get(`[data-testid="perk-count-${KNIFE}"]`).text()).toBe('×1')
    expect(h.getWalletMock).toHaveBeenCalled()
    expect(w.get('.perk-error-row').classes()).toContain('short') // the boxed message, as in the prototype

    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    const ids = h.buyPerkMock.mock.calls.map((c) => c[2])
    expect(ids[2]).toBe(ids[0])
  })
  it('a buy with no answer keeps its id across a reload: the next tap reuses it', async () => {
    const first = await mountGuest()
    h.buyPerkMock
      .mockRejectedValueOnce(networkError())
      .mockRejectedValueOnce(networkError())
      .mockResolvedValueOnce(inv({ [KNIFE]: 1 }))
    await first.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    first.unmount() // the page reloads

    const again = await mountGuest()
    await again.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    const ids = h.buyPerkMock.mock.calls.map((c) => c[2])
    expect(ids[2]).toBe(ids[0])
  })

  it('damaged stored buy ids are ignored: the buy is sent with a fresh id', async () => {
    for (const bad of ['null', '5', '"x"', `{"${KNIFE}":7}`]) {
      sessionStorage.setItem('perkBuyIds:u2', bad) // u2 is mountGuest's player
      h.buyPerkMock.mockClear()
      const w = await mountGuest()
      await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
      await flushPromises()
      expect(h.buyPerkMock).toHaveBeenCalledWith('1', KNIFE, expect.any(String))
      expect(w.get(`[data-testid="perk-buy-${KNIFE}"]`).attributes('disabled')).toBeUndefined()
      w.unmount()
    }
  })

  it('storage that refuses to save does not block or confuse a buy', async () => {
    const real = sessionStorage
    vi.stubGlobal('sessionStorage', {
      getItem: () => null,
      removeItem: () => {},
      setItem: () => {
        throw new Error('QuotaExceededError')
      },
    })
    try {
      const w = await mountGuest()
      h.buyPerkMock.mockResolvedValue(inv({ [KNIFE]: 1 }))
      await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
      await flushPromises()
      expect(h.buyPerkMock).toHaveBeenCalledTimes(1)
      expect(w.get(`[data-testid="perk-count-${KNIFE}"]`).text()).toBe('×1')
      expect(w.find('[data-testid="perk-error"]').exists()).toBe(false)
      expect(w.get(`[data-testid="perk-buy-${KNIFE}"]`).attributes('disabled')).toBeUndefined()
    } finally {
      vi.stubGlobal('sessionStorage', real) // only this one: setup.ts stubs localStorage too
    }
  })

  it('storage that throws on read does not block a buy', async () => {
    const real = sessionStorage
    vi.stubGlobal('sessionStorage', {
      getItem: (key: string) => {
        if (key.startsWith('perkBuyIds')) throw new Error('SecurityError')
        return null
      },
      setItem: () => {},
      removeItem: () => {},
    })
    try {
      const w = await mountGuest()
      h.buyPerkMock.mockResolvedValue(inv({ [KNIFE]: 1 }))
      await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
      await flushPromises()
      expect(h.buyPerkMock).toHaveBeenCalledWith('1', KNIFE, expect.any(String))
      expect(w.get('[data-testid="perk-success"]').text()).toBe('購買成功')
    } finally {
      vi.stubGlobal('sessionStorage', real) // only this one: setup.ts stubs localStorage too
    }
  })

  it('no pending id leaves no stored key behind', async () => {
    const w = await mountGuest()
    h.buyPerkMock.mockResolvedValue(inv({ [KNIFE]: 1 }))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(sessionStorage.getItem('perkBuyIds:u2')).toBeNull()
  })

  it('an answered buy is forgotten across a reload: the next tap sends a new id', async () => {
    h.buyPerkMock
      .mockResolvedValueOnce(inv({ [KNIFE]: 1 }))
      .mockRejectedValueOnce(axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'))
      .mockResolvedValueOnce(inv({ [KNIFE]: 2 }))
    for (let i = 0; i < 3; i++) {
      const w = await mountGuest() // a reload before each tap
      await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
      await flushPromises()
      w.unmount()
    }
    const ids = h.buyPerkMock.mock.calls.map((c) => c[2])
    expect(new Set(ids).size).toBe(3)
  })

  it('a pending id belongs to its player: after a real logout another player gets a new id, the first gets theirs back', async () => {
    const notReady = room({ u2Ready: false })
    notReady.players[2] = { ...notReady.players[2]!, status: 'NOT_READY' } // u3 can buy too
    h.buyPerkMock
      .mockRejectedValueOnce(networkError())
      .mockRejectedValueOnce(networkError())
      .mockResolvedValue(inv({ [KNIFE]: 1 }))
    for (const user of ['u2', 'u3', 'u2']) {
      const w = await mountRoom(user, notReady)
      await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
      await flushPromises()
      w.unmount()
      await useUserStore().logout() // the real logout, then the next player logs in on this tab
    }
    const [u2First, , u3, u2Again] = h.buyPerkMock.mock.calls.map((c) => c[2])
    expect(u3).not.toBe(u2First)
    expect(u2Again).toBe(u2First)
  })
  it('a refusal ends the request id: the next buy sends a new one', async () => {
    const w = await mountGuest()
    h.buyPerkMock
      .mockRejectedValueOnce(axiosError(400, 'Perks are disabled in this room', 'PERKS_DISABLED'))
      .mockResolvedValueOnce(inv({ [KNIFE]: 1 }))
    for (let i = 0; i < 2; i++) {
      await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
      await flushPromises()
    }
    const ids = h.buyPerkMock.mock.calls.map((c) => c[2])
    expect(ids[1]).toEqual(expect.any(String))
    expect(ids[1]).not.toBe(ids[0])
  })

  it('a 5xx answer is an unknown outcome too: resent with the same id', async () => {
    const w = await mountGuest()
    h.buyPerkMock
      .mockRejectedValueOnce(axiosError(502, 'Bad Gateway'))
      .mockResolvedValueOnce(inv({ [KNIFE]: 1 }))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    const ids = h.buyPerkMock.mock.calls.map((c) => c[2])
    expect(ids).toHaveLength(2)
    expect(ids[1]).toBe(ids[0])
    expect(w.get('[data-testid="perk-success"]').text()).toBe('購買成功')
  })
  it('a slow balance read after a too-few-coins refusal keeps the cards off until the message shows', async () => {
    h.buyPerkMock.mockRejectedValue(axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'))
    const w = await mountGuest()
    let answer!: (v: { balance: number; recent: [] }) => void
    h.getWalletMock.mockReturnValue(new Promise((r) => (answer = r)))
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.get(`[data-testid="perk-buy-${KNIFE}"]`).attributes('disabled')).toBeDefined()
    expect(w.find('[data-testid="perk-error"]').exists()).toBe(false)
    answer({ balance: 5, recent: [] })
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe('金幣不足，還差 ◈25')
    expect(w.get(`[data-testid="perk-buy-${KNIFE}"]`).attributes('disabled')).toBeUndefined()
  })

  it('other refusals show the translated code and no 去充值 button', async () => {
    h.buyPerkMock.mockRejectedValue(
      axiosError(400, 'Perks are disabled in this room', 'PERKS_DISABLED'),
    )
    const w = await mountGuest()
    await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe('本房間未開放道具')
    expect(w.find('[data-testid="perk-topup"]').exists()).toBe(false)
  })

  it('an unknown or missing code shows 操作失敗, never the backend text', async () => {
    const w = await mountGuest()
    for (const code of ['SOMETHING_NEW', undefined]) {
      h.buyPerkMock.mockRejectedValueOnce(axiosError(400, 'Some English text', code))
      await w.get(`[data-testid="perk-buy-${KNIFE}"]`).trigger('click')
      await flushPromises()
      expect(w.get('[data-testid="perk-error"]').text()).toBe('操作失敗')
    }
  })

  it('every perk error code has a zh and an en text', () => {
    // The codes PerkController sends; ROLE_PICK_* only come from the role-pick calls.
    const src = readFileSync(
      join(process.cwd(), '../backend/src/main/kotlin/com/werewolf/controller/PerkController.kt'),
      'utf8',
    )
    const codes = [...src.matchAll(/is \w+Exception -> "([A-Z_]+)"/g)]
      .map((m) => m[1] ?? '')
      .filter((c) => !c.startsWith('ROLE_PICK_'))
    expect(codes).toContain('INSUFFICIENT_CREDITS')
    for (const locale of [zh, en]) {
      expect(Object.keys(locale.room.perkErrors).sort()).toEqual([...codes].sort())
    }
  })

  it('perks off: 購買 is disabled with the note, and 準備 gets ready without the sheet', async () => {
    h.getInventoryMock.mockResolvedValue(inv({ [IMM]: 1 }))
    const w = await mountGuest(room({ perksAllowed: false, u2Ready: false }))
    expect(w.get('[data-testid="perks-off-note"]').text()).toBe(
      '本房間未開放道具：本局不能使用，也不能購買。你的道具會保留。',
    )
    for (const p of CATALOG) {
      expect(w.get(`[data-testid="perk-buy-${p.perkCode}"]`).attributes('disabled')).toBeDefined()
    }
    expect(w.get(`[data-testid="perk-count-${IMM}"]`).text()).toBe('×1')
    h.getInventoryMock.mockClear()
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="perk-sheet"]').exists()).toBe(false)
    expect(h.getInventoryMock).not.toHaveBeenCalled()
    expect(h.choosePerksMock).not.toHaveBeenCalled()
    expect(roomService.setReady).toHaveBeenCalledWith(true, '1')
  })

  // ── the choice before 準備 ───────────────────────────────────────────────────

  it('no cards: 準備 gets ready without the sheet', async () => {
    const w = await mountGuest()
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="perk-sheet"]').exists()).toBe(false)
    expect(h.choosePerksMock).not.toHaveBeenCalled()
    expect(roomService.setReady).toHaveBeenCalledWith(true, '1')
  })

  it('one card: the same sheet, with that card chosen', async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockResolvedValue(inv({ [POISON]: 1 }))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="perk-sheet"]').exists()).toBe(true)
    expect(roomService.setReady).not.toHaveBeenCalled()
    expect(checked(w, POISON)).toBe('true')
    expect(checked(w, 'none')).toBe('false')
    expect(w.find(`[data-testid="perk-opt-${IMM}"]`).exists()).toBe(false) // not owned

    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(h.choosePerksMock).toHaveBeenCalledWith('1', [POISON])
    expect(roomService.setReady).toHaveBeenCalledWith(true, '1')
    expect(w.find('[data-testid="perk-sheet"]').exists()).toBe(false)
  })

  it('several cards: the strongest first-night card and 免查 are chosen by default', async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockResolvedValue(inv({ [IMM]: 1, [POISON]: 2, [CHECK]: 1 }))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(checked(w, IMM)).toBe('true')
    expect(checked(w, POISON)).toBe('false')
    expect(checked(w, CHECK)).toBe('true')
    expect(w.get(`[data-testid="perk-opt-${POISON}"]`).text()).toContain('×2')

    // A different first-night card replaces the first; 不使用 clears it.
    await w.get(`[data-testid="perk-opt-${POISON}"]`).trigger('click')
    expect(checked(w, IMM)).toBe('false')
    expect(checked(w, POISON)).toBe('true')
    await w.get('[data-testid="perk-opt-none"]').trigger('click')
    await w.get(`[data-testid="perk-opt-${CHECK}"]`).trigger('click')
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(h.choosePerksMock).toHaveBeenCalledWith('1', [])
  })

  it('本局VIP is a tick of its own, on by default, chosen with a first-night card and 免查', async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockResolvedValue(inv({ [IMM]: 1, [CHECK]: 1, [VIP]: 1 }))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.get(`[data-testid="perk-opt-${VIP}"]`).attributes('role')).toBe('checkbox')
    expect(checked(w, VIP)).toBe('true')
    expect(checked(w, IMM)).toBe('true')
    expect(w.get(`[data-testid="perk-opt-${VIP}"]`).text()).toContain(
      '×1 · 對局傾向 ＋ 超長發言時長',
    )

    // Untick it, tick it again, untick: only its own tick changes.
    await w.get(`[data-testid="perk-opt-${VIP}"]`).trigger('click')
    await w.get(`[data-testid="perk-opt-${VIP}"]`).trigger('click')
    expect(checked(w, VIP)).toBe('true')
    await w.get(`[data-testid="perk-opt-${VIP}"]`).trigger('click')
    expect(checked(w, VIP)).toBe('false')
    expect(checked(w, CHECK)).toBe('true')
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(h.choosePerksMock).toHaveBeenCalledWith('1', [IMM, CHECK])
  })

  it('only a 本局VIP card: the sheet shows its tick alone', async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockResolvedValue(inv({ [VIP]: 2 }))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.findAll('[data-testid^="perk-opt-"]').map((o) => o.attributes('data-testid'))).toEqual(
      [`perk-opt-${VIP}`],
    )
    expect(checked(w, VIP)).toBe('true')
    expect(w.get('[data-testid="perk-sheet"]').text()).not.toContain('另外可加')
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(h.choosePerksMock).toHaveBeenCalledWith('1', [VIP])
  })

  it('ready again after 取消準備: the sheet starts from the earlier choice', async () => {
    const w = await mountGuest()
    // The earlier choice (免毒, no 免查) is still chosen in this room.
    h.getInventoryMock.mockResolvedValue(inv({ [IMM]: 1, [CHECK]: 1 }, [POISON]))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(checked(w, POISON)).toBe('true')
    expect(checked(w, IMM)).toBe('false')
    expect(checked(w, CHECK)).toBe('false')
    expect(w.get(`[data-testid="perk-opt-${POISON}"]`).text()).toContain('×1')
  })

  it('the counts fail to load on 準備: a message, and no ready', async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockRejectedValue(new Error('network'))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-error"]').text()).toBe('讀取道具失敗，請再試一次')
    expect(w.find('[data-testid="perk-sheet"]').exists()).toBe(false)
    expect(roomService.setReady).not.toHaveBeenCalled()
  })

  it('a refused choice shows the message and does not get ready', async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockResolvedValue(inv({ [KNIFE]: 1 }))
    h.choosePerksMock.mockRejectedValue(
      axiosError(400, 'No NIGHT1_KNIFE_IMMUNITY card to choose', 'PERK_NOT_OWNED'),
    )
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-sheet-error"]').text()).toBe('你沒有這張卡')
    expect(w.find('[data-testid="perk-sheet"]').exists()).toBe(true)
    expect(roomService.setReady).not.toHaveBeenCalled()
  })

  it('a slow count read on 準備 keeps the button off and sends ready once', async () => {
    const w = await mountGuest()
    let answer!: (v: PerkInventory) => void
    h.getInventoryMock.mockClear().mockReturnValue(new Promise((r) => (answer = r)))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="ready-btn"]').attributes('disabled')).toBeDefined()
    await w.get('[data-testid="ready-btn"]').trigger('click') // ignored while off
    answer(inv())
    await flushPromises()
    expect(h.getInventoryMock).toHaveBeenCalledTimes(1)
    expect(roomService.setReady).toHaveBeenCalledTimes(1)
  })

  it('confirm tapped twice sends one choice and one ready', async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockResolvedValue(inv({ [KNIFE]: 1 }))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    let answer!: (v: PerkInventory) => void
    h.choosePerksMock.mockReturnValue(new Promise((r) => (answer = r)))
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    answer(inv({}, [KNIFE]))
    await flushPromises()
    expect(h.choosePerksMock).toHaveBeenCalledTimes(1)
    expect(roomService.setReady).toHaveBeenCalledTimes(1)
  })

  it('the host chooses in the sheet before the game starts', async () => {
    const w = await mountRoom('u-host')
    h.getInventoryMock.mockResolvedValue(inv({ [KNIFE]: 1 }))
    const order: string[] = []
    h.choosePerksMock.mockImplementation(async () => {
      order.push('choose')
      return inv({}, [KNIFE])
    })
    vi.mocked(gameService.startGame).mockImplementation(async () => {
      order.push('start')
      return undefined as never
    })
    await w.get('[data-testid="start-game-btn"]').trigger('click')
    await flushPromises()
    expect(gameService.startGame).not.toHaveBeenCalled()
    expect(checked(w, KNIFE)).toBe('true')
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(h.choosePerksMock).toHaveBeenCalledWith('1', [KNIFE])
    expect(order).toEqual(['choose', 'start'])
  })

  it('card names and descriptions come from the locale, not the server text', async () => {
    // What the database sends (V52 / E2ePerkSeeder): Simplified Chinese.
    h.getPerksMock.mockResolvedValue([
      {
        perkCode: IMM,
        name: '首夜免死',
        description:
          '第一夜狼人的刀和女巫的毒都杀不死你（与被救无法区分）。没用上的道具留到下一局。',
        priceCredits: 50,
      },
      {
        perkCode: CHECK,
        name: '首夜免查',
        description: '第一夜预言家查验你时，只会看到"无法查验"。没用上的道具留到下一局。',
        priceCredits: 20,
      },
    ])
    h.getInventoryMock.mockResolvedValue(inv({ [IMM]: 1, [CHECK]: 1 }))
    h.choosePerksMock.mockResolvedValue(inv({}, [IMM, CHECK]))
    const zhPanel = (await mountGuest()).get('[data-testid="perk-panel"]').text()
    expect(zhPanel).toContain('第一夜狼人的刀和女巫的毒都殺不死你（與被救無法區分）')
    expect(zhPanel).toContain('只會看到「無法查驗」')
    expect(zhPanel).not.toMatch(/杀|与|没|预|验|无/)

    setLocale('en')
    const w = await mountGuest()
    const enPanel = w.get('[data-testid="perk-panel"]').text()
    expect(enPanel).toContain('First-night immunity · ◈50')
    expect(enPanel).toContain('First-night check immunity · ◈20')
    expect(enPanel).toContain("neither the wolves' knife nor the witch's poison can kill you")
    expect(enPanel).not.toMatch(/\p{Script=Han}/u)
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    expect(w.get(`[data-testid="perk-opt-${IMM}"]`).text()).toContain('First-night immunity')
    expect(w.get(`[data-testid="perk-opt-${CHECK}"]`).text()).toContain(
      'First-night check immunity',
    )
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-using"]').text()).toContain('First-night immunity')
    expect(w.get('[data-testid="perk-using"]').text()).not.toMatch(/\p{Script=Han}/u)
  })

  it("after ready the panel shows this game's cards", async () => {
    const w = await mountGuest()
    h.getInventoryMock.mockResolvedValue(inv({ [IMM]: 1, [POISON]: 1, [CHECK]: 1 }))
    h.choosePerksMock.mockResolvedValue(inv({ [POISON]: 1 }, [IMM, CHECK]))
    await w.get('[data-testid="ready-btn"]').trigger('click')
    await flushPromises()
    await w.get('[data-testid="perk-sheet-confirm"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="perk-using"]').text()).toContain('本局使用：首夜免死 ＋ 首夜免查')
    // A chosen card is still mine until the game uses it.
    expect(w.get(`[data-testid="perk-count-${IMM}"]`).text()).toBe('×1')
    // Buying waits until the player cancels ready.
    expect(w.get(`[data-testid="perk-buy-${IMM}"]`).attributes('disabled')).toBeDefined()
  })
})
