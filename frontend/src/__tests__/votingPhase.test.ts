import { describe, it, expect, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRouter, createMemoryHistory } from 'vue-router'
import VotingPhase from '@/components/VotingPhase.vue'
import type { GamePlayer, GameSettings, VotingState } from '@/types'
import ActionMenu from '@/components/ActionMenu.vue'

describe('VotingPhase - Badge Handover UI Bug', () => {
  let pinia: ReturnType<typeof createPinia>
  let router: ReturnType<typeof createRouter>

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
    router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
  })

  // Helper to create voting phase state
  const createVotingPhase = (
    subPhase: string,
    eliminatedPlayerId?: string,
    badgeDestroyed = false,
  ): VotingState => ({
    dayNumber: 1,
    subPhase: subPhase as 'BADGE_HANDOVER' | 'BADGE_RECEIVED' | 'VOTE_RESULT',
    phaseStarted: Date.now() - 10000,
    phaseDeadline: Date.now() + 60000,
    canVote: false,
    selectedPlayerId: undefined,
    myVote: undefined,
    myVoteSkipped: false,
    votesSubmitted: 0,
    totalVoters: 0,
    tallyRevealed: false,
    revealDeadline: undefined,
    tally: [],
    eliminatedPlayerId,
    eliminatedNickname: eliminatedPlayerId ? 'Sheriff' : undefined,
    eliminatedSeatIndex: eliminatedPlayerId ? 1 : undefined,
    eliminatedAvatar: '⭐',
    idiotRevealedId: undefined,
    idiotRevealedNickname: undefined,
    idiotRevealedSeatIndex: undefined,
    badgeDestroyed,
  })

  // Helper to create players
  const createPlayers = (sheriffUserId: string): GamePlayer[] => [
    {
      userId: sheriffUserId,
      nickname: 'Sheriff',
      avatar: '⭐',
      seatIndex: 1,
      role: 'VILLAGER' as const,
      isAlive: false,
      isSheriff: true,
      canVote: true,
      idiotRevealed: false,
    },
    {
      userId: 'player-2',
      nickname: 'Player2',
      avatar: '😊',
      seatIndex: 2,
      role: 'VILLAGER' as const,
      isAlive: true,
      isSheriff: false,
      canVote: true,
      idiotRevealed: false,
    },
    {
      userId: 'player-3',
      nickname: 'Player3',
      avatar: '😊',
      seatIndex: 3,
      role: 'VILLAGER' as const,
      isAlive: true,
      isSheriff: false,
      canVote: true,
      idiotRevealed: false,
    },
  ]

  it('only eliminated sheriff can see badge handover buttons', async () => {
    const sheriffUserId = 'sheriff-1'
    const votingPhase = createVotingPhase('BADGE_HANDOVER', sheriffUserId)
    const players = createPlayers(sheriffUserId)

    const wrapper = mount(VotingPhase, {
      global: {
        plugins: [pinia, router],
      },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: sheriffUserId, // Current user is the dying sheriff
        currentSheriffUserId: sheriffUserId,
        isHost: false,
      },
    })

    await wrapper.vm.$nextTick()

    // Check that badge handover buttons are visible by checking button elements
    const buttons = wrapper.findAll('button')
    const buttonLabels = buttons.map((btn) => btn.text())
    expect(buttonLabels).toContain('移交警徽')
    expect(buttonLabels).toContain('銷燬')
  })

  it('other players cannot see badge handover buttons', async () => {
    const sheriffUserId = 'sheriff-1'
    const otherPlayerId = 'player-2'
    const votingPhase = createVotingPhase('BADGE_HANDOVER', sheriffUserId)
    const players = createPlayers(sheriffUserId)

    const wrapper = mount(VotingPhase, {
      global: {
        plugins: [pinia, router],
      },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: otherPlayerId, // Current user is NOT the dying sheriff
        currentSheriffUserId: sheriffUserId,
        isHost: false,
      },
    })

    await wrapper.vm.$nextTick()

    // Check that badge handover buttons are NOT visible
    const buttons = wrapper.findAll('button')
    const buttonLabels = buttons.map((btn) => btn.text())
    expect(buttonLabels).not.toContain('移交警徽')
    expect(buttonLabels).not.toContain('銷燬')

    // Should show waiting message
    expect(wrapper.html()).toContain('等待警長移交警徽')
  })

  it('host cannot see badge handover buttons if not eliminated sheriff', async () => {
    const sheriffUserId = 'sheriff-1'
    const hostId = 'player-2'
    const votingPhase = createVotingPhase('BADGE_HANDOVER', sheriffUserId)
    const players = createPlayers(sheriffUserId)

    const wrapper = mount(VotingPhase, {
      global: {
        plugins: [pinia, router],
      },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: hostId, // Current user is the host but NOT the dying sheriff
        currentSheriffUserId: sheriffUserId,
        isHost: true,
      },
    })

    await wrapper.vm.$nextTick()

    // Check that badge handover buttons are NOT visible
    const buttons = wrapper.findAll('button')
    const buttonLabels = buttons.map((btn) => btn.text())
    expect(buttonLabels).not.toContain('移交警徽')
    expect(buttonLabels).not.toContain('銷燬')

    // Should show waiting message
    expect(wrapper.html()).toContain('等待警長移交警徽')
  })

  // Removed: "shows badge passed message after badge is handed over".
  // The previous test set subPhase=BADGE_HANDOVER while the player flags
  // already reflected a completed pass — a state the backend never actually
  // emits. handleBadge atomically updates both player.sheriff flags AND
  // sub-phase=VOTE_RESULT in the same transaction, and `broadcastGameAfterCommit`
  // defers STOMP fan-out until the commit lands, so by the time any client
  // observes the new flags subPhase is already VOTE_RESULT (covered by the
  // "host can continue to night after badge is handed over (VOTE_RESULT phase)"
  // test below).

  it('shows badge destroyed message when badge is destroyed', async () => {
    const sheriffUserId = 'sheriff-1'
    const votingPhase = createVotingPhase('BADGE_HANDOVER', sheriffUserId, true) // badgeDestroyed = true
    const players = [
      {
        userId: sheriffUserId,
        nickname: 'Sheriff',
        avatar: '⭐',
        seatIndex: 1,
        role: 'VILLAGER' as const,
        isAlive: false,
        isSheriff: false, // Badge destroyed
        canVote: true,
        idiotRevealed: false,
      },
      {
        userId: 'player-2',
        nickname: 'Player2',
        avatar: '😊',
        seatIndex: 2,
        role: 'VILLAGER' as const,
        isAlive: true,
        isSheriff: false,
        canVote: true,
        idiotRevealed: false,
      },
    ]

    const wrapper = mount(VotingPhase, {
      global: {
        plugins: [pinia, router],
      },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: 'player-2',
        // After destroy, backend cleared game.sheriffUserId.
        currentSheriffUserId: null,
        isHost: false,
      },
    })

    await wrapper.vm.$nextTick()

    // Check that badge destroyed message is visible
    expect(wrapper.html()).toContain('警徽已銷燬')

    // Check that badge handover buttons are NOT visible
    const buttons = wrapper.findAll('button')
    const buttonLabels = buttons.map((btn) => btn.text())
    expect(buttonLabels).not.toContain('移交警徽')
    expect(buttonLabels).not.toContain('銷燬')
  })

  // The "你已出局 · 先點選繼承人，再按「移交警徽」" banner is addressed to "you"
  // and only the dying sheriff is in fact eliminated. It must not show to
  // alive viewers — they already see the footer hint "等待警長移交警徽".
  it('alive non-sheriff does NOT see "you are eliminated" banner during BADGE_HANDOVER', async () => {
    const sheriffUserId = 'sheriff-1'
    const aliveOtherId = 'player-2'
    const votingPhase = createVotingPhase('BADGE_HANDOVER', sheriffUserId)
    const players = createPlayers(sheriffUserId)

    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: aliveOtherId,
        currentSheriffUserId: sheriffUserId,
        isHost: false,
      },
    })

    await wrapper.vm.$nextTick()

    expect(wrapper.html()).not.toContain('你已出局')
    expect(wrapper.html()).not.toContain('You are eliminated')
    expect(wrapper.html()).toContain('等待警長移交警徽')
  })

  it('alive host does NOT see "you are eliminated" banner during BADGE_HANDOVER', async () => {
    const sheriffUserId = 'sheriff-1'
    const hostId = 'player-2'
    const votingPhase = createVotingPhase('BADGE_HANDOVER', sheriffUserId)
    const players = createPlayers(sheriffUserId)

    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: hostId,
        currentSheriffUserId: sheriffUserId,
        isHost: true,
      },
    })

    await wrapper.vm.$nextTick()

    expect(wrapper.html()).not.toContain('你已出局')
  })

  it('eliminated sheriff DOES see "you are eliminated · choose heir" banner during BADGE_HANDOVER', async () => {
    const sheriffUserId = 'sheriff-1'
    const votingPhase = createVotingPhase('BADGE_HANDOVER', sheriffUserId)
    const players = createPlayers(sheriffUserId)

    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: sheriffUserId,
        currentSheriffUserId: sheriffUserId,
        isHost: false,
      },
    })

    await wrapper.vm.$nextTick()

    expect(wrapper.html()).toContain('你已出局')
    expect(wrapper.html()).toContain('先點選繼承人，再按「移交警徽」')
  })

  it('hunter shoots sheriff: the dying sheriff (not the voted-out hunter) sees the pass-badge UI', async () => {
    // 2026-05-12 bug repro (game 23 in production): hunter was voted out and
    // shot the sheriff. Frontend previously gated `isEliminatedSheriff` on
    // `eliminatedPlayerId === myUserId`, which is the *hunter's* id in this
    // path — so the sheriff (the actual badge-holder who must pass) never saw
    // the pass-badge button and the host was offered the Night button
    // prematurely. backend then rejected VOTING_CONTINUE with
    // "Not in VOTE_RESULT sub-phase".
    const hunterUserId = 'hunter-1' // voted out → eliminatedPlayerId
    const sheriffUserId = 'sheriff-1' // shot by hunter → currentSheriffUserId
    const votingPhase = createVotingPhase('BADGE_HANDOVER', hunterUserId)
    const players = [
      {
        userId: hunterUserId,
        nickname: 'Hunter',
        avatar: '🏹',
        seatIndex: 1,
        role: 'HUNTER' as const,
        isAlive: false,
        isSheriff: false,
        canVote: true,
        idiotRevealed: false,
      },
      {
        userId: sheriffUserId,
        nickname: 'Sheriff',
        avatar: '⭐',
        seatIndex: 2,
        role: 'VILLAGER' as const,
        // Deferred-kill: still alive during BADGE_HANDOVER per the 國標 cadence
        // the backend now implements.
        isAlive: true,
        isSheriff: true,
        canVote: true,
        idiotRevealed: false,
      },
    ]

    // Mount as the dying sheriff: they must see Pass + Destroy buttons.
    const sheriffWrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: sheriffUserId,
        currentSheriffUserId: sheriffUserId,
        isHost: false,
      },
    })
    await sheriffWrapper.vm.$nextTick()
    const sheriffButtons = sheriffWrapper.findAll('button').map((b) => b.text())
    expect(sheriffButtons).toContain('移交警徽')
    expect(sheriffButtons).toContain('銷燬')

    // And the host must NOT yet see "Night" — badge handover blocks it.
    const hostWrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: 'host-x',
        currentSheriffUserId: sheriffUserId,
        isHost: true,
      },
    })
    await hostWrapper.vm.$nextTick()
    const hostButtons = hostWrapper.findAll('button').map((b) => b.text())
    expect(hostButtons).not.toContain('→ 進入夜晚 / Night')
    expect(hostWrapper.html()).toContain('等待警長移交警徽')
  })

  it('host can continue to night after badge is handed over (VOTE_RESULT phase)', async () => {
    // Bug fix: when sheriff passes badge, backend transitions to VOTE_RESULT
    // Host should be able to see the continue button
    const oldSheriffId = 'sheriff-1'
    const newSheriffId = 'player-2'
    // After badge handover, backend transitions to VOTE_RESULT
    const votingPhase = createVotingPhase('VOTE_RESULT', oldSheriffId, false)
    // VOTE_RESULT shows tally, so we need to set tallyRevealed
    const votingPhaseWithTally = { ...votingPhase, tallyRevealed: true }
    const players = [
      {
        userId: oldSheriffId,
        nickname: 'OldSheriff',
        avatar: '⭐',
        seatIndex: 1,
        role: 'VILLAGER' as const,
        isAlive: false,
        isSheriff: false, // Badge has been handed over
        canVote: true,
        idiotRevealed: false,
      },
      {
        userId: newSheriffId,
        nickname: 'NewSheriff',
        avatar: '😊',
        seatIndex: 2,
        role: 'VILLAGER' as const,
        isAlive: true,
        isSheriff: true, // New sheriff
        canVote: true,
        idiotRevealed: false,
      },
      {
        userId: 'player-3',
        nickname: 'Player3',
        avatar: '😊',
        seatIndex: 3,
        role: 'VILLAGER' as const,
        isAlive: true,
        isSheriff: false,
        canVote: true,
        idiotRevealed: false,
      },
    ]

    const wrapper = mount(VotingPhase, {
      global: {
        plugins: [pinia, router],
      },
      props: {
        gameId: 1,
        votingPhase: votingPhaseWithTally,
        players,
        myUserId: 'player-3',
        isHost: true, // Current user is host
      },
    })

    await wrapper.vm.$nextTick()

    // Check that host can see the continue button
    const buttons = wrapper.findAll('button')
    const buttonLabels = buttons.map((btn) => btn.text())
    expect(buttonLabels).toContain('→ 進入夜晚')
  })

  it('host can continue to night after badge is destroyed (VOTE_RESULT phase)', async () => {
    // Bug fix: when sheriff destroys badge, backend transitions to VOTE_RESULT
    // Host should be able to see the continue button
    const sheriffUserId = 'sheriff-1'
    // After badge destruction, backend transitions to VOTE_RESULT
    const votingPhase = createVotingPhase('VOTE_RESULT', sheriffUserId, true) // badgeDestroyed = true
    // VOTE_RESULT shows tally, so we need to set tallyRevealed
    const votingPhaseWithTally = { ...votingPhase, tallyRevealed: true }
    const players = [
      {
        userId: sheriffUserId,
        nickname: 'Sheriff',
        avatar: '⭐',
        seatIndex: 1,
        role: 'VILLAGER' as const,
        isAlive: false,
        isSheriff: false, // Badge destroyed
        canVote: true,
        idiotRevealed: false,
      },
      {
        userId: 'player-2',
        nickname: 'Player2',
        avatar: '😊',
        seatIndex: 2,
        role: 'VILLAGER' as const,
        isAlive: true,
        isSheriff: false,
        canVote: true,
        idiotRevealed: false,
      },
    ]

    const wrapper = mount(VotingPhase, {
      global: {
        plugins: [pinia, router],
      },
      props: {
        gameId: 1,
        votingPhase: votingPhaseWithTally,
        players,
        myUserId: 'player-2',
        isHost: true, // Current user is host
      },
    })

    await wrapper.vm.$nextTick()

    // Check that host can see the continue button
    const buttons = wrapper.findAll('button')
    const buttonLabels = buttons.map((btn) => btn.text())
    expect(buttonLabels).toContain('→ 進入夜晚')
  })
})

// ── Layout regression: my-role-chip left, log-fab + ActionMenu in right-stack ────
describe('VotingPhase — below-arch layout', () => {
  let pinia: ReturnType<typeof createPinia>
  let router: ReturnType<typeof createRouter>

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
    router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
  })

  const baseVoting: VotingState = {
    dayNumber: 1,
    subPhase: 'VOTING',
    phaseStarted: Date.now() - 10000,
    phaseDeadline: Date.now() + 60000,
    canVote: true,
    votesSubmitted: 0,
    totalVoters: 6,
    tallyRevealed: false,
    tally: [],
    badgeDestroyed: false,
  } as unknown as VotingState

  const wolfPlayers: GamePlayer[] = [
    {
      userId: 'wolf-1',
      nickname: 'Wolf',
      avatar: '🐺',
      seatIndex: 1,
      role: 'WEREWOLF' as const,
      isAlive: true,
      isSheriff: false,
      canVote: true,
      idiotRevealed: false,
    },
    {
      userId: 'p-2',
      nickname: 'P2',
      avatar: '😊',
      seatIndex: 2,
      role: 'VILLAGER' as const,
      isAlive: true,
      isSheriff: false,
      canVote: true,
      idiotRevealed: false,
    },
  ]

  function mountVoting() {
    return mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase: baseVoting,
        players: wolfPlayers,
        myUserId: 'wolf-1',
        isHost: false,
        myRole: 'WEREWOLF',
        isAlive: true,
      },
    })
  }

  it('my-role-chip is a direct child of role-history-row (left side, original spot)', () => {
    const wrapper = mountVoting()
    const chip = wrapper.find('.role-history-row > .my-role-chip')
    expect(chip.exists()).toBe(true)
  })

  it('log-fab + ActionMenu live inside .right-stack inside role-history-row', () => {
    const wrapper = mountVoting()
    const rightStack = wrapper.find('.role-history-row > .right-stack')
    expect(rightStack.exists()).toBe(true)
    expect(rightStack.find('[data-testid="log-fab"]').exists()).toBe(true)
    expect(rightStack.find('[data-testid="action-menu-btn"]').exists()).toBe(true)
  })

  it('Action chip is NOT bundled under my-role-chip on the left', () => {
    const wrapper = mountVoting()
    // The old role-action-col wrapper must be gone — ActionMenu lives on the right now.
    expect(wrapper.find('.role-action-col').exists()).toBe(false)
  })

  it('passes the ActionMenu take target up with self-destruct', () => {
    const wrapper = mountVoting()
    wrapper.findComponent(ActionMenu).vm.$emit('self-destruct', 'p-2')
    expect(wrapper.emitted('self-destruct')?.[0]).toEqual(['p-2'])
  })
})

describe('VotingPhase — room info button (settings-fab)', () => {
  let pinia: ReturnType<typeof createPinia>
  let router: ReturnType<typeof createRouter>

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
    router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
  })

  const GAME_SETTINGS: GameSettings = {
    roomCode: '358',
    totalPlayers: 6,
    wolfCount: 2,
    roles: ['WEREWOLF', 'WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'],
    hasSheriff: true,
    witchSelfSaveAllowed: true,
    noKillAllowed: false,
    guardSkipAllowed: false,
    winCondition: 'CLASSIC',
  }

  const votingPhase: VotingState = {
    dayNumber: 1,
    subPhase: 'VOTING',
    phaseStarted: Date.now() - 10000,
    phaseDeadline: Date.now() + 60000,
    canVote: true,
    myVoteSkipped: false,
    votesSubmitted: 0,
    totalVoters: 2,
    tallyRevealed: false,
    tally: [],
    badgeDestroyed: false,
  } as VotingState

  const players: GamePlayer[] = [
    {
      userId: 'u1',
      nickname: 'Alice',
      seatIndex: 1,
      isAlive: true,
      isSheriff: false,
      canVote: true,
      idiotRevealed: false,
    },
    {
      userId: 'u2',
      nickname: 'Bob',
      seatIndex: 2,
      isAlive: true,
      isSheriff: false,
      canVote: true,
      idiotRevealed: false,
    },
  ]

  it('renders the settings-fab and opens the room info modal on click', async () => {
    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId: 'u1',
        isHost: false,
        // myRole present so the role-history-row (which hosts the right-stack) renders
        myRole: 'VILLAGER',
        isAlive: true,
        gameSettings: GAME_SETTINGS,
      },
      attachTo: document.body,
    })

    const fab = wrapper.find('[data-testid="settings-fab"]')
    expect(fab.exists()).toBe(true)

    await fab.trigger('click')
    await wrapper.vm.$nextTick()

    expect(document.body.querySelector('[data-testid="settings-modal"]')).not.toBeNull()
    expect(
      document.body.querySelector('[data-testid="settings-room-code"]')?.textContent,
    ).toContain('358')

    wrapper.unmount()
  })
})

describe('VotingPhase — abstainers on the revealed tally', () => {
  const players: GamePlayer[] = [1, 2, 3].map((seat) => ({
    userId: `p${seat}`,
    nickname: `P${seat}`,
    avatar: '😊',
    seatIndex: seat,
    role: 'VILLAGER' as const,
    isAlive: true,
    isSheriff: false,
    canVote: true,
    idiotRevealed: false,
  }))

  const mountResult = (abstainVoters: VotingState['abstainVoters'], extra: object = {}) => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    return mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        players,
        myUserId: 'p1',
        isHost: false,
        votingPhase: {
          subPhase: 'VOTE_RESULT',
          dayNumber: 1,
          phaseDeadline: 0,
          phaseStarted: 0,
          tallyRevealed: true,
          tally: [
            {
              playerId: 'p2',
              nickname: 'P2',
              seatIndex: 2,
              votes: 1,
              voters: [{ userId: 'p1', nickname: 'P1', seatIndex: 1 }],
            },
          ],
          abstainVoters,
        } as VotingState,
        ...extra,
      },
    })
  }

  it('each voted-for column shows the seat on one line and the name on the next, with no avatar', () => {
    const wrapper = mountResult([{ userId: 'p3', nickname: 'P3', seatIndex: 3 }])
    const col = wrapper.find('.vote-col:not(.vote-col-abstain)')
    expect(col.find('.vote-col-seat').text()).toBe('2號')
    expect(col.find('.vote-col-name').text()).toBe('P2')
    expect(col.find('.vcol-row .vcol-seatno').text()).toBe('1號')
    expect(col.find('.vcol-row .vcol-name').text()).toBe('P1')
    expect(wrapper.find('.vote-columns .vote-col-avatar').exists()).toBe(false)
    expect(wrapper.find('.vote-columns .vcol-avatar').exists()).toBe(false)
    expect(wrapper.find('.vote-col-abstain .vcol-seatno').text()).toBe('3號')
  })

  it('the vote history columns use the same seat-and-name layout', async () => {
    const wrapper = mountResult([], {
      voteHistory: [
        {
          dayNumber: 1,
          tally: [
            {
              playerId: 'p3',
              nickname: 'P3',
              seatIndex: 3,
              votes: 1,
              voters: [{ userId: 'p1', nickname: 'P1', seatIndex: 1 }],
            },
          ],
        },
      ],
    })
    try {
      await wrapper.find('.history-btn').trigger('click')
      const col = document.body.querySelector('.history-round .vote-col')!
      expect(col.querySelector('.vote-col-seat')?.textContent?.trim()).toBe('3號')
      expect(col.querySelector('.vote-col-name')?.textContent?.trim()).toBe('P3')
      expect(col.querySelector('.vcol-row .vcol-seatno')?.textContent?.trim()).toBe('1號')
      expect(col.querySelector('.vcol-row .vcol-name')?.textContent?.trim()).toBe('P1')
      expect(col.querySelector('.vote-col-avatar, .vcol-avatar')).toBeNull()
    } finally {
      wrapper.unmount()
    }
  })

  it('shows a 棄票 column naming every abstainer', () => {
    const wrapper = mountResult([{ userId: 'p3', nickname: 'P3', seatIndex: 3 }])
    const col = wrapper.find('.vote-col-abstain')
    expect(col.exists()).toBe(true)
    expect(col.text()).toContain('棄票')
    expect(col.text()).toContain('P3')
    expect(col.find('.vote-col-count').text()).toBe('1')
  })

  it('still shows the 棄票 column with 無 when nobody abstained', () => {
    const wrapper = mountResult([])
    const col = wrapper.find('.vote-col-abstain')
    expect(col.exists()).toBe(true)
    expect(col.find('.vote-col-count').text()).toBe('0')
    expect(col.find('.vote-col-body').text()).toContain('無')
  })
})

describe('VotingPhase — hunter role card', () => {
  it('states that a poisoned hunter cannot shoot', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      attachTo: document.body,
      props: {
        gameId: 1,
        players: [],
        myUserId: 'p1',
        isHost: false,
        myRole: 'HUNTER',
        votingPhase: {
          subPhase: 'VOTING',
          dayNumber: 1,
          phaseDeadline: 0,
          phaseStarted: 0,
        } as VotingState,
      },
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('.rc-desc')?.textContent).toContain(
      '被黑狼王開槍帶走時也可以',
    )
    wrapper.unmount()
  })
})

describe('VotingPhase — 黑狼王 role card', () => {
  it('role card shows the 黑狼王 shot rule', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      attachTo: document.body,
      props: {
        gameId: 1,
        players: [],
        myUserId: 'p1',
        isHost: false,
        myRole: 'BLACK_WOLF_KING',
        votingPhase: {
          subPhase: 'VOTING',
          dayNumber: 1,
          phaseDeadline: 0,
          phaseStarted: 0,
        } as VotingState,
      },
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('.rc-name-zh')?.textContent).toBe('黑狼王')
    expect(document.body.querySelector('.rc-desc')?.textContent).toBe(
      '夜晚與狼隊一起襲擊。出局時（被投出、夜晚死亡或被獵人帶走）可開槍帶走一名玩家；被女巫毒死或自爆時無法開槍。',
    )
    wrapper.unmount()
  })
})

describe('VotingPhase — PK re-vote and badge heir rules', () => {
  let pinia: ReturnType<typeof createPinia>
  let router: ReturnType<typeof createRouter>

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
    router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
  })

  const players: GamePlayer[] = [1, 2, 3, 4].map((n) => ({
    userId: `p${n}`,
    nickname: `P${n}`,
    seatIndex: n,
    isAlive: true,
    isSheriff: n === 3,
    canVote: true,
  }))

  const voting = (over: Partial<VotingState>): VotingState => ({
    dayNumber: 1,
    subPhase: 'RE_VOTING',
    phaseStarted: Date.now() - 1000,
    phaseDeadline: 0,
    canVote: true,
    votesSubmitted: 0,
    totalVoters: 2,
    tallyRevealed: false,
    tally: [],
    ...over,
  })

  const mountAs = (myUserId: string, votingPhase: VotingState) =>
    mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players,
        myUserId,
        isHost: false,
        currentSheriffUserId: 'p3',
      },
    })

  it('a PK re-vote names the tied players and only they can be picked', async () => {
    const wrapper = mountAs('p1', voting({ pkCandidates: ['p2', 'p3'] }))
    expect(wrapper.find('[data-testid="pk-banner"]').text()).toContain('2號')
    expect(wrapper.find('[data-testid="pk-banner"]').text()).toContain('3號')

    await wrapper.find('.player-grid [data-seat="4"]').trigger('click')
    expect(wrapper.emitted('selectPlayer')).toBeUndefined()
    await wrapper.find('.player-grid [data-seat="2"]').trigger('click')
    expect(wrapper.emitted('selectPlayer')?.[0]).toEqual(['p2'])
  })

  const pkSpeech = {
    stage: 'PK' as const,
    status: 'WAITING' as const,
    currentIdx: 0,
    currentSpeakerId: 'p2',
    order: [
      { userId: 'p2', seatIndex: 2, nickname: 'P2', out: false },
      { userId: 'p3', seatIndex: 3, nickname: 'P3', out: false },
    ],
  }
  const mountPk = (myUserId: string, isHost = false) =>
    mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase: voting({ subPhase: 'PK_SPEECH', pkCandidates: ['p2', 'p3'], canVote: false }),
        players,
        myUserId,
        isHost,
        currentSheriffUserId: 'p3',
        speech: pkSpeech,
        timerPresets: [75, 180],
      },
    })

  it('PK speeches: the tied players are named and the speech card shows whose turn it is', () => {
    const wrapper = mountPk('p1')
    expect(wrapper.find('[data-testid="pk-banner"]').text()).toContain('2號')
    expect(wrapper.find('[data-testid="speech-card"]').attributes('data-stage')).toBe('PK')
    expect(wrapper.find('[data-testid="speech-current-speaker"]').attributes('data-seat')).toBe('2')
  })

  it("PK speeches: the speaker's seat has a gold frame; it breathes only while the countdown runs", async () => {
    const wrapper = mountPk('p1')
    const seat = () => wrapper.find('[data-testid="vote-status-grid"] [data-seat="2"]').classes()
    expect(seat()).toContain('seat-speaker')
    expect(wrapper.findAll('.seat-pulse')).toHaveLength(0) // waiting for the start

    await wrapper.setProps({
      timer: { remainingMs: 60_000, durationMs: 75_000, running: true, paused: false },
    })
    expect(seat()).toContain('seat-pulse')
    expect(wrapper.findAll('[data-testid="vote-status-grid"] .seat-pulse')).toHaveLength(1)

    await wrapper.setProps({
      timer: { remainingMs: 40_000, durationMs: 75_000, running: false, paused: true },
    })
    expect(seat()).toContain('seat-speaker')
    expect(seat()).not.toContain('seat-pulse')
  })

  it('a vote in progress has no speaker seat', () => {
    const wrapper = mountAs('p1', voting({ subPhase: 'VOTING' }))
    expect(wrapper.findAll('.seat-speaker')).toHaveLength(0)
  })

  it('PK speeches: nobody has a vote, abstain or reveal button — only the card can be pressed', () => {
    for (const [me, host] of [
      ['p1', false],
      ['p4', true],
      ['p2', false],
    ] as const) {
      const wrapper = mountPk(me, host)
      expect(wrapper.find('[data-testid="pk-speech-hint"]').exists()).toBe(true)
      for (const id of [
        'voting-vote',
        'voting-skip',
        'voting-unvote',
        'voting-reveal',
        'voting-continue',
      ])
        expect(wrapper.find(`[data-testid="${id}"]`).exists()).toBe(false)
    }
  })

  it('PK speeches: the speaker starts the countdown, a bystander cannot', async () => {
    expect(mountPk('p1').find('[data-testid="speech-start-75"]').exists()).toBe(false)
    const speaker = mountPk('p2')
    await speaker.find('[data-testid="speech-start-75"]').trigger('click')
    expect(speaker.emitted('speech-start')).toEqual([[75]])
  })

  it('PK speeches: a seat tap selects nobody and no vote count is shown', async () => {
    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase: voting({ subPhase: 'PK_SPEECH', pkCandidates: ['p2', 'p3'], canVote: true }),
        players,
        myUserId: 'p1',
        isHost: false,
        currentSheriffUserId: 'p3',
        speech: pkSpeech,
        timerPresets: [75, 180],
      },
    })
    await wrapper.find('[data-seat="2"]').trigger('click')
    expect(wrapper.find('.selected, .slot-selected').exists()).toBe(false)
    expect(wrapper.find('.vote-count-bar').exists()).toBe(false)
    expect(wrapper.find('.vote-columns-wrap').exists()).toBe(false)
  })

  it('the voting screens have no timer and no sun arc', () => {
    for (const subPhase of ['VOTING', 'RE_VOTING', 'PK_SPEECH'] as const) {
      const wrapper = mountAs('p1', voting({ subPhase }))
      expect(wrapper.find('.day-timer').exists()).toBe(false)
      expect(wrapper.find('.sun-arc-wrap').exists()).toBe(false)
    }
  })

  it('a PK candidate is told they cannot vote this round', () => {
    const wrapper = mountAs('p2', voting({ pkCandidates: ['p2', 'p3'], canVote: false }))
    expect(wrapper.find('[data-testid="voting-no-vote"]').text()).toBe('你在PK臺上，本輪不能投票')
  })

  it('the dying sheriff cannot pick himself as the badge heir', async () => {
    const wrapper = mountAs(
      'p3',
      voting({ subPhase: 'BADGE_HANDOVER', eliminatedPlayerId: 'p4', canVote: false }),
    )
    await wrapper.find('.player-grid [data-seat="3"]').trigger('click')
    expect(wrapper.emitted('selectPlayer')).toBeUndefined()
    await wrapper.find('.player-grid [data-seat="1"]').trigger('click')
    expect(wrapper.emitted('selectPlayer')?.[0]).toEqual(['p1'])
  })
})

describe('VotingPhase — private shot of the voted-out shooter', () => {
  const players: GamePlayer[] = [1, 2, 3].map((seat) => ({
    userId: `p${seat}`,
    nickname: `P${seat}`,
    avatar: '😊',
    seatIndex: seat,
    role: seat === 2 ? ('HUNTER' as const) : undefined,
    isAlive: seat !== 2,
    isSheriff: false,
    canVote: true,
    idiotRevealed: false,
  }))

  // canShoot is private: the backend sets it only on the shooter's own state
  // (the voted-out p2, or a chained shooter).
  const mountShot = (
    myUserId: string,
    { isHost = false, tallyRevealed = true, shooter = 'p2', subPhase = 'VOTE_RESULT' } = {},
  ) => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    return mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        players,
        myUserId,
        isHost,
        sheriffUserId: subPhase === 'BADGE_HANDOVER' ? 'p2' : null,
        votingPhase: {
          subPhase,
          dayNumber: 2,
          phaseDeadline: 0,
          phaseStarted: 0,
          tallyRevealed,
          tally: [
            {
              playerId: 'p2',
              nickname: 'P2',
              seatIndex: 2,
              votes: 2,
              voters: [
                { userId: 'p1', nickname: 'P1', seatIndex: 1 },
                { userId: 'p3', nickname: 'P3', seatIndex: 3 },
              ],
            },
          ],
          abstainVoters: [],
          eliminatedPlayerId: 'p2',
          eliminatedNickname: 'P2',
          eliminatedSeatIndex: 2,
          canShoot: myUserId === shooter,
        } as VotingState,
      },
    })
  }

  it('the shooter sees the shot banner and the shoot buttons', () => {
    const wrapper = mountShot('p2')
    expect(wrapper.find('[data-testid="voting-shoot-banner"]').text()).toContain('開槍')
    expect(wrapper.find('[data-testid="voting-hunter-shoot"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="voting-hunter-pass"]').exists()).toBe(true)
  })

  // The hunter and the 黑狼王 share this screen: it must not tell which one fires.
  it('the shoot screen names no role and warns the chance ends', () => {
    const text = mountShot('p2').text()
    for (const word of ['獵人', 'Hunter', '狼王', 'Wolf King']) expect(text).not.toContain(word)
    expect(text).toContain('主持人')
  })

  it('the chain shooter (not the voted-out player) gets the shoot buttons', async () => {
    const shooter = mountShot('p3', { shooter: 'p3' })
    expect(shooter.find('[data-testid="voting-hunter-shoot"]').exists()).toBe(true)
    await shooter.find('.player-grid [data-seat="1"]').trigger('click')
    expect(shooter.emitted('selectPlayer')?.[0]).toEqual(['p1'])

    const votedOut = mountShot('p2', { shooter: 'p3' })
    expect(votedOut.find('[data-testid="voting-hunter-shoot"]').exists()).toBe(false)
  })

  it('other players see no shot wording at all', () => {
    const text = mountShot('p1').text()
    for (const word of ['獵人', 'Hunter', '開槍']) expect(text).not.toContain(word)
  })

  it('other players keep seeing the normal vote result with the eliminated player', () => {
    const wrapper = mountShot('p3')
    expect(wrapper.find('.elim-banner-name').text()).toContain('P2')
    expect(wrapper.find('.vote-columns').exists()).toBe(true)
  })

  it('the host can continue at once (it ends an unused shot)', () => {
    const wrapper = mountShot('p1', { isHost: true })
    expect(wrapper.find('[data-testid="voting-continue"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('開槍')
  })

  it('other players get no vote buttons on VOTE_RESULT even if the payload lacks tallyRevealed', () => {
    const wrapper = mountShot('p3', { tallyRevealed: false })
    expect(wrapper.find('[data-testid="voting-vote"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="voting-skip"]').exists()).toBe(false)
  })

  it('a voted-out sheriff who can shoot sees the shot before the badge handover', () => {
    const wrapper = mountShot('p2', { subPhase: 'BADGE_HANDOVER' })
    expect(wrapper.find('[data-testid="voting-hunter-shoot"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="badge-handover-screen"]').exists()).toBe(false)
  })

  // The shot and the badge share one sub-phase (BADGE_HANDOVER), so nothing rebuilds the page between them.
  it('after the shot the pass-badge button is off until an heir is picked', async () => {
    const wrapper = mountShot('p2', { subPhase: 'BADGE_HANDOVER' })
    await wrapper.find('.player-grid [data-seat="1"]').trigger('click') // the shot target
    expect(
      wrapper.find('[data-testid="voting-hunter-shoot"]').attributes('disabled'),
    ).toBeUndefined()

    // The shot lands: P1 is dead and my state no longer says canShoot.
    await wrapper.setProps({
      players: players.map((p) => (p.userId === 'p1' ? { ...p, isAlive: false } : p)),
      votingPhase: { ...wrapper.props('votingPhase'), canShoot: false },
      currentSheriffUserId: 'p2',
    })
    const pass = wrapper.find('[data-testid="badge-pass"]')
    expect(pass.attributes('disabled')).toBeDefined()

    await wrapper.find('.player-grid [data-seat="3"]').trigger('click')
    expect(pass.attributes('disabled')).toBeUndefined()
    await pass.trigger('click')
    expect(wrapper.emitted('passBadge')?.[0]).toEqual(['p3'])
  })

  it('the shot header shows only the day', () => {
    const wrapper = mountShot('p2')
    expect(wrapper.find('.day-pill').text().replace(/\s+/g, ' ').trim()).toBe('第 2 天')
  })
})

describe('VotingPhase — role card shows my name and seat', () => {
  it('shows seat number and nickname of the viewing player', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      attachTo: document.body,
      props: {
        gameId: 1,
        players: [
          { userId: 'p1', nickname: 'Zed', seatIndex: 4, isAlive: true, isSheriff: false },
        ] as GamePlayer[],
        myUserId: 'p1',
        isHost: false,
        myRole: 'GUARD',
        votingPhase: {
          subPhase: 'VOTING',
          dayNumber: 1,
          phaseDeadline: 0,
          phaseStarted: 0,
        } as VotingState,
      },
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('[data-testid="rc-identity"]')?.textContent?.trim()).toBe(
      '4號 · Zed',
    )
    wrapper.unmount()
  })
})

describe('VotingPhase — role card history', () => {
  it('the role card offers the private history for a role with night tools', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      attachTo: document.body,
      props: {
        gameId: 1,
        players: [],
        myUserId: 'p1',
        isHost: false,
        myRole: 'SEER',
        roleHistory: { role: 'SEER', entries: [] },
        votingPhase: {
          subPhase: 'VOTING',
          dayNumber: 1,
          phaseDeadline: 0,
          phaseStarted: 0,
        } as VotingState,
      },
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('[data-testid="role-history-btn"]')).not.toBeNull()
    wrapper.unmount()
  })

  it('locks page scroll while the vote-history sheet is open', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    const wrapper = mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      attachTo: document.body,
      props: {
        gameId: 1,
        players: [],
        myUserId: 'p1',
        isHost: false,
        voteHistory: [{ dayNumber: 1, round: 1, tallies: [] } as never],
        votingPhase: {
          subPhase: 'VOTING',
          dayNumber: 1,
          phaseDeadline: 0,
          phaseStarted: 0,
        } as VotingState,
      },
    })
    expect(document.body.style.position).toBe('')
    await wrapper.find('.history-btn').trigger('click')
    expect(document.body.style.position).toBe('fixed')
    wrapper.unmount()
    expect(document.body.style.position).toBe('')
  })
})

describe('VotingPhase - 殉情 banner', () => {
  const mountVoting = (
    charmDeath: VotingState['charmDeath'],
    subPhase: VotingState['subPhase'] = 'VOTE_RESULT',
  ) => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
    const votingPhase: VotingState = {
      dayNumber: 1,
      subPhase,
      phaseStarted: Date.now() - 10000,
      phaseDeadline: Date.now() + 60000,
      canVote: false,
      votesSubmitted: 0,
      totalVoters: 0,
      tallyRevealed: true,
      tally: [],
      charmDeath,
    }
    return mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players: [],
        myUserId: 'x',
        isHost: false,
        settings: {} as GameSettings,
      },
    })
  }

  it('shows the charm-death banner from state whenever charmDeath is set', () => {
    const w = mountVoting({
      beautySeatIndex: 3,
      beautyNickname: 'Bea',
      victimSeatIndex: 5,
      victimNickname: 'Vic',
    })
    expect(w.find('[data-testid="charm-death-banner"]').text()).toContain(
      '3號 · Bea（狼美人）出局，5號 · Vic殉情出局',
    )
  })

  it('shows the banner in BADGE_HANDOVER too', () => {
    const w = mountVoting(
      { beautySeatIndex: 3, beautyNickname: 'Bea', victimSeatIndex: 5, victimNickname: 'Vic' },
      'BADGE_HANDOVER',
    )
    expect(w.find('[data-testid="charm-death-banner"]').exists()).toBe(true)
  })

  it('no charmDeath in BADGE_HANDOVER → no banner', () => {
    expect(
      mountVoting(null, 'BADGE_HANDOVER').find('[data-testid="charm-death-banner"]').exists(),
    ).toBe(false)
  })

  it('no charmDeath → no banner', () => {
    expect(mountVoting(null).find('[data-testid="charm-death-banner"]').exists()).toBe(false)
  })
})

describe('VotingPhase — who may vote this round (the footer follows votingPhase.canVote)', () => {
  let pinia: ReturnType<typeof createPinia>
  let router: ReturnType<typeof createRouter>

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
    router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div></div>' } }],
    })
  })

  const players = (over: Partial<GamePlayer> & { userId: string }): GamePlayer[] =>
    [1, 2, 3, 4].map((n) => {
      const p: GamePlayer = {
        userId: `p${n}`,
        nickname: `P${n}`,
        seatIndex: n,
        isAlive: true,
        isSheriff: false,
        canVote: true,
      }
      return p.userId === over.userId ? { ...p, ...over } : p
    })

  const voting = (over: Partial<VotingState>): VotingState => ({
    dayNumber: 1,
    subPhase: 'RE_VOTING',
    phaseStarted: Date.now() - 1000,
    phaseDeadline: 0,
    canVote: true,
    pkCandidates: ['p2', 'p3'],
    votesSubmitted: 0,
    totalVoters: 2,
    tallyRevealed: false,
    tally: [],
    ...over,
  })

  const mountAs = (
    myUserId: string,
    votingPhase: VotingState,
    opts: { isHost?: boolean; me?: Partial<GamePlayer>; actionPending?: boolean } = {},
  ) =>
    mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: {
        gameId: 1,
        votingPhase,
        players: players({ userId: myUserId, ...opts.me }),
        myUserId,
        isHost: opts.isHost ?? false,
        actionPending: opts.actionPending ?? false,
      },
    })

  const has = (w: ReturnType<typeof mountAs>, id: string) =>
    w.find(`[data-testid="${id}"]`).exists()

  it('a PK candidate in the re-vote gets no vote or abstain button, only the cannot-vote state', () => {
    // Backend (GameService): canVote=false for a PK candidate in RE_VOTING; VotingPipeline rejects the tap.
    const w = mountAs('p2', voting({ canVote: false }))
    expect(has(w, 'voting-vote')).toBe(false)
    expect(has(w, 'voting-skip')).toBe(false)
    const note = w.find('[data-testid="voting-no-vote"]')
    expect(note.exists()).toBe(true)
    expect(note.attributes('disabled')).toBeDefined()
    expect(note.text()).toBe('你在PK臺上，本輪不能投票')
    // Prototype: the message is shown once, in the footer — no second note under the banner.
    expect(has(w, 'pk-stage-note')).toBe(false)
  })

  it('a host on the PK stage gets no vote or abstain button and keeps the reveal button', () => {
    const w = mountAs('p3', voting({ canVote: false }), { isHost: true })
    expect(has(w, 'voting-vote')).toBe(false)
    expect(has(w, 'voting-skip')).toBe(false)
    expect(w.find('[data-testid="voting-no-vote"]').text()).toBe('你在PK臺上，本輪不能投票')
    expect(has(w, 'pk-stage-note')).toBe(false)
    expect(has(w, 'voting-reveal')).toBe(true)
  })

  it('a revealed idiot gets the idiot cannot-vote state', () => {
    const w = mountAs(
      'p1',
      voting({ subPhase: 'VOTING', pkCandidates: undefined, canVote: false }),
      { me: { canVote: false, idiotRevealed: true } },
    )
    expect(has(w, 'voting-vote')).toBe(false)
    expect(has(w, 'voting-skip')).toBe(false)
    expect(w.find('[data-testid="voting-no-vote"]').text()).toBe('🃏 已揭示白癡 · 無投票權')
  })

  it('a dead player gets only the disabled voting button', () => {
    const w = mountAs(
      'p1',
      voting({ subPhase: 'VOTING', pkCandidates: undefined, canVote: false }),
      { me: { isAlive: false } },
    )
    expect(has(w, 'voting-vote')).toBe(false)
    expect(has(w, 'voting-skip')).toBe(false)
    expect(has(w, 'voting-no-vote')).toBe(false)
    expect(w.find('.voting-footer button[disabled]').text()).toBe('投票已禁用')
  })

  it('a voter who is not on the PK stage keeps vote and abstain', () => {
    for (const isHost of [false, true]) {
      const w = mountAs('p1', voting({}), { isHost })
      expect(has(w, 'voting-vote')).toBe(true)
      expect(has(w, 'voting-skip')).toBe(true)
      expect(has(w, 'voting-no-vote')).toBe(false)
    }
  })

  it('after my vote the footer offers unvote', () => {
    const w = mountAs('p1', voting({ myVote: 'p2', votedPlayerIds: ['p1'], votesSubmitted: 1 }))
    expect(has(w, 'voting-unvote')).toBe(true)
    expect(has(w, 'voting-no-vote')).toBe(false)
  })

  it('vote and abstain are off while an action is on its way', () => {
    const w = mountAs('p1', voting({}), { actionPending: true })
    expect(w.find('[data-testid="voting-vote"]').attributes('disabled')).toBeDefined()
    expect(w.find('[data-testid="voting-skip"]').attributes('disabled')).toBeDefined()
  })
})
