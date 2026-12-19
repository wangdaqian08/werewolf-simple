/**
 * The Stripe return page: it polls the order (the redirect itself is not trusted),
 * shows the credits once COMPLETED, the order's own status once it is final, and
 * after 30 s tells the player they can leave while the payment is confirmed.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import PayResultView from '@/views/PayResultView.vue'

const h = vi.hoisted(() => ({ getOrderMock: vi.fn(), getActiveRoomMock: vi.fn() }))

vi.mock('@/services/paymentService', () => ({
  paymentService: { getOrder: h.getOrderMock },
}))
vi.mock('@/services/roomService', () => ({
  roomService: { getActiveRoom: h.getActiveRoomMock },
}))

const ROOM = {
  roomId: '1',
  roomCode: '123',
  hostId: 'u-host',
  status: 'WAITING',
  players: [],
  config: {},
}

async function mountAt(query: string) {
  setActivePinia(createPinia())
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: { template: '<div />' } },
      { path: '/pay/result', name: 'pay-result', component: PayResultView },
      { path: '/room/:roomId', name: 'room', component: { template: '<div />' } },
      { path: '/game/:gameId', name: 'game', component: { template: '<div />' } },
    ],
  })
  await router.push(`/pay/result?${query}`)
  await router.isReady()
  const wrapper = mount(PayResultView, { global: { plugins: [createPinia(), router] } })
  await flushPromises()
  return Object.assign(wrapper, { router })
}

describe('PayResultView', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    h.getOrderMock.mockReset()
    h.getActiveRoomMock.mockReset().mockResolvedValue(null)
  })
  afterEach(() => vi.useRealTimers())

  it('shows the credits once the order is COMPLETED', async () => {
    h.getOrderMock
      .mockResolvedValueOnce({ orderNo: 'WW1', status: 'CREATED', credits: 300 })
      .mockResolvedValue({ orderNo: 'WW1', status: 'COMPLETED', credits: 300 })
    const wrapper = await mountAt('status=success&orderNo=WW1')
    await vi.advanceTimersByTimeAsync(1500)

    expect(wrapper.find('[data-testid="pay-credits"]').text()).toBe('+300 金幣')
  })

  it.each([
    ['EXPIRED', '已過期（未扣款）'],
    ['FAILED', '失敗（未扣款）'],
    ['REFUNDED', '已退款'],
  ])('stops polling and shows the %s order status', async (status, label) => {
    h.getOrderMock.mockResolvedValue({ orderNo: 'WW1', status, credits: 300 })
    const wrapper = await mountAt('status=success&orderNo=WW1')
    await vi.advanceTimersByTimeAsync(5000)

    expect(wrapper.find('[data-testid="pay-status"]').text()).toBe(label)
    expect(h.getOrderMock).toHaveBeenCalledTimes(1)
  })

  it('after 30 s still processing, says the player can leave', async () => {
    h.getOrderMock.mockResolvedValue({ orderNo: 'WW1', status: 'CREATED', credits: 300 })
    const wrapper = await mountAt('status=success&orderNo=WW1')
    await vi.advanceTimersByTimeAsync(31_000)

    expect(wrapper.text()).toContain(
      '正在確認付款，你可以先離開；金幣到賬後會顯示在餘額和充值記錄裡',
    )
    const calls = h.getOrderMock.mock.calls.length
    await vi.advanceTimersByTimeAsync(10_000)
    expect(h.getOrderMock).toHaveBeenCalledTimes(calls)
  })

  it('a cancelled checkout says nothing was charged and never polls', async () => {
    const wrapper = await mountAt('status=cancel&orderNo=WW1')

    expect(wrapper.text()).toContain('未產生扣款')
    expect(h.getOrderMock).not.toHaveBeenCalled()
  })

  describe('the way back', () => {
    it('in a room: the main button goes back to the room; the lobby button stays', async () => {
      h.getActiveRoomMock.mockResolvedValue(ROOM)
      h.getOrderMock.mockResolvedValue({ orderNo: 'WW1', status: 'COMPLETED', credits: 165 })
      const w = await mountAt('status=success&orderNo=WW1')

      expect(w.get('[data-testid="pay-return"]').text()).toBe('返回房間 123')
      expect(w.get('[data-testid="pay-back"]').text()).toBe('返回大廳')
      await w.get('[data-testid="pay-return"]').trigger('click')
      await flushPromises()
      expect(w.router.currentRoute.value.fullPath).toBe('/room/1')
    })

    it('in a game: the main button goes back to the game', async () => {
      h.getActiveRoomMock.mockResolvedValue({ ...ROOM, status: 'IN_GAME', activeGameId: 7 })
      h.getOrderMock.mockResolvedValue({ orderNo: 'WW1', status: 'COMPLETED', credits: 165 })
      const w = await mountAt('status=success&orderNo=WW1')

      expect(w.get('[data-testid="pay-return"]').text()).toBe('返回遊戲')
      await w.get('[data-testid="pay-return"]').trigger('click')
      await flushPromises()
      expect(w.router.currentRoute.value.fullPath).toBe('/game/7')
    })

    it('a cancelled payment offers the same way back', async () => {
      h.getActiveRoomMock.mockResolvedValue({ ...ROOM, status: 'IN_GAME', activeGameId: 7 })
      const w = await mountAt('status=cancel&orderNo=WW1')

      expect(w.get('[data-testid="pay-return"]').text()).toBe('返回遊戲')
    })

    it('no active room offers the lobby only', async () => {
      const w = await mountAt('status=cancel&orderNo=WW1')

      expect(w.find('[data-testid="pay-return"]').exists()).toBe(false)
      await w.get('[data-testid="pay-back"]').trigger('click')
      await flushPromises()
      expect(w.router.currentRoute.value.fullPath).toBe('/')
    })

    it('a failed active-room lookup offers the lobby only', async () => {
      h.getActiveRoomMock.mockRejectedValue(new Error('network'))
      const w = await mountAt('status=cancel&orderNo=WW1')

      expect(w.find('[data-testid="pay-return"]').exists()).toBe(false)
      expect(w.find('[data-testid="pay-back"]').exists()).toBe(true)
    })

    it('the lobby button does not wait for the active-room lookup', async () => {
      h.getActiveRoomMock.mockReturnValue(new Promise(() => {}))
      const w = await mountAt('status=cancel&orderNo=WW1')

      expect(w.find('[data-testid="pay-back"]').exists()).toBe(true)
      expect(w.find('[data-testid="pay-return"]').exists()).toBe(false)
    })
  })
})
