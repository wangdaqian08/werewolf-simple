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
import type { DayPhaseState, GamePlayer, GameSettings, OrderChoice, SpeechState } from '@/types'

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
    expect(wrapper.find('[data-testid="day-badge-eliminated-banner"]').text()).toContain(
      '先點選繼承人，再按「移交警徽」',
    )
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

  // In the handover a tap picks the heir (the dying sheriff) or does nothing (everybody else).
  it('the handover does not show the hint that a tap on an avatar writes a note', () => {
    expect(mountAs('sheriff').find('.notes-hint').text()).toBe('')
    expect(mountAs('alice').find('.notes-hint').text()).toBe('')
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

  // The shooter's tap picks the target; everybody else still opens their notes with a tap.
  it('the shooter does not get the hint that a tap writes a note; other players keep it', () => {
    expect(mountAs('hunter').find('.notes-hint').text()).toBe('')
    expect(mountAs('alice').find('.notes-hint').text()).toBe('點其他玩家的頭像，記下他的發言重點')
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
  const opt = (side: 'LEFT' | 'RIGHT', seats: number[], anchor: number | null = null) => ({
    side,
    anchorUserId: anchor === null ? null : `u${anchor}`,
    firstUserId: `u${seats[0]}`,
    seats,
  })
  // What the backend offers. A sheriff and no death last night: 警左 / 警右 beside the sheriff (seat 3).
  const SHERIFF_SIDES: OrderChoice = {
    kind: 'SHERIFF',
    lastNightDead: [],
    options: [opt('LEFT', [2, 1, 6, 5, 3]), opt('RIGHT', [5, 6, 1, 2, 3])],
  }
  // Seat 5 died last night: 死左 / 死右 beside it. Seat 4 went out earlier and is only skipped.
  const FIVE_DEAD = SIX.map((p) => (p.seatIndex === 5 ? { ...p, isAlive: false } : p))
  const DEAD_SIDES: OrderChoice = {
    kind: 'DEAD',
    lastNightDead: ['u5'],
    options: [opt('LEFT', [2, 1, 6, 3]), opt('RIGHT', [6, 1, 2, 3])],
  }
  const choosingState = (
    chooserUserId: string,
    orderChoice: OrderChoice = SHERIFF_SIDES,
  ): SpeechState => ({
    stage: 'DAY',
    status: 'CHOOSING',
    order: [],
    currentIdx: 0,
    chooserUserId,
    orderChoice,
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
  const hintOf = (w: ReturnType<typeof day>) => w.find(tid('speech-order-hint')).text()
  const markOf = (w: ReturnType<typeof day>, seat: number) =>
    w.find(tid(`seat-mark-${seat}`)).exists() ? w.find(tid(`seat-mark-${seat}`)).text() : null
  const pickableSeats = (w: ReturnType<typeof day>) =>
    w.findAll('.seat-pickable').map((s) => Number(s.attributes('data-seat')))
  const pulsingSeats = (w: ReturnType<typeof day>) =>
    w.findAll('.player-grid .seat-pulse').map((s) => Number(s.attributes('data-seat')))

  it('host: "開始投票" is disabled until every speech is done', () => {
    for (const speech of [choosingState('u3'), orderState('WAITING'), orderState('RUNNING')]) {
      const w = day({ myUserId: 'u1', isHost: true, speech })
      expect(w.find(tid('day-start-vote')).attributes('disabled')).toBeDefined()
    }
    const done = day({ myUserId: 'u1', isHost: true, speech: orderState('DONE') })
    expect(done.find(tid('day-start-vote')).attributes('disabled')).toBeUndefined()
  })

  it('one death: 死左 or 死右 — the seat that speaks first and the footer button are one choice; the choice goes up, the order is not built here', async () => {
    const w = day({ players: FIVE_DEAD, speech: choosingState('u3', DEAD_SIDES) })
    expect(hintOf(w)).toBe('選 死左 或 死右')
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeDefined()
    expect(w.find(tid('day-order-left')).text().replace(/\s/g, '')).toBe('2→1→6⋯')
    expect(w.find(tid('day-order-right')).text().replace(/\s/g, '')).toBe('6→1→2⋯')
    expect(w.findAll('.order-dir svg')).toHaveLength(0) // only the sequence, no direction icon
    expect(w.find(tid('day-order-left')).attributes('aria-label')).toBe('死左')
    expect(w.find(tid('speech-order-skeleton')).exists()).toBe(true)
    // The seats that speak first carry the option's name; last night's dead and the sheriff are marked too.
    expect([2, 6, 5, 3, 1].map((n) => markOf(w, n))).toEqual(['死左', '死右', '昨晚', '最後', null])
    expect(pickableSeats(w)).toEqual([2, 6])
    expect(pulsingSeats(w)).toEqual([2, 6])

    await w.find(tid('day-slot-6')).trigger('click')
    expect(w.find(tid('day-order-right')).attributes('aria-pressed')).toBe('true')
    expect(w.find(tid('day-slot-6')).classes()).toContain('seat-picked')
    expect(w.find(tid('speech-order-preview')).text().replace(/\s/g, '')).toBe('6123')
    expect(hintOf(w)).toBe('按確定')
    expect(pulsingSeats(w)).toEqual([])

    await w.find(tid('day-order-left')).trigger('click')
    expect(w.find(tid('day-slot-2')).classes()).toContain('seat-picked')
    expect(w.find(tid('day-slot-6')).classes()).not.toContain('seat-picked')
    expect(w.find(tid('day-order-right')).attributes('aria-pressed')).toBe('false')

    await w.find(tid('day-order-confirm')).trigger('click')
    expect(w.emitted('set-speech-order')).toEqual([['u2', 'LEFT']])
  })

  it('a sheriff and no death: 警左 or 警右 — no other seat can be picked', async () => {
    const w = day({ speech: choosingState('u3') })
    expect(hintOf(w)).toBe('選 警左 或 警右')
    expect([2, 5, 3].map((n) => markOf(w, n))).toEqual(['警左', '警右', '最後'])
    expect(pickableSeats(w)).toEqual([2, 5])

    await w.find(tid('day-slot-6')).trigger('click') // not a first speaker: nothing is chosen
    await w.find(tid('day-slot-3')).trigger('click') // the sheriff speaks last
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeDefined()

    await w.find(tid('day-order-right')).trigger('click')
    await w.find(tid('day-order-confirm')).trigger('click')
    expect(w.emitted('set-speech-order')).toEqual([['u5', 'RIGHT']])
  })

  it("no sheriff, deaths apart: the host taps one of last night's dead, then 死左 or 死右 beside that one", async () => {
    const players = SIX.map((p) => ({
      ...p,
      isSheriff: false,
      isAlive: ![2, 4, 5].includes(p.seatIndex),
    }))
    const apart: OrderChoice = {
      kind: 'PICK_DEAD',
      lastNightDead: ['u2', 'u5'],
      options: [
        opt('LEFT', [1, 6, 3], 2),
        opt('RIGHT', [3, 6, 1], 2),
        opt('LEFT', [3, 1, 6], 5),
        opt('RIGHT', [6, 1, 3], 5),
      ],
    }
    const w = day({
      myUserId: 'u1',
      isHost: true,
      players,
      sheriffUserId: null,
      speech: choosingState('u1', apart),
    })
    expect(hintOf(w)).toBe('點一位死者')
    expect(pickableSeats(w)).toEqual([2, 5])
    expect(pulsingSeats(w)).toEqual([2, 5])
    expect(w.find(tid('day-order-left')).attributes('disabled')).toBeDefined()
    expect(w.find(tid('day-order-left')).text().replace(/\s/g, '')).toBe('?→⋯')
    expect(w.findAll('.speech-steps i')).toHaveLength(3) // tap a seat, pick a side, confirm

    await w.find(tid('day-slot-5')).trigger('click')
    expect(hintOf(w)).toBe('選 死左 或 死右')
    expect(w.find(tid('day-slot-5')).classes()).toContain('seat-picked')
    expect([3, 6].map((n) => markOf(w, n))).toEqual(['死左', '死右'])
    expect(pulsingSeats(w)).toEqual([3, 6])
    await w.find(tid('day-order-right')).trigger('click')
    expect(hintOf(w)).toBe('按確定')

    // Another dead seat: the side picked for the first one is dropped.
    await w.find(tid('day-slot-2')).trigger('click')
    expect(hintOf(w)).toBe('選 死左 或 死右')
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeDefined()
    await w.find(tid('day-slot-3')).trigger('click') // 死右 beside seat 2 starts at seat 3
    await w.find(tid('day-order-confirm')).trigger('click')
    expect(w.emitted('set-speech-order')).toEqual([['u3', 'RIGHT']])
  })

  it('no sheriff and no death: the host taps who speaks first, then the side', async () => {
    const players = SIX.map((p) => ({ ...p, isSheriff: false }))
    const living = [1, 2, 3, 5, 6]
    const from = (n: number, side: 'LEFT' | 'RIGHT') => {
      const seats = side === 'RIGHT' ? living : [...living].reverse()
      const i = seats.indexOf(n)
      return opt(side, [...seats.slice(i), ...seats.slice(0, i)], n)
    }
    const free: OrderChoice = {
      kind: 'PICK_PLAYER',
      lastNightDead: [],
      options: living.flatMap((n) => [from(n, 'LEFT'), from(n, 'RIGHT')]),
    }
    const w = day({
      myUserId: 'u1',
      isHost: true,
      players,
      sheriffUserId: null,
      speech: choosingState('u1', free),
    })
    expect(hintOf(w)).toBe('點誰先發言')
    expect(pickableSeats(w)).toEqual(living)

    await w.find(tid('day-slot-2')).trigger('click')
    expect(hintOf(w)).toBe('選方向')
    expect(w.find(tid('day-order-left')).attributes('aria-label')).toBe('往左')
    expect(w.find(tid('day-order-left')).text().replace(/\s/g, '')).toBe('2→1→6⋯')
    expect(w.find(tid('day-order-right')).text().replace(/\s/g, '')).toBe('2→3→5⋯')
    expect(w.findAll('.order-dir svg')).toHaveLength(0)
    expect(living.map((n) => markOf(w, n))).toEqual([null, null, null, null, null])

    await w.find(tid('day-order-left')).trigger('click')
    expect(w.find(tid('speech-order-preview')).text().replace(/\s/g, '')).toBe('21653')
    await w.find(tid('day-order-confirm')).trigger('click')
    expect(w.emitted('set-speech-order')).toEqual([['u2', 'LEFT']])
  })

  it('the offer changes before the confirm (a shot at dawn): the pick is dropped', async () => {
    const w = day({ players: FIVE_DEAD, speech: choosingState('u3', DEAD_SIDES) })
    await w.find(tid('day-order-left')).trigger('click')
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeUndefined()

    // The same offer arriving again (a state refetch) keeps the pick.
    await w.setProps({ speech: choosingState('u3', structuredClone(DEAD_SIDES)) })
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeUndefined()

    await w.setProps({
      players: FIVE_DEAD.map((p) => (p.seatIndex === 6 ? { ...p, isAlive: false } : p)),
      speech: choosingState('u3', {
        kind: 'SHERIFF',
        lastNightDead: ['u5', 'u6'],
        options: [opt('LEFT', [2, 1, 3]), opt('RIGHT', [1, 2, 3])],
      }),
    })
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeDefined()
    expect(hintOf(w)).toBe('選 警左 或 警右')
    expect(w.find(tid('speech-order-skeleton')).exists()).toBe(true)
  })

  it('the confirm is shut while the choice is being sent', async () => {
    const w = day({ speech: choosingState('u3') })
    await w.find(tid('day-order-left')).trigger('click')
    await w.setProps({ actionPending: true })
    expect(w.find(tid('day-order-confirm')).attributes('disabled')).toBeDefined()
    await w.find(tid('day-order-confirm')).trigger('click')
    expect(w.emitted('set-speech-order')).toBeUndefined()
  })

  it('rebuilt while choosing (a sub-phase change): nothing is picked, and the host opens the picker again', async () => {
    const props = { myUserId: 'u1', isHost: true, myRole: 'VILLAGER', isAlive: true }
    const first = day({ ...props, speech: choosingState('u3') })
    first.findComponent(ActionMenu).vm.$emit('set-speech-order')
    await first.vm.$nextTick()
    await first.find(tid('day-order-left')).trigger('click')
    expect(first.find(tid('day-order-confirm')).attributes('disabled')).toBeUndefined()
    first.unmount()

    const rebuilt = day({ ...props, speech: choosingState('u3') })
    expect(rebuilt.find(tid('day-order-confirm')).exists()).toBe(false)
    expect(rebuilt.findComponent(ActionMenu).props('canSetSpeechOrder')).toBe(true)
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

  it("everyone else waits: no seat to tap, no side buttons — but last night's dead and the sheriff are marked", () => {
    const w = day({ myUserId: 'u6', players: FIVE_DEAD, speech: choosingState('u3', DEAD_SIDES) })
    expect(w.findAll('.seat-pickable')).toHaveLength(0)
    expect(pulsingSeats(w)).toEqual([])
    expect(w.find(tid('day-order-confirm')).exists()).toBe(false)
    expect(w.find(tid('speech-wait-chooser')).exists()).toBe(true)
    expect([2, 6, 5, 3].map((n) => markOf(w, n))).toEqual([null, null, '昨晚', '最後'])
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
    expect(pickableSeats(w)).toEqual([2, 5]) // the two first speakers on offer
    expect(w.findComponent(ActionMenu).props('canSetSpeechOrder')).toBe(false)
    expect(w.find(tid('day-start-vote')).exists()).toBe(false) // the footer holds the picker now
  })

  it("the speaker's seat has a gold frame; it breathes only while the countdown runs", async () => {
    const idle = { remainingMs: 0, durationMs: 0, running: false, paused: false }
    const w = day({ myUserId: 'u6', speech: orderState('WAITING'), timer: idle })
    const seat = () => w.find(tid('day-slot-5')).classes()
    expect(seat()).toContain('seat-speaker')
    expect(pulsingSeats(w)).toEqual([]) // waiting for the start: no breath

    await w.setProps({
      speech: orderState('RUNNING'),
      timer: { remainingMs: 60_000, durationMs: 75_000, running: true, paused: false },
    })
    expect(pulsingSeats(w)).toEqual([5]) // the speaker or the host tapped 開始

    await w.setProps({
      speech: orderState('PAUSED'),
      timer: { remainingMs: 40_000, durationMs: 75_000, running: false, paused: true },
    })
    expect(seat()).toContain('seat-speaker')
    expect(pulsingSeats(w)).toEqual([]) // paused: the breath stops

    await w.setProps({ speech: orderState('DONE'), timer: idle })
    expect(w.findAll('.seat-speaker')).toHaveLength(0)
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
