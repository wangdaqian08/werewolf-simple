import { describe, it, expect, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import NightPhase from '@/components/NightPhase.vue'
import type { GamePlayer, NightPhaseState, PlayerRole } from '@/types'

// Contract under test: ONLY dead players see "你已經出局"
// during NIGHT. The user's edge case: a guard who was wolf-attacked on night 1
// is still alive=true in DB during their own GUARD_PICK turn (kills are
// deferred until host reveal at dawn — see NightOrchestrator.applyNightKills),
// so the eliminated banner must NOT show. On the NEXT night, the guard's
// alive=false and the banner SHOULD show.

describe('NightPhase - eliminated banner gating', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const mkPlayer = (overrides: Partial<GamePlayer> = {}): GamePlayer => ({
    userId: 'u1',
    nickname: 'Alice',
    seatIndex: 1,
    isAlive: true,
    isSheriff: false,
    ...overrides,
  })

  const mkNight = (overrides: Partial<NightPhaseState> = {}): NightPhaseState => ({
    subPhase: 'WEREWOLF_PICK',
    dayNumber: 1,
    ...overrides,
  })

  const mountNight = (props: {
    nightPhase: NightPhaseState
    players: GamePlayer[]
    myUserId: string
    myRole?: PlayerRole
  }) => mount(NightPhase, { props })

  it('guard wolf-attacked on N1 still sees their action UI on N1 (alive=true in DB until reveal)', () => {
    // The wolf has already chosen to kill the guard, but kills are deferred
    // until host REVEAL_NIGHT_RESULT. During GUARD_PICK on this same night,
    // the guard's alive=true, so they should see the protect UI, NOT the
    // eliminated banner.
    const guard = mkPlayer({ userId: 'g1', nickname: 'Guard', seatIndex: 4, isAlive: true })
    const wolf = mkPlayer({ userId: 'w1', nickname: 'Wolf', seatIndex: 2 })
    const others = [mkPlayer({ userId: 'v1', nickname: 'V1', seatIndex: 3 })]

    const wrapper = mountNight({
      nightPhase: mkNight({ subPhase: 'GUARD_PICK', dayNumber: 1 }),
      players: [guard, wolf, ...others],
      myUserId: 'g1',
      myRole: 'GUARD',
    })

    expect(wrapper.html()).not.toContain('你已經出局')
    expect(wrapper.find('[data-testid="guard-confirm-protect"]').exists()).toBe(true)
  })

  it('dead guard on N2 sees the eliminated banner (alive=false after host revealed N1 kills)', () => {
    // After day 1 reveal, the wolf-attacked guard is now alive=false. On
    // the next night their dashboard must show "你已經出局"
    // and NOT show the protect UI.
    const guard = mkPlayer({ userId: 'g1', nickname: 'Guard', seatIndex: 4, isAlive: false })
    const wolf = mkPlayer({ userId: 'w1', nickname: 'Wolf', seatIndex: 2 })

    const wrapper = mountNight({
      nightPhase: mkNight({ subPhase: 'GUARD_PICK', dayNumber: 2 }),
      players: [guard, wolf],
      myUserId: 'g1',
      myRole: 'GUARD',
    })

    expect(wrapper.html()).toContain('你已經出局')
    expect(wrapper.find('[data-testid="guard-confirm-protect"]').exists()).toBe(false)
  })

  it('witch sees the self-save-blocked note + the antidote button is HIDDEN when self-save is off and she is the wolves victim', () => {
    const witch = mkPlayer({ userId: 'witch1', nickname: 'Witch', seatIndex: 1, isAlive: true })
    const wolf = mkPlayer({ userId: 'w1', nickname: 'Wolf', seatIndex: 2 })

    const wrapper = mountNight({
      // hasAntidote=true so the antidote section actually renders. The
      // wolves' target is the witch herself.
      nightPhase: mkNight({
        subPhase: 'WITCH_ACT',
        dayNumber: 1,
        hasAntidote: true,
        attackedPlayerId: 'witch1',
        attackedNickname: 'Witch',
        attackedSeatIndex: 1,
      }),
      players: [witch, wolf],
      myUserId: 'witch1',
      myRole: 'WITCH',
      // @ts-expect-error — extra prop accepted by the component
      witchSelfSaveAllowed: false,
    })

    // "使用解藥" button must NOT render.
    expect(wrapper.find('[data-testid="witch-antidote"]').exists()).toBe(false)
    // Explanatory note shown in its place.
    expect(wrapper.find('[data-testid="witch-self-save-blocked"]').exists()).toBe(true)
    // "放棄" button still available so the witch can advance.
    expect(wrapper.find('[data-testid="switch-pass-antidote"]').exists()).toBe(true)
  })

  it('witch sees the antidote button when self-save is off but wolves attacked someone else', () => {
    const witch = mkPlayer({ userId: 'witch1', nickname: 'Witch', seatIndex: 1, isAlive: true })
    const other = mkPlayer({ userId: 'other1', nickname: 'Other', seatIndex: 2, isAlive: true })

    const wrapper = mountNight({
      nightPhase: mkNight({
        subPhase: 'WITCH_ACT',
        dayNumber: 1,
        hasAntidote: true,
        attackedPlayerId: 'other1',
        attackedNickname: 'Other',
        attackedSeatIndex: 2,
      }),
      players: [witch, other],
      myUserId: 'witch1',
      myRole: 'WITCH',
      // @ts-expect-error — extra prop accepted by the component
      witchSelfSaveAllowed: false,
    })

    expect(wrapper.find('[data-testid="witch-antidote"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="witch-self-save-blocked"]').exists()).toBe(false)
  })

  it('witch sees the antidote button when self-save is allowed (default), even when wolves attacked her', () => {
    const witch = mkPlayer({ userId: 'witch1', nickname: 'Witch', seatIndex: 1, isAlive: true })
    const filler = mkPlayer({ userId: 'v1', nickname: 'V1', seatIndex: 2, isAlive: true })

    const wrapper = mountNight({
      nightPhase: mkNight({
        subPhase: 'WITCH_ACT',
        dayNumber: 1,
        hasAntidote: true,
        attackedPlayerId: 'witch1',
        attackedNickname: 'Witch',
        attackedSeatIndex: 1,
      }),
      players: [witch, filler],
      myUserId: 'witch1',
      myRole: 'WITCH',
      // No witchSelfSaveAllowed prop → undefined → defaults to allow (existing
      // behavior preserved).
    })

    expect(wrapper.find('[data-testid="witch-antidote"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="witch-self-save-blocked"]').exists()).toBe(false)
  })

  it('alive non-actor (villager during WEREWOLF_PICK) does NOT see the eliminated banner', () => {
    const villager = mkPlayer({ userId: 'v1', isAlive: true })
    const wolf = mkPlayer({ userId: 'w1', seatIndex: 2 })

    const wrapper = mountNight({
      nightPhase: mkNight({ subPhase: 'WEREWOLF_PICK', dayNumber: 1 }),
      players: [villager, wolf],
      myUserId: 'v1',
      myRole: 'VILLAGER',
    })

    expect(wrapper.html()).not.toContain('你已經出局')
  })

  it('alive actor on their own turn does NOT see the eliminated banner (regression guard for werewolf)', () => {
    const wolf = mkPlayer({ userId: 'w1', isAlive: true, role: 'WEREWOLF' })
    const target = mkPlayer({ userId: 'v1', seatIndex: 2 })

    const wrapper = mountNight({
      nightPhase: mkNight({
        subPhase: 'WEREWOLF_PICK',
        dayNumber: 1,
        teammates: [],
        wolfKiller: true,
      }),
      players: [wolf, target],
      myUserId: 'w1',
      myRole: 'WEREWOLF',
    })

    expect(wrapper.html()).not.toContain('你已經出局')
  })

  it('dead actor sees the eliminated banner across all sub-phases', () => {
    const subPhases: NightPhaseState['subPhase'][] = [
      'WAITING',
      'WEREWOLF_PICK',
      'SEER_PICK',
      'WITCH_ACT',
      'GUARD_PICK',
    ]
    for (const subPhase of subPhases) {
      const me = mkPlayer({ userId: 'me', isAlive: false })
      const wrapper = mountNight({
        nightPhase: mkNight({ subPhase, dayNumber: 2 }),
        players: [me, mkPlayer({ userId: 'a1', seatIndex: 2 })],
        myUserId: 'me',
        myRole: 'VILLAGER',
      })
      expect(wrapper.html(), `subPhase=${subPhase}`).toContain('你已經出局')
    }
  })
})

describe('NightPhase - mechanical wolf and medium turns', () => {
  const pl = (userId: string, seatIndex: number): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive: true,
    isSheriff: false,
  })
  const base = (nightPhase: NightPhaseState, myUserId: string, myRole: PlayerRole) => ({
    nightPhase,
    players: [pl('m1', 1), pl('v1', 2), pl('w1', 3)],
    myUserId,
    myRole,
  })

  it('mechanical wolf sees closed eyes in WEREWOLF_PICK when wolfKiller is false', () => {
    const wrapper = mount(NightPhase, {
      props: base(
        { subPhase: 'WEREWOLF_PICK', dayNumber: 1, wolfKiller: false },
        'm1',
        'MECHANICAL_WOLF',
      ),
    })
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="sleep-screen-title"]').exists()).toBe(true)
  })

  // The last wolf kills in its own turn (机械狼请睁眼): the wolf kill grid first, no 空刀, then its skill.
  const mechLearn = {
    learnedRole: null,
    learnedPlayerId: null,
    skillTonight: 'LEARN' as const,
    result: null,
  }

  it('lone mechanical wolf gets the wolf kill grid, without 空刀, in MECH_WOLF_PICK', () => {
    const wrapper = mount(NightPhase, {
      props: {
        ...base(
          { subPhase: 'MECH_WOLF_PICK', dayNumber: 2, loneKillPending: true, mechWolf: mechLearn },
          'm1',
          'MECHANICAL_WOLF',
        ),
        noKillAllowed: true,
      },
    })
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="wolf-skip-kill"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="mech-learn-confirm"]').exists()).toBe(false)
  })

  it('lone mechanical wolf: confirming the kill emits confirm and keeps the turn open', async () => {
    const wrapper = mount(NightPhase, {
      props: base(
        { subPhase: 'MECH_WOLF_PICK', dayNumber: 2, loneKillPending: true, mechWolf: mechLearn },
        'm1',
        'MECHANICAL_WOLF',
      ),
    })
    await wrapper.find('.player-grid [data-seat="2"]').trigger('click')
    await wrapper.find('[data-testid="wolf-confirm-kill"]').trigger('click')
    expect(wrapper.emitted('confirm')).toEqual([['v1']])

    // The refetched state clears loneKillPending: its skill UI shows, not closed eyes.
    await wrapper.setProps({
      nightPhase: {
        subPhase: 'MECH_WOLF_PICK',
        dayNumber: 2,
        loneKillPending: false,
        mechWolf: mechLearn,
      },
    })
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="mech-learn-confirm"]').exists()).toBe(true)
  })

  it('a pack wolf without wolfKiller does not get the kill UI', () => {
    const wrapper = mount(NightPhase, {
      props: base({ subPhase: 'WEREWOLF_PICK', dayNumber: 1 }, 'w1', 'WEREWOLF'),
    })
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(false)
  })

  it('other players see the closed badge during MECH_WOLF_PICK and MEDIUM_PICK', () => {
    for (const subPhase of ['MECH_WOLF_PICK', 'MEDIUM_PICK'] as const) {
      const wrapper = mount(NightPhase, {
        props: base({ subPhase, dayNumber: 1 }, 'v1', 'VILLAGER'),
      })
      expect(wrapper.find('[data-testid="sleep-screen-title"]').exists(), subPhase).toBe(true)
      expect(wrapper.find('[data-testid="mech-skip"]').exists(), subPhase).toBe(false)
      expect(wrapper.find('[data-testid="medium-confirm"]').exists(), subPhase).toBe(false)
    }
  })

  it('the mechanical wolf gets its turn UI in MECH_WOLF_PICK and a nightAction emit', async () => {
    const wrapper = mount(NightPhase, {
      props: base(
        {
          subPhase: 'MECH_WOLF_PICK',
          dayNumber: 1,
          mechWolf: {
            learnedRole: null,
            learnedPlayerId: null,
            skillTonight: 'LEARN',
            result: null,
          },
        },
        'm1',
        'MECHANICAL_WOLF',
      ),
    })
    await wrapper.find('[data-testid="mech-learn-target-2"]').trigger('click')
    await wrapper.find('[data-testid="mech-learn-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['MECH_LEARN', 'v1']])
  })

  it('the medium gets its turn UI in MEDIUM_PICK and a nightAction emit', async () => {
    const wrapper = mount(NightPhase, {
      props: base({ subPhase: 'MEDIUM_PICK', dayNumber: 1 }, 'm1', 'MEDIUM'),
    })
    await wrapper.find('[data-testid="medium-target-3"]').trigger('click')
    await wrapper.find('[data-testid="medium-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['MEDIUM_CHECK', 'w1']])
  })
})

describe('NightPhase - gravekeeper turn', () => {
  const pl = (userId: string, seatIndex: number, isAlive = true): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive,
    isSheriff: false,
  })
  const night = (over: Partial<NightPhaseState> = {}): NightPhaseState => ({
    subPhase: 'GRAVEKEEPER_RESULT',
    dayNumber: 2,
    gravekeeperResult: {
      result: 'WOLF',
      exiledPlayerId: 'w1',
      exiledNickname: 'w1',
      exiledSeatIndex: 3,
      history: [{ round: 2, nickname: 'w1', isWerewolf: true }],
    },
    ...over,
  })
  const mountAs = (myUserId: string, myRole: PlayerRole, nightPhase = night(), alive = true) =>
    mount(NightPhase, {
      props: {
        nightPhase,
        players: [pl('g1', 1, myUserId !== 'g1' || alive), pl('v1', 2), pl('w1', 3, false)],
        myUserId,
        myRole,
      },
    })
  const result = (w: ReturnType<typeof mountAs>) => w.find('[data-testid="gravekeeper-result"]')
  const confirm = (w: ReturnType<typeof mountAs>) =>
    w.find('[data-testid="gravekeeper-result-confirm"]')
  const sleeping = (w: ReturnType<typeof mountAs>) =>
    w.find('[data-testid="sleep-screen-title"]').exists()

  it('living gravekeeper sees the result screen in GRAVEKEEPER_RESULT', async () => {
    const wrapper = mountAs('g1', 'GRAVEKEEPER')
    expect(result(wrapper).attributes('data-verdict')).toBe('WOLF')
    expect(result(wrapper).attributes('data-exiled-seat')).toBe('3')
    expect(wrapper.find('.rb-sub').text()).toBe('昨日放逐者的陣營')
    expect(sleeping(wrapper)).toBe(false)
    await confirm(wrapper).trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['GRAVEKEEPER_CONFIRM', undefined]])
    expect(sleeping(wrapper)).toBe(true)
  })

  it('night 1 reads 首夜無信息 from the night number, not from a stored value', () => {
    const none = {
      result: 'NONE' as const,
      exiledPlayerId: null,
      exiledNickname: null,
      exiledSeatIndex: null,
      history: [],
    }
    const first = mountAs('g1', 'GRAVEKEEPER', night({ dayNumber: 1, gravekeeperResult: none }))
    expect(result(first).attributes('data-verdict')).toBe('FIRST_NIGHT')
    const later = mountAs('g1', 'GRAVEKEEPER', night({ dayNumber: 3, gravekeeperResult: none }))
    expect(result(later).attributes('data-verdict')).toBe('NO_EXILE')
  })

  it('a living gravekeeper without a result can still end the turn', () => {
    const wrapper = mountAs('g1', 'GRAVEKEEPER', night({ gravekeeperResult: undefined }))
    expect(result(wrapper).exists()).toBe(false)
    expect(confirm(wrapper).exists()).toBe(true)
  })

  it('dead gravekeeper sees the sleep screen', () => {
    const wrapper = mountAs('g1', 'GRAVEKEEPER', night({ gravekeeperResult: undefined }), false)
    expect(sleeping(wrapper)).toBe(true)
    expect(confirm(wrapper).exists()).toBe(false)
  })

  it('other roles see the sleep screen in GRAVEKEEPER_RESULT', () => {
    const wrapper = mountAs('v1', 'VILLAGER', night({ gravekeeperResult: undefined }))
    expect(sleeping(wrapper)).toBe(true)
    expect(result(wrapper).exists()).toBe(false)
    expect(confirm(wrapper).exists()).toBe(false)
  })
})

describe('NightPhase - gargoyle turn', () => {
  const pl = (userId: string, seatIndex: number, isAlive = true): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive,
    isSheriff: false,
  })
  const gargoyle = {
    checkedPlayerIds: ['w1'],
    result: null,
    history: [],
  }
  const mountAs = (
    myUserId: string,
    myRole: PlayerRole,
    nightPhase: NightPhaseState,
    alive = true,
  ) =>
    mount(NightPhase, {
      props: {
        nightPhase,
        players: [pl('g1', 1, myUserId !== 'g1' || alive), pl('v1', 2), pl('w1', 3)],
        myUserId,
        myRole,
      },
    })
  const turn = (w: ReturnType<typeof mountAs>) => w.find('[data-testid="gargoyle-turn"]')
  const sleeping = (w: ReturnType<typeof mountAs>) =>
    w.find('[data-testid="sleep-screen-title"]').exists()

  it('the living gargoyle gets its turn in GARGOYLE_PICK; a check keeps the screen', async () => {
    const wrapper = mountAs('g1', 'GARGOYLE', { subPhase: 'GARGOYLE_PICK', dayNumber: 2, gargoyle })
    expect(turn(wrapper).exists()).toBe(true)
    expect(wrapper.find('.rb-sub').text()).toBe('查驗一名玩家的具體身份')
    expect(wrapper.find('[data-testid="gargoyle-target-3"]').attributes('disabled')).toBeDefined()
    await wrapper.find('[data-testid="gargoyle-target-2"]').trigger('click')
    await wrapper.find('[data-testid="gargoyle-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['GARGOYLE_CHECK', 'v1']])
    expect(sleeping(wrapper)).toBe(false)
  })

  it('a skip keeps the screen until GARGOYLE_RESULT', async () => {
    const wrapper = mountAs('g1', 'GARGOYLE', { subPhase: 'GARGOYLE_PICK', dayNumber: 2, gargoyle })
    await wrapper.find('[data-testid="gargoyle-skip"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['GARGOYLE_SKIP', undefined]])
    expect(sleeping(wrapper)).toBe(false)
  })

  it('confirming the result closes the eyes at once', async () => {
    const wrapper = mountAs('g1', 'GARGOYLE', {
      subPhase: 'GARGOYLE_RESULT',
      dayNumber: 2,
      gargoyle: { ...gargoyle, result: { kind: 'SKIP' } },
    })
    await wrapper.find('[data-testid="gargoyle-result-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['GARGOYLE_CONFIRM', undefined]])
    expect(sleeping(wrapper)).toBe(true)
  })

  it.each(['GARGOYLE_PICK', 'GARGOYLE_RESULT'] as const)(
    'everyone else sees the plain closed-eyes screen in %s',
    (subPhase) => {
      for (const role of ['VILLAGER', 'WEREWOLF', 'SEER', 'MECHANICAL_WOLF'] as const) {
        const wrapper = mountAs('v1', role, { subPhase, dayNumber: 2 })
        expect(turn(wrapper).exists(), role).toBe(false)
        expect(sleeping(wrapper), role).toBe(true)
        expect(wrapper.find('.rb').exists(), role).toBe(false)
      }
    },
  )

  it('a dead gargoyle sees the sleep screen', () => {
    const wrapper = mountAs('g1', 'GARGOYLE', { subPhase: 'GARGOYLE_PICK', dayNumber: 2 }, false)
    expect(turn(wrapper).exists()).toBe(false)
    expect(sleeping(wrapper)).toBe(true)
  })

  it('the gargoyle sees closed eyes in WEREWOLF_PICK, even as the last wolf', () => {
    const wrapper = mountAs('g1', 'GARGOYLE', { subPhase: 'WEREWOLF_PICK', dayNumber: 2 })
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(false)
    expect(sleeping(wrapper)).toBe(true)
  })

  it('the last wolf, the gargoyle, checks first, then gets the wolf kill grid without 空刀 above which its result stays', async () => {
    const checked = {
      ...gargoyle,
      result: {
        kind: 'CHECK' as const,
        targetPlayerId: 'w1',
        targetNickname: 'w1',
        targetSeatIndex: 3,
        role: 'SEER' as const,
      },
    }
    // GARGOYLE_PICK: no kill yet, its check comes first.
    const wrapper = mountAs('g1', 'GARGOYLE', { subPhase: 'GARGOYLE_PICK', dayNumber: 3, gargoyle })
    expect(wrapper.find('[data-testid="gargoyle-confirm"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(false)

    await wrapper.setProps({
      noKillAllowed: true,
      nightPhase: {
        subPhase: 'GARGOYLE_RESULT',
        dayNumber: 3,
        loneKillPending: true,
        gargoyle: checked,
      },
    })
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="wolf-skip-kill"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="gargoyle-result"]').attributes('data-role')).toBe('SEER')
    expect(wrapper.find('[data-testid="gargoyle-result-confirm"]').exists()).toBe(false)

    await wrapper.find('.player-grid [data-seat="2"]').trigger('click')
    await wrapper.find('[data-testid="wolf-confirm-kill"]').trigger('click')
    expect(wrapper.emitted('confirm')).toEqual([['v1']])

    // The refetched state clears loneKillPending: its result screen with the confirm, not closed eyes.
    await wrapper.setProps({
      nightPhase: {
        subPhase: 'GARGOYLE_RESULT',
        dayNumber: 3,
        loneKillPending: false,
        gargoyle: checked,
      },
    })
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="gargoyle-result-confirm"]').exists()).toBe(true)
  })
})

describe('NightPhase - 狼美人 turn', () => {
  const pl = (userId: string, seatIndex: number, isAlive = true): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive,
    isSheriff: false,
  })
  const wolfBeauty = {
    canCharm: true,
    lastNightTargetUserId: null,
    result: null,
    history: [],
    packUserIds: ['w1'],
  }
  const mountAs = (
    myUserId: string,
    myRole: PlayerRole,
    nightPhase: NightPhaseState,
    alive = true,
  ) =>
    mount(NightPhase, {
      props: {
        nightPhase,
        players: [pl('b1', 1, myUserId !== 'b1' || alive), pl('v1', 2), pl('w1', 3)],
        myUserId,
        myRole,
      },
    })
  const turn = (w: ReturnType<typeof mountAs>) => w.find('[data-testid="wolf-beauty-turn"]')
  const sleeping = (w: ReturnType<typeof mountAs>) =>
    w.find('[data-testid="sleep-screen-title"]').exists()

  it('the living 狼美人 gets its turn in WOLF_BEAUTY_PICK; a charm closes the eyes', async () => {
    const wrapper = mountAs('b1', 'WOLF_BEAUTY', {
      subPhase: 'WOLF_BEAUTY_PICK',
      dayNumber: 2,
      wolfBeauty,
    })
    expect(turn(wrapper).exists()).toBe(true)
    expect(wrapper.find('.rb-sub').text()).toBe('選擇今晚魅惑的玩家')
    expect(
      wrapper.find('[data-testid="wolf-beauty-target-3"]').attributes('disabled'),
    ).toBeDefined()
    await wrapper.find('[data-testid="wolf-beauty-target-2"]').trigger('click')
    await wrapper.find('[data-testid="wolf-beauty-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['WOLF_BEAUTY_CHARM', 'v1']])
    expect(sleeping(wrapper)).toBe(true)
  })

  it('night 1: 確認 sends WOLF_BEAUTY_SKIP and closes the eyes', async () => {
    const wrapper = mountAs('b1', 'WOLF_BEAUTY', {
      subPhase: 'WOLF_BEAUTY_PICK',
      dayNumber: 1,
      wolfBeauty: { ...wolfBeauty, canCharm: false },
    })
    await wrapper.find('[data-testid="wolf-beauty-n1-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['WOLF_BEAUTY_SKIP', undefined]])
    expect(sleeping(wrapper)).toBe(true)
  })

  it('once tonight’s choice is in (a reload), it sees closed eyes', () => {
    const wrapper = mountAs('b1', 'WOLF_BEAUTY', {
      subPhase: 'WOLF_BEAUTY_PICK',
      dayNumber: 2,
      wolfBeauty: { ...wolfBeauty, result: { kind: 'SKIP' } },
    })
    expect(turn(wrapper).exists()).toBe(false)
    expect(sleeping(wrapper)).toBe(true)
  })

  it('after a charm (a reload) it sees closed eyes: no pick list, no confirm', () => {
    const wrapper = mountAs('b1', 'WOLF_BEAUTY', {
      subPhase: 'WOLF_BEAUTY_PICK',
      dayNumber: 2,
      wolfBeauty: {
        ...wolfBeauty,
        result: { kind: 'CHARM', targetPlayerId: 'v1', targetNickname: 'v1', targetSeatIndex: 2 },
      },
    })
    expect(turn(wrapper).exists()).toBe(false)
    expect(wrapper.find('[data-testid^="wolf-beauty-target-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="wolf-beauty-confirm"]').exists()).toBe(false)
    expect(sleeping(wrapper)).toBe(true)
  })

  it('everyone else sees the plain closed-eyes screen', () => {
    for (const role of ['VILLAGER', 'WEREWOLF', 'SEER', 'GARGOYLE'] as const) {
      const wrapper = mountAs('v1', role, { subPhase: 'WOLF_BEAUTY_PICK', dayNumber: 2 })
      expect(turn(wrapper).exists(), role).toBe(false)
      expect(sleeping(wrapper), role).toBe(true)
      expect(wrapper.find('.rb').exists(), role).toBe(false)
    }
  })

  it('a dead 狼美人 sees the sleep screen', () => {
    const wrapper = mountAs(
      'b1',
      'WOLF_BEAUTY',
      { subPhase: 'WOLF_BEAUTY_PICK', dayNumber: 2 },
      false,
    )
    expect(turn(wrapper).exists()).toBe(false)
    expect(sleeping(wrapper)).toBe(true)
  })
})

describe('NightPhase - pick actions keep the screen until the result arrives', () => {
  const pl = (userId: string, seatIndex: number): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive: true,
    isSheriff: false,
  })
  const props = (nightPhase: NightPhaseState) => ({
    nightPhase,
    players: [pl('m1', 1), pl('v1', 2), pl('w1', 3)],
    myUserId: 'm1',
    myRole: 'MEDIUM' as PlayerRole,
  })

  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('a medium pick does not flash the eyes-closed screen before MEDIUM_RESULT', async () => {
    const wrapper = mount(NightPhase, { props: props({ subPhase: 'MEDIUM_PICK', dayNumber: 1 }) })
    await wrapper.find('[data-testid="medium-target-3"]').trigger('click')
    await wrapper.find('[data-testid="medium-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['MEDIUM_CHECK', 'w1']])
    expect(wrapper.find('[data-testid="sleep-screen-title"]').exists()).toBe(false)
  })

  it('confirming the medium result closes the eyes at once', async () => {
    const wrapper = mount(NightPhase, {
      props: props({
        subPhase: 'MEDIUM_RESULT',
        dayNumber: 1,
        mediumResult: {
          checkedPlayerId: 'w1',
          checkedSeatIndex: 3,
          checkedNickname: 'w1',
          role: 'WEREWOLF',
          history: [],
        },
      }),
    })
    await wrapper.find('[data-testid="medium-result-confirm"]').trigger('click')
    expect(wrapper.emitted('nightAction')).toEqual([['MEDIUM_CONFIRM', undefined]])
    expect(wrapper.find('[data-testid="sleep-screen-title"]').exists()).toBe(true)
  })
})

describe('NightPhase - 白狼王 acts in the wolf turn', () => {
  it('WHITE_WOLF_KING sees the wolf badge and target grid during WEREWOLF_PICK', () => {
    const king: GamePlayer = {
      userId: 'k1',
      nickname: 'King',
      seatIndex: 1,
      isAlive: true,
      isSheriff: false,
    }
    const target: GamePlayer = {
      userId: 'v1',
      nickname: 'Vic',
      seatIndex: 2,
      isAlive: true,
      isSheriff: false,
    }
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: {
          subPhase: 'WEREWOLF_PICK',
          dayNumber: 1,
          teammates: ['3·Wolf'],
          wolfKiller: true,
        },
        players: [king, target],
        myUserId: 'k1',
        myRole: 'WHITE_WOLF_KING',
      },
    })
    expect(wrapper.text()).toContain('白狼王')
    expect(wrapper.text()).toContain('與隊友商議攻擊目標')
    expect(wrapper.text()).toContain('選擇今晚的襲擊目標')
    expect(wrapper.text()).toContain('3·Wolf')
  })
})

describe('NightPhase - 空刀 and witch self-save rules', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const p = (userId: string, seatIndex: number): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive: true,
    isSheriff: false,
  })

  it('the 空刀 button is hidden when the room has not enabled 空刀 (default)', () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: {
          subPhase: 'WEREWOLF_PICK',
          dayNumber: 1,
          wolfKiller: true,
        } as NightPhaseState,
        players: [p('w1', 1), p('v1', 2)],
        myUserId: 'w1',
        myRole: 'WEREWOLF' as PlayerRole,
      },
    })
    expect(wrapper.find('[data-testid="wolf-skip-kill"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(true)
  })

  it('a wolf can choose 空刀 (no kill) and the click emits wolfSkip', async () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: {
          subPhase: 'WEREWOLF_PICK',
          dayNumber: 1,
          wolfKiller: true,
        } as NightPhaseState,
        players: [p('w1', 1), p('v1', 2)],
        myUserId: 'w1',
        myRole: 'WEREWOLF' as PlayerRole,
        noKillAllowed: true,
      },
    })
    await wrapper.find('[data-testid="wolf-skip-kill"]').trigger('click')
    expect(wrapper.emitted('wolfSkip')).toHaveLength(1)
  })

  it('after 空刀 the witch is told no one was attacked and cannot use the antidote', () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: { subPhase: 'WITCH_ACT', dayNumber: 1, hasAntidote: true } as NightPhaseState,
        players: [p('witch1', 1), p('v1', 2)],
        myUserId: 'witch1',
        myRole: 'WITCH' as PlayerRole,
      },
    })
    expect(wrapper.find('[data-testid="witch-no-victim"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="witch-antidote"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="switch-pass-antidote"]').exists()).toBe(true)
  })

  it('the backend selfSaveBlocked flag hides the antidote and explains the night-1 rule', () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: {
          subPhase: 'WITCH_ACT',
          dayNumber: 2,
          hasAntidote: true,
          attackedPlayerId: 'witch1',
          attackedNickname: 'witch1',
          attackedSeatIndex: 1,
          selfSaveBlocked: true,
        } as NightPhaseState,
        players: [p('witch1', 1), p('v1', 2)],
        myUserId: 'witch1',
        myRole: 'WITCH' as PlayerRole,
      },
    })
    const note = wrapper.find('[data-testid="witch-self-save-blocked"]')
    expect(note.exists()).toBe(true)
    expect(note.text()).toContain('首夜')
    expect(wrapper.find('[data-testid="witch-antidote"]').exists()).toBe(false)
  })
})

describe('NightPhase - a rejected action gives the turn back', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('after a rejection the guard sees the protect controls again', async () => {
    const guard: GamePlayer = {
      userId: 'g1',
      nickname: 'G',
      seatIndex: 1,
      isAlive: true,
      isSheriff: false,
    }
    const other: GamePlayer = {
      userId: 'v1',
      nickname: 'V',
      seatIndex: 2,
      isAlive: true,
      isSheriff: false,
    }
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: { subPhase: 'GUARD_PICK', dayNumber: 2 } as NightPhaseState,
        players: [guard, other],
        myUserId: 'g1',
        myRole: 'GUARD' as PlayerRole,
        rejectionCount: 0,
      },
    })
    await wrapper.find('.player-grid [data-seat="2"]').trigger('click')
    await wrapper.find('[data-testid="guard-confirm-protect"]').trigger('click')
    expect(wrapper.find('[data-testid="guard-confirm-protect"]').exists()).toBe(false)

    await wrapper.setProps({ rejectionCount: 1 })
    expect(wrapper.find('[data-testid="guard-confirm-protect"]').exists()).toBe(true)
  })
})
describe('NightPhase - 空守 (guard protects no one)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const p = (userId: string, seatIndex: number): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive: true,
    isSheriff: false,
  })
  const guardProps = (extra: Record<string, unknown> = {}) => ({
    nightPhase: { subPhase: 'GUARD_PICK', dayNumber: 1 } as NightPhaseState,
    players: [p('g1', 1), p('v1', 2)],
    myUserId: 'g1',
    myRole: 'GUARD' as PlayerRole,
    ...extra,
  })

  it('the 空守 button is hidden when the room has not enabled 空守 (default)', () => {
    const wrapper = mount(NightPhase, { props: guardProps() })
    expect(wrapper.find('[data-testid="guard-skip"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="guard-confirm-protect"]').exists()).toBe(true)
  })

  it('the guard can choose 空守 and the click emits guardSkip and ends the turn', async () => {
    const wrapper = mount(NightPhase, { props: guardProps({ guardSkipAllowed: true }) })
    await wrapper.find('[data-testid="guard-skip"]').trigger('click')
    expect(wrapper.emitted('guardSkip')).toHaveLength(1)
    expect(wrapper.find('[data-testid="guard-confirm-protect"]').exists()).toBe(false)
  })
})

describe('NightPhase - host narration line', () => {
  beforeEach(() => setActivePinia(createPinia()))

  const players: GamePlayer[] = [
    { userId: 'h1', nickname: 'Host', seatIndex: 1, isAlive: true, isSheriff: false },
    { userId: 'w1', nickname: 'Wolf', seatIndex: 2, isAlive: true, isSheriff: false },
  ]
  const narrationOf = (w: ReturnType<typeof mount>) => w.find('[data-testid="night-narration"]')

  it('replaces the sleep-screen title with the line, English line below', () => {
    const w = mount(NightPhase, {
      props: {
        nightPhase: { subPhase: 'SEER_PICK', dayNumber: 1 },
        players,
        myUserId: 'h1',
        myRole: 'VILLAGER',
        narration: 'seerOpen',
      },
    })
    expect(narrationOf(w).text()).toBe('預言家請睜眼')
    expect(w.find('[data-testid="sleep-screen-title"]').text()).toBe('預言家請睜眼')
    expect(w.find('.ss-en').text()).toBe('Seer, open your eyes')
  })

  it('shows 天黑請閉眼 on the WAITING screen', () => {
    const w = mount(NightPhase, {
      props: {
        nightPhase: { subPhase: 'WAITING', dayNumber: 1 },
        players,
        myUserId: 'h1',
        myRole: 'VILLAGER',
        narration: 'dark',
      },
    })
    expect(narrationOf(w).text()).toBe('天黑請閉眼')
  })

  it('shows a dead host the line too', () => {
    const w = mount(NightPhase, {
      props: {
        nightPhase: { subPhase: 'WITCH_ACT', dayNumber: 2 },
        players: [{ ...players[0]!, isAlive: false }, players[1]!],
        myUserId: 'h1',
        myRole: 'VILLAGER',
        narration: 'witchClose',
      },
    })
    expect(narrationOf(w).text()).toBe('女巫請閉眼')
  })

  it("keeps the line as a strip above the host's own action screen", () => {
    const w = mount(NightPhase, {
      props: {
        nightPhase: { subPhase: 'WEREWOLF_PICK', dayNumber: 1, wolfKiller: true },
        players,
        myUserId: 'h1',
        myRole: 'WEREWOLF',
        narration: 'wolfOpen',
      },
    })
    expect(w.find('[data-testid="wolf-confirm-kill"]').exists()).toBe(true)
    expect(w.find('.narration-strip').text()).toBe('狼人請睜眼')
    expect(w.findAll('[data-testid="night-narration"]')).toHaveLength(1)
  })

  it('shows no line without the prop (every non-host player)', () => {
    const w = mount(NightPhase, {
      props: {
        nightPhase: { subPhase: 'SEER_PICK', dayNumber: 1 },
        players,
        myUserId: 'w1',
        myRole: 'WEREWOLF',
      },
    })
    expect(narrationOf(w).exists()).toBe(false)
    expect(w.find('[data-testid="sleep-screen-title"]').text()).toBe('請閉眼')
  })
})

describe('NightPhase - the pack greys out the 狼美人', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })
  const pl = (userId: string, seatIndex: number): GamePlayer => ({
    userId,
    nickname: userId,
    seatIndex,
    isAlive: true,
    isSheriff: false,
  })

  it('the 狼美人 teammate is aria-disabled in the kill picker; the others are not', () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: {
          subPhase: 'WEREWOLF_PICK',
          dayNumber: 1,
          wolfKiller: true,
          wolfBeautyUserId: 'b1',
        },
        players: [pl('w1', 1), pl('b1', 2), pl('v1', 3)],
        myUserId: 'w1',
        myRole: 'WEREWOLF',
      },
    })
    const slots = wrapper.findAll('.player-slot')
    expect(slots.map((s) => s.attributes('aria-disabled'))).toEqual([undefined, 'true', undefined])
  })
})

describe('NightPhase - 混血兒', () => {
  const pl = (userId: string, seatIndex: number): GamePlayer => ({
    userId,
    nickname: userId.toUpperCase(),
    seatIndex,
    isAlive: true,
    isSheriff: false,
  })
  const night = (subPhase: string): NightPhaseState =>
    ({ subPhase, dayNumber: 1 }) as NightPhaseState

  it('MIXED_BLOOD_PICK shows the pick turn to the 混血兒 and closed eyes to others', () => {
    const me = pl('m1', 3)
    const other = pl('v1', 5)
    const props = { nightPhase: night('MIXED_BLOOD_PICK'), players: [me, other] }
    const mine = mount(NightPhase, { props: { ...props, myUserId: 'm1', myRole: 'MIXED_BLOOD' } })
    expect(mine.find('[data-testid="mixed-blood-turn"]').exists()).toBe(true)
    const theirs = mount(NightPhase, { props: { ...props, myUserId: 'v1', myRole: 'VILLAGER' } })
    expect(theirs.find('[data-testid="mixed-blood-turn"]').exists()).toBe(false)
  })

  it('the 混血兒 sees the confirm card for the rest of night 1', () => {
    const me = pl('m1', 3)
    const w = mount(NightPhase, {
      props: {
        nightPhase: night('WEREWOLF_PICK'),
        players: [me],
        myUserId: 'm1',
        myRole: 'MIXED_BLOOD',
        mentor: { userId: 'v1', seatIndex: 5, nickname: 'V1' },
      },
    })
    expect(w.find('[data-testid="mixed-blood-picked"]').text()).toContain('5號 · V1')
  })
})

// Audit #3: when the backend night loop gives up after its automatic restarts,
// the state carries nightPhase.stalled. The host gets a 继续夜晚 button; others wait.
describe('NightPhase - stalled night loop', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const players: GamePlayer[] = [
    { userId: 'h1', nickname: 'Host', seatIndex: 1, isAlive: true, isSheriff: false },
    { userId: 'v1', nickname: 'V1', seatIndex: 2, isAlive: true, isSheriff: false },
  ]
  const night = (stalled?: boolean): NightPhaseState => ({
    subPhase: 'SEER_PICK',
    dayNumber: 1,
    stalled,
  })

  it('the host sees the resume button and tapping it emits resumeNight', async () => {
    const wrapper = mount(NightPhase, {
      props: { nightPhase: night(true), players, myUserId: 'h1', myRole: 'VILLAGER', isHost: true },
    })
    expect(wrapper.find('[data-testid="night-stalled"]').exists()).toBe(true)
    await wrapper.find('[data-testid="night-resume"]').trigger('click')
    expect(wrapper.emitted('resumeNight')).toHaveLength(1)
  })

  it('a non-host player sees the stalled notice without the button', () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: night(true),
        players,
        myUserId: 'v1',
        myRole: 'VILLAGER',
        isHost: false,
      },
    })
    expect(wrapper.find('[data-testid="night-stalled"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="night-resume"]').exists()).toBe(false)
  })

  it('a running night shows no stalled notice', () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: night(false),
        players,
        myUserId: 'h1',
        myRole: 'VILLAGER',
        isHost: true,
      },
    })
    expect(wrapper.find('[data-testid="night-stalled"]').exists()).toBe(false)
  })
})

describe('NightPhase seer blocked by 首夜免查', () => {
  beforeEach(() => setActivePinia(createPinia()))
  const me = { userId: 's1', nickname: 'Seer', seatIndex: 1, isAlive: true, isSheriff: false }
  const target = { userId: 'v1', nickname: 'V1', seatIndex: 2, isAlive: true, isSheriff: false }

  it('null result: blocked card and blocked history row', () => {
    const wrapper = mount(NightPhase, {
      props: {
        nightPhase: {
          subPhase: 'SEER_RESULT',
          dayNumber: 1,
          seerResult: {
            checkedPlayerId: 'v1',
            checkedNickname: 'V1',
            checkedSeatIndex: 2,
            isWerewolf: null,
            history: [{ round: 1, nickname: 'V1', isWerewolf: null }],
          },
        },
        players: [me, target],
        myUserId: 's1',
        myRole: 'SEER',
      },
    })
    const card = wrapper.get('[data-testid="seer-result-card"]')
    expect(card.attributes('data-alignment')).toBe('blocked')
    expect(card.classes()).toContain('sr-blocked')
    expect(card.classes()).not.toContain('sr-village')
    expect(card.classes()).not.toContain('sr-wolf')
    expect(card.text()).toContain('此人首夜無法查驗')
    expect(wrapper.get('.srh-row').text()).toContain('無法查驗')
    const hist = wrapper.get('.srh-row span:last-child')
    expect(hist.classes()).toContain('srh-blocked')
    expect(hist.classes()).not.toContain('srh-ok')
    expect(hist.classes()).not.toContain('srh-wolf')
    expect(wrapper.get('.srh-row').text()).not.toContain('好人')
  })
})
