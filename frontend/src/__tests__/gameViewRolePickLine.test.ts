/** GameView ROLE_REVEAL: the holder-only band at the top of the role card with the role-pick result. */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { setLocale } from '@/i18n'
import GameView from '@/views/GameView.vue'
import { useUserStore } from '@/stores/userStore'
import type { GameState } from '@/types'

const h = vi.hoisted(() => ({
  fakeClient: {
    onConnect: null as null | (() => void),
    active: true,
    activate: vi.fn(),
    forceDisconnect: vi.fn(),
  },
  getStateMock: vi.fn(),
}))

vi.mock('@/services/stompClient', () => ({
  createStompClient: () => h.fakeClient,
  subscribeToTopic: vi.fn(),
  getStompClient: () => h.fakeClient,
  disconnectStomp: vi.fn(),
}))
vi.mock('@/services/gameService', () => ({
  gameService: { getState: h.getStateMock, submitAction: vi.fn() },
}))
vi.mock('@/services/http', () => ({ default: { post: vi.fn(), get: vi.fn() } }))
vi.mock('@/services/audioService', () => ({
  audioService: { setMuted: vi.fn(), isMuted: vi.fn().mockReturnValue(false) },
}))
vi.mock('@/composables/useAudioService', () => ({ useAudioService: vi.fn() }))
vi.mock('@/composables/useNavigationGuard', () => ({ useNavigationGuard: vi.fn() }))
vi.mock('@/composables/useConnectionLifecycle', () => ({ useConnectionLifecycle: vi.fn() }))
vi.mock('@/composables/useWakeLock', () => ({ useWakeLock: vi.fn() }))
vi.mock('element-plus', async (orig) => ({
  ...(await orig<typeof import('element-plus')>()),
  ElMessage: vi.fn(),
}))

const revealState = (myRolePick?: GameState['myRolePick']): GameState =>
  ({
    gameId: '7',
    phase: 'ROLE_REVEAL',
    dayNumber: 0,
    hostId: 'u1',
    myRole: 'SEER',
    players: [],
    events: [],
    myRolePick,
  }) as GameState

async function mountWith(state: GameState, reveal = true) {
  h.getStateMock.mockResolvedValue(state)
  const pinia = createPinia()
  setActivePinia(pinia)
  const userStore = useUserStore()
  userStore.token = 'tok'
  userStore.userId = 'u1'
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: { template: '<div />' } },
      { path: '/game/:gameId', name: 'game', component: GameView },
      { path: '/result/:gameId', name: 'result', component: { template: '<div />' } },
    ],
  })
  await router.push('/game/7')
  await router.isReady()
  const wrapper = mount(GameView, {
    global: {
      plugins: [pinia, router],
      stubs: {
        PlayerSlot: true,
        VolumeControl: true,

        ActionMenu: true,
      },
    },
  })
  await flushPromises()
  if (reveal) {
    await wrapper.get('[data-testid="reveal-role-btn"]').trigger('click')
    await flushPromises()
  }
  return wrapper
}

const BAND = '[data-testid="role-pick-result"]'

/** The band's state class and its two lines. */
function readBand(w: Awaited<ReturnType<typeof mountWith>>) {
  const band = w.get(BAND)
  const title = band.get('strong').text()
  return {
    state: band.classes().filter((c) => c === 'hit' || c === 'miss'),
    title,
    detail: band.text().slice(title.length).trim(),
  }
}

describe('GameView role-reveal — role-pick result band', () => {
  beforeEach(() => vi.clearAllMocks())

  it('a card that took effect: hit band with the camp and the price spent', async () => {
    const w = await mountWith(
      revealState({ choice: 'GOD', tookEffect: true, noSeats: false, price: 25 }),
    )
    expect(readBand(w)).toEqual({
      state: ['hit'],
      title: '✓ 點將卡生效',
      detail: '你點了「神」· 花費 25◈',
    })
  })

  it('a card that missed: miss band with the camp and the refund', async () => {
    const w = await mountWith(
      revealState({ choice: 'WOLF', tookEffect: false, noSeats: false, price: 30 }),
    )
    expect(readBand(w)).toEqual({
      state: ['miss'],
      title: '點將卡未抽中',
      detail: '你點了「狼人」· 30◈ 已退回',
    })
  })

  it('says the board had no such role when the card was refunded for that reason, not 未抽中', async () => {
    const w = await mountWith(
      revealState({ choice: 'MIXED_BLOOD', tookEffect: false, noSeats: true, price: 30 }),
    )
    expect(readBand(w)).toEqual({
      state: ['miss'],
      title: '本局無此陣營',
      detail: '你點了「混血兒」· 30◈ 已退回',
    })
  })

  it('en: a card refunded because the board had no such role', async () => {
    setLocale('en')
    const w = await mountWith(
      revealState({ choice: 'MIXED_BLOOD', tookEffect: false, noSeats: true, price: 30 }),
    )
    expect(readBand(w)).toMatchObject({
      title: 'Not on this board',
      detail: 'You picked Mixed Blood · 30◈ refunded',
    })
  })

  it.each([
    ['GOD', '神'],
    ['VILLAGER', '村民'],
    ['WOLF', '狼人'],
    ['MIXED_BLOOD', '混血兒'],
  ] as const)('names the camp of a %s card', async (choice, camp) => {
    const w = await mountWith(revealState({ choice, tookEffect: true, noSeats: false, price: 10 }))
    expect(readBand(w).detail).toBe(`你點了「${camp}」· 花費 10◈`)
  })

  it('en: a hit and a miss', async () => {
    setLocale('en')
    const hit = await mountWith(
      revealState({ choice: 'GOD', tookEffect: true, noSeats: false, price: 25 }),
    )
    expect(readBand(hit)).toMatchObject({
      title: '✓ Role-pick card took effect',
      detail: 'You picked God · 25◈ spent',
    })
    const miss = await mountWith(
      revealState({ choice: 'WOLF', tookEffect: false, noSeats: false, price: 30 }),
    )
    expect(readBand(miss)).toMatchObject({
      title: 'Role-pick card not drawn',
      detail: 'You picked Werewolf · 30◈ refunded',
    })
  })

  it('is inside the role card, above the role name', async () => {
    const w = await mountWith(
      revealState({ choice: 'GOD', tookEffect: true, noSeats: false, price: 25 }),
    )
    const card = w.get('[data-testid="role-reveal-card"]')
    expect(card.element.firstElementChild).toBe(w.get(BAND).element)
    expect(card.text().indexOf('點將卡生效')).toBeLessThan(card.text().indexOf('預言家'))
  })

  it('shows no band before the flip', async () => {
    const w = await mountWith(
      revealState({ choice: 'GOD', tookEffect: true, noSeats: false, price: 25 }),
      false,
    )
    expect(w.find(BAND).exists()).toBe(false)
  })

  it('shows no band after 隱藏', async () => {
    const w = await mountWith(
      revealState({ choice: 'GOD', tookEffect: true, noSeats: false, price: 25 }),
    )
    expect(w.find(BAND).exists()).toBe(true)
    await w.get('.hide-btn').trigger('click')
    expect(w.find(BAND).exists()).toBe(false)
  })

  it.each([null, undefined])('renders nothing when myRolePick is %s', async (v) => {
    const w = await mountWith(revealState(v))
    expect(w.find('[data-testid="role-reveal-card"]').exists()).toBe(true)
    expect(w.find(BAND).exists()).toBe(false)
  })
})
