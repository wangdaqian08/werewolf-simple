/** ResultView 「本局道具」: my cards bound to this game, from my history on the server. */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ResultView from '@/views/ResultView.vue'
import { useUserStore } from '@/stores/userStore'
import type { GameState, MyPerkActivation } from '@/types'

const h = vi.hoisted(() => ({ getMyPerks: vi.fn(), getState: vi.fn() }))

vi.mock('@/services/gameService', () => ({ gameService: { getState: h.getState } }))
vi.mock('@/services/walletService', () => ({
  walletService: {
    getMyPerks: h.getMyPerks,
    getWallet: vi.fn().mockResolvedValue({ balance: 0, recent: [] }),
  },
}))

const STATE: GameState = {
  gameId: '7',
  phase: 'GAME_OVER',
  dayNumber: 2,
  winner: 'VILLAGER',
  players: [],
  events: [],
}

const row = (o: Partial<MyPerkActivation>): MyPerkActivation => ({
  perkCode: 'NIGHT1_KNIFE_IMMUNITY',
  perkName: '首夜免刀',
  status: 'RETURNED',
  pricePaid: 30,
  roomId: 1,
  gameId: 7,
  createdAt: '2026-12-19T20:00:00',
  settledAt: '2026-12-19T21:00:00',
  ...o,
})

async function mountResult() {
  const pinia = createPinia()
  setActivePinia(pinia)
  const user = useUserStore()
  user.token = 't'
  user.userId = 'u1'
  h.getState.mockResolvedValue(STATE)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: { template: '<div />' } },
      { path: '/result/:gameId', name: 'result', component: ResultView },
      { path: '/review/:gameId', name: 'review', component: { template: '<div />' } },
      { path: '/review/:gameId/me', name: 'player-review', component: { template: '<div />' } },
    ],
  })
  await router.push('/result/7')
  await router.isReady()
  const w = mount(ResultView, { global: { plugins: [pinia, router] } })
  await flushPromises()
  return w
}

describe('ResultView perk block', () => {
  beforeEach(() => {
    h.getMyPerks.mockReset()
    h.getState.mockReset()
  })

  it('a failed history read shows no card block', async () => {
    h.getMyPerks.mockRejectedValue(new Error('network'))
    const w = await mountResult()
    expect(w.find('[data-testid="result-perks"]').exists()).toBe(false)
    expect(w.find('[data-testid="play-again"]').exists()).toBe(true)
  })

  it('no card in this game shows no block', async () => {
    h.getMyPerks.mockResolvedValue([
      row({ gameId: 6 }), // another game
      row({ perkCode: 'ROLE_PICK_WOLF', perkName: '點將卡·狼', status: 'CONSUMED' }), // not a card
      row({ status: 'OWNED', gameId: null }),
    ])
    const w = await mountResult()
    expect(w.find('[data-testid="result-perks"]').exists()).toBe(false)
  })

  it('a used card and a returned card show their lines', async () => {
    h.getMyPerks.mockResolvedValue([
      row({ status: 'CONSUMED' }),
      row({ perkCode: 'NIGHT1_CHECK_IMMUNITY', perkName: '首夜免查', status: 'RETURNED' }),
    ])
    const w = await mountResult()
    const lines = w.findAll('[data-testid="result-perk"]').map((l) => l.text())
    expect(w.get('[data-testid="result-perks"]').text()).toContain('本局道具')
    expect(lines).toEqual(['首夜免刀：救了你，已用掉', '首夜免查：沒有用上，下一局還能用'])
  })
})
