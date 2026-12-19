/**
 * LobbyView credits chip: the balance chip in the identity card renders only
 * once the wallet has been refreshed (credits !== null), and stays hidden
 * otherwise. Isolated from LobbyView.test.ts so mocking walletService here
 * doesn't change that file's behaviour.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import LobbyView from '@/views/LobbyView.vue'

const h = vi.hoisted(() => ({
  getWalletMock: vi.fn(),
  getLeaderboard: vi.fn(),
  getProducts: vi.fn(),
}))

vi.mock('@/services/userService', () => ({
  userService: {
    login: vi.fn(),
    loginWithGoogle: vi.fn(),
    loginWithWechat: vi.fn(),
    logout: vi.fn().mockResolvedValue(undefined),
    getProviders: vi.fn().mockResolvedValue({ google: null, wechat: null, guest: true }),
    getLeaderboard: h.getLeaderboard,
  },
}))
vi.mock('@/services/roomService', () => ({
  roomService: {
    getActiveRoom: vi.fn().mockResolvedValue(null),
    joinRoom: vi.fn(),
    createRoom: vi.fn(),
  },
}))
vi.mock('@/services/walletService', () => ({ walletService: { getWallet: h.getWalletMock } }))
vi.mock('@/services/paymentService', () => ({
  paymentService: { getProducts: h.getProducts, createCheckout: vi.fn() },
}))

function makeJwt(expSecondsFromNow: number): string {
  const header = btoa(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))
  const payload = btoa(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + expSecondsFromNow }))
  return `${header}.${payload}.sig`
}

async function mountLobby(opts: { loggedIn?: boolean; guest?: boolean } = {}) {
  if (opts.loggedIn !== false) {
    localStorage.setItem('jwt', makeJwt(3600))
    localStorage.setItem('userId', opts.guest ? 'guest:abc' : 'google:abc')
    localStorage.setItem('nickname', 'Daniel')
  }
  const pinia = createPinia()
  setActivePinia(pinia)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: LobbyView },
      { path: '/create-room', name: 'create-room', component: { template: '<div />' } },
      { path: '/room/:roomId', name: 'room', component: { template: '<div />' } },
      { path: '/account', name: 'account', component: { template: '<div />' } },
    ],
  })
  await router.push('/')
  await router.isReady()
  const wrapper = mount(LobbyView, {
    global: { plugins: [pinia, router], stubs: { Teleport: true } },
  })
  await flushPromises()
  return { wrapper, router }
}

describe('LobbyView credits chip', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    h.getWalletMock.mockReset()
    h.getLeaderboard.mockReset()
    h.getLeaderboard.mockResolvedValue({ top: [], me: null })
  })
  afterEach(() => vi.clearAllMocks())

  it('shows the credits chip with the balance once the wallet is refreshed', async () => {
    h.getWalletMock.mockResolvedValue({ balance: 250, recent: [] })
    const { wrapper } = await mountLobby()
    const chip = wrapper.find('[data-testid="credits-chip"]')
    expect(chip.exists()).toBe(true)
    expect(chip.text()).toContain('250')
    expect(chip.text()).toContain('金幣')
  })

  it('renders the chip even at a zero balance', async () => {
    h.getWalletMock.mockResolvedValue({ balance: 0, recent: [] })
    const { wrapper } = await mountLobby()
    const chip = wrapper.find('[data-testid="credits-chip"]')
    expect(chip.exists()).toBe(true)
    expect(chip.text()).toContain('0')
  })

  it('shows a negative balance as is, with the cannot-spend hint', async () => {
    h.getWalletMock.mockResolvedValue({ balance: -120, recent: [] })
    const { wrapper } = await mountLobby()
    expect(wrapper.find('[data-testid="credits-chip"]').text()).toContain('-120')
    expect(wrapper.find('[data-testid="lobby-negative-hint"]').text()).toBe(
      '餘額不足，暫時無法使用金幣',
    )
  })

  it('shows no cannot-spend hint at a zero balance', async () => {
    h.getWalletMock.mockResolvedValue({ balance: 0, recent: [] })
    const { wrapper } = await mountLobby()
    expect(wrapper.find('[data-testid="lobby-negative-hint"]').exists()).toBe(false)
  })

  it('hides the chip when the wallet fetch fails (credits stays null)', async () => {
    h.getWalletMock.mockRejectedValue(new Error('network'))
    const { wrapper } = await mountLobby()
    expect(wrapper.find('[data-testid="credits-chip"]').exists()).toBe(false)
  })
})

describe('LobbyView account menu (☰)', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    h.getWalletMock.mockReset().mockResolvedValue({ balance: 250, recent: [] })
  })
  afterEach(() => vi.clearAllMocks())

  it('is visible when logged in', async () => {
    const { wrapper } = await mountLobby()
    expect(wrapper.find('[data-testid="account-menu-btn"]').exists()).toBe(true)
  })

  it('is absent when logged out', async () => {
    const { wrapper } = await mountLobby({ loggedIn: false })
    expect(wrapper.find('[data-testid="account-menu-btn"]').exists()).toBe(false)
  })

  it('navigates to /account on click', async () => {
    const { wrapper, router } = await mountLobby()
    await wrapper.find('[data-testid="account-menu-btn"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/account')
  })

  it('shows the leaderboard to a logged-in player', async () => {
    h.getLeaderboard.mockResolvedValue({
      top: [{ rank: 1, nickname: 'Alice', score: 320, me: false }],
      me: null,
    })
    const { wrapper } = await mountLobby()
    expect(wrapper.find('[data-testid="leaderboard"]').text()).toContain('Alice')
  })

  it('shows no leaderboard, and asks for none, before login', async () => {
    const { wrapper } = await mountLobby({ loggedIn: false })
    expect(wrapper.find('[data-testid="leaderboard"]').exists()).toBe(false)
    expect(h.getLeaderboard).not.toHaveBeenCalled()
  })
})

describe('LobbyView buy sheet and legal links', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    h.getWalletMock.mockReset()
    h.getWalletMock.mockResolvedValue({ balance: 0, recent: [] })
    h.getLeaderboard.mockResolvedValue({ top: [], me: null })
    h.getProducts.mockResolvedValue([
      {
        productKey: 'value',
        name: '超值包',
        credits: 300,
        bonusCredits: 30,
        priceCents: 499,
        currency: 'aud',
      },
      {
        productKey: 'big',
        name: '豪华包',
        credits: 700,
        bonusCredits: 100,
        priceCents: 999,
        currency: 'aud',
      },
    ])
  })
  afterEach(() => vi.clearAllMocks())

  it('the ＋ 充值 button opens the shared buy sheet, and its close button closes it', async () => {
    const { wrapper } = await mountLobby()
    const btn = wrapper.get('[data-testid="buy-credits-toggle"]')
    expect(btn.text()).toBe('＋ 充值')
    expect(wrapper.find('[data-testid="buy-sheet"]').exists()).toBe(false)
    await btn.trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="buy-sheet-title"]').text()).toBe('充值金幣')
    await wrapper.get('[data-testid="buy-close"]').trigger('click')
    expect(wrapper.find('[data-testid="buy-sheet"]').exists()).toBe(false)
  })

  it('a guest sees the ＋ 充值 button; the sheet shows the guest note and no packs', async () => {
    const { wrapper } = await mountLobby({ guest: true })
    await wrapper.get('[data-testid="buy-credits-toggle"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="buy-guest-note"]').text()).toBe(
      '訪客賬號無法充值，請使用 Google 登錄。',
    )
    expect(wrapper.find('[data-testid="buy-value"]').exists()).toBe(false)
    expect(h.getProducts).not.toHaveBeenCalled()
  })

  it('shows AUD prices, the AUD line and the Terms / Refund Policy links', async () => {
    const { wrapper } = await mountLobby()
    await wrapper.get('[data-testid="buy-credits-toggle"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="buy-value"]').text()).toContain('A$4.99')
    expect(wrapper.get('[data-testid="buy-big"]').text()).toContain('A$9.99')
    expect(wrapper.get('[data-testid="buy-terms-line"]').text()).toContain('Prices in AUD.')
    expect(wrapper.get('[data-testid="buy-terms-link"]').attributes('href')).toBe('/terms.html')
    expect(wrapper.get('[data-testid="buy-refunds-link"]').attributes('href')).toBe('/refunds.html')
  })

  for (const loggedIn of [true, false]) {
    it(`shows the legal footer when ${loggedIn ? 'signed in' : 'signed out'}`, async () => {
      const { wrapper } = await mountLobby({ loggedIn })
      expect(wrapper.get('[data-testid="legal-terms"]').attributes('href')).toBe('/terms.html')
      expect(wrapper.get('[data-testid="legal-privacy"]').attributes('href')).toBe('/privacy.html')
      expect(wrapper.get('[data-testid="legal-refunds"]').attributes('href')).toBe('/refunds.html')
      expect(wrapper.get('[data-testid="legal-contact"]').attributes('href')).toBe(
        'mailto:wangdaqian08@gmail.com',
      )
    })
  }
})
