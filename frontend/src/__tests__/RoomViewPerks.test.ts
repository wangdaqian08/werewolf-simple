/**
 * Component tests for RoomView's perk panel (Phase B): catalog render,
 * activate/withdraw service calls + wallet refresh, FCFS/insufficient error
 * toast, the public shield badge on a holder's seat, and the Ready-button gate
 * while a perk request is in flight.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import RoomView from '@/views/RoomView.vue'
import { useRoomStore } from '@/stores/roomStore'
import { roomService } from '@/services/roomService'
import type { Perk, PerkActivation, Room, RoomPlayer } from '@/types'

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
    activatePerkMock: vi.fn(),
    withdrawPerkMock: vi.fn(),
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
    activatePerk: h.activatePerkMock,
    withdrawPerk: h.withdrawPerkMock,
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

const CATALOG: Perk[] = [
  {
    perkCode: 'NIGHT1_IMMUNITY',
    name: 'First Night Immunity',
    description: 'Safe night 1',
    priceCredits: 30,
  },
]

function rp(userId: string, seatIndex: number, opts: Partial<RoomPlayer> = {}): RoomPlayer {
  return { userId, nickname: userId, seatIndex, status: 'READY', isHost: false, ...opts }
}

function room(
  opts: { perksAllowed?: boolean; activations?: PerkActivation[]; u2Ready?: boolean } = {},
): Room {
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
    perkActivations: opts.activations ?? [],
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

function axiosError(status: number, error?: string, code?: string) {
  return Object.assign(new Error('request failed'), {
    isAxiosError: true,
    response: { status, data: error ? { error, ...(code ? { code } : {}) } : {} },
  })
}

describe('RoomView perk panel', () => {
  beforeEach(() => {
    localStorage.clear()
    h.getPerksMock.mockReset().mockResolvedValue(CATALOG)
    h.getRolePickMock.mockReset().mockResolvedValue({
      choice: 'NONE',
      frozenCredits: 0,
      prices: {},
      seats: { WOLF: 0, GOD: 0, VILLAGER: 0 },
    })
    h.activatePerkMock.mockReset().mockResolvedValue(undefined)
    h.withdrawPerkMock.mockReset().mockResolvedValue(undefined)
    h.getWalletMock.mockReset().mockResolvedValue({ balance: 100, recent: [] })
    h.fakeClient.onConnect = null
  })
  afterEach(() => vi.clearAllMocks())

  it('renders the catalog row with name, price and description', async () => {
    const wrapper = await mountRoom('u-host')
    const panel = wrapper.find('[data-testid="perk-panel"]')
    expect(panel.exists()).toBe(true)
    expect(panel.text()).toContain('First Night Immunity')
    expect(panel.text()).toContain('◈30')
    expect(panel.text()).toContain('Safe night 1')
  })

  it('hides the perk panel when the host disabled perks', async () => {
    const wrapper = await mountRoom('u-host', room({ perksAllowed: false }))
    expect(wrapper.find('[data-testid="perk-panel"]').exists()).toBe(false)
  })

  it('tapping a card activates it: calls roomService.activatePerk and refreshes the wallet', async () => {
    const wrapper = await mountRoom('u-host')
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(h.activatePerkMock).toHaveBeenCalledWith('1', 'NIGHT1_IMMUNITY')
    expect(h.getWalletMock).toHaveBeenCalled() // refreshWallet ran
    expect(wrapper.find('[data-testid="perk-error"]').exists()).toBe(false)
  })

  it('shows the backend error message when activation is rejected (FCFS / insufficient)', async () => {
    h.activatePerkMock.mockRejectedValue(axiosError(400, 'Perk already taken by another player'))
    const wrapper = await mountRoom('u-host')
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    const err = wrapper.find('[data-testid="perk-error"]')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain('Perk already taken by another player')
  })

  it('too few coins: says how many are missing from the server balance, and 去充值 opens the sheet for the price', async () => {
    h.activatePerkMock.mockRejectedValue(
      axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'),
    )
    const wrapper = await mountRoom('u-host') // the balance shown on mount is 100
    h.getWalletMock.mockResolvedValue({ balance: 5, recent: [] }) // the server knows better
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="perk-error"]').text()).toBe('金幣不足，還差 ◈25')
    expect(wrapper.findComponent({ name: 'BuyCreditsSheet' }).exists()).toBe(false)

    await wrapper.get('[data-testid="perk-topup"]').trigger('click')
    const sheet = wrapper.findComponent({ name: 'BuyCreditsSheet' })
    expect(sheet.props('need')).toBe(30)
    expect(sheet.props('inGame')).toBeFalsy()
  })

  it('too few coins, but the server balance now covers the price: the backend message, no 去充值', async () => {
    h.activatePerkMock.mockRejectedValue(
      axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'),
    )
    const wrapper = await mountRoom('u-host')
    h.getWalletMock.mockResolvedValue({ balance: 100, recent: [] })
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="perk-error"]').text()).toBe('Insufficient credits')
    expect(wrapper.find('[data-testid="perk-topup"]').exists()).toBe(false)
  })

  it('a slow balance read after a too-few-coins refusal keeps the cards off until the message shows', async () => {
    h.activatePerkMock.mockRejectedValue(
      axiosError(400, 'Insufficient credits', 'INSUFFICIENT_CREDITS'),
    )
    const wrapper = await mountRoom('u-host')
    let answer!: (w: { balance: number; recent: [] }) => void
    h.getWalletMock.mockReturnValue(new Promise((r) => (answer = r)))
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(
      wrapper.get('[data-testid="perk-card-NIGHT1_IMMUNITY"]').attributes('disabled'),
    ).toBeDefined()
    expect(wrapper.find('[data-testid="perk-error"]').exists()).toBe(false)
    answer({ balance: 5, recent: [] })
    await flushPromises()
    expect(wrapper.get('[data-testid="perk-error"]').text()).toBe('金幣不足，還差 ◈25')
    expect(
      wrapper.get('[data-testid="perk-card-NIGHT1_IMMUNITY"]').attributes('disabled'),
    ).toBeUndefined()
  })

  it('other refusals show no 去充值 button', async () => {
    h.activatePerkMock.mockRejectedValue(axiosError(400, 'Perk already taken by another player'))
    const wrapper = await mountRoom('u-host')
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="perk-topup"]').exists()).toBe(false)
  })

  it('falls back to a generic error message when the response carries no error field', async () => {
    h.activatePerkMock.mockRejectedValue(axiosError(400))
    const wrapper = await mountRoom('u-host')
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="perk-error"]').text()).toContain('操作失敗')
  })

  it('tapping the selected card withdraws it', async () => {
    const activations = [
      { userId: 'u2', perkCode: 'NIGHT1_IMMUNITY', perkName: 'First Night Immunity' },
    ]
    const wrapper = await mountRoom('u2', room({ activations }))
    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(h.withdrawPerkMock).toHaveBeenCalledWith('1', 'NIGHT1_IMMUNITY')
    expect(h.activatePerkMock).not.toHaveBeenCalled()
  })

  it('holding one first-night card, tapping a different card activates it and does not withdraw', async () => {
    h.getPerksMock.mockResolvedValue([
      ...CATALOG,
      {
        perkCode: 'NIGHT1_KNIFE_IMMUNITY',
        name: 'Knife Immunity',
        description: 'No knife',
        priceCredits: 20,
      },
    ])
    const activations = [
      { userId: 'u2', perkCode: 'NIGHT1_IMMUNITY', perkName: 'First Night Immunity' },
    ]
    const wrapper = await mountRoom('u2', room({ activations }))
    await wrapper.find('[data-testid="perk-card-NIGHT1_KNIFE_IMMUNITY"]').trigger('click')
    await flushPromises()
    expect(h.activatePerkMock).toHaveBeenCalledWith('1', 'NIGHT1_KNIFE_IMMUNITY')
    expect(h.withdrawPerkMock).not.toHaveBeenCalled()
  })

  it('the selected card has aria-pressed=true and shows the tick', async () => {
    const activations = [
      { userId: 'u2', perkCode: 'NIGHT1_IMMUNITY', perkName: 'First Night Immunity' },
    ]
    const wrapper = await mountRoom('u2', room({ activations }))
    const card = wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]')
    expect(card.attributes('aria-pressed')).toBe('true')
    expect(card.find('.perk-check').exists()).toBe(true)
  })

  it('a held card hides the holder line', async () => {
    const activations = [
      { userId: 'u2', perkCode: 'NIGHT1_IMMUNITY', perkName: 'First Night Immunity' },
    ]
    const wrapper = await mountRoom('u2', room({ activations }))
    expect(wrapper.find('.perk-holder').exists()).toBe(false)
  })

  it('an unselected card has aria-pressed=false and no tick', async () => {
    const wrapper = await mountRoom('u2')
    const card = wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]')
    expect(card.attributes('aria-pressed')).toBe('false')
    expect(card.find('.perk-check').exists()).toBe(false)
  })

  it('a card held by another player is disabled and shows who took it, and badges the holder seat', async () => {
    const activations = [
      { userId: 'u2', perkCode: 'NIGHT1_IMMUNITY', perkName: 'First Night Immunity' },
    ]
    const wrapper = await mountRoom('u-host', room({ activations }))
    // Non-holder host sees the perk as taken by Alice and cannot activate.
    expect(wrapper.find('[data-testid="perk-panel"]').text()).toContain('Alice')
    const card = wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]')
    expect((card.element as HTMLButtonElement).disabled).toBe(true)
    expect(card.text()).toContain('Alice')
    // Public shield badge on the holder's seat (Alice = seat 2), not elsewhere.
    expect(wrapper.find('[data-testid="perk-badge-2"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="perk-badge-2"]').text()).toContain('🛡')
    expect(wrapper.find('[data-testid="perk-badge-1"]').exists()).toBe(false)
  })

  it('disables the guest Ready button while a perk request is in flight', async () => {
    // u2 is seated but NOT_READY → the Ready button is shown.
    h.activatePerkMock.mockReturnValue(new Promise(() => {})) // never resolves
    const wrapper = await mountRoom('u2', room({ u2Ready: false }))
    const readyBtn = () => wrapper.find('button.btn-gold')
    expect((readyBtn().element as HTMLButtonElement).disabled).toBe(false)

    await wrapper.find('[data-testid="perk-card-NIGHT1_IMMUNITY"]').trigger('click')
    await wrapper.vm.$nextTick()

    expect((readyBtn().element as HTMLButtonElement).disabled).toBe(true)
  })
})
