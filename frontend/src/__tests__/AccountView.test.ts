/**
 * Component tests for AccountView (/account): the three sections + balance,
 * my perk counts, the perk status badges, the guest payments gate (note shown, orders
 * never fetched), back navigation, and the per-section error fallback when
 * the wallet fetch fails.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import AccountView from '@/views/AccountView.vue'
import { MOCK_USER_STATS } from '@/mocks/data'
import { setLocale } from '@/i18n'
import type { MyPerkActivation, PaymentOrderSummary, Wallet } from '@/types'

const h = vi.hoisted(() => ({
  getWalletMock: vi.fn(),
  getMyPerksMock: vi.fn(),
  listOrdersMock: vi.fn(),
  getOrderMock: vi.fn(),
  isAdminMock: vi.fn(),
  getStatsMock: vi.fn(),
  requestRefundMock: vi.fn(),
  getPerksMock: vi.fn(),
  getInventoryMock: vi.fn(),
}))

vi.mock('@/services/walletService', () => ({
  walletService: { getWallet: h.getWalletMock, getMyPerks: h.getMyPerksMock },
}))
vi.mock('@/services/paymentService', () => ({
  paymentService: {
    listOrders: h.listOrdersMock,
    getOrder: h.getOrderMock,
    requestRefund: h.requestRefundMock,
  },
}))
vi.mock('@/services/roomService', () => ({
  roomService: { getPerks: h.getPerksMock, getPerkInventory: h.getInventoryMock },
}))
vi.mock('@/services/userService', () => ({
  userService: { getStats: h.getStatsMock },
}))
vi.mock('@/services/adminService', () => ({
  adminService: { isAdmin: h.isAdminMock },
}))

function makeJwt(expSecondsFromNow: number): string {
  const header = btoa(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))
  const payload = btoa(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + expSecondsFromNow }))
  return `${header}.${payload}.sig`
}

const WALLET: Wallet = {
  balance: 250,
  recent: [
    {
      type: 'PERK_SPEND',
      amount: -30,
      balanceAfter: 220,
      note: null,
      createdAt: '2026-06-10T20:00:00',
    },
    {
      type: 'GAME_REWARD',
      amount: 20,
      balanceAfter: 250,
      note: null,
      createdAt: '2026-06-09T22:15:00',
    },
  ],
}

function perk(
  status: MyPerkActivation['status'],
  settledAt: string | null = null,
): MyPerkActivation {
  return {
    perkCode: 'NIGHT1_IMMUNITY',
    perkName: '首夜免死',
    status,
    pricePaid: 30,
    roomId: 1,
    gameId: 101,
    createdAt: '2026-06-10T20:00:00',
    settledAt,
  }
}

const ORDERS: PaymentOrderSummary[] = [
  {
    orderNo: 'WW1',
    productKey: 'test-starter',
    productName: 'Starter Pack',
    credits: 100,
    amountCents: 499,
    currency: 'aud',
    status: 'COMPLETED',
    createdAt: '2026-06-10T19:55:00',
  },
  {
    orderNo: 'WW2',
    productKey: 'test-value',
    productName: 'Value Pack',
    credits: 300,
    amountCents: 999,
    currency: 'usd',
    status: 'CREATED',
    createdAt: '2026-06-09T10:00:00',
  },
  {
    orderNo: 'WW3',
    productKey: 'test-big',
    productName: 'Big Pack',
    credits: 700,
    amountCents: 1999,
    currency: 'usd',
    status: 'EXPIRED',
    createdAt: '2026-06-08T10:00:00',
  },
  {
    orderNo: 'WW4',
    productKey: 'test-fail',
    productName: 'Fail Pack',
    credits: 100,
    amountCents: 499,
    currency: 'usd',
    status: 'FAILED',
    createdAt: '2026-06-07T10:00:00',
  },
  {
    orderNo: 'WW5',
    productKey: 'test-euro',
    productName: 'Euro Pack',
    credits: 100,
    amountCents: 999,
    currency: 'eur',
    status: 'COMPLETED',
    createdAt: '2026-06-06T10:00:00',
  },
]

async function mountAccount(userId = 'google:abc') {
  localStorage.setItem('jwt', makeJwt(3600))
  localStorage.setItem('userId', userId)
  localStorage.setItem('nickname', 'Daniel')
  const pinia = createPinia()
  setActivePinia(pinia)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: { template: '<div />' } },
      { path: '/account', name: 'account', component: AccountView },
      { path: '/admin', name: 'admin', component: { template: '<div />' } },
      { path: '/help', name: 'help', component: { template: '<div />' } },
    ],
  })
  await router.push('/account')
  await router.isReady()
  const wrapper = mount(AccountView, {
    global: { plugins: [pinia, router], stubs: { BuyCreditsSheet: true } },
  })
  await flushPromises()
  return { wrapper, router }
}

describe('AccountView', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    h.getWalletMock.mockReset().mockResolvedValue(WALLET)
    h.getMyPerksMock.mockReset().mockResolvedValue([perk('ACTIVE')])
    h.listOrdersMock.mockReset().mockResolvedValue({ orders: ORDERS, hasMore: false })
    h.getOrderMock
      .mockReset()
      .mockImplementation((orderNo: string) =>
        Promise.resolve({ orderNo, status: 'CREATED', credits: 300 }),
      )
    h.isAdminMock.mockReset().mockResolvedValue(false)
    h.getStatsMock.mockReset().mockResolvedValue(MOCK_USER_STATS)
    h.getPerksMock.mockReset().mockResolvedValue([
      { perkCode: 'NIGHT1_IMMUNITY', name: '首夜免死', description: '', priceCredits: 50 },
      { perkCode: 'NIGHT1_POISON_IMMUNITY', name: '首夜免毒', description: '', priceCredits: 20 },
    ])
    h.getInventoryMock.mockReset().mockResolvedValue({ owned: {}, chosen: [] })
  })
  afterEach(() => vi.clearAllMocks())

  it('renders the three sections, the balance and the ledger rows', async () => {
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="account-wallet"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="account-perks"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="account-payments"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="account-balance"]').text()).toContain('250')
    const ledger = wrapper.findAll('[data-testid="ledger-row"]')
    expect(ledger).toHaveLength(2)
    expect(ledger[0]!.text()).toContain('道具購買')
    expect(ledger[0]!.text()).toContain('−30')
    expect(ledger[0]!.text()).toContain('餘額 220')
    expect(ledger[1]!.text()).toContain('對局獎勵')
    expect(ledger[1]!.text()).toContain('+20')
    const order = wrapper.find('[data-testid="order-row"]')
    expect(order.text()).toContain('Starter Pack')
    expect(order.text()).toContain('A$4.99')
    expect(order.text()).toContain('已完成')
  })

  it('renders the Chinese label for every perk status', async () => {
    h.getMyPerksMock.mockResolvedValue([
      perk('OWNED'),
      perk('ACTIVE'),
      perk('CONSUMED'),
      perk('RETURNED'),
      perk('REFUNDED'),
    ])
    const { wrapper } = await mountAccount()
    const badges = wrapper.findAll('[data-testid="perk-status"]')
    expect(badges.map((b) => b.text())).toEqual([
      '未使用',
      '使用中',
      '已使用',
      '沒有用上，保留',
      '已退還',
    ])
  })

  it('my perks: each card with ×N from the server', async () => {
    h.getInventoryMock.mockResolvedValue({ owned: { NIGHT1_POISON_IMMUNITY: 2 }, chosen: [] })
    const { wrapper } = await mountAccount()
    const section = wrapper.get('[data-testid="account-cards"]')
    expect(section.text()).toContain('我的道具')
    expect(section.text()).not.toContain('背包')
    expect(h.getInventoryMock).toHaveBeenCalledWith() // no room: all my cards
    expect(wrapper.get('[data-testid="my-card-NIGHT1_IMMUNITY"]').text()).toBe('首夜免死×0')
    expect(wrapper.get('[data-testid="my-card-NIGHT1_POISON_IMMUNITY"]').text()).toBe('首夜免毒×2')
  })

  it('perk names come from the locale, not the server text', async () => {
    // What the database sends (V31 / V50 / E2ePerkSeeder): Simplified Chinese.
    h.getMyPerksMock.mockResolvedValue([
      { ...perk('REFUNDED'), perkCode: 'ROLE_PICK_WOLF', perkName: '点将卡·狼人' },
      { ...perk('ACTIVE'), perkCode: 'ROLE_PICK_GOD', perkName: '点将卡·神' },
      { ...perk('REFUNDED'), perkCode: 'ROLE_PICK_VILLAGER', perkName: '点将卡·村民' },
      { ...perk('CONSUMED'), perkCode: 'VOTE_INSIGHT', perkName: '本局VIP' },
      { ...perk('RETURNED'), perkCode: 'NIGHT1_KNIFE_IMMUNITY', perkName: '首夜免刀' },
    ])
    const names = async () => {
      const { wrapper } = await mountAccount()
      return {
        history: wrapper.findAll('[data-testid="perk-row"] .row-name').map((n) => n.text()),
        mine: wrapper.get('[data-testid="my-card-NIGHT1_IMMUNITY"]').text(),
      }
    }
    expect(await names()).toEqual({
      history: ['點將卡 · 狼人', '點將卡 · 神', '點將卡 · 村民', '本局VIP', '首夜免刀'],
      mine: '首夜免死×0',
    })
    setLocale('en')
    expect(await names()).toEqual({
      history: [
        'Role card · Wolf',
        'Role card · God',
        'Role card · Villager',
        'VIP this game',
        'First-night knife immunity',
      ],
      mine: 'First-night immunity×0',
    })
  })

  it('a failed perk count read shows a message; the rest of the page works', async () => {
    h.getInventoryMock.mockRejectedValue(new Error('network'))
    const { wrapper } = await mountAccount()
    expect(wrapper.get('[data-testid="account-cards"]').text()).toContain('無法加載我的道具')
    expect(wrapper.find('[data-testid^="my-card-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="account-balance"]').text()).toContain('250')
  })

  it('a card that came back costs nothing, so its row shows no price', async () => {
    h.getMyPerksMock.mockResolvedValue([{ ...perk('OWNED'), pricePaid: 0 }, perk('RETURNED')])
    const { wrapper } = await mountAccount()
    const rows = wrapper.findAll('[data-testid="perk-row"]')
    expect(rows[0]!.text()).not.toContain('◈')
    expect(rows[1]!.text()).toContain('◈30')
  })

  it('guest: shows the payments note and never calls listOrders', async () => {
    const { wrapper } = await mountAccount('guest:abc')
    expect(wrapper.find('[data-testid="payments-guest-note"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="order-row"]').exists()).toBe(false)
    expect(h.listOrdersMock).not.toHaveBeenCalled()
  })

  it('the ＋ 充值 button next to the balance opens the buy sheet, for a guest too', async () => {
    for (const userId of ['google:abc', 'guest:abc']) await expectBuyButtonOpensSheet(userId)
  })

  async function expectBuyButtonOpensSheet(userId: string) {
    const { wrapper } = await mountAccount(userId)
    const btn = wrapper.get('[data-testid="account-buy"]')
    expect(btn.text()).toBe('＋ 充值')
    expect(wrapper.findComponent({ name: 'BuyCreditsSheet' }).exists()).toBe(false)
    await btn.trigger('click')
    const sheet = wrapper.findComponent({ name: 'BuyCreditsSheet' })
    expect(sheet.exists()).toBe(true)
    sheet.vm.$emit('close')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'BuyCreditsSheet' }).exists()).toBe(false)
    wrapper.unmount()
  }

  it('back button navigates to the lobby', async () => {
    const { wrapper, router } = await mountAccount()
    await wrapper.find('[data-testid="account-back-btn"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/')
  })

  it('still renders the page when the wallet fetch fails (per-section fallback)', async () => {
    h.getWalletMock.mockRejectedValue(new Error('network'))
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="account-wallet"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="account-wallet"]').text()).toContain('無法加載金幣記錄')
    // Balance line is hidden on error so stale credits from userStore are not shown.
    expect(wrapper.find('[data-testid="account-balance"]').exists()).toBe(false)
    // Other sections are unaffected.
    expect(wrapper.find('[data-testid="perk-row"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="order-row"]').exists()).toBe(true)
  })

  it('pack names come from the locale by product key, not the server text', async () => {
    h.listOrdersMock.mockResolvedValue({
      orders: [
        { ...ORDERS[0]!, orderNo: 'K1', productKey: 'starter', productName: '入门包' },
        { ...ORDERS[0]!, orderNo: 'K2', productKey: 'value', productName: '超值包' },
        { ...ORDERS[0]!, orderNo: 'K3', productKey: 'big', productName: '豪华包' },
        { ...ORDERS[0]!, orderNo: 'K4', productKey: 'new-pack', productName: '新包' },
      ],
      hasMore: false,
    })
    const { wrapper } = await mountAccount()
    const names = () => wrapper.findAll('[data-testid="order-row"] .row-name').map((r) => r.text())
    expect(names()).toEqual(['入門包', '超值包', '豪華包', '新包'])
    setLocale('en')
    await flushPromises()
    expect(names()).toEqual(['Starter pack', 'Value pack', 'Deluxe pack', '新包'])
  })

  it('renders all four order status labels', async () => {
    const { wrapper } = await mountAccount()
    const rows = wrapper.findAll('[data-testid="order-row"]')
    expect(rows).toHaveLength(5)
    const texts = rows.map((r) => r.text())
    expect(texts.some((t) => t.includes('已完成'))).toBe(true)
    expect(texts.some((t) => t.includes('處理中'))).toBe(true)
    expect(texts.some((t) => t.includes('已過期'))).toBe(true)
    expect(texts.some((t) => t.includes('失敗'))).toBe(true)
  })

  it('labels every order status, with no internal review label', async () => {
    const statuses: PaymentOrderSummary['status'][] = [
      'CREATED',
      'COMPLETED',
      'EXPIRED',
      'FAILED',
      'REFUNDED',
      'DISPUTED',
      'DISPUTE_LOST',
    ]
    h.listOrdersMock.mockResolvedValue({
      orders: statuses.map((status, i) => ({ ...ORDERS[0]!, orderNo: `S${i}`, status })),
      hasMore: false,
    })
    const { wrapper } = await mountAccount()
    const labels = wrapper.findAll('[data-testid="order-status"]').map((r) => r.text())
    expect(labels).toEqual([
      '處理中',
      '已完成',
      '已過期（未扣款）',
      '失敗（未扣款）',
      '已退款',
      '拒付處理中',
      '已拒付',
    ])
  })

  it('links the Stripe receipt in a new tab when the order has one', async () => {
    h.listOrdersMock.mockResolvedValue({
      orders: [
        { ...ORDERS[0]!, receiptUrl: 'https://pay.stripe.com/receipts/r1' },
        { ...ORDERS[4]!, receiptUrl: null },
      ],
      hasMore: false,
    })
    const { wrapper } = await mountAccount()
    const rows = wrapper.findAll('[data-testid="order-row"]')
    const link = rows[0]!.find('a[data-testid="order-receipt"]')
    expect(link.attributes('href')).toBe('https://pay.stripe.com/receipts/r1')
    expect(link.attributes('target')).toBe('_blank')
    expect(link.attributes('rel')).toContain('noopener')
    expect(link.text()).toBe('收據')
    expect(rows[1]!.find('[data-testid="order-receipt"]').exists()).toBe(false)
  })

  it('loads the next page of orders on demand and hides the button on the last page', async () => {
    h.listOrdersMock
      .mockResolvedValueOnce({ orders: [ORDERS[0]], hasMore: true })
      .mockResolvedValueOnce({ orders: [ORDERS[4]], hasMore: false })
    const { wrapper } = await mountAccount()
    expect(h.listOrdersMock).toHaveBeenLastCalledWith(0)
    expect(wrapper.findAll('[data-testid="order-row"]')).toHaveLength(1)

    await wrapper.find('[data-testid="orders-more"]').trigger('click')
    await flushPromises()

    expect(h.listOrdersMock).toHaveBeenLastCalledWith(1)
    expect(wrapper.findAll('[data-testid="order-row"]').map((r) => r.text())).toEqual([
      expect.stringContaining('Starter Pack'),
      expect.stringContaining('Euro Pack'),
    ])
    expect(wrapper.find('[data-testid="orders-more"]').exists()).toBe(false)
  })

  it('shows the empty text only when there are no orders', async () => {
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="account-payments"]').text()).not.toContain('暫無充值記錄')
    expect(wrapper.find('[data-testid="orders-more"]').exists()).toBe(false)

    h.listOrdersMock.mockResolvedValue({ orders: [], hasMore: false })
    const empty = (await mountAccount()).wrapper
    expect(empty.find('[data-testid="account-payments"]').text()).toContain('暫無充值記錄')
  })

  it('a failed order load shows only the error, not the empty text', async () => {
    h.listOrdersMock.mockRejectedValue(new Error('network'))
    const { wrapper } = await mountAccount()
    const text = wrapper.find('[data-testid="account-payments"]').text()
    expect(text).toContain('無法加載充值記錄')
    expect(text).not.toContain('暫無充值記錄')
  })

  it('load more skips an order already shown and re-checks the processing ones it brings', async () => {
    h.listOrdersMock
      .mockResolvedValueOnce({ orders: [ORDERS[0]], hasMore: true })
      // a new order pushed every row down one, so page 1 repeats ORDERS[0]
      .mockResolvedValueOnce({ orders: [ORDERS[0], ORDERS[1]], hasMore: false })
    h.getOrderMock.mockResolvedValue({
      orderNo: 'WW2',
      status: 'COMPLETED',
      credits: 300,
      receiptUrl: 'https://pay.stripe.com/receipts/r2',
    })
    const { wrapper } = await mountAccount()

    await wrapper.find('[data-testid="orders-more"]').trigger('click')
    await flushPromises()

    const rows = wrapper.findAll('[data-testid="order-row"]')
    expect(rows).toHaveLength(2)
    expect(h.getOrderMock).toHaveBeenCalledWith('WW2')
    expect(rows[1]!.find('[data-testid="order-status"]').text()).toBe('已完成')
    expect(rows[1]!.find('[data-testid="order-receipt"]').attributes('href')).toBe(
      'https://pay.stripe.com/receipts/r2',
    )
  })

  it('re-checks a processing order once, and reloads the wallet when it settles', async () => {
    let settle!: (v: unknown) => void
    h.getOrderMock.mockReturnValue(new Promise((r) => (settle = r)))
    const { wrapper } = await mountAccount()
    expect(h.getOrderMock).toHaveBeenCalledTimes(1)
    expect(h.getOrderMock).toHaveBeenCalledWith('WW2')

    h.getWalletMock.mockResolvedValue({ ...WALLET, balance: 550 })
    settle({ orderNo: 'WW2', status: 'COMPLETED', credits: 300 })
    await flushPromises()

    const row = wrapper.findAll('[data-testid="order-row"]')[1]!
    expect(row.find('[data-testid="order-status"]').text()).toBe('已完成')
    expect(wrapper.find('[data-testid="account-balance"]').text()).toBe('◈ 550')
  })

  it('shows a negative balance as is, with the cannot-spend hint', async () => {
    h.getWalletMock.mockResolvedValue({ balance: -120, recent: [] })
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="account-balance"]').text()).toBe('◈ −120')
    expect(wrapper.find('[data-testid="negative-balance-hint"]').text()).toBe(
      '餘額不足，暫時無法使用金幣',
    )
  })

  it('shows no cannot-spend hint for a balance of zero or more', async () => {
    h.getWalletMock.mockResolvedValue({ balance: 0, recent: [] })
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="negative-balance-hint"]').exists()).toBe(false)
  })

  it('labels refund, dispute and reinstated ledger rows, with their order number', async () => {
    h.getWalletMock.mockResolvedValue({
      balance: 0,
      recent: [
        {
          type: 'PURCHASE_REINSTATED',
          amount: 100,
          balanceAfter: 0,
          orderNo: 'WW9',
          createdAt: '2026-06-10T22:00:00',
        },
        {
          type: 'DISPUTE_REVERSAL',
          amount: -100,
          balanceAfter: -100,
          orderNo: 'WW9',
          createdAt: '2026-06-10T21:00:00',
        },
        {
          type: 'PURCHASE_REVERSAL',
          amount: -100,
          balanceAfter: 0,
          orderNo: 'WW8',
          createdAt: '2026-06-10T20:00:00',
        },
        {
          type: 'GAME_REWARD',
          amount: 20,
          balanceAfter: 100,
          orderNo: null,
          createdAt: '2026-06-10T19:00:00',
        },
      ],
    })
    const { wrapper } = await mountAccount()
    const rows = wrapper.findAll('[data-testid="ledger-row"]').map((r) => r.text())
    expect(rows[0]).toContain('充值恢復')
    expect(rows[0]).toContain('WW9')
    expect(rows[1]).toContain('拒付扣回')
    expect(rows[1]).toContain('−100')
    expect(rows[2]).toContain('充值退回')
    expect(rows[2]).toContain('WW8')
    expect(wrapper.findAll('[data-testid="ledger-order"]')).toHaveLength(3)
  })

  it('formats AUD orders as A$ and other currencies (old USD test orders) as amount + code', async () => {
    const { wrapper } = await mountAccount()
    const rows = wrapper.findAll('[data-testid="order-row"]')
    expect(rows[0]!.text()).toContain('A$4.99')
    // An old USD order keeps its own currency, shown by code
    expect(rows[1]!.text()).toContain('9.99 USD')
    expect(rows[1]!.text()).not.toContain('$9.99')
    // Last row: EUR — no $ prefix, shows code
    expect(rows[4]!.text()).toContain('9.99 EUR')
    expect(rows[4]!.text()).not.toMatch(/^\$/)
  })

  it('ledger rows use amount-neg for debits and amount-pos for credits', async () => {
    const { wrapper } = await mountAccount()
    const ledger = wrapper.findAll('[data-testid="ledger-row"]')
    // First row: PERK_SPEND, amount -30 → amount-neg
    const debitSpan = ledger[0]!.find('.row-amount')
    expect(debitSpan.classes()).toContain('amount-neg')
    // Second row: GAME_REWARD, amount +20 → amount-pos
    const creditSpan = ledger[1]!.find('.row-amount')
    expect(creditSpan.classes()).toContain('amount-pos')
  })

  it('settled perk row shows settledAt date; ACTIVE row does not', async () => {
    h.getMyPerksMock.mockResolvedValue([
      perk('CONSUMED', '2026-06-09T22:00:00'),
      perk('ACTIVE', null),
    ])
    const { wrapper } = await mountAccount()
    const rows = wrapper.findAll('[data-testid="perk-row"]')
    expect(rows[0]!.text()).toContain('結算')
    expect(rows[1]!.text()).not.toContain('結算')
  })

  it('settled perk row shows one separator dot, and each date as its own unbreakable piece', async () => {
    h.getMyPerksMock.mockResolvedValue([perk('CONSUMED', '2026-06-09T22:00:00')])
    const { wrapper } = await mountAccount()
    const row = wrapper.find('[data-testid="perk-row"]')
    expect(row.text().match(/·/g)).toHaveLength(1)
    const created = row.find('[data-testid="perk-created"]')
    const settled = row.find('[data-testid="perk-settled"]')
    expect(created.classes()).toContain('nowrap')
    expect(settled.classes()).toContain('nowrap')
    expect(created.text()).not.toContain('結算')
    expect(settled.text()).toContain('結算')
  })

  it('not logged in: shows the sign-in prompt and fetches nothing', async () => {
    localStorage.clear()
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', name: 'lobby', component: { template: '<div />' } },
        { path: '/account', name: 'account', component: AccountView },
      ],
    })
    await router.push('/account')
    await router.isReady()
    const wrapper = mount(AccountView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(wrapper.find('[data-testid="account-login-prompt"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="account-wallet"]').exists()).toBe(false)
    expect(h.getWalletMock).not.toHaveBeenCalled()
    expect(h.getMyPerksMock).not.toHaveBeenCalled()
    expect(h.getInventoryMock).not.toHaveBeenCalled()
    expect(h.listOrdersMock).not.toHaveBeenCalled()
  })
})

describe('AccountView admin entry', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    h.getWalletMock.mockReset().mockResolvedValue(WALLET)
    h.getMyPerksMock.mockReset().mockResolvedValue([])
    h.listOrdersMock.mockReset().mockResolvedValue({ orders: [], hasMore: false })
    h.isAdminMock.mockReset().mockResolvedValue(false)
  })
  afterEach(() => vi.clearAllMocks())

  it('shows the grant-credits link only when the backend says the viewer is the admin', async () => {
    h.isAdminMock.mockResolvedValue(true)
    const { wrapper, router } = await mountAccount('guest:ray')
    const link = wrapper.find('[data-testid="account-admin-link"]')
    expect(link.exists()).toBe(true)
    await link.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/admin')
  })

  it('hides the link for everyone else, and when the status call fails', async () => {
    h.isAdminMock.mockResolvedValue(false)
    let { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="account-admin-link"]').exists()).toBe(false)

    h.isAdminMock.mockRejectedValue(new Error('network'))
    ;({ wrapper } = await mountAccount())
    expect(wrapper.find('[data-testid="account-admin-link"]').exists()).toBe(false)
  })

  it('labels admin grants in the ledger', async () => {
    h.getWalletMock.mockResolvedValue({
      balance: 50,
      recent: [
        {
          type: 'ADMIN_GRANT',
          amount: 50,
          balanceAfter: 50,
          note: null,
          createdAt: '2026-06-10T20:00:00',
        },
      ],
    })
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="ledger-row"]').text()).toMatch(/管理員發放|Admin grant/)
  })
})

describe('AccountView money formatting and status fallbacks', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    h.getWalletMock.mockReset().mockResolvedValue(WALLET)
    h.getMyPerksMock.mockReset().mockResolvedValue([perk('ACTIVE')])
    h.listOrdersMock.mockReset().mockResolvedValue({ orders: ORDERS, hasMore: false })
    h.getOrderMock
      .mockReset()
      .mockImplementation((orderNo: string) =>
        Promise.resolve({ orderNo, status: 'CREATED', credits: 300 }),
      )
    h.isAdminMock.mockReset().mockResolvedValue(false)
  })
  afterEach(() => vi.clearAllMocks())

  it('renders zero-decimal (JPY) and three-decimal (KWD) Stripe amounts in whole/thousandth units', async () => {
    h.listOrdersMock.mockResolvedValue({
      orders: [
        {
          orderNo: 'J1',
          productName: 'JP Pack',
          credits: 100,
          amountCents: 500, // Stripe zero-decimal: ¥500, NOT ¥5.00
          currency: 'jpy',
          status: 'COMPLETED',
          createdAt: '2026-06-10T10:00:00',
        },
        {
          orderNo: 'K1',
          productName: 'KW Pack',
          credits: 100,
          amountCents: 12345, // Stripe three-decimal: 12.345 KWD
          currency: 'kwd',
          status: 'COMPLETED',
          createdAt: '2026-06-09T10:00:00',
        },
      ],
      hasMore: false,
    })
    const { wrapper } = await mountAccount()
    const rows = wrapper.findAll('[data-testid="order-row"]')
    expect(rows[0]!.text()).toContain('500 JPY')
    expect(rows[0]!.text()).not.toContain('5.00')
    expect(rows[1]!.text()).toContain('12.345 KWD')
  })

  it('falls back to the raw status code for unknown perk/order statuses (deploy skew)', async () => {
    // Simulates a newer backend enum member reaching an older cached bundle.
    h.getMyPerksMock.mockResolvedValue([{ ...perk('ACTIVE'), status: 'SUPERSEDED' }])
    h.listOrdersMock.mockResolvedValue({
      orders: [
        {
          orderNo: 'X1',
          productName: 'Pack',
          credits: 100,
          amountCents: 499,
          currency: 'usd',
          status: 'SOMETHING_NEW' as PaymentOrderSummary['status'],
          createdAt: '2026-06-10T10:00:00',
        },
      ],
      hasMore: false,
    })
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="perk-status"]').text()).toBe('SUPERSEDED')
    expect(wrapper.find('[data-testid="order-row"]').text()).toContain('SOMETHING_NEW')
  })

  it('still renders the page when the perks fetch fails (per-section fallback)', async () => {
    h.getMyPerksMock.mockRejectedValue(new Error('network'))
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="account-perks"]').text()).toContain('無法加載道具記錄')
    expect(wrapper.find('[data-testid="perk-row"]').exists()).toBe(false)
    // Other sections are unaffected and loading cleared (no unhandled rejection).
    expect(wrapper.find('[data-testid="account-balance"]').text()).toContain('250')
    expect(wrapper.find('[data-testid="order-row"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('加載中')
  })

  it('still renders the page when the orders fetch fails (per-section fallback)', async () => {
    h.listOrdersMock.mockRejectedValue(new Error('network'))
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="account-payments"]').text()).toContain('無法加載充值記錄')
    expect(wrapper.find('[data-testid="order-row"]').exists()).toBe(false)
    // Other sections are unaffected and loading cleared (no unhandled rejection).
    expect(wrapper.find('[data-testid="account-balance"]').text()).toContain('250')
    expect(wrapper.find('[data-testid="perk-row"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('加載中')
  })

  it('renders the stats card above the wallet', async () => {
    const { wrapper } = await mountAccount()
    const html = wrapper.html()
    expect(wrapper.find('[data-testid="stats-card"]').exists()).toBe(true)
    expect(html.indexOf('stats-card')).toBeLessThan(html.indexOf('account-wallet'))
  })

  it('hides the card but keeps the wallet when stats fail to load', async () => {
    h.getStatsMock.mockRejectedValue(new Error('boom'))
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="stats-card"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="account-wallet"]').exists()).toBe(true)
  })

  it('shows the guest note only for guests', async () => {
    const guest = await mountAccount('guest:abc')
    expect(guest.wrapper.find('[data-testid="account-guest-note"]').text()).toBe(
      '訪客帳號跟隨暱稱，更換暱稱會看不到原來的戰績和金幣',
    )
    const google = await mountAccount('google:abc')
    expect(google.wrapper.find('[data-testid="account-guest-note"]').exists()).toBe(false)
  })
})

describe('AccountView help link', () => {
  it('routes to /help', async () => {
    const { wrapper, router } = await mountAccount()
    await wrapper.find('[data-testid="account-help-link"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/help')
  })
})

describe('AccountView self-service refund', () => {
  const base: PaymentOrderSummary = {
    orderNo: 'WW9',
    productKey: 'value',
    productName: '超值包',
    credits: 330,
    amountCents: 499,
    currency: 'aud',
    status: 'COMPLETED',
    createdAt: '2026-11-20T10:00:00',
  }
  const withRefund = (refund: PaymentOrderSummary['refund']) => ({
    orders: [{ ...base, refund }],
    hasMore: false,
  })

  beforeEach(() => {
    localStorage.clear()
    h.getWalletMock.mockReset().mockResolvedValue(WALLET)
    h.getMyPerksMock.mockReset().mockResolvedValue([])
    h.getOrderMock.mockReset()
    h.isAdminMock.mockReset().mockResolvedValue(false)
    h.getStatsMock.mockReset().mockResolvedValue(MOCK_USER_STATS)
    h.requestRefundMock.mockReset().mockResolvedValue({ status: 'REFUNDED', refundPending: false })
  })
  afterEach(() => vi.clearAllMocks())

  it('shows the button on an eligible order and nothing when the order has no refund field', async () => {
    h.listOrdersMock.mockReset().mockResolvedValue(withRefund({ eligible: true }))
    let { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="order-refund-btn"]').text()).toBe('申請退款')
    expect(wrapper.find('[data-testid="order-refund-reason"]').exists()).toBe(false)

    h.listOrdersMock.mockReset().mockResolvedValue({ orders: [base], hasMore: false })
    ;({ wrapper } = await mountAccount())
    expect(wrapper.find('[data-testid="order-refund-btn"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="order-refund-reason"]').exists()).toBe(false)
  })

  it.each([
    ['SPENT', '已消費，不可退款'],
    ['IN_ROOM', '請先離開房間'],
    ['LIMIT', '30 天內已退過一次，請發郵件聯繫 wangdaqian08@gmail.com'],
    ['PENDING', '退款處理中'],
  ] as const)('shows why %s orders cannot be refunded', async (reason, text) => {
    h.listOrdersMock.mockReset().mockResolvedValue(withRefund({ eligible: false, reason }))
    const { wrapper } = await mountAccount()
    expect(wrapper.find('[data-testid="order-refund-reason"]').text()).toBe(text)
    expect(wrapper.find('[data-testid="order-refund-btn"]').exists()).toBe(false)
  })

  it('asks to confirm with the amount, the credits, the lock and the payout time, then refunds once and reloads', async () => {
    h.listOrdersMock
      .mockReset()
      .mockResolvedValueOnce(withRefund({ eligible: true }))
      .mockResolvedValue({ orders: [{ ...base, status: 'REFUNDED' }], hasMore: false })
    const { wrapper } = await mountAccount()

    await wrapper.find('[data-testid="order-refund-btn"]').trigger('click')
    const confirm = wrapper.find('[data-testid="refund-confirm"]').text()
    expect(confirm).toContain('A$4.99')
    expect(confirm).toContain('330')
    expect(confirm).toContain('無法進入遊戲')
    expect(confirm).toContain('5–10 個工作日')
    expect(h.requestRefundMock).not.toHaveBeenCalled()

    const walletCalls = h.getWalletMock.mock.calls.length
    await wrapper.find('[data-testid="refund-confirm-yes"]').trigger('click')
    await flushPromises()

    expect(h.requestRefundMock).toHaveBeenCalledTimes(1)
    expect(h.requestRefundMock).toHaveBeenCalledWith('WW9')
    expect(h.listOrdersMock).toHaveBeenLastCalledWith(0)
    expect(h.getWalletMock.mock.calls.length).toBeGreaterThan(walletCalls)
    expect(wrapper.find('[data-testid="order-status"]').text()).toBe('已退款')
  })

  it('cancel closes the confirm without refunding', async () => {
    h.listOrdersMock.mockReset().mockResolvedValue(withRefund({ eligible: true }))
    const { wrapper } = await mountAccount()
    await wrapper.find('[data-testid="order-refund-btn"]').trigger('click')
    await wrapper.find('[data-testid="refund-confirm-no"]').trigger('click')
    expect(wrapper.find('[data-testid="refund-confirm"]').exists()).toBe(false)
    expect(h.requestRefundMock).not.toHaveBeenCalled()
  })

  it('a Stripe failure says to try again later; a 409 reloads the orders', async () => {
    h.listOrdersMock.mockReset().mockResolvedValue(withRefund({ eligible: true }))
    h.requestRefundMock.mockRejectedValueOnce(
      Object.assign(new Error('503'), {
        isAxiosError: true,
        response: { status: 503, data: { code: 'REFUND_UNAVAILABLE' } },
      }),
    )
    const { wrapper } = await mountAccount()
    await wrapper.find('[data-testid="order-refund-btn"]').trigger('click')
    await wrapper.find('[data-testid="refund-confirm-yes"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="refund-error"]').text()).toBe('退款失敗，請稍後再試')

    h.requestRefundMock.mockRejectedValueOnce(
      Object.assign(new Error('409'), {
        isAxiosError: true,
        response: { status: 409, data: { code: 'IN_ROOM' } },
      }),
    )
    h.listOrdersMock.mockResolvedValue(withRefund({ eligible: false, reason: 'IN_ROOM' }))
    await wrapper.find('[data-testid="order-refund-btn"]').trigger('click')
    await wrapper.find('[data-testid="refund-confirm-yes"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="order-refund-reason"]').text()).toBe('請先離開房間')
  })
})
