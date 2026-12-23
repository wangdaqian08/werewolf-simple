/**
 * useVipUnlock: buying 本局VIP from the notes sheet or the speech card, and the state read after it.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { defineComponent } from 'vue'
import { useVipUnlock } from '@/composables/useVipUnlock'
import { gameService } from '@/services/gameService'
import { useGameStore } from '@/stores/gameStore'
import type { GameState } from '@/types'

vi.mock('@/services/gameService', () => ({
  gameService: { unlockVoteInsight: vi.fn(), getState: vi.fn() },
}))
vi.mock('@/services/walletService', () => ({
  walletService: { getWallet: vi.fn().mockResolvedValue({ balance: 0, recent: [] }) },
}))

const LOCK = { seconds: [180], price: 150 }

function turn(idx: number, speakerId: string) {
  return {
    stage: 'DAY',
    status: 'WAITING',
    order: [],
    currentIdx: idx,
    currentSpeakerId: speakerId,
  }
}

function waiting(
  idx: number,
  speakerId: string,
  presets: number[],
  lock: typeof LOCK | null,
): GameState {
  return {
    gameId: 7,
    phase: 'DAY_DISCUSSION',
    speech: turn(idx, speakerId),
    timer: { remainingMs: 0, durationMs: 0, running: false },
    timerPresetsSeconds: presets,
    timerVipLock: lock,
  } as unknown as GameState
}

// The purchase succeeds; the state read after it waits until the test answers it.
function pendingRead() {
  vi.mocked(gameService.unlockVoteInsight).mockResolvedValue({
    available: true,
    unlocked: true,
    price: 150,
    rounds: 0,
    votes: null,
    allies: null,
    threats: null,
  })
  let answer: (s: GameState) => void = () => {}
  vi.mocked(gameService.getState).mockReturnValue(new Promise((r) => (answer = r)))
  return (s: GameState) => answer(s)
}

function use() {
  let api!: ReturnType<typeof useVipUnlock>
  mount(defineComponent({ setup: () => ((api = useVipUnlock(() => 7)), () => null) }))
  return api
}

describe('useVipUnlock', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('the state read after a purchase does not overwrite a timer that changed meanwhile', async () => {
    const store = useGameStore()
    store.setState({
      gameId: 7,
      speech: turn(0, 'u4'),
      timer: { remainingMs: 0, durationMs: 0, running: false },
    } as unknown as GameState)
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue({
      available: true,
      unlocked: true,
      price: 150,
      rounds: 0,
      votes: null,
      allies: null,
      threats: null,
    })
    let answer: (s: GameState) => void = () => {}
    vi.mocked(gameService.getState).mockReturnValue(new Promise((r) => (answer = r)))
    const vip = use()

    await vip.tap(150)
    await vip.tap(150)
    // The host starts 1:15 while the read is on its way; the read's snapshot predates it.
    store.setTimer({ remainingMs: 75_000, durationMs: 75_000, running: true })
    answer({
      gameId: 7,
      speech: turn(0, 'u4'),
      timer: { remainingMs: 0, durationMs: 0, running: false },
      timerPresetsSeconds: [75, 180],
    } as unknown as GameState)
    await flushPromises()

    expect(store.state?.timerPresetsSeconds).toEqual([75, 180])
    expect(store.state?.timer).toMatchObject({ running: true, durationMs: 75_000 })
  })

  it('a purchase read that lands after the turn passed changes nothing: the newer speaker, lengths and lock stay', async () => {
    const store = useGameStore()
    store.setState(waiting(0, 'u4', [75], LOCK))
    const answer = pendingRead()
    const vip = use()

    await vip.tap(150)
    await vip.tap(150)
    // The host ends u4's speech; GameView's refetch applies u5's turn first.
    store.setState(waiting(1, 'u5', [75], null))
    answer(waiting(0, 'u4', [75, 180], null))
    await flushPromises()

    expect(store.state?.speech?.currentSpeakerId).toBe('u5')
    expect(store.state?.timerPresetsSeconds).toEqual([75])
    expect(store.state?.timerVipLock).toBeNull()
  })

  it('a purchase read for the same turn changes only the lengths and the lock, nothing else', async () => {
    const store = useGameStore()
    store.setState({ ...waiting(0, 'u4', [75], LOCK), dayNumber: 3 })
    const answer = pendingRead()
    const vip = use()

    await vip.tap(150)
    await vip.tap(150)
    answer({ ...waiting(0, 'u4', [75, 180], null), dayNumber: 2 })
    await flushPromises()

    expect(store.state?.timerPresetsSeconds).toEqual([75, 180])
    expect(store.state?.timerVipLock).toBeNull()
    expect(store.state?.dayNumber).toBe(3)
  })
})
