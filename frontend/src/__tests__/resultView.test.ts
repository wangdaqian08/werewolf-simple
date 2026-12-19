import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createRouter, createMemoryHistory } from 'vue-router'
import ResultView from '@/views/ResultView.vue'
import { useGameStore } from '@/stores/gameStore'
import { useUserStore } from '@/stores/userStore'
import { gameService } from '@/services/gameService'
import type { GamePlayer, GameState, PlayerRole } from '@/types'

vi.mock('@/services/gameService', () => ({
  gameService: {
    getState: vi.fn(),
  },
}))
vi.mock('@/services/walletService', () => ({
  walletService: {
    getGamePerks: vi.fn().mockResolvedValue([]),
    getWallet: vi.fn().mockResolvedValue({ balance: 0, recent: [] }),
  },
}))

function makePlayer(
  seatIndex: number,
  userId: string,
  nickname: string,
  role: PlayerRole,
  isAlive = true,
): GamePlayer {
  return { userId, nickname, seatIndex, isAlive, isSheriff: false, role }
}

async function mountResultView(state: GameState, options: { authedUserId?: string } = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: { template: '<div>Lobby</div>' } },
      { path: '/result/:gameId', name: 'result', component: ResultView },
      { path: '/review/:gameId', name: 'review', component: { template: '<div>Review</div>' } },
      {
        path: '/review/:gameId/me',
        name: 'player-review',
        component: { template: '<div>My Review</div>' },
      },
    ],
  })

  const userStore = useUserStore()
  userStore.token = 'test-token'
  userStore.userId = options.authedUserId ?? 'user-1'
  userStore.nickname = 'Alice'

  const gameStore = useGameStore()
  gameStore.setState(state)
  vi.mocked(gameService.getState).mockResolvedValue(state)

  await router.push(`/result/${state.gameId}`)
  const wrapper = mount(ResultView, { global: { plugins: [pinia, router] } })
  await wrapper.vm.$nextTick()
  await new Promise((resolve) => setTimeout(resolve, 50))
  await wrapper.vm.$nextTick()
  return { wrapper, router, gameStore }
}

describe('ResultView - new dashboard-style gameover screen', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('renders title 好人勝 + WOLVES → 狼人勝 with sub WOLVES WIN', async () => {
    const wolvesWin: GameState = {
      gameId: 'g-wolves',
      phase: 'GAME_OVER',
      dayNumber: 5,
      winner: 'WEREWOLF',
      players: [makePlayer(1, 'user-1', 'Alice', 'VILLAGER')],
      events: [],
    }
    const { wrapper } = await mountResultView(wolvesWin)
    expect(wrapper.text()).toContain('狼人勝')
    expect(wrapper.text()).not.toContain('狼人勝利')
    expect(wrapper.text()).toContain('WOLVES WIN')
    expect(wrapper.find('.result-wolves').exists()).toBe(true)
  })

  it('renders title 好人勝 + sub VILLAGE WINS for villager win', async () => {
    const villageWin: GameState = {
      gameId: 'g-village',
      phase: 'GAME_OVER',
      dayNumber: 5,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'VILLAGER')],
      events: [],
    }
    const { wrapper } = await mountResultView(villageWin)
    expect(wrapper.text()).toContain('好人勝')
    expect(wrapper.text()).not.toContain('村民勝利')
    expect(wrapper.text()).toContain('VILLAGE WINS')
    expect(wrapper.find('.result-wolves').exists()).toBe(false)
  })

  it('shows GAME OVER label and ROLES REVEALED section header', async () => {
    const state: GameState = {
      gameId: 'g-1',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'VILLAGER')],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    expect(wrapper.text()).toContain('遊戲結束')
    expect(wrapper.text()).toContain('身份揭曉')
  })

  it('renders one .reveal-card per player (no .role-pill any more)', async () => {
    const state: GameState = {
      gameId: 'g-2',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER'),
        makePlayer(2, 'user-2', 'Bob', 'WEREWOLF'),
        makePlayer(3, 'user-3', 'Charlie', 'SEER'),
      ],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    expect(wrapper.findAll('.reveal-card')).toHaveLength(3)
    expect(wrapper.findAll('.role-pill')).toHaveLength(0)
  })

  it('sorts cards by seatIndex ascending regardless of input order', async () => {
    const state: GameState = {
      gameId: 'g-3',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [
        // intentionally shuffled
        makePlayer(7, 'user-7', 'Gina', 'WITCH'),
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER'),
        makePlayer(4, 'user-4', 'Dan', 'WEREWOLF'),
        makePlayer(2, 'user-2', 'Bob', 'WEREWOLF'),
        makePlayer(3, 'user-3', 'Charlie', 'SEER'),
      ],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    const cards = wrapper.findAll('.reveal-card')
    const seats = cards.map((c) => Number(c.attributes('data-testid')?.split('-').pop()))
    expect(seats).toEqual([1, 2, 3, 4, 7])
  })

  it('marks ONLY WEREWOLF cards with .reveal-wolf', async () => {
    const state: GameState = {
      gameId: 'g-4',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'WEREWOLF',
      players: [
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER'),
        makePlayer(2, 'user-2', 'Bob', 'WEREWOLF'),
        makePlayer(3, 'user-3', 'Charlie', 'SEER'),
        makePlayer(4, 'user-4', 'Dan', 'WEREWOLF'),
        makePlayer(5, 'user-5', 'Eve', 'GUARD'),
      ],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    const cards = wrapper.findAll('.reveal-card')
    const wolfStates = cards.map((c) => c.classes().includes('reveal-wolf'))
    expect(wolfStates).toEqual([false, true, false, true, false])
  })

  it('styles 白狼王 as a wolf and shows its name', async () => {
    const state: GameState = {
      gameId: 'g-wk',
      phase: 'GAME_OVER',
      dayNumber: 2,
      winner: 'WEREWOLF',
      players: [
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER'),
        makePlayer(2, 'user-2', 'King', 'WHITE_WOLF_KING'),
      ],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    const cards = wrapper.findAll('.reveal-card')
    expect(cards[1]?.classes()).toContain('reveal-wolf')
    expect(cards[1]?.text()).toContain('白狼王')
  })

  it('formats meta line as "{paddedSeat} · {nickname}"', async () => {
    const state: GameState = {
      gameId: 'g-5',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER'),
        makePlayer(10, 'user-10', 'Jay', 'WEREWOLF'),
      ],
      events: [],
    }
    // authed as a non-player to avoid the "我" alias replacing the nickname
    const { wrapper } = await mountResultView(state, { authedUserId: 'spectator-x' })
    const texts = wrapper.findAll('.reveal-card').map((c) => c.text())
    expect(texts[0]).toContain('01 · Alice')
    expect(texts[1]).toContain('10 · Jay')
  })

  it('renders Chinese role name in each card', async () => {
    const state: GameState = {
      gameId: 'g-6',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER'),
        makePlayer(2, 'user-2', 'Bob', 'WEREWOLF'),
        makePlayer(3, 'user-3', 'Charlie', 'SEER'),
        makePlayer(4, 'user-4', 'Dan', 'WITCH'),
        makePlayer(5, 'user-5', 'Eve', 'HUNTER'),
      ],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    const texts = wrapper.findAll('.reveal-card').map((c) => c.text())
    expect(texts[0]).toContain('村民')
    expect(texts[1]).toContain('狼人')
    expect(texts[2]).toContain('預言家')
    expect(texts[3]).toContain('女巫')
    expect(texts[4]).toContain('獵人')
  })

  it('greys out reveal-cards for players who died during the game', async () => {
    // 2026-05-11 behaviour change: the GAME_OVER reveal grid must indicate
    // which players were killed during the game. Dead players' cards get a
    // `reveal-dead` class so they render desaturated/grey.
    const state: GameState = {
      gameId: 'g-dead',
      phase: 'GAME_OVER',
      dayNumber: 3,
      winner: 'VILLAGER',
      players: [
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER', true),
        makePlayer(2, 'user-2', 'Bob', 'WEREWOLF', false), // killed
        makePlayer(3, 'user-3', 'Charlie', 'SEER', false), // killed
        makePlayer(4, 'user-4', 'Dan', 'WEREWOLF', true),
      ],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    const cards = wrapper.findAll('.reveal-card')
    const deadStates = cards.map((c) => c.classes().includes('reveal-dead'))
    expect(deadStates).toEqual([false, true, true, false])
  })

  it('dead WEREWOLF keeps reveal-wolf class so wolf identity stays readable beneath the grey', async () => {
    // Death is rendered as a grey overlay/desaturation; the role-team colour
    // underneath is still meaningful (e.g. for "who was on which team").
    const state: GameState = {
      gameId: 'g-dead-wolf',
      phase: 'GAME_OVER',
      dayNumber: 3,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Wolfie', 'WEREWOLF', false)],
      events: [],
    }
    const { wrapper } = await mountResultView(state)
    const card = wrapper.find('.reveal-card')
    expect(card.classes()).toContain('reveal-wolf')
    expect(card.classes()).toContain('reveal-dead')
  })

  it('Play Again button triggers router push to lobby', async () => {
    const state: GameState = {
      gameId: 'g-7',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'VILLAGER')],
      events: [],
    }
    const { wrapper, router } = await mountResultView(state)
    const pushSpy = vi.spyOn(router, 'push')
    await wrapper.find('[data-testid="play-again"]').trigger('click')
    expect(pushSpy).toHaveBeenCalledWith({ name: 'lobby' })
  })

  // ── Credit settlement (game-end rewards) ─────────────────────────────────

  it('renders the settlement block with my earnings, balance and per-player rewards', async () => {
    const state: GameState = {
      gameId: 'g-settle',
      phase: 'GAME_OVER',
      dayNumber: 3,
      winner: 'VILLAGER',
      players: [
        makePlayer(1, 'user-1', 'Alice', 'VILLAGER'),
        makePlayer(3, 'user-3', 'Bob', 'WEREWOLF'),
      ],
      events: [],
      settlement: {
        myEarned: 50,
        myBalance: 500,
        rewards: [
          { userId: 'user-3', nickname: 'Bob', seatIndex: 3, amount: 12 },
          { userId: 'user-1', nickname: 'Alice', seatIndex: 1, amount: 50 },
        ],
      },
    }
    // authed as a spectator so reward names render as nicknames, not "我".
    const { wrapper } = await mountResultView(state, { authedUserId: 'spectator' })
    const settlement = wrapper.find('[data-testid="settlement"]')
    expect(settlement.exists()).toBe(true)
    expect(settlement.text()).toContain('+50')
    expect(wrapper.find('[data-testid="my-earned"]').text()).toBe('+50 戰績分')
    // the same reward is also paid out as spendable coins
    expect(wrapper.find('[data-testid="my-coins"]').text()).toBe('限時特惠：同時獲得 50 金幣')
    expect(settlement.text()).toContain('500')
    // rewards sorted by seatIndex ascending regardless of input order
    const rows = wrapper.findAll('.reward-row').map((r) => r.text())
    expect(rows[0]).toContain('01 · Alice')
    expect(rows[0]).toContain('+50')
    expect(rows[1]).toContain('03 · Bob')
    expect(rows[1]).toContain('+12')
  })

  it('omits the settlement block entirely when there is no settlement', async () => {
    const state: GameState = {
      gameId: 'g-nosettle',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'VILLAGER')],
      events: [],
      settlement: null,
    }
    const { wrapper } = await mountResultView(state)
    expect(wrapper.find('[data-testid="settlement"]').exists()).toBe(false)
  })

  it('hides the my-earned line when myEarned is null but still lists rewards', async () => {
    const state: GameState = {
      gameId: 'g-noearn',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'VILLAGER')],
      events: [],
      settlement: {
        myEarned: null,
        myBalance: 200,
        rewards: [{ userId: 'user-1', nickname: 'Alice', seatIndex: 1, amount: 5 }],
      },
    }
    const { wrapper } = await mountResultView(state, { authedUserId: 'spectator' })
    expect(wrapper.find('[data-testid="settlement"]').exists()).toBe(true)
    expect(wrapper.find('.my-earned').exists()).toBe(false)
    expect(wrapper.find('[data-testid="my-coins"]').exists()).toBe(false)
    expect(wrapper.findAll('.reward-row')).toHaveLength(1)
  })

  it('a done task: 戰績分 includes it, coins do not, and the task says 已完成', async () => {
    const state: GameState = {
      gameId: 'g-task',
      phase: 'GAME_OVER',
      dayNumber: 3,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'VILLAGER')],
      events: [],
      myTask: { code: 'VILLAGER_SURVIVE_WIN', score: 10, done: true },
      settlement: { myEarned: 20, myScore: 30, myBalance: 120, rewards: [] },
    }
    const { wrapper } = await mountResultView(state)
    expect(wrapper.find('[data-testid="my-earned"]').text()).toBe('+30 戰績分')
    expect(wrapper.find('[data-testid="my-coins"]').text()).toBe('限時特惠：同時獲得 20 金幣')
    expect(wrapper.get('[data-testid="task-status"]').text()).toBe('已完成')
  })

  it('a game that earned 0 shows +0 戰績分 and no coins line', async () => {
    const state: GameState = {
      gameId: 'g-zero',
      phase: 'GAME_OVER',
      dayNumber: 1,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'WEREWOLF')],
      events: [],
      settlement: { myEarned: 0, myBalance: 200, rewards: [] },
    }
    const { wrapper } = await mountResultView(state)
    expect(wrapper.find('[data-testid="my-earned"]').text()).toBe('+0 戰績分')
    expect(wrapper.find('[data-testid="my-coins"]').exists()).toBe(false)
  })

  it('📜 上帝視角復盤 opens the review page of this game', async () => {
    const state: GameState = {
      gameId: '42',
      phase: 'GAME_OVER',
      dayNumber: 3,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'SEER')],
      events: [],
    }
    const { wrapper, router } = await mountResultView(state)
    await wrapper.find('[data-testid="open-review"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/review/42')
  })

  it('👤 玩家視角復盤 opens the player-perspective review of this game', async () => {
    const state: GameState = {
      gameId: '42',
      phase: 'GAME_OVER',
      dayNumber: 3,
      winner: 'VILLAGER',
      players: [makePlayer(1, 'user-1', 'Alice', 'SEER')],
      events: [],
    }
    const { wrapper, router } = await mountResultView(state)
    await wrapper.find('[data-testid="open-player-review"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/review/42/me')
  })
  describe('混血兒', () => {
    const mixedState = (over: Partial<GameState> = {}): GameState => ({
      gameId: 'g-mb',
      phase: 'GAME_OVER',
      dayNumber: 3,
      winner: 'VILLAGER',
      players: [
        { ...makePlayer(1, 'user-1', 'Alice', 'MIXED_BLOOD'), mentorSeatIndex: 5 },
        makePlayer(5, 'user-5', 'Eve', 'WEREWOLF'),
      ],
      events: [],
      myRole: 'MIXED_BLOOD',
      mixedBlood: {
        mentor: { userId: 'user-5', seatIndex: 5, nickname: 'Eve' },
        mentorRole: 'WEREWOLF',
        wolfSide: true,
        won: false,
      },
      ...over,
    })

    it('shows camp and the server result; the card shows the server won, not a guess', async () => {
      // Good won and the mentor is a wolf, so the roles suggest "lose"; the server says won = true.
      const { wrapper } = await mountResultView(
        mixedState({
          mixedBlood: {
            mentor: { userId: 'user-5', seatIndex: 5, nickname: 'Eve' },
            mentorRole: 'WEREWOLF',
            wolfSide: true,
            won: true,
          },
        }),
      )
      const card = wrapper.find('[data-testid="my-mixed-blood-result"]')
      expect(card.text()).toContain('你的榜樣是 5號（狼人），你屬於狼人陣營')
      expect(card.text()).toContain('你的結果：勝利')
      expect(wrapper.find('[data-testid="reveal-mentor-1"]').text()).toContain('→ 5號')
      // It sits right under the outcome subtitle, above 身份揭曉.
      expect(card.element.previousElementSibling?.classList).toContain('outcome-sub')
    })

    it('a 混血兒 who never picked counts as good: no broken 榜樣 text, no arrow', async () => {
      const { wrapper } = await mountResultView(
        mixedState({
          players: [
            makePlayer(1, 'user-1', 'Alice', 'MIXED_BLOOD'),
            makePlayer(5, 'user-5', 'Eve', 'WEREWOLF'),
          ],
          mixedBlood: { mentor: null, mentorRole: null, wolfSide: false, won: true },
        }),
      )
      const card = wrapper.find('[data-testid="my-mixed-blood-result"]')
      expect(card.text()).toContain('你沒有選擇榜樣，按好人陣營計算')
      expect(card.text()).toContain('你的結果：勝利')
      expect(card.text()).not.toContain('號（')
      expect(wrapper.find('[data-testid="reveal-mentor-1"]').exists()).toBe(false)
    })

    it('shows 失敗 and is absent for other players', async () => {
      const { wrapper } = await mountResultView(mixedState())
      expect(wrapper.find('[data-testid="my-mixed-blood-result"]').text()).toContain(
        '你的結果：失敗',
      )
      const other = await mountResultView(mixedState({ mixedBlood: null, myRole: 'VILLAGER' }), {
        authedUserId: 'user-5',
      })
      expect(other.wrapper.find('[data-testid="my-mixed-blood-result"]').exists()).toBe(false)
      expect(other.wrapper.find('[data-testid="reveal-mentor-1"]').text()).toContain('→ 5號')
    })
  })
})
