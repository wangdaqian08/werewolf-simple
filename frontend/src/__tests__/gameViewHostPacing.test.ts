/**
 * Host pacing buttons in GameView: while the host's action is on its way, the
 * button is off, so a double tap sends one request and shows no error.
 *
 * Mounts the real GameView with the real VotingPhase; services, STOMP and audio are mocked.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import GameView from '@/views/GameView.vue'
import { useUserStore } from '@/stores/userStore'
import { useGameStore } from '@/stores/gameStore'
import type { GameState } from '@/types'

const h = vi.hoisted(() => ({
  fakeClient: {
    onConnect: null as null | (() => void),
    active: true,
    activate: vi.fn(),
    forceDisconnect: vi.fn(),
  },
  getStateMock: vi.fn(),
  submitActionMock: vi.fn(),
}))

vi.mock('@/services/stompClient', () => ({
  createStompClient: () => h.fakeClient,
  subscribeToTopic: vi.fn(),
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

const voteResult = (dayNumber = 1, hostId = 'u1'): GameState =>
  ({
    gameId: '7',
    phase: 'DAY_VOTING',
    dayNumber,
    hostId,
    players: [1, 2, 3].map((seat) => ({
      userId: `u${seat}`,
      nickname: `P${seat}`,
      avatar: '😊',
      seatIndex: seat,
      isAlive: seat !== 2,
      isSheriff: false,
      canVote: true,
    })),
    events: [],
    votingPhase: {
      subPhase: 'VOTE_RESULT',
      dayNumber,
      phaseDeadline: 0,
      phaseStarted: 0,
      tallyRevealed: true,
      tally: [],
      abstainVoters: [],
      eliminatedPlayerId: 'u2',
      eliminatedNickname: 'P2',
      eliminatedSeatIndex: 2,
    },
  }) as unknown as GameState

/** An action whose answer the test releases by hand. */
function pendingAnswer() {
  let answer!: (v: unknown) => void
  let fail!: (e: unknown) => void
  h.submitActionMock.mockImplementation(
    () =>
      new Promise((res, rej) => {
        answer = res
        fail = rej
      }),
  )
  return { answer: (v: unknown) => answer(v), fail: (e: unknown) => fail(e) }
}

async function mountGame(state: GameState, userId = 'u1') {
  const pinia = createPinia()
  setActivePinia(pinia)
  const userStore = useUserStore()
  userStore.token = 'tok'
  userStore.userId = userId
  h.getStateMock.mockResolvedValue(state)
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
  // A network failure reaches Vue's error handler (the http layer shows its own message).
  const wrapper = mount(GameView, {
    global: {
      plugins: [pinia, router],
      config: { errorHandler: () => {} },
      stubs: { VolumeControl: true, PlayerSlot: true, ActionMenu: true, SpeechCard: true },
    },
  })
  await flushPromises()
  return wrapper
}

const continueBtn = (w: Awaited<ReturnType<typeof mountGame>>) =>
  w.get('[data-testid="voting-continue"]')

describe('GameView host pacing: 進入夜晚 (voting-continue)', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('a double tap on 進入夜晚 sends one request and shows no error', async () => {
    const pending = pendingAnswer()
    const w = await mountGame(voteResult())
    await continueBtn(w).trigger('click')
    await continueBtn(w).trigger('click')
    expect(h.submitActionMock).toHaveBeenCalledTimes(1)
    expect(h.submitActionMock).toHaveBeenCalledWith(
      expect.objectContaining({ actionType: 'VOTING_CONTINUE' }),
    )
    expect(continueBtn(w).attributes('disabled')).toBeDefined()
    pending.answer({ success: true })
    await flushPromises()
    expect(ElMessage).not.toHaveBeenCalled()
  })

  it('the screen is rebuilt before the answer: the button is on again once the answer is in', async () => {
    const pending = pendingAnswer()
    const w = await mountGame(voteResult())
    await continueBtn(w).trigger('click')
    // The phase event lands first: GameView rebuilds VotingPhase (new key).
    useGameStore().setState(voteResult(2))
    await flushPromises()
    expect(continueBtn(w).attributes('disabled')).toBeDefined()
    pending.answer({ success: true })
    await flushPromises()
    expect(continueBtn(w).attributes('disabled')).toBeUndefined()
  })

  it('the backend refuses: the button is on again, so the host can tap once more', async () => {
    const pending = pendingAnswer()
    const w = await mountGame(voteResult())
    await continueBtn(w).trigger('click')
    pending.answer({ success: false, message: 'refused' })
    await flushPromises()
    expect(continueBtn(w).attributes('disabled')).toBeUndefined()
  })

  it('the request fails on the network: the button is on again, so the host is not stuck', async () => {
    const pending = pendingAnswer()
    const w = await mountGame(voteResult())
    await continueBtn(w).trigger('click')
    pending.fail(new Error('Network Error'))
    await flushPromises()
    expect(continueBtn(w).attributes('disabled')).toBeUndefined()
  })

  it('a player who is not the host gets no 進入夜晚 button', async () => {
    const w = await mountGame(voteResult(1, 'u3'))
    expect(w.find('[data-testid="voting-continue"]').exists()).toBe(false)
  })
})
