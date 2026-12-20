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
      timer: { remainingMs: 0, durationMs: 0, running: false },
      timerPresetsSeconds: [75, 180],
    } as unknown as GameState)
    await flushPromises()

    expect(store.state?.timerPresetsSeconds).toEqual([75, 180])
    expect(store.state?.timer).toMatchObject({ running: true, durationMs: 75_000 })
  })
})
