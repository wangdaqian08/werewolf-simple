/**
 * GameView wiring for the mechanical wolf + medium night turns:
 *  - every one of their 8 actions is a NIGHT_TURN_ACTION, so a rejected submit bumps
 *    NightPhase's rejection-count (which resets its hasActed);
 *  - the private MediumResult / MechWolfResult events refetch the game state.
 *
 * Mounts the real GameView with a stub NightPhase; services, STOMP and audio are mocked.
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

const NEW_ACTIONS = [
  'MECH_LEARN',
  'MECH_CHECK',
  'MECH_POISON',
  'MECH_PROTECT',
  'MECH_SKIP',
  'MECH_CONFIRM',
  'MEDIUM_CHECK',
  'MEDIUM_CONFIRM',
  'GRAVEKEEPER_CONFIRM',
  'GARGOYLE_CHECK',
  'GARGOYLE_SKIP',
  'GARGOYLE_CONFIRM',
  'WOLF_BEAUTY_CHARM',
  'WOLF_BEAUTY_SKIP',
  'MIXED_BLOOD_PICK',
]

// Stands in for NightPhase: exposes the rejection count; the test emits night-action on it.
const NightPhaseStub = defineComponent({
  props: {
    rejectionCount: { type: Number, default: 0 },
    narration: { type: String, default: '' },
    mentor: { type: Object, default: null },
  },
  emits: ['night-action', 'confirm'],
  template: `<div data-testid="night-stub" :data-rejections="rejectionCount" :data-narration="narration">
    <div v-if="mentor" data-testid="mixed-blood-picked" />
  </div>`,
})

const nightState = (): GameState =>
  ({
    gameId: '7',
    phase: 'NIGHT',
    dayNumber: 1,
    hostId: 'u1',
    myRole: 'MEDIUM',
    players: [],
    events: [],
    nightPhase: { subPhase: 'MEDIUM_PICK', dayNumber: 1 },
  }) as GameState

async function mountGame(errorHandler?: (err: unknown) => void) {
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
      ...(errorHandler ? { config: { errorHandler } } : {}),
      plugins: [pinia, router],
      stubs: {
        NightPhase: NightPhaseStub,
        PlayerSlot: true,
        VolumeControl: true,
        RoleRevealCard: true,
        ActionMenu: true,
        SheriffElection: true,
        DayPhase: true,
        VotingPhase: true,
      },
    },
  })
  await flushPromises()
  return wrapper
}

async function connectAndGetPrivateHandler() {
  h.fakeClient.onConnect?.()
  await flushPromises()
  const call = h.subscribeToTopicMock.mock.calls.find((c) => c[0] === '/user/queue/private')
  return call![1] as (msg: { body: string }) => Promise<void>
}

describe('GameView — mechanical wolf + medium night turns', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.fakeClient.onConnect = null
    h.getStateMock.mockResolvedValue(nightState())
  })

  it.each(NEW_ACTIONS)('a rejected %s bumps the night rejection count', async (actionType) => {
    h.submitActionMock.mockResolvedValue({ success: false, message: 'not your turn' })
    const wrapper = await mountGame()
    const stub = wrapper.find('[data-testid="night-stub"]')
    expect(stub.attributes('data-rejections')).toBe('0')
    wrapper.findComponent(NightPhaseStub).vm.$emit('night-action', actionType, 'u2')
    await flushPromises()
    expect(h.submitActionMock).toHaveBeenCalledWith(expect.objectContaining({ actionType }))
    expect(stub.attributes('data-rejections')).toBe('1')
  })

  it('an accepted action does not bump the rejection count', async () => {
    h.submitActionMock.mockResolvedValue({ success: true })
    const wrapper = await mountGame()
    wrapper.findComponent(NightPhaseStub).vm.$emit('night-action', 'MEDIUM_CHECK', 'u2')
    await flushPromises()
    expect(wrapper.find('[data-testid="night-stub"]').attributes('data-rejections')).toBe('0')
  })

  it('an accepted 混血兒 pick re-reads the state and shows the confirm card at once', async () => {
    h.submitActionMock.mockResolvedValue({ success: true })
    const wrapper = await mountGame()
    expect(wrapper.find('[data-testid="mixed-blood-picked"]').exists()).toBe(false)
    // The pick is private: no STOMP push, so the 榜樣 shows only on the next state fetch.
    h.getStateMock.mockResolvedValue({
      ...nightState(),
      myRole: 'MIXED_BLOOD',
      nightPhase: { subPhase: 'MIXED_BLOOD_PICK', dayNumber: 1 },
      mixedBlood: {
        mentor: { userId: 'u2', seatIndex: 2, nickname: 'Bob' },
        mentorRole: null,
        wolfSide: null,
        won: null,
      },
    } as GameState)
    wrapper.findComponent(NightPhaseStub).vm.$emit('night-action', 'MIXED_BLOOD_PICK', 'u2')
    await flushPromises()
    expect(wrapper.find('[data-testid="mixed-blood-picked"]').exists()).toBe(true)
  })

  it.each(['MediumResult', 'MechWolfResult', 'GargoyleResult'])(
    '%s refetches the game state',
    async (type) => {
      await mountGame()
      const onPrivate = await connectAndGetPrivateHandler()
      h.getStateMock.mockClear()
      await onPrivate({ body: JSON.stringify({ type }) })
      expect(h.getStateMock).toHaveBeenCalledTimes(1)
    },
  )

  describe("the last wolf's kill in its own turn re-reads the state, whatever the answer", () => {
    // Nothing is broadcast after a lone kill: only a state read takes the kill grid down. Without it a
    // lost response, or "Kill already confirmed" (silently dropped by action()), left the grid up with
    // no way to end the turn, and the night (no timeout) waited forever.
    const loneTurns = [
      ['MECHANICAL_WOLF', 'MECH_WOLF_PICK'],
      ['GARGOYLE', 'GARGOYLE_RESULT'],
    ] as const
    const loneState = (myRole: string, subPhase: string): GameState =>
      ({
        ...nightState(),
        myRole,
        nightPhase: { subPhase, dayNumber: 2, loneKillPending: true },
      }) as GameState

    async function confirmKill(
      myRole: string,
      subPhase: string,
      errorHandler?: (err: unknown) => void,
    ) {
      h.getStateMock.mockResolvedValue(loneState(myRole, subPhase))
      const wrapper = await mountGame(errorHandler)
      h.getStateMock.mockClear()
      wrapper.findComponent(NightPhaseStub).vm.$emit('confirm', 'u2')
      await flushPromises()
      expect(h.submitActionMock).toHaveBeenCalledWith(
        expect.objectContaining({ actionType: 'WOLF_KILL', targetId: 'u2' }),
      )
    }

    it.each(loneTurns)('%s in %s: an accepted kill', async (role, sub) => {
      h.submitActionMock.mockResolvedValue({ success: true })
      await confirmKill(role, sub)
      expect(h.getStateMock).toHaveBeenCalledTimes(1)
    })

    it.each(loneTurns)('%s in %s: "Kill already confirmed"', async (role, sub) => {
      h.submitActionMock.mockResolvedValue({ success: false, message: 'Kill already confirmed' })
      await confirmKill(role, sub)
      expect(h.getStateMock).toHaveBeenCalledTimes(1)
    })

    it.each(loneTurns)('%s in %s: a request that fails (lost response)', async (role, sub) => {
      h.submitActionMock.mockRejectedValue(new Error('Network Error'))
      const errors: unknown[] = []
      await confirmKill(role, sub, (e) => errors.push(e))
      expect(h.getStateMock).toHaveBeenCalledTimes(1)
      // The failure still surfaces as before; the state read is added, not a swallowed error.
      expect(errors).toEqual([new Error('Network Error')])
    })

    it.each(loneTurns)('%s in %s: a rejected kill', async (role, sub) => {
      h.submitActionMock.mockResolvedValue({ success: false, message: 'Target not found or dead' })
      await confirmKill(role, sub)
      expect(h.getStateMock).toHaveBeenCalledTimes(1)
    })
  })

  it('the host gets the narration line of the newest audio; other players get none', async () => {
    const withAudio = (hostId: string): GameState =>
      ({
        ...nightState(),
        hostId,
        audioReplayBuffer: [
          {
            id: 'a',
            phase: 'NIGHT',
            subPhase: null,
            audioFiles: ['medium_open_eyes.mp3'],
            priority: 5,
            timestamp: 1,
          },
        ],
        audioSequence: {
          id: 'b',
          phase: 'NIGHT',
          subPhase: 'MEDIUM_PICK',
          audioFiles: ['medium_close_eyes.mp3'],
          priority: 5,
          timestamp: 2,
        },
      }) as GameState

    h.getStateMock.mockResolvedValue(withAudio('u1'))
    let wrapper = await mountGame()
    expect(wrapper.find('[data-testid="night-stub"]').attributes('data-narration')).toBe(
      'mediumClose',
    )

    h.getStateMock.mockResolvedValue(withAudio('someone-else'))
    wrapper = await mountGame()
    expect(wrapper.find('[data-testid="night-stub"]').attributes('data-narration')).toBe('')
  })
})
