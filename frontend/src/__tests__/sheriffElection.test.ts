/**
 * Unit tests for SheriffElection.vue sub-phase rendering.
 *
 * Each sub-phase must render visible, identifiable UI content.
 * These tests catch the class of bug where the backend enum value
 * (e.g. ElectionSubPhase.VOTING → "VOTING") diverges from a frontend
 * string literal (e.g. 'DAY_VOTING'), causing a blank screen.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import SheriffElection from '@/components/SheriffElection.vue'
import ActionMenu from '@/components/ActionMenu.vue'
import type { SheriffElectionState } from '@/types'

const CANDIDATES = [
  { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' as const },
  { userId: 'u3', nickname: 'Bob', avatar: '🐻', status: 'RUNNING' as const },
]

function makeElection(overrides: Partial<SheriffElectionState>): SheriffElectionState {
  return {
    subPhase: 'SIGNUP',
    timeRemaining: 60,
    candidates: CANDIDATES,
    decisionProgress: { decided: CANDIDATES.length, total: 8 },
    speakingOrder: ['u2', 'u3'],
    canVote: true,
    allVoted: false,
    voteProgress: { voted: 0, total: 8 },
    ...overrides,
  }
}

const DEFAULT_PROPS = {
  myUserId: 'u1',
  isHost: true,
  actionPending: false,
}

describe('SheriffElection — sub-phase rendering', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('SIGNUP: renders only decision progress, no candidate identities', () => {
    // 2026-05-11 behaviour change: during SIGNUP, players see only "X / Y
    // decided" — no per-candidate names, no aggregate candidate count, no
    // explanatory text.
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'SIGNUP',
          candidates: [],
          decisionProgress: { decided: 5, total: 8 },
        }),
        ...DEFAULT_PROPS,
      },
    })
    expect(wrapper.find('.sheriff-wrap').exists()).toBe(true)
    // Decision progress is the only metric shown
    expect(wrapper.find('[data-testid="sheriff-decision-progress"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="sheriff-decision-progress"]').text()).toContain('5')
    expect(wrapper.find('[data-testid="sheriff-decision-progress"]').text()).toContain('8')
    // No nicknames leak through
    expect(wrapper.text()).not.toContain('Alice')
    expect(wrapper.text()).not.toContain('Bob')
  })

  it('SIGNUP: never renders the candidate-list with names — even if the backend leaks them', () => {
    // Defence-in-depth: if a backend regression sends names back during SIGNUP,
    // the frontend still hides them. Pulls the rug on any stale snapshot.
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'SIGNUP',
          candidates: CANDIDATES, // backend leaked names
          decisionProgress: { decided: 2, total: 8 },
        }),
        ...DEFAULT_PROPS,
      },
    })
    // The old per-candidate list rendering must be gone from SIGNUP.
    expect(wrapper.find('.candidate-list').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('Alice')
    expect(wrapper.text()).not.toContain('Bob')
  })

  it('SIGNUP: does not render a host "Start Campaign" button (auto-transition handles it)', () => {
    // The campaign now only begins once every player has decided, via a backend
    // auto-trigger. The host has no information to base an early-start decision
    // on, so the manual button is removed entirely.
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'SIGNUP',
          candidates: [],
          decisionProgress: { decided: 4, total: 8 },
        }),
        ...DEFAULT_PROPS,
        isHost: true,
      },
    })
    expect(wrapper.find('[data-testid="sheriff-start-campaign"]').exists()).toBe(false)
  })

  it('SIGNUP: shows Withdraw button when I am running (self-row preserved in candidates)', () => {
    // The backend includes the requesting player's own candidate row in SIGNUP
    // so the UI knows whether to show Run-for-Sheriff or Withdraw.
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'SIGNUP',
          candidates: [{ userId: 'u1', nickname: 'Me', avatar: '🙂', status: 'RUNNING' }],
          decisionProgress: { decided: 5, total: 8 },
        }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
      },
    })
    expect(wrapper.find('[data-testid="sheriff-withdraw"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="sheriff-run"]').exists()).toBe(false)
  })

  it('SIGNUP: shows Run/Pass buttons when I have not decided yet', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'SIGNUP',
          candidates: [],
          decisionProgress: { decided: 3, total: 8 },
        }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
      },
    })
    expect(wrapper.find('[data-testid="sheriff-run"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="sheriff-pass"]').exists()).toBe(true)
  })

  it('SPEECH (not current speaker): renders speech UI', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'SPEECH', currentSpeakerId: 'u2' }),
        ...DEFAULT_PROPS,
        myUserId: 'u1', // not the speaker
      },
    })
    expect(wrapper.find('.sheriff-wrap').exists()).toBe(true)
    // Should show some speech-phase content, not a blank sheriff-wrap
    expect(wrapper.text().length).toBeGreaterThan(10)
  })

  it('VOTING: renders candidate vote list — catches "VOTING" vs "DAY_VOTING" mismatch', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', canVote: true }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
      },
    })
    expect(wrapper.find('.sheriff-wrap').exists()).toBe(true)
    // Must show the voting UI, not a blank screen
    expect(wrapper.find('.vote-list').exists()).toBe(true)
    // Candidates must be visible
    expect(wrapper.text()).toContain('Alice')
    expect(wrapper.text()).toContain('Bob')
  })

  it('RESULT: renders result screen', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'RESULT',
          result: {
            sheriffId: 'u2',
            sheriffNickname: 'Alice',
            sheriffAvatar: '😊',
            tally: [],
            abstainCount: 0,
            abstainVoters: [],
          },
        }),
        ...DEFAULT_PROPS,
      },
    })
    expect(wrapper.find('.sheriff-wrap').exists()).toBe(true)
    expect(wrapper.text()).toContain('Alice')
  })

  it.each([
    ['a lone candidate elected without a vote', 0, 0, true],
    ['a voted win', 3, 0, false],
    ['a win where everyone else abstained', 0, 2, false],
  ])('RESULT: the sole-elected line shows only for %s', (_label, votes, abstainCount, shown) => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'RESULT',
          result: {
            sheriffId: 'u2',
            sheriffNickname: 'Alice',
            sheriffAvatar: '😊',
            tally: [{ candidateId: 'u2', nickname: 'Alice', votes, voters: [] }],
            abstainCount,
            abstainVoters: [],
          },
        }),
        ...DEFAULT_PROPS,
      },
    })
    expect(wrapper.find('[data-testid="sheriff-sole-elected"]').exists()).toBe(shown)
  })

  it('TIED: renders tied result screen', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'TIED',
          result: {
            sheriffId: 'u2',
            sheriffNickname: 'Alice',
            sheriffAvatar: '😊',
            tally: [],
            abstainCount: 0,
            abstainVoters: [],
          },
        }),
        ...DEFAULT_PROPS,
      },
    })
    expect(wrapper.find('.sheriff-wrap').exists()).toBe(true)
    expect(wrapper.text().length).toBeGreaterThan(10)
  })
})

describe('SheriffElection — VOTING sub-phase interactions', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('non-candidate can click a candidate row to select', async () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', canVote: true }),
        ...DEFAULT_PROPS,
        myUserId: 'u1', // not a candidate
      },
    })
    const rows = wrapper.findAll('.vote-row')
    expect(rows.length).toBeGreaterThan(0)
    expect(rows[0]).toBeDefined()
    await rows[0]!.trigger('click')
    // After clicking, the row should be selected (not error out)
    expect(wrapper.find('.vote-row-selected').exists()).toBe(true)
  })

  it('VOTING: each candidate row shows the player seat number', () => {
    // #3: during the sheriff campaign vote, voters must be able to identify
    // candidates by seat (the table announces by seat, not nickname).
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', canVote: true }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
        players: [
          { userId: 'u2', nickname: 'Alice', seatIndex: 4, isAlive: true, isSheriff: false },
          { userId: 'u3', nickname: 'Bob', seatIndex: 7, isAlive: true, isSheriff: false },
        ],
      },
    })
    const rows = wrapper.findAll('.vote-row')
    expect(rows[0]!.text()).toContain('4號')
    expect(rows[1]!.text()).toContain('7號')
  })

  it('VOTING: each candidate row has the shared test id and its seat', () => {
    // One element holds one data-testid: the e2e suites count the rows by the
    // shared id and the review suite picks a row by data-seat.
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', canVote: true }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
        players: [
          { userId: 'u2', nickname: 'Alice', seatIndex: 4, isAlive: true, isSheriff: false },
          { userId: 'u3', nickname: 'Bob', seatIndex: 7, isAlive: true, isSheriff: false },
        ],
      },
    })
    const rows = wrapper.findAll('[data-testid="sheriff-vote-row"]')
    expect(rows.map((r) => r.attributes('data-seat'))).toEqual(['4', '7'])
  })

  it('host sees Confirm Vote button when a candidate is selected', async () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', canVote: true }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
        isHost: false, // regular alive player
      },
    })
    // 2 RUNNING candidates (Alice + Bob) → 2 vote-rows
    expect(wrapper.findAll('.vote-row')).toHaveLength(2)
    await wrapper.findAll('.vote-row')![0]!.trigger('click')
    expect(wrapper.find('[data-testid="sheriff-vote"]').exists()).toBe(true)
  })

  it('candidate cannot vote for themselves', async () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', canVote: true }),
        ...DEFAULT_PROPS,
        myUserId: 'u2', // IS a candidate
        isHost: false,
      },
    })
    // u2's own row should have vote-row-self class
    const selfRow = wrapper.find('.vote-row-self')
    expect(selfRow.exists()).toBe(true)
    await selfRow.trigger('click')
    // Confirm Vote button should NOT appear (self-select blocked)
    expect(wrapper.find('[data-testid="sheriff-confirm-vote"]').exists()).toBe(false)
  })

  it('VOTING: RUNNING candidate sees "候選人不參與投票" banner (not speech-quitter copy)', () => {
    // Feature 1: when canVote===false AND the player is a RUNNING candidate,
    // show the new "candidates can't vote" message instead of "已放棄投票".
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'VOTING',
          canVote: false,
          candidates: [
            { userId: 'u1', nickname: 'Me', avatar: '🙂', status: 'RUNNING' }, // I am a running candidate
            { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' },
          ],
        }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
        isHost: false,
      },
    })
    expect(wrapper.find('[data-testid="sheriff-candidate-no-vote"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('候選人不參與投票')
    expect(wrapper.find('[data-testid="sheriff-vote-forfeited"]').exists()).toBe(false)
  })

  it('VOTING: speech-quitter (QUIT in speaking order) still sees "已放棄投票"', () => {
    // Feature 1: when canVote===false AND the player is a speech-quitter (not RUNNING),
    // keep the existing "已放棄投票" copy.
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'VOTING',
          canVote: false,
          speakingOrder: ['u1', 'u2'],
          candidates: [
            { userId: 'u1', nickname: 'Me', avatar: '🙂', status: 'QUIT' }, // I quit during speech
            { userId: 'u2', nickname: 'Alice', avatar: '😊', status: 'RUNNING' },
          ],
        }),
        ...DEFAULT_PROPS,
        myUserId: 'u1',
        isHost: false,
      },
    })
    expect(wrapper.find('[data-testid="sheriff-vote-forfeited"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('已放棄投票')
    expect(wrapper.find('[data-testid="sheriff-candidate-no-vote"]').exists()).toBe(false)
  })

  it('VOTING: a dead voter sees "投票已禁用", no vote or abstain', () => {
    // Declared out by the host during the vote: the backend sends canVote=false and rejects a vote.
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', canVote: false }),
        ...DEFAULT_PROPS,
        players: [{ userId: 'u1', nickname: 'Me', seatIndex: 1, isAlive: false, isSheriff: false }],
        isAlive: false,
        myUserId: 'u1',
        isHost: false,
      },
    })
    expect(wrapper.find('[data-testid="sheriff-vote"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="sheriff-abstain"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="sheriff-dead-no-vote"]').text()).toBe('投票已禁用')
    expect(wrapper.find('[data-testid="sheriff-vote-forfeited"]').exists()).toBe(false)
  })
})

// ── Round 2: a tied election re-votes (pkCandidates from the backend) ──────────
describe('SheriffElection — round 2 after a tie', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const THREE = [
    ...CANDIDATES,
    { userId: 'u4', nickname: 'Carol', avatar: '🌙', status: 'RUNNING' as const },
  ]
  const PLAYERS = [
    { userId: 'u1', seatIndex: 1 },
    { userId: 'u2', seatIndex: 2 },
    { userId: 'u3', seatIndex: 3 },
    { userId: 'u4', seatIndex: 4 },
  ].map((p) => ({ ...p, nickname: p.userId, isAlive: true, isSheriff: false })) as never

  it('round 2: the banner lists the tied seats and only they can be voted for', async () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({
          subPhase: 'VOTING',
          candidates: THREE,
          speakingOrder: ['u2', 'u3', 'u4'],
          pkCandidates: ['u2', 'u3'],
        }),
        ...DEFAULT_PROPS,
        players: PLAYERS,
      },
    })
    const banner = wrapper.find('[data-testid="sheriff-round2-banner"]')
    expect(banner.text()).toContain('第二輪投票')
    expect(banner.text()).toContain('2號 · 3號')
    const rows = wrapper.findAll('.vote-list .vote-row')
    expect(rows.map((r) => r.text()).join()).toContain('Alice')
    expect(rows.map((r) => r.text()).join()).toContain('Bob')
    expect(rows.map((r) => r.text()).join()).not.toContain('Carol')
    expect(wrapper.text()).toContain('候選人 (2)')
  })

  it('round 1 has no round-2 banner and lists every running candidate', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'VOTING', candidates: THREE, pkCandidates: null }),
        ...DEFAULT_PROPS,
        players: PLAYERS,
      },
    })
    expect(wrapper.find('[data-testid="sheriff-round2-banner"]').exists()).toBe(false)
    expect(wrapper.findAll('.vote-list .vote-row')).toHaveLength(3)
  })

  it('round 2 tie speeches: only a tied candidate may quit, everyone else sees the tie-break hint', () => {
    const at = (me: string, pkCandidates: string[] | null) =>
      mount(SheriffElection, {
        props: {
          election: makeElection({
            subPhase: 'SPEECH',
            candidates: THREE,
            speakingOrder: ['u2', 'u3', 'u4'],
            currentSpeakerId: 'u2',
            pkCandidates,
          }),
          ...DEFAULT_PROPS,
          isHost: false,
          myUserId: me,
          players: PLAYERS,
        },
      })
    // Tied candidate: may withdraw.
    expect(at('u3', ['u2', 'u3']).find('[data-testid="sheriff-quit"]').exists()).toBe(true)
    // Running, but out of the tie: nothing to withdraw from.
    const outside = at('u4', ['u2', 'u3'])
    expect(outside.find('[data-testid="sheriff-quit"]').exists()).toBe(false)
    expect(outside.find('[data-testid="sheriff-pk-speech-hint"]').text()).toBe('平票發言中')
    expect(at('u1', ['u2', 'u3']).find('[data-testid="sheriff-pk-speech-hint"]').exists()).toBe(
      true,
    )
    expect(at('u1', ['u2', 'u3']).find('[data-testid="sheriff-round2-banner"]').exists()).toBe(true)
    // Round 1: every running candidate may quit; no tie-break hint.
    const round1 = at('u4', null)
    expect(round1.find('[data-testid="sheriff-quit"]').exists()).toBe(true)
    expect(at('u1', null).find('[data-testid="sheriff-pk-speech-hint"]').exists()).toBe(false)
  })
})

// ── Layout regression: Action chip lives in the header, right-aligned ──────────
// (A row of its own pushed the footer action under the volume button.)
describe('SheriffElection — header layout (Action chip on the right)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('renders the Action chip in the .sheriff-header right group in SIGNUP', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'SIGNUP' }),
        ...DEFAULT_PROPS,
        myRole: 'WEREWOLF',
        isAlive: true,
      },
    })
    expect(wrapper.find('.below-header-row').exists()).toBe(false)
    expect(
      wrapper.find('.sheriff-header .header-actions [data-testid="action-menu-btn"]').exists(),
    ).toBe(true)
  })

  it('ActionMenu remains rendered in every sheriff sub-phase (SIGNUP/SPEECH/VOTING/RESULT/TIED)', () => {
    for (const sub of ['SIGNUP', 'SPEECH', 'VOTING', 'RESULT', 'TIED'] as const) {
      const wrapper = mount(SheriffElection, {
        props: {
          election: makeElection({ subPhase: sub }),
          ...DEFAULT_PROPS,
          myRole: 'WEREWOLF',
          isAlive: true,
        },
      })
      expect(wrapper.find('[data-testid="action-menu-btn"]').exists()).toBe(true)
    }
  })

  it('passes the ActionMenu take target up with self-destruct', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'SIGNUP' }),
        ...DEFAULT_PROPS,
        myRole: 'WHITE_WOLF_KING',
        isAlive: true,
      },
    })
    wrapper.findComponent(ActionMenu).vm.$emit('self-destruct', 'u2')
    expect(wrapper.emitted('self-destruct')?.[0]).toEqual(['u2'])
  })

  it('non-wolf still gets the universal Action chip (with 暫無操作 inside on tap)', () => {
    const wrapper = mount(SheriffElection, {
      props: {
        election: makeElection({ subPhase: 'SIGNUP' }),
        ...DEFAULT_PROPS,
        myRole: 'VILLAGER',
        isAlive: true,
      },
    })
    expect(wrapper.find('[data-testid="action-menu-btn"]').exists()).toBe(true)
  })
})

describe('SheriffElection — speaking order is random (no host toggle)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('host sees no ASC/DESC speaking-order toggle during SIGNUP', () => {
    const wrapper = mount(SheriffElection, {
      props: { ...DEFAULT_PROPS, isHost: true, election: makeElection({ subPhase: 'SIGNUP' }) },
    })
    expect(wrapper.find('[data-testid="speech-order-asc"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="speech-order-desc"]').exists()).toBe(false)
  })
})

describe('SheriffElection — speech timer presets', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const speech = (out = false) => ({
    stage: 'SHERIFF' as const,
    status: 'WAITING' as const,
    currentIdx: 0,
    currentSpeakerId: 'u2',
    order: [
      { userId: 'u2', seatIndex: 2, nickname: 'Alice', out: false },
      { userId: 'u6', seatIndex: 6, nickname: 'Tom', out },
    ],
  })
  const mountSpeech = (props: Record<string, unknown> = {}) =>
    mount(SheriffElection, {
      props: {
        ...DEFAULT_PROPS,
        timerPresets: [75, 180],
        election: makeElection({ subPhase: 'SPEECH', currentSpeakerId: 'u2' }),
        speech: speech(),
        ...props,
      },
    })

  it('host gets the same backend presets as day discussion (1:15 and 3:00) during SPEECH', () => {
    const wrapper = mountSpeech({ isHost: true })
    expect(wrapper.find('[data-testid="speech-start-75"]').text()).toContain('1:15')
    expect(wrapper.find('[data-testid="speech-start-180"]').text()).toContain('3:00')
    expect(wrapper.find('[data-testid="speech-start-60"]').exists()).toBe(false)
  })

  it('SPEECH shows the speech card instead of the big speaker and the vertical list', () => {
    const wrapper = mountSpeech({ speech: speech(true) })
    expect(wrapper.find('[data-testid="speech-card"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="speech-order-seat-6"]').attributes('data-state')).toBe('out')
    expect(wrapper.find('[data-testid="sheriff-speaking-row"]').exists()).toBe(false)
    expect(wrapper.find('.speaker-hero').exists()).toBe(false)
  })

  it('the host has no "next speaker" button: the turn passes on time-up or force-end', async () => {
    const wrapper = mountSpeech({
      isHost: true,
      timer: { remainingMs: 40_000, durationMs: 75_000, running: true },
    })
    expect(wrapper.find('[data-testid="sheriff-advance-speech"]').exists()).toBe(false)
    await wrapper.find('[data-testid="speech-end"]').trigger('click')
    // The confirm button ignores a double tap; wait until it is live.
    await vi.waitFor(() =>
      expect(
        wrapper.find('[data-testid="speech-end-confirm"]').attributes('disabled'),
      ).toBeUndefined(),
    )
    await wrapper.find('[data-testid="speech-end-confirm"]').trigger('click')
    expect(wrapper.emitted('speech-end')).toHaveLength(1)
  })

  it('the card passes start, pause and resume up unchanged', async () => {
    const waiting = mountSpeech({ isHost: true })
    await waiting.find('[data-testid="speech-start-180"]').trigger('click')
    expect(waiting.emitted('speech-start')).toEqual([[180]])

    const running = mountSpeech({
      isHost: true,
      timer: { remainingMs: 40_000, durationMs: 75_000, running: true },
    })
    await running.find('[data-testid="speech-pause"]').trigger('click')
    expect(running.emitted('speech-pause')).toHaveLength(1)
  })
})

describe('SheriffElection — abstain column is always shown on reveal', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const result = {
    sheriffId: 'u2',
    sheriffNickname: 'Alice',
    sheriffAvatar: '😊',
    tally: [
      {
        candidateId: 'u2',
        nickname: 'Alice',
        seatIndex: 2,
        votes: 1,
        voters: [{ userId: 'u1', nickname: 'Host', avatar: '😊', seatIndex: 1 }],
      },
    ],
    abstainCount: 0,
    abstainVoters: [],
  }

  it.each(['RESULT', 'TIED'] as const)(
    '%s: shows 棄票 with 無 when nobody abstained',
    (subPhase) => {
      const wrapper = mount(SheriffElection, {
        props: { election: makeElection({ subPhase, result }), ...DEFAULT_PROPS },
      })
      const col = wrapper.find('.vote-col-abstain')
      expect(col.exists()).toBe(true)
      expect(col.find('.vote-col-count').text()).toBe('0')
      expect(col.find('.vote-col-body').text()).toContain('無')
    },
  )
})

describe('SheriffElection — tally shows seat and name, no avatars (same as the day vote)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const players = [1, 2, 3, 4].map((n) => ({
    userId: `u${n}`,
    nickname: `P${n}`,
    seatIndex: n,
    isAlive: true,
    isSheriff: false,
  }))
  const result = {
    sheriffId: 'u2',
    sheriffNickname: 'P2',
    tally: [
      {
        candidateId: 'u2',
        nickname: 'P2',
        seatIndex: 2,
        votes: 1,
        voters: [{ userId: 'u1', nickname: 'P1', seatIndex: 1 }],
      },
    ],
    abstainCount: 1,
    abstainVoters: [{ userId: 'u4', nickname: 'P4', seatIndex: 4 }],
  }

  it.each(['RESULT', 'TIED'] as const)('%s', (subPhase) => {
    const wrapper = mount(SheriffElection, {
      props: {
        ...DEFAULT_PROPS,
        players,
        election: makeElection({
          subPhase,
          result,
          candidates: [
            { userId: 'u2', nickname: 'P2', status: 'RUNNING' },
            { userId: 'u3', nickname: 'P3', status: 'QUIT' },
          ],
          speakingOrder: ['u2', 'u3'],
        }),
      },
    })
    const col = wrapper.find('.vote-columns .vote-col:not(.vote-col-abstain):not(.vote-col-quit)')
    expect(col.find('.vote-col-seat').text()).toBe('2號')
    expect(col.find('.vote-col-name').text()).toBe('P2')
    expect(col.find('.vcol-row .vcol-seatno').text()).toBe('1號')
    expect(col.find('.vcol-row .vcol-name').text()).toBe('P1')
    expect(wrapper.find('.vote-col-abstain .vcol-seatno').text()).toBe('4號')
    const quit = wrapper.find('.vote-col-quit')
    expect(quit.find('.vote-col-seat').text()).toBe('退出競選')
    expect(quit.find('.vcol-seatno').text()).toBe('3號')
    expect(quit.find('.vcol-name').text()).toBe('P3')
    expect(
      wrapper.find('.vote-columns .vote-col-avatar, .vote-columns .vcol-avatar').exists(),
    ).toBe(false)
  })
})

describe('SheriffElection — my role chip', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const players = [
    { userId: 'u1', nickname: 'Me', seatIndex: 1, isAlive: true, isSheriff: false },
    { userId: 'u4', nickname: 'Mate', seatIndex: 4, isAlive: true, isSheriff: false },
  ]

  it('opens my role card (rules, wolf teammates, no excluded roles) in every sub-phase', async () => {
    for (const sub of ['SIGNUP', 'SPEECH', 'VOTING', 'RESULT', 'TIED'] as const) {
      const wrapper = mount(SheriffElection, {
        props: {
          election: makeElection({ subPhase: sub }),
          ...DEFAULT_PROPS,
          players,
          myRole: 'WEREWOLF',
          isAlive: true,
          wolfTeammates: ['u4'],
        },
        attachTo: document.body,
      })
      await wrapper.find('.sheriff-header [data-testid="my-role-chip"]').trigger('click')
      const q = (id: string) => document.body.querySelector(`[data-testid="${id}"]`)
      expect(q('role-card-sheet'), sub).not.toBeNull()
      expect(q('rc-rules')).not.toBeNull()
      expect(q('rc-teammates')?.textContent).toContain('Mate')
      expect(q('rc-excludes')).toBeNull()
      wrapper.unmount()
    }
  })

  it('no chip before my role is known', () => {
    const wrapper = mount(SheriffElection, {
      props: { election: makeElection({ subPhase: 'SIGNUP' }), ...DEFAULT_PROPS },
    })
    expect(wrapper.find('[data-testid="my-role-chip"]').exists()).toBe(false)
  })
})

describe('SheriffElection — Chinese UI shows Chinese only', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  const result = {
    sheriffId: 'u2',
    sheriffNickname: 'Alice',
    tally: [{ candidateId: 'u2', nickname: 'Alice', seatIndex: 2, votes: 1, voters: [] }],
    abstainCount: 0,
    abstainVoters: [],
  }

  it.each([
    ['VOTING', 'Speeches done'],
    ['TIED', 'Tie vote'],
    ['RESULT', 'Sheriff Elected'],
  ] as const)('%s has no English line', (subPhase, english) => {
    for (const isHost of [true, false]) {
      const wrapper = mount(SheriffElection, {
        props: { ...DEFAULT_PROPS, isHost, election: makeElection({ subPhase, result }) },
      })
      expect(wrapper.text(), `isHost=${isHost}`).not.toContain(english)
      wrapper.unmount()
    }
  })
})
