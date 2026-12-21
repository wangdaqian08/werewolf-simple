/** ResultView 「本局道具」: my cards bound to this game, read from the server by game id. */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ResultView from '@/views/ResultView.vue'
import { useUserStore } from '@/stores/userStore'
import { setLocale } from '@/i18n'
import type { GameState, MyPerkActivation } from '@/types'

const h = vi.hoisted(() => ({ getGamePerks: vi.fn(), getMyPerks: vi.fn(), getState: vi.fn() }))

vi.mock('@/services/gameService', () => ({ gameService: { getState: h.getState } }))
vi.mock('@/services/walletService', () => ({
  walletService: {
    getGamePerks: h.getGamePerks,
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
    h.getGamePerks.mockReset()
    h.getMyPerks.mockReset()
    h.getState.mockReset()
  })

  it('a failed history read shows no card block', async () => {
    h.getGamePerks.mockRejectedValue(new Error('network'))
    const w = await mountResult()
    expect(w.find('[data-testid="result-perks"]').exists()).toBe(false)
    expect(w.find('[data-testid="play-again"]').exists()).toBe(true)
  })

  it('card names come from the locale, not the server text', async () => {
    h.getGamePerks.mockResolvedValue([
      row({ perkCode: 'NIGHT1_CHECK_IMMUNITY', perkName: '首夜免查' }),
    ])
    setLocale('en')
    const w = await mountResult()
    expect(w.get('[data-testid="result-perk"]').text()).toContain('First-night check immunity')
    expect(w.get('[data-testid="result-perk"]').text()).not.toMatch(/\p{Script=Han}/u)
  })

  it('the en line uses an ASCII colon, not the full-width one', async () => {
    h.getGamePerks.mockResolvedValue([
      row({ perkCode: 'NIGHT1_CHECK_IMMUNITY', perkName: '首夜免查' }),
    ])
    setLocale('en')
    const w = await mountResult()
    expect(w.get('[data-testid="result-perk"]').text()).toBe(
      'First-night check immunity: not used, you can use it next game',
    )
  })

  it('no card in this game shows no block', async () => {
    h.getGamePerks.mockResolvedValue([
      row({ perkCode: 'ROLE_PICK_WOLF', perkName: '點將卡·狼', status: 'CONSUMED' }), // not a card
      row({ perkCode: 'VOTE_INSIGHT', perkName: '本局VIP', status: 'REFUNDED' }), // bought in the game, coins paid back
    ])
    const w = await mountResult()
    expect(w.find('[data-testid="result-perks"]').exists()).toBe(false)
  })

  it("reads this game's cards from the server by game id, not from the newest history", async () => {
    h.getGamePerks.mockResolvedValue([row({ status: 'CONSUMED' })])
    const w = await mountResult()
    expect(h.getGamePerks).toHaveBeenCalledWith(7)
    expect(h.getMyPerks).not.toHaveBeenCalled()
    expect(w.findAll('[data-testid="result-perk"]')).toHaveLength(1)
  })

  it('a used card and a returned card show their lines', async () => {
    h.getGamePerks.mockResolvedValue([
      row({ status: 'CONSUMED' }),
      row({ perkCode: 'NIGHT1_CHECK_IMMUNITY', perkName: '首夜免查', status: 'RETURNED' }),
    ])
    const w = await mountResult()
    const lines = w.findAll('[data-testid="result-perk"]').map((l) => l.text())
    expect(w.get('[data-testid="result-perks"]').text()).toContain('本局道具')
    expect(lines).toEqual(['首夜免刀：救了你，已用掉', '首夜免查：沒有用上，下一局還能用'])
  })

  it('本局VIP: used says 本局已生效, a card back says 下一局還能用, coins paid back show no line', async () => {
    const vip = { perkCode: 'VOTE_INSIGHT', perkName: '本局VIP', pricePaid: 150 }
    h.getGamePerks.mockResolvedValue([row({ ...vip, status: 'CONSUMED' })])
    let w = await mountResult()
    expect(w.findAll('[data-testid="result-perk"]').map((l) => l.text())).toEqual([
      '本局VIP：本局已生效，已用掉',
    ])

    h.getGamePerks.mockResolvedValue([
      row({ ...vip, status: 'RETURNED' }),
      row({ ...vip, status: 'REFUNDED' }),
    ])
    w = await mountResult()
    expect(w.findAll('[data-testid="result-perk"]').map((l) => l.text())).toEqual([
      '本局VIP：沒有用上，下一局還能用',
    ])
  })
})
