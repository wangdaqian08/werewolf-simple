/**
 * DayPhase component tests.
 *
 * Key regression: the game log (📋) button must be hidden during RESULT_HIDDEN
 * to prevent players from reading elimination history before the host reveals it.
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import DayPhase from '@/components/DayPhase.vue'
import ActionMenu from '@/components/ActionMenu.vue'
import type { DayPhaseState, GamePlayer, GameSettings, SpeechState } from '@/types'

vi.mock('@/services/gameService', () => ({
  gameService: {
    getNotes: vi.fn().mockResolvedValue([{ targetUserId: 'u2', dayNumber: 1, text: 'note' }]),
    saveNote: vi.fn(),
    getVoteInsight: vi.fn().mockResolvedValue({
      available: false,
      unlocked: false,
      price: null,
      rounds: 0,
      votes: null,
    }),
    getActionLog: vi.fn().mockResolvedValue([]),
  },
}))

const PLAYERS: GamePlayer[] = [
  { userId: 'u1', nickname: 'Alice', seatIndex: 1, isAlive: true, isSheriff: false },
  { userId: 'u2', nickname: 'Bob', seatIndex: 2, isAlive: false, isSheriff: false },
]

function makeDay(subPhase: 'RESULT_HIDDEN' | 'RESULT_REVEALED' | 'BADGE_HANDOVER'): DayPhaseState {
  return {
    subPhase,
    dayNumber: 2,
    phaseDeadline: Date.now() + 60000,
    phaseStarted: Date.now() - 5000,
    canVote: true,
    nightResult: { killedPlayers: [] },
  }
}

const BASE_PROPS = {
  gameId: 1,
  players: PLAYERS,
  myUserId: 'u1',
  isHost: false,
  actionPending: false,
}

describe('DayPhase — game log button visibility', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('RESULT_HIDDEN: log button is NOT rendered (prevents spoiling night result)', () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_HIDDEN') },
    })
    expect(wrapper.find('[data-testid="log-fab"]').exists()).toBe(false)
  })

  it('RESULT_REVEALED: log button IS rendered', () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_REVEALED') },
    })
    expect(wrapper.find('[data-testid="log-fab"]').exists()).toBe(true)
  })
})

describe('DayPhase — observability testids (action-observability sentinel)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const peacefulDay: DayPhaseState = {
    subPhase: 'RESULT_REVEALED',
    dayNumber: 2,
    phaseDeadline: Date.now() + 60000,
    phaseStarted: Date.now() - 5000,
    canVote: true,
    nightResult: { killedPlayers: [] },
  }

  it('peaceful night surfaces day-banner-peaceful testid', () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: peacefulDay },
    })
    expect(wrapper.find('[data-testid="day-banner-peaceful"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-banner-kill"]').exists()).toBe(false)
  })

  it('kill night surfaces day-banner-kill testid + per-seat testids', () => {
    const dayWithKill: DayPhaseState = {
      ...peacefulDay,
      nightResult: {
        killedPlayers: [{ killedPlayerId: 'u-killed', killedSeatIndex: 5, killedNickname: 'Eve' }],
      },
    }
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: dayWithKill },
    })
    expect(wrapper.find('[data-testid="day-banner-kill"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-banner-peaceful"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-killed-seat-5"]').exists()).toBe(true)
  })

  it('self-destruct surfaces day-banner-self-destruct testid with seat + nickname + 自爆', () => {
    const dayWithSelfDestruct: DayPhaseState = {
      ...peacefulDay,
      selfDestruct: { seatIndex: 3, nickname: 'WolfBob' },
    }
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: dayWithSelfDestruct },
    })
    const banner = wrapper.find('[data-testid="day-banner-self-destruct"]')
    expect(banner.exists()).toBe(true)
    expect(banner.text()).toContain('3號')
    expect(banner.text()).toContain('WolfBob')
    expect(banner.text()).toContain('自爆')
  })

  it('a day 殉情 shows the charm-death banner built from state, with both seats', () => {
    const wrapper = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        dayPhase: {
          ...peacefulDay,
          charmDeath: {
            beautySeatIndex: 3,
            beautyNickname: 'Bea',
            victimSeatIndex: 5,
            victimNickname: 'Vic',
          },
        },
      },
    })
    const banner = wrapper.find('[data-testid="charm-death-banner"]')
    expect(banner.text()).toContain('3號 · Bea（狼美人）出局，5號 · Vic殉情出局')
  })

  it('no charmDeath → no charm-death banner', () => {
    const wrapper = mount(DayPhase, { props: { ...BASE_PROPS, dayPhase: peacefulDay } })
    expect(wrapper.find('[data-testid="charm-death-banner"]').exists()).toBe(false)
  })

  it('no self-destruct → day-banner-self-destruct is absent', () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: peacefulDay },
    })
    expect(wrapper.find('[data-testid="day-banner-self-destruct"]').exists()).toBe(false)
  })

  it('multiple kills each get their own per-seat testid', () => {
    const dayWithKills: DayPhaseState = {
      ...peacefulDay,
      nightResult: {
        killedPlayers: [
          { killedPlayerId: 'a', killedSeatIndex: 3, killedNickname: 'Ann' },
          { killedPlayerId: 'b', killedSeatIndex: 7, killedNickname: 'Bea' },
        ],
      },
    }
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: dayWithKills },
    })
    expect(wrapper.find('[data-testid="day-killed-seat-3"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-killed-seat-7"]').exists()).toBe(true)
  })

  it('RESULT_HIDDEN renders neither banner (so result is not leaked)', () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_HIDDEN') },
    })
    expect(wrapper.find('[data-testid="day-banner-peaceful"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-banner-kill"]').exists()).toBe(false)
  })
})

describe('DayPhase — daySkipVoting host footer', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const hostProps = { ...BASE_PROPS, isHost: true }

  it('RESULT_REVEALED + daySkipVoting=false → host sees "開始投票" button', () => {
    const wrapper = mount(DayPhase, {
      props: { ...hostProps, dayPhase: makeDay('RESULT_REVEALED'), daySkipVoting: false },
    })
    expect(wrapper.find('[data-testid="day-start-vote"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-enter-night"]').exists()).toBe(false)
  })

  it('RESULT_REVEALED + daySkipVoting=true → host sees "進入夜晚" button, not "開始投票"', () => {
    const wrapper = mount(DayPhase, {
      props: { ...hostProps, dayPhase: makeDay('RESULT_REVEALED'), daySkipVoting: true },
    })
    expect(wrapper.find('[data-testid="day-enter-night"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-start-vote"]').exists()).toBe(false)
  })
  it('host timer presets come from the backend (1:15 and 3:00)', () => {
    const wrapper = mount(DayPhase, {
      props: {
        ...hostProps,
        dayPhase: makeDay('RESULT_REVEALED'),
        timerPresets: [75, 180],
        speech: {
          stage: 'DAY',
          status: 'WAITING',
          currentIdx: 0,
          currentSpeakerId: 'u1',
          order: [{ userId: 'u1', seatIndex: 1, nickname: 'Alice', out: false }],
        },
      },
    })
    expect(wrapper.find('[data-testid="speech-start-75"]').text()).toContain('1:15')
    expect(wrapper.find('[data-testid="speech-start-180"]').text()).toContain('3:00')
    expect(wrapper.find('[data-testid="speech-start-120"]').exists()).toBe(false)
  })

  it('RESULT_REVEALED + daySkipVoting=true → clicking "進入夜晚" emits continueToNight', async () => {
    const wrapper = mount(DayPhase, {
      props: { ...hostProps, dayPhase: makeDay('RESULT_REVEALED'), daySkipVoting: true },
    })
    await wrapper.find('[data-testid="day-enter-night"]').trigger('click')
    expect(wrapper.emitted('continueToNight')).toBeTruthy()
  })
})

describe('DayPhase — below-arch layout (my-role-chip left, log-fab + ActionMenu right-stack)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  // Layout regression: a previous iteration stacked the Action chip BELOW my-role-chip on
  // the left. The intended layout is my-role-chip on the left at its original spot, and
  // log-fab + ActionMenu stacked on the right side of the same below-arch row.
  const wolfProps = { ...BASE_PROPS, myRole: 'WEREWOLF' as const, isAlive: true }

  it('renders a below-arch-row sibling between SunArc and the player grid', () => {
    const wrapper = mount(DayPhase, {
      props: { ...wolfProps, dayPhase: makeDay('RESULT_REVEALED') },
    })
    expect(wrapper.find('.below-arch-row').exists()).toBe(true)
  })

  it('my-role-chip is a direct child of below-arch-row (left side, original position)', () => {
    const wrapper = mount(DayPhase, {
      props: { ...wolfProps, dayPhase: makeDay('RESULT_REVEALED') },
    })
    const chip = wrapper.find('.below-arch-row > .my-role-chip')
    expect(chip.exists()).toBe(true)
  })

  it('log-fab and ActionMenu live inside .right-stack on the right of below-arch-row', () => {
    const wrapper = mount(DayPhase, {
      props: { ...wolfProps, dayPhase: makeDay('RESULT_REVEALED') },
    })
    const rightStack = wrapper.find('.below-arch-row > .right-stack')
    expect(rightStack.exists()).toBe(true)
    expect(rightStack.find('[data-testid="log-fab"]').exists()).toBe(true)
    expect(rightStack.find('[data-testid="action-menu-btn"]').exists()).toBe(true)
  })

  it('Action chip is NOT placed under my-role-chip (defensive: ensures left col was unbundled)', () => {
    const wrapper = mount(DayPhase, {
      props: { ...wolfProps, dayPhase: makeDay('RESULT_REVEALED') },
    })
    // The deprecated .day-role-action-col / .role-action-col wrappers must not stack chip+menu together.
    expect(wrapper.find('.day-role-action-col').exists()).toBe(false)
    expect(wrapper.find('.role-action-col').exists()).toBe(false)
  })

  it('RESULT_HIDDEN: ActionMenu still rendered (wolves can self-destruct before reveal)', () => {
    const wrapper = mount(DayPhase, {
      props: { ...wolfProps, dayPhase: makeDay('RESULT_HIDDEN') },
    })
    expect(wrapper.find('[data-testid="action-menu-btn"]').exists()).toBe(true)
    // log-fab is hidden in RESULT_HIDDEN to prevent spoilers, ActionMenu is not
    expect(wrapper.find('[data-testid="log-fab"]').exists()).toBe(false)
  })
})

describe('DayPhase — sheriff night-death badge handover', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  // The dying sheriff is alive=false (kills applied in revealNightResult),
  // but still owns the badge identity until they pass or destroy it.
  const SHERIFF_PLAYERS: GamePlayer[] = [
    { userId: 'sheriff', nickname: 'Sheriff', seatIndex: 1, isAlive: false, isSheriff: true },
    { userId: 'alice', nickname: 'Alice', seatIndex: 2, isAlive: true, isSheriff: false },
    { userId: 'bob', nickname: 'Bob', seatIndex: 3, isAlive: true, isSheriff: false },
  ]

  function mountAs(myUserId: string, sheriffUserId: string | null = 'sheriff') {
    return mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        myUserId,
        sheriffUserId,
        players: SHERIFF_PLAYERS,
        dayPhase: makeDay('BADGE_HANDOVER'),
      },
    })
  }

  it('dying sheriff sees the heir-prompt banner + pass/destroy buttons', () => {
    const wrapper = mountAs('sheriff')
    expect(wrapper.find('[data-testid="day-badge-eliminated-banner"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-badge-wait-banner"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-badge-pass"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-badge-destroy"]').exists()).toBe(true)
  })

  it('non-sheriff players see only the waiting banner — no pass/destroy buttons', () => {
    const wrapper = mountAs('alice')
    expect(wrapper.find('[data-testid="day-badge-wait-banner"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-badge-eliminated-banner"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-badge-pass"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-badge-destroy"]').exists()).toBe(false)
  })

  it('pass button is disabled until the sheriff taps a live heir', async () => {
    const wrapper = mountAs('sheriff')
    const passBtn = wrapper.get('[data-testid="day-badge-pass"]')
    expect(passBtn.attributes('disabled')).toBeDefined()

    // Tap an alive non-self player → button enables.
    await wrapper.find('[data-seat="2"]').trigger('click')
    expect(passBtn.attributes('disabled')).toBeUndefined()
  })

  it('passBadge emits with the selected heir userId', async () => {
    const wrapper = mountAs('sheriff')
    await wrapper.find('[data-seat="2"]').trigger('click')
    await wrapper.get('[data-testid="day-badge-pass"]').trigger('click')
    expect(wrapper.emitted('passBadge')).toEqual([['alice']])
  })

  it('destroyBadge emits without arguments and works without a selection', async () => {
    const wrapper = mountAs('sheriff')
    await wrapper.get('[data-testid="day-badge-destroy"]').trigger('click')
    expect(wrapper.emitted('destroyBadge')).toHaveLength(1)
  })

  it('host who is NOT the sheriff sees the waiting hint, not the host start-vote footer', () => {
    // Sheriff death takes precedence over the regular host footer template.
    const wrapper = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        myUserId: 'alice',
        isHost: true,
        sheriffUserId: 'sheriff',
        players: SHERIFF_PLAYERS,
        dayPhase: makeDay('BADGE_HANDOVER'),
      },
    })
    expect(wrapper.find('[data-testid="day-start-vote"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-reveal-result"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-badge-wait-banner"]').exists()).toBe(true)
  })

  it('tapping a dead player or self does NOT select them as heir', async () => {
    const wrapper = mountAs('sheriff')
    // Tap self (dead sheriff) — should not become selected.
    await wrapper.find('[data-seat="1"]').trigger('click')
    expect(wrapper.get('[data-testid="day-badge-pass"]').attributes('disabled')).toBeDefined()
    // Tap an alive player — that should work.
    await wrapper.find('[data-seat="2"]').trigger('click')
    expect(wrapper.get('[data-testid="day-badge-pass"]').attributes('disabled')).toBeUndefined()
  })

  it('shows the night-death kill banner during badge handover (deaths stay visible)', () => {
    const day: DayPhaseState = {
      ...makeDay('BADGE_HANDOVER'),
      nightResult: {
        killedPlayers: [
          { killedPlayerId: 'sheriff', killedSeatIndex: 1, killedNickname: 'Sheriff' },
        ],
      },
    }
    const wrapper = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        myUserId: 'alice',
        sheriffUserId: 'sheriff',
        players: SHERIFF_PLAYERS,
        dayPhase: day,
      },
    })
    expect(wrapper.find('[data-testid="day-banner-kill"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-killed-seat-1"]').exists()).toBe(true)
  })
})

describe('DayPhase — private night-death shot', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  // The wolf-killed shooter is alive=false (kills applied at reveal). Only its
  // own state says canShoot; every other player gets canShoot=false and sees
  // the ordinary revealed day.
  const SHOOT_PLAYERS: GamePlayer[] = [
    { userId: 'hunter', nickname: 'Hunter', seatIndex: 1, isAlive: false, isSheriff: false },
    { userId: 'alice', nickname: 'Alice', seatIndex: 2, isAlive: true, isSheriff: false },
    { userId: 'bob', nickname: 'Bob', seatIndex: 3, isAlive: false, isSheriff: false },
  ]

  function shotDay(
    canShoot: boolean,
    subPhase: DayPhaseState['subPhase'] = 'RESULT_REVEALED',
  ): DayPhaseState {
    return {
      subPhase,
      dayNumber: 2,
      phaseDeadline: Date.now() + 60000,
      phaseStarted: Date.now() - 5000,
      canVote: false,
      canShoot,
      nightResult: {
        killedPlayers: [{ killedPlayerId: 'hunter', killedSeatIndex: 1, killedNickname: 'Hunter' }],
      },
    }
  }

  function mountAs(myUserId: string, extra: Record<string, unknown> = {}) {
    return mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        myUserId,
        players: SHOOT_PLAYERS,
        dayPhase: shotDay(myUserId === 'hunter'),
        ...extra,
      },
    })
  }

  it('the shooter sees the shoot prompt + shoot/pass buttons + kill banner', () => {
    const wrapper = mountAs('hunter')
    expect(wrapper.find('[data-testid="day-hunter-night-banner"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-hunter-night-shoot"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-hunter-night-pass"]').exists()).toBe(true)
    // Deaths stay visible while the shooter acts.
    expect(wrapper.find('[data-testid="day-banner-kill"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-killed-seat-1"]').exists()).toBe(true)
  })

  // The hunter and the 黑狼王 share this screen: it must not tell which one fires,
  // nor claim the wolves killed the shooter (a chained shooter was shot instead).
  it('the shot prompt names no role and no cause of death, and warns the chance ends', () => {
    const shooter = mountAs('hunter').get('[data-testid="day-hunter-night-banner"]').text()
    for (const word of ['獵人', 'Hunter', '狼王', 'Wolf King', '狼人殺害']) {
      expect(shooter).not.toContain(word)
    }
    expect(shooter).toContain('開槍')
    expect(shooter).toContain('主持人')
  })

  it('other players see the ordinary revealed day - no hint that anyone may shoot', () => {
    const wrapper = mountAs('alice')
    expect(wrapper.find('[data-testid="day-banner-kill"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="day-hunter-night-banner"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-hunter-night-wait-banner"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="day-hunter-night-shoot"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('開槍')
  })

  it('the host can start the vote at once (it ends any unused shot)', () => {
    const wrapper = mountAs('alice', { isHost: true })
    expect(wrapper.find('[data-testid="day-start-vote"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('開槍')
  })

  it('a host who can shoot sees the shot first, then the host controls', () => {
    const shooting = mountAs('hunter', { isHost: true })
    expect(shooting.find('[data-testid="day-hunter-night-shoot"]').exists()).toBe(true)
    expect(shooting.find('[data-testid="day-start-vote"]').exists()).toBe(false)

    const after = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        myUserId: 'hunter',
        isHost: true,
        players: SHOOT_PLAYERS,
        dayPhase: shotDay(false),
      },
    })
    expect(after.find('[data-testid="day-start-vote"]').exists()).toBe(true)
  })

  it('a dead sheriff who can also shoot sees the shot first, then the badge handover', () => {
    const props = {
      ...BASE_PROPS,
      myUserId: 'hunter',
      sheriffUserId: 'hunter',
      players: SHOOT_PLAYERS,
    }
    const shooting = mount(DayPhase, {
      props: { ...props, dayPhase: shotDay(true, 'BADGE_HANDOVER') },
    })
    expect(shooting.find('[data-testid="day-hunter-night-shoot"]').exists()).toBe(true)
    expect(shooting.find('[data-testid="day-badge-pass"]').exists()).toBe(false)

    const handing = mount(DayPhase, {
      props: { ...props, dayPhase: shotDay(false, 'BADGE_HANDOVER') },
    })
    expect(handing.find('[data-testid="day-hunter-night-shoot"]').exists()).toBe(false)
    expect(handing.find('[data-testid="day-badge-pass"]').exists()).toBe(true)
  })

  it('shoot button is disabled until the shooter taps a live target', async () => {
    const wrapper = mountAs('hunter')
    const shootBtn = wrapper.get('[data-testid="day-hunter-night-shoot"]')
    expect(shootBtn.attributes('disabled')).toBeDefined()
    await wrapper.find('[data-seat="2"]').trigger('click')
    expect(shootBtn.attributes('disabled')).toBeUndefined()
  })

  it('hunterShoot emits with the selected target userId', async () => {
    const wrapper = mountAs('hunter')
    await wrapper.find('[data-seat="2"]').trigger('click')
    await wrapper.get('[data-testid="day-hunter-night-shoot"]').trigger('click')
    expect(wrapper.emitted('hunterShoot')).toEqual([['alice']])
  })

  it('hunterPass emits without arguments', async () => {
    const wrapper = mountAs('hunter')
    await wrapper.get('[data-testid="day-hunter-night-pass"]').trigger('click')
    expect(wrapper.emitted('hunterPass')).toHaveLength(1)
  })

  it('tapping a dead player or self does NOT select them as a target', async () => {
    const wrapper = mountAs('hunter')
    const shootBtn = () => wrapper.get('[data-testid="day-hunter-night-shoot"]')
    // self (dead hunter, seat 1)
    await wrapper.find('[data-seat="1"]').trigger('click')
    expect(shootBtn().attributes('disabled')).toBeDefined()
    // another dead player (seat 3, Bob)
    await wrapper.find('[data-seat="3"]').trigger('click')
    expect(shootBtn().attributes('disabled')).toBeDefined()
    // a live player enables it
    await wrapper.find('[data-seat="2"]').trigger('click')
    expect(shootBtn().attributes('disabled')).toBeUndefined()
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

describe('DayPhase — room info button (settings-fab)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('renders the settings-fab and opens the room info modal on click', async () => {
    const wrapper = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        dayPhase: makeDay('RESULT_REVEALED'),
        gameSettings: GAME_SETTINGS,
      },
      attachTo: document.body,
    })

    const fab = wrapper.find('[data-testid="settings-fab"]')
    expect(fab.exists()).toBe(true)

    await fab.trigger('click')
    await wrapper.vm.$nextTick()

    const modal = document.body.querySelector('[data-testid="settings-modal"]')
    expect(modal).not.toBeNull()
    expect(
      document.body.querySelector('[data-testid="settings-room-code"]')?.textContent,
    ).toContain('358')

    wrapper.unmount()
  })

  it('RESULT_HIDDEN: settings-fab is still rendered (no night-result spoiler in settings)', () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_HIDDEN'), gameSettings: GAME_SETTINGS },
    })
    expect(wrapper.find('[data-testid="settings-fab"]').exists()).toBe(true)
    wrapper.unmount()
  })
})

describe('DayPhase — hunter role card', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('states that a poisoned hunter cannot shoot', async () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_REVEALED'), myRole: 'HUNTER' },
      attachTo: document.body,
    })
    await wrapper.find('.my-role-chip').trigger('click')
    // Exact text, matching VotingPhase / RoleRevealCard — catches punctuation typos.
    expect(document.body.querySelector('.rc-desc')?.textContent).toBe(
      '死亡時可開槍帶走一名玩家，被黑狼王開槍帶走時也可以；被女巫毒死或被白狼王帶走時無法開槍。',
    )
    wrapper.unmount()
  })
})

describe('DayPhase — 白狼王', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('self-destruct banner names the player the White Wolf King took', () => {
    const day: DayPhaseState = {
      ...makeDay('RESULT_REVEALED'),
      selfDestruct: { seatIndex: 3, nickname: 'King', takenSeatIndex: 5, takenNickname: 'Eve' },
    }
    const banner = mount(DayPhase, { props: { ...BASE_PROPS, dayPhase: day } }).find(
      '[data-testid="day-banner-self-destruct"]',
    )
    expect(banner.text()).toContain('3號')
    expect(banner.text()).toContain('帶走了')
    expect(banner.find('[data-testid="day-self-destruct-taken-seat-5"]').text()).toContain('Eve')
  })

  it('plain self-destruct banner has no taken player', () => {
    const day: DayPhaseState = {
      ...makeDay('RESULT_REVEALED'),
      selfDestruct: { seatIndex: 3, nickname: 'Wolf' },
    }
    const banner = mount(DayPhase, { props: { ...BASE_PROPS, dayPhase: day } }).find(
      '[data-testid="day-banner-self-destruct"]',
    )
    expect(banner.text()).not.toContain('帶走了')
  })

  it('passes the ActionMenu take target up with self-destruct', () => {
    const wrapper = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        dayPhase: makeDay('RESULT_REVEALED'),
        myRole: 'WHITE_WOLF_KING',
        isAlive: true,
      },
    })
    wrapper.findComponent(ActionMenu).vm.$emit('self-destruct', 'u2')
    expect(wrapper.emitted('self-destruct')?.[0]).toEqual(['u2'])
  })

  it('role card describes 白狼王', async () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_REVEALED'), myRole: 'WHITE_WOLF_KING' },
      attachTo: document.body,
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('.rc-name-zh')?.textContent).toBe('白狼王')
    wrapper.unmount()
  })
})

describe('DayPhase — 黑狼王', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('role card shows the 黑狼王 shot rule', async () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_REVEALED'), myRole: 'BLACK_WOLF_KING' },
      attachTo: document.body,
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('.rc-name-zh')?.textContent).toBe('黑狼王')
    expect(document.body.querySelector('.rc-desc')?.textContent).toBe(
      '夜晚與狼隊一起襲擊。出局時（被投出、夜晚死亡或被獵人帶走）可開槍帶走一名玩家；被女巫毒死或自爆時無法開槍。',
    )
    wrapper.unmount()
  })
})

describe('DayPhase — role card shows my name and seat', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('shows seat number and nickname of the viewing player', async () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_REVEALED'), myRole: 'SEER' },
      attachTo: document.body,
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('[data-testid="rc-identity"]')?.textContent?.trim()).toBe(
      '1號 · Alice',
    )
    wrapper.unmount()
  })
})

describe('DayPhase — role card history', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('the role card offers the private history for a role with night tools', async () => {
    const wrapper = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        dayPhase: makeDay('RESULT_REVEALED'),
        myRole: 'GUARD',
        roleHistory: { role: 'GUARD', entries: [] },
      },
      attachTo: document.body,
    })
    await wrapper.find('.my-role-chip').trigger('click')
    expect(document.body.querySelector('[data-testid="role-history-btn"]')).not.toBeNull()
    wrapper.unmount()
  })
})

describe('DayPhase — knight duel', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const duelDay = (targetIsWolf: boolean): DayPhaseState => ({
    ...makeDay('RESULT_REVEALED'),
    knightDuel: {
      knightSeatIndex: 4,
      knightNickname: 'Kay',
      targetSeatIndex: 6,
      targetNickname: 'Tom',
      targetIsWolf,
    },
  })

  it('knight duel banner, wolf outcome', () => {
    const banner = mount(DayPhase, { props: { ...BASE_PROPS, dayPhase: duelDay(true) } }).find(
      '[data-testid="day-banner-knight-duel"]',
    )
    expect(banner.exists()).toBe(true)
    expect(banner.find('[data-testid="day-knight-duel-knight-seat-4"]').text()).toContain('Kay')
    expect(banner.find('[data-testid="day-knight-duel-target-seat-6"]').text()).toContain('Tom')
    expect(banner.text()).toContain('翻牌騎士，決鬥')
    expect(banner.text()).toContain('是狼人，出局')
    expect(banner.text()).not.toContain('騎士出局')
  })

  it('knight duel banner, good outcome', () => {
    const banner = mount(DayPhase, { props: { ...BASE_PROPS, dayPhase: duelDay(false) } }).find(
      '[data-testid="day-banner-knight-duel"]',
    )
    expect(banner.text()).toContain('是好人，騎士出局')
    expect(banner.text()).not.toContain('是狼人')
  })

  it('no banner when knightDuel is null', () => {
    const day = { ...makeDay('RESULT_REVEALED'), knightDuel: null }
    const wrapper = mount(DayPhase, { props: { ...BASE_PROPS, dayPhase: day } })
    expect(wrapper.find('[data-testid="day-banner-knight-duel"]').exists()).toBe(false)
  })

  it('forwards knight-duel', () => {
    const wrapper = mount(DayPhase, {
      props: {
        ...BASE_PROPS,
        dayPhase: makeDay('RESULT_REVEALED'),
        myRole: 'KNIGHT',
        isAlive: true,
      },
    })
    wrapper.findComponent(ActionMenu).vm.$emit('knight-duel', 'u2')
    expect(wrapper.emitted('knight-duel')?.[0]).toEqual(['u2'])
  })
})

describe('DayPhase — Chinese UI shows Chinese only', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it.each([
    ['peaceful night', 'u1', 'Peaceful night'],
    ['dead player', 'u2', 'You were eliminated'],
  ])('%s banner has no English line', (_, myUserId, english) => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, myUserId, dayPhase: makeDay('RESULT_REVEALED') },
    })
    expect(wrapper.text()).not.toContain(english)
  })
})

describe('DayPhase — speech order and the vote gate', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  // Seats 1..6; seat 4 is out; u3 holds the badge; u1 is the host.
  const SIX: GamePlayer[] = [1, 2, 3, 4, 5, 6].map((n) => ({
    userId: `u${n}`,
    nickname: `P${n}`,
    seatIndex: n,
    isAlive: n !== 4,
    isSheriff: n === 3,
  }))
  const choosingState = (chooserUserId: string): SpeechState => ({
    stage: 'DAY',
    status: 'CHOOSING',
    order: [],
    currentIdx: 0,
    chooserUserId,
  })
  const orderState = (status: SpeechState['status']): SpeechState => ({
    stage: 'DAY',
    status,
    currentIdx: status === 'DONE' ? 2 : 0,
    currentSpeakerId: status === 'DONE' ? null : 'u5',
    order: [
      { userId: 'u5', seatIndex: 5, nickname: 'P5', out: false },
      { userId: 'u3', seatIndex: 3, nickname: 'P3', out: false },
    ],
  })
  const day = (props: Record<string, unknown>) =>
    mount(DayPhase, {
      props: {
        gameId: 1,
        players: SIX,
        myUserId: 'u3',
        isHost: false,
        actionPending: false,
        sheriffUserId: 'u3',
        dayPhase: makeDay('RESULT_REVEALED'),
        ...props,
      },
    })
  const tid = (id: string) => `[data-testid="${id}"]`

  it('host: "開始投票" is disabled until every speech is done', () => {
    for (const speech of [choosingState('u3'), orderState('WAITING'), orderState('RUNNING')]) {
      const w = day({ myUserId: 'u1', isHost: true, speech })
      expect(w.find(tid('day-start-vote')).attributes('disabled')).toBeDefined()
    }
    const done = day({ myUserId: 'u1', isHost: true, speech: orderState('DONE') })
    expect(done.find(tid('day-start-vote')).attributes('disabled')).toBeUndefined()
  })

  it('sheriff: pick a seat, pick a direction, confirm — the pick goes up, the order is not built here', async () => {
    const w = day({ speech: choosingState('u3') })
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeDefined()
    expect(w.find(tid('day-order-asc')).attributes('disabled')).toBeDefined()
    expect(w.find(tid('speech-order-skeleton')).exists()).toBe(true)

    await w.find(tid('day-slot-5')).trigger('click')
    expect(w.find(tid('speech-order-preview')).text().replace(/\s/g, '')).toBe('56123') // sheriff 3 last, dead 4 left out
    expect(w.find(tid('day-order-asc')).text()).toContain('5→6⋯')
    expect(w.find(tid('day-order-desc')).text()).toContain('5→2⋯')

    await w.find(tid('day-order-desc')).trigger('click')
    expect(w.find(tid('speech-order-preview')).text().replace(/\s/g, '')).toBe('52163')
    await w.find(tid('day-order-confirm')).trigger('click')
    expect(w.emitted('set-speech-order')).toEqual([['u5', 'DESC']])
  })

  it('the picked seat goes out before the confirm: the pick is dropped', async () => {
    const w = day({ speech: choosingState('u3') })
    await w.find(tid('day-slot-5')).trigger('click')
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeUndefined()
    await w.setProps({
      players: SIX.map((p) => (p.userId === 'u5' ? { ...p, isAlive: false } : p)),
    })
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeDefined()
    expect(w.find(tid('speech-order-skeleton')).exists()).toBe(true)
  })

  it('the sheriff and the dead cannot be picked as the first speaker', async () => {
    const w = day({ speech: choosingState('u3') })
    expect(w.find(tid('day-slot-3')).classes()).not.toContain('seat-pickable')
    expect(w.find(tid('day-slot-4')).classes()).not.toContain('seat-pickable')
    expect(w.find(tid('day-slot-5')).classes()).toContain('seat-pickable')
    await w.find(tid('day-slot-3')).trigger('click')
    await w.find(tid('day-slot-4')).trigger('click')
    expect(w.find(tid('speech-order-preview')).exists()).toBe(false)
  })

  it("a pending private shot comes first: the chooser's taps aim the shot, not the order", async () => {
    // The dead host must set the order (no sheriff) and also holds a night-death shot.
    const w = day({
      myUserId: 'u4',
      isHost: true,
      sheriffUserId: null,
      speech: choosingState('u4'),
      dayPhase: { ...makeDay('RESULT_REVEALED'), canShoot: true },
    })
    expect(w.findAll('.seat-pickable')).toHaveLength(0)
    await w.find(tid('day-slot-5')).trigger('click')
    expect(w.find(tid('day-hunter-night-shoot')).attributes('disabled')).toBeUndefined()
  })

  it('everyone else waits: no pickable seats, no direction buttons', () => {
    const w = day({ myUserId: 'u5', speech: choosingState('u3') })
    expect(w.findAll('.seat-pickable')).toHaveLength(0)
    expect(w.find(tid('day-order-confirm')).exists()).toBe(false)
    expect(w.find(tid('speech-wait-chooser')).exists()).toBe(true)
  })

  it('host: the action menu offers to set the order while the sheriff has not', async () => {
    const w = day({
      myUserId: 'u1',
      isHost: true,
      myRole: 'VILLAGER',
      isAlive: true,
      speech: choosingState('u3'),
    })
    expect(w.findAll('.seat-pickable')).toHaveLength(0)
    expect(w.findComponent(ActionMenu).props('canSetSpeechOrder')).toBe(true)

    w.findComponent(ActionMenu).vm.$emit('set-speech-order')
    await w.vm.$nextTick()
    expect(w.findAll('.seat-pickable')).toHaveLength(4) // living seats 1, 2, 5, 6 — not the sheriff, not the dead
    expect(w.findComponent(ActionMenu).props('canSetSpeechOrder')).toBe(false)
    expect(w.find(tid('day-start-vote')).exists()).toBe(false) // the footer holds the picker now
  })

  it('with no sheriff the host is the chooser and nobody is moved last', async () => {
    const noSheriff = SIX.map((p) => ({ ...p, isSheriff: false }))
    const w = day({
      myUserId: 'u1',
      isHost: true,
      players: noSheriff,
      sheriffUserId: null,
      speech: choosingState('u1'),
    })
    await w.find(tid('day-slot-2')).trigger('click')
    expect(w.find(tid('speech-order-preview')).text().replace(/\s/g, '')).toBe('23561')
  })

  it('no sun arc and no corner timer are left on the day screen', () => {
    const w = day({
      speech: orderState('RUNNING'),
      timer: { remainingMs: 30_000, durationMs: 75_000, running: true },
    })
    expect(w.find('.sun-arc-wrap').exists()).toBe(false)
    expect(w.findAll(tid('phase-countdown'))).toHaveLength(1) // the one inside the speech card
  })
})

describe('DayPhase — private notes', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const mountDay = () =>
    mount(DayPhase, {
      props: { ...BASE_PROPS, dayPhase: makeDay('RESULT_REVEALED') },
      global: { stubs: { Teleport: true } },
    })

  it('tapping another player opens my notes on them; tapping myself does nothing', async () => {
    const wrapper = mountDay()
    await flushPromises()

    await wrapper.get('[data-seat="1"]').trigger('click')
    expect(wrapper.find('[data-testid="notes-sheet"]').exists()).toBe(false)

    await wrapper.get('[data-seat="2"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="notes-title"]').text()).toContain('Bob')
  })

  it('marks the players I have notes on and counts them on the overview button', async () => {
    const wrapper = mountDay()
    await flushPromises()

    expect(wrapper.find('[data-testid="note-mark-2"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="note-mark-1"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="notes-all"]').text()).toContain('1')
  })

  it('the overview button is named 筆記與票型 when the game has the paid part', async () => {
    const { gameService } = await import('@/services/gameService')
    vi.mocked(gameService.getVoteInsight).mockResolvedValueOnce({
      available: true,
      unlocked: false,
      price: 150,
      rounds: 0,
      votes: null,
      allies: null,
      threats: null,
    })
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, gameId: 41, dayPhase: makeDay('RESULT_REVEALED') },
      global: { stubs: { Teleport: true } },
    })
    await flushPromises()

    expect(wrapper.get('[data-testid="notes-all"]').text()).toContain('筆記與票型')
  })

  it('rebuilt on a sub-phase change: the marks, the count and the name are there at once', async () => {
    const { gameService } = await import('@/services/gameService')
    vi.mocked(gameService.getVoteInsight).mockResolvedValueOnce({
      available: true,
      unlocked: false,
      price: 150,
      rounds: 0,
      votes: null,
      allies: null,
      threats: null,
    })
    const first = mount(DayPhase, {
      props: { ...BASE_PROPS, gameId: 42, dayPhase: makeDay('RESULT_HIDDEN') },
      global: { stubs: { Teleport: true } },
    })
    await flushPromises()
    first.unmount()

    // the host reveals the result: GameView builds a new DayPhase; its loads have not answered yet
    vi.mocked(gameService.getNotes).mockReturnValueOnce(new Promise(() => {}))
    vi.mocked(gameService.getVoteInsight).mockReturnValueOnce(new Promise(() => {}))
    const second = mount(DayPhase, {
      props: { ...BASE_PROPS, gameId: 42, dayPhase: makeDay('RESULT_REVEALED') },
      global: { stubs: { Teleport: true } },
    })

    expect(second.find('[data-testid="note-mark-2"]').exists()).toBe(true)
    expect(second.get('[data-testid="notes-all"]').text()).toContain('筆記與票型 1')
  })

  it('a watcher who is not a player gets no notes', () => {
    const wrapper = mount(DayPhase, {
      props: { ...BASE_PROPS, myUserId: 'host-only', dayPhase: makeDay('RESULT_REVEALED') },
    })
    expect(wrapper.find('[data-testid="notes-all"]').exists()).toBe(false)
  })
})
