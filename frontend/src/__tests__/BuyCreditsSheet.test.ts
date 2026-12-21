/**
 * The shared 「充值金幣」 sheet (lobby, account, room, game). It reads the balance
 * from the server on every open, lists the packs, sends at most one checkout per
 * tap, and leaves for Stripe only while it is still open. A guest sees the note
 * and never sends a checkout.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import BuyCreditsSheet from '@/components/BuyCreditsSheet.vue'
import { setLocale } from '@/i18n'

const h = vi.hoisted(() => ({
  getProducts: vi.fn(),
  createCheckout: vi.fn(),
  getWallet: vi.fn(),
  leaveForPayment: vi.fn(),
}))

vi.mock('@/services/paymentService', () => ({
  paymentService: { getProducts: h.getProducts, createCheckout: h.createCheckout },
}))
vi.mock('@/services/walletService', () => ({ walletService: { getWallet: h.getWallet } }))
vi.mock('@/composables/useNavigationGuard', () => ({ leaveForPayment: h.leaveForPayment }))

const PRODUCTS = [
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

function makeJwt(): string {
  const header = btoa(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))
  const payload = btoa(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + 3600 }))
  return `${header}.${payload}.sig`
}

function deferred<T>() {
  let resolve!: (v: T) => void
  let reject!: (e: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

async function mountSheet(
  props: { need?: number | null; inGame?: boolean } = {},
  who: 'google' | 'guest' = 'google',
) {
  localStorage.setItem('jwt', makeJwt())
  localStorage.setItem('userId', who === 'google' ? 'google:abc' : 'guest:abc')
  localStorage.setItem('nickname', 'Daniel')
  setActivePinia(createPinia())
  const wrapper = mount(BuyCreditsSheet, {
    props,
    global: { stubs: { Teleport: true } },
  })
  await flushPromises()
  return wrapper
}

describe('BuyCreditsSheet', () => {
  beforeEach(() => {
    localStorage.clear()
    h.getProducts.mockReset().mockResolvedValue(PRODUCTS)
    h.createCheckout.mockReset()
    h.getWallet.mockReset().mockResolvedValue({ balance: 5, recent: [] })
    h.leaveForPayment.mockReset()
  })
  afterEach(() => vi.clearAllMocks())

  it('lists the packs with AUD prices and the terms line', async () => {
    const wrapper = await mountSheet()
    expect(wrapper.get('[data-testid="buy-sheet-title"]').text()).toBe('充值金幣')
    expect(wrapper.get('[data-testid="buy-value"]').text()).toContain('A$4.99')
    expect(wrapper.get('[data-testid="buy-big"]').text()).toContain('A$9.99')
    expect(wrapper.get('[data-testid="buy-terms-line"]').text()).toContain('Prices in AUD.')
    expect(wrapper.get('[data-testid="buy-terms-link"]').attributes('href')).toBe('/terms.html')
    expect(wrapper.get('[data-testid="buy-refunds-link"]').attributes('href')).toBe('/refunds.html')
  })

  it('pack names come from the locale by product key, not the server text', async () => {
    h.getProducts.mockResolvedValue([
      ...PRODUCTS,
      { ...PRODUCTS[0]!, productKey: 'new', name: '新包' },
    ])
    const wrapper = await mountSheet()
    const names = () => wrapper.findAll('.buy-name').map((n) => n.text())
    expect(names()).toEqual(['超值包', '豪華包', '新包'])
    setLocale('en')
    await flushPromises()
    expect(names()).toEqual(['Value pack', 'Deluxe pack', '新包'])
  })

  it('each open reads the balance from the server', async () => {
    h.getWallet.mockResolvedValueOnce({ balance: 5, recent: [] })
    const first = await mountSheet()
    expect(first.get('[data-testid="buy-balance"]').text()).toBe('餘額 ◈5')
    first.unmount()

    h.getWallet.mockResolvedValueOnce({ balance: 170, recent: [] })
    const second = await mountSheet()
    expect(second.get('[data-testid="buy-balance"]').text()).toBe('餘額 ◈170')
    expect(h.getWallet).toHaveBeenCalledTimes(2)
  })

  it('opened for a price it shows how much is missing', async () => {
    const wrapper = await mountSheet({ need: 150 })
    expect(wrapper.get('[data-testid="buy-balance"]').text()).toBe('餘額 ◈5，還差 ◈145')
  })

  it('shows no shortfall when the balance already covers the price', async () => {
    h.getWallet.mockResolvedValue({ balance: 200, recent: [] })
    const wrapper = await mountSheet({ need: 150 })
    expect(wrapper.get('[data-testid="buy-balance"]').text()).toBe('餘額 ◈200')
  })

  it('in a game it says the seat is kept and how to come back', async () => {
    const wrapper = await mountSheet({ inGame: true })
    expect(wrapper.get('[data-testid="buy-game-note"]').text()).toBe(
      '將前往 Stripe 付款，你的座位會保留。付款後點「返回遊戲」。',
    )
  })

  it('outside a game it shows no game note', async () => {
    const wrapper = await mountSheet()
    expect(wrapper.find('[data-testid="buy-game-note"]').exists()).toBe(false)
  })

  it('a guest sees the note and sends no checkout request', async () => {
    const wrapper = await mountSheet({ need: 150, inGame: true }, 'guest')
    expect(wrapper.get('[data-testid="buy-guest-note"]').text()).toBe(
      '訪客賬號無法充值，請使用 Google 登錄。',
    )
    expect(wrapper.find('[data-testid="buy-value"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="buy-game-note"]').exists()).toBe(false)
    expect(h.getProducts).not.toHaveBeenCalled()
    expect(h.createCheckout).not.toHaveBeenCalled()
  })

  it('products that fail to load show a message and a retry', async () => {
    h.getProducts.mockRejectedValueOnce(new Error('network'))
    const wrapper = await mountSheet()
    expect(wrapper.get('[data-testid="buy-error"]').text()).toBe('無法加載商品')
    expect(wrapper.find('[data-testid="buy-value"]').exists()).toBe(false)

    await wrapper.get('[data-testid="buy-retry"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="buy-value"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="buy-error"]').exists()).toBe(false)
  })

  it('a tap on a pack leaves for the Stripe URL the backend returned', async () => {
    h.createCheckout.mockResolvedValue('https://checkout.stripe.com/c/pay/cs_1')
    const wrapper = await mountSheet()
    await wrapper.get('[data-testid="buy-value"]').trigger('click')
    await flushPromises()
    expect(h.createCheckout).toHaveBeenCalledWith('value')
    expect(h.leaveForPayment).toHaveBeenCalledWith('https://checkout.stripe.com/c/pay/cs_1')
  })

  it('packs are disabled while a checkout is in flight', async () => {
    const d = deferred<string>()
    h.createCheckout.mockReturnValue(d.promise)
    const wrapper = await mountSheet()
    await wrapper.get('[data-testid="buy-value"]').trigger('click')
    expect(wrapper.get('[data-testid="buy-value"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[data-testid="buy-big"]').attributes('disabled')).toBeDefined()
    d.resolve('https://checkout.stripe.com/c/pay/cs_1')
    await flushPromises()
  })

  it('a double tap sends one checkout request', async () => {
    const d = deferred<string>()
    h.createCheckout.mockReturnValue(d.promise)
    const wrapper = await mountSheet()
    const btn = wrapper.get('[data-testid="buy-value"]')
    void btn.trigger('click')
    void wrapper.get('[data-testid="buy-big"]').trigger('click')
    await flushPromises()
    expect(h.createCheckout).toHaveBeenCalledTimes(1)
    d.resolve('https://checkout.stripe.com/c/pay/cs_1')
    await flushPromises()
    expect(h.leaveForPayment).toHaveBeenCalledTimes(1)
  })

  it('a failed checkout shows a message and enables the packs again', async () => {
    h.createCheckout.mockRejectedValue(new Error('network'))
    const wrapper = await mountSheet()
    await wrapper.get('[data-testid="buy-value"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="buy-error"]').text()).toBe('支付暫不可用')
    expect(wrapper.get('[data-testid="buy-value"]').attributes('disabled')).toBeUndefined()
    expect(h.leaveForPayment).not.toHaveBeenCalled()
  })

  it('a failed checkout leaves the leave-page warning on', async () => {
    h.createCheckout.mockRejectedValue(new Error('network'))
    const wrapper = await mountSheet()
    await wrapper.get('[data-testid="buy-value"]').trigger('click')
    await flushPromises()
    // The bypass is turned on only inside leaveForPayment, which a failure never reaches.
    expect(h.leaveForPayment).not.toHaveBeenCalled()
  })

  it('a checkout that answers after the sheet closed does not leave the page', async () => {
    const d = deferred<string>()
    h.createCheckout.mockReturnValue(d.promise)
    const wrapper = await mountSheet()
    await wrapper.get('[data-testid="buy-value"]').trigger('click')
    wrapper.unmount()
    d.resolve('https://checkout.stripe.com/c/pay/cs_1')
    await flushPromises()
    expect(h.leaveForPayment).not.toHaveBeenCalled()
  })

  it('the close button and the backdrop close the sheet', async () => {
    const wrapper = await mountSheet()
    await wrapper.get('[data-testid="buy-close"]').trigger('click')
    await wrapper.get('[data-testid="buy-backdrop"]').trigger('click')
    expect(wrapper.emitted('close')).toHaveLength(2)
  })
})
