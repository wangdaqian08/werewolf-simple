/**
 * Two vote events, two state reads, and the answers come back in the wrong order.
 * The page must keep the newer answer: the last vote stays green and the host can reveal.
 * gameService.getState's order guard does this; this test proves it for the vote screen.
 *
 * Mounts the real GameView + VotingPhase + gameService; HTTP, STOMP and audio are mocked.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import GameView from '@/views/GameView.vue'
import { useUserStore } from '@/stores/userStore'
import type { GamePlayer, GameState } from '@/types'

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
    httpGetMock: vi.fn(),
  }
})

vi.mock('@/services/stompClient', () => ({
  createStompClient: () => h.fakeClient,
  subscribeToTopic: h.subscribeToTopicMock,
  getStompClient: () => h.fakeClient,
  disconnectStomp: vi.fn(),
}))
// The real gameService runs; only the HTTP layer is faked, so its order guard is in the test.
vi.mock('@/services/http', () => ({ default: { post: vi.fn(), get: h.httpGetMock } }))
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

const SEATS = ['u1', 'u2', 'u3', 'u4', 'u5', 'u6']
const players: GamePlayer[] = SEATS.map((id, i) => ({
  userId: id,
  nickname: `P${i + 1}`,
  seatIndex: i + 1,
  isAlive: true,
  isSheriff: false,
}))

// Day vote, six voters; u1 is the host.
const voted = (ids: string[]): GameState =>
  ({
    gameId: '7',
    phase: 'DAY_VOTING',
    dayNumber: 1,
    hostId: 'u1',
    myRole: 'VILLAGER',
    players,
    events: [],
    votingPhase: {
      subPhase: 'VOTING',
      dayNumber: 1,
      phaseDeadline: 0,
      phaseStarted: 0,
      votedPlayerIds: ids,
      votesSubmitted: ids.length,
      totalVoters: 6,
      voterIds: SEATS,
      myVote: 'u2',
    },
  }) as GameState

async function mountGame() {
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
      stubs: { VolumeControl: true, ActionMenu: true, PlayerNotesSheet: true },
    },
  })
  await flushPromises()
  h.fakeClient.onConnect?.()
  await flushPromises()
  const call = h.subscribeToTopicMock.mock.calls.find((c) => c[0] === '/topic/game/7')
  return { wrapper, onGame: call![1] as (msg: { body: string }) => Promise<void> }
}

const seatVoted = (w: ReturnType<typeof mount>, seat: number) =>
  w.find(`[data-testid="vote-status-grid"] [data-seat="${seat}"]`).classes().includes('slot-ready')

describe('GameView — two state reads answer out of order', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    h.fakeClient.onConnect = null
    h.httpGetMock.mockResolvedValue({ data: voted(['u1', 'u2', 'u4', 'u6']) })
  })

  it('the older answer landing last does not undo the last vote: the host can still reveal', async () => {
    const { wrapper, onGame } = await mountGame()
    expect(wrapper.get('[data-testid="voting-reveal"]').attributes('disabled')).toBeDefined()

    // Seat 3 votes, then seat 5: each event reads the state; both reads are still on the way.
    const answers: ((s: GameState) => void)[] = []
    h.httpGetMock.mockImplementation(
      () => new Promise((r) => answers.push((s: GameState) => r({ data: s }))),
    )
    void onGame({ body: JSON.stringify({ type: 'VoteSubmitted', voterUserId: 'u3' }) })
    void onGame({ body: JSON.stringify({ type: 'VoteSubmitted', voterUserId: 'u5' }) })
    await flushPromises()
    expect(answers).toHaveLength(2)

    answers[1]!(voted(['u1', 'u2', 'u3', 'u4', 'u5', 'u6'])) // the newer read answers first
    await flushPromises()
    answers[0]!(voted(['u1', 'u2', 'u3', 'u4', 'u6'])) // the older read lands last
    await flushPromises()

    expect(seatVoted(wrapper, 5)).toBe(true)
    expect(wrapper.get('[data-testid="vote-count"]').text()).toMatch(/6\s*\/\s*6/)
    expect(wrapper.get('[data-testid="voting-reveal"]').attributes('disabled')).toBeUndefined()
  })
})
