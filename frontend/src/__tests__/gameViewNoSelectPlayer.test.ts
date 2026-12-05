/**
 * Audit #11: the backend has no SELECT_PLAYER action, so every tap that sent it
 * came back "Bad Request". No tap on a player slot may send it.
 *  - fallback grid (a phase whose sub-state has not loaded yet, GAME_OVER before redirect)
 *  - DayPhase's select-player event
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { defineComponent } from 'vue'
import GameView from '@/views/GameView.vue'
import { useUserStore } from '@/stores/userStore'
import type { GameState } from '@/types'

const h = vi.hoisted(() => {
  const fakeClient = {
    onConnect: null as null | (() => void),
    active: true,
    activate: vi.fn(),
    forceDisconnect: vi.fn(),
  }
  return {
    fakeClient,
    subscribeToTopicMock: vi.fn(),
    getStateMock: vi.fn(),
    submitActionMock: vi.fn(),
  }
})

vi.mock('@/services/stompClient', () => ({
  createStompClient: () => h.fakeClient,
  subscribeToTopic: h.subscribeToTopicMock,
  getStompClient: () => h.fakeClient,
  disconnectStomp: vi.fn(),
}))
vi.mock('@/services/gameService', () => ({
  gameService: { getState: h.getStateMock, submitAction: h.submitActionMock },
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

const PlayerSlotStub = defineComponent({
  props: { seat: Number, nickname: String },
  template: `<button data-testid="slot" @click="$emit('click')"><slot name="top" /></button>`,
})

const DayPhaseStub = defineComponent({
  emits: ['select-player'],
  template: `<button data-testid="day-stub" @click="$emit('select-player', 'u2')" />`,
})

const player = (userId: string, seatIndex: number) => ({
  userId,
  seatIndex,
  nickname: userId,
  avatar: '',
  isAlive: true,
  isSheriff: false,
})

async function mountWith(state: Partial<GameState>) {
  h.getStateMock.mockResolvedValue({
    gameId: '7',
    dayNumber: 1,
    hostId: 'u1',
    myRole: 'VILLAGER',
    events: [],
    players: [player('u1', 1), player('u2', 2)],
    ...state,
  } as GameState)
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
        PlayerSlot: PlayerSlotStub,
        DayPhase: DayPhaseStub,
        NightPhase: true,
        VolumeControl: true,
        RoleRevealCard: true,
        ActionMenu: true,
        SheriffElection: true,
        VotingPhase: true,
      },
    },
  })
  await flushPromises()
  return wrapper
}

describe('GameView — no SELECT_PLAYER on player taps (audit #11)', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.submitActionMock.mockResolvedValue({ success: true })
  })

  it('tapping a live player in the fallback grid sends no action', async () => {
    // NIGHT without nightPhase renders the fallback grid.
    const wrapper = await mountWith({ phase: 'NIGHT' })
    const slots = wrapper.findAll('[data-testid="slot"]')
    expect(slots).toHaveLength(2)
    await slots[1]!.trigger('click')
    await flushPromises()
    expect(h.submitActionMock).not.toHaveBeenCalled()
  })

  it("DayPhase's select-player event sends no action", async () => {
    const wrapper = await mountWith({
      phase: 'DAY_DISCUSSION',
      dayPhase: {
        subPhase: 'RESULT_REVEALED',
        dayNumber: 1,
        phaseDeadline: 0,
        phaseStarted: 0,
        canVote: true,
      },
    })
    await wrapper.get('[data-testid="day-stub"]').trigger('click')
    await flushPromises()
    expect(h.submitActionMock).not.toHaveBeenCalled()
  })
})
