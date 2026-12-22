/**
 * Vote status for all: in every vote (sheriff VOTING, day VOTING, day RE_VOTING) every player
 * sees who has voted, who has not yet, and who does not vote this round — never a target.
 * One shared grid (VoteStatusGrid) and one shared count (VoteCountChip) serve both votes.
 */
import { beforeEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import SheriffElection from '@/components/SheriffElection.vue'
import VotingPhase from '@/components/VotingPhase.vue'
import VoteStatusGrid from '@/components/VoteStatusGrid.vue'
import type { GamePlayer, SheriffElectionState, VotingState } from '@/types'

// p1 host · p2, p3 candidates (day: PK) · p4 speech-quitter · p5 dead · p6, p7 voters
const players: GamePlayer[] = [1, 2, 3, 4, 5, 6, 7].map((n) => ({
  userId: `p${n}`,
  nickname: `P${n}`,
  seatIndex: n,
  isAlive: n !== 5,
  isSheriff: false,
  canVote: true,
}))

const statusOf = (w: ReturnType<typeof mount>, seat: number) => {
  const cls = w.find(`[data-testid="vote-status-grid"] [data-seat="${seat}"]`).classes()
  if (cls.includes('slot-dead')) return 'dead'
  if (cls.includes('slot-ready')) return 'voted'
  if (cls.includes('slot-waiting')) return 'no-vote'
  if (cls.includes('slot-selected')) return 'selected'
  return 'not-yet'
}

describe('VoteStatusGrid — one look for every vote', () => {
  it('voted is green, may vote is plain, no vote this round is grey, dead is crossed out', () => {
    const w = mount(VoteStatusGrid, {
      props: { players, myUserId: 'p6', votedPlayerIds: ['p1'], voterIds: ['p1', 'p6', 'p7'] },
    })
    expect([1, 2, 3, 4, 5, 6, 7].map((s) => statusOf(w, s))).toEqual([
      'voted',
      'no-vote',
      'no-vote',
      'no-vote',
      'dead',
      'not-yet',
      'not-yet',
    ])
    expect(w.find('[data-seat="5"] .dead-overlay').exists()).toBe(true)
  })

  it('without a list of voters (no vote open) nobody is grey; who voted stays green', () => {
    const w = mount(VoteStatusGrid, {
      props: { players, myUserId: 'p6', votedPlayerIds: ['p1'], voterIds: null },
    })
    expect(statusOf(w, 1)).toBe('voted')
    expect(statusOf(w, 2)).toBe('not-yet')
  })

  it('my own pick shows gold, and a tap is passed up', async () => {
    const w = mount(VoteStatusGrid, {
      props: {
        players,
        myUserId: 'p6',
        votedPlayerIds: ['p7'],
        voterIds: ['p6', 'p7'],
        selectedId: 'p7',
      },
    })
    expect(statusOf(w, 7)).toBe('selected')
    await w.find('[data-seat="2"]').trigger('click')
    expect(w.emitted('tap')?.[0]?.[0]).toMatchObject({ userId: 'p2' })
  })
})

describe('Sheriff vote — every player sees the status', () => {
  beforeEach(() => setActivePinia(createPinia()))

  const election = (over: Partial<SheriffElectionState> = {}): SheriffElectionState => ({
    subPhase: 'VOTING',
    timeRemaining: 0,
    candidates: [
      { userId: 'p2', nickname: 'P2', status: 'RUNNING' },
      { userId: 'p3', nickname: 'P3', status: 'RUNNING' },
      { userId: 'p4', nickname: 'P4', status: 'QUIT' },
    ],
    speakingOrder: ['p2', 'p3', 'p4'],
    canVote: true,
    allVoted: false,
    voteProgress: { voted: 4, total: 6 },
    votedPlayerIds: ['p1'],
    voterIds: ['p1', 'p6', 'p7'],
    ...over,
  })
  const mountAs = (myUserId: string, isHost = false, over: Partial<SheriffElectionState> = {}) =>
    mount(SheriffElection, { props: { election: election(over), myUserId, isHost, players } })

  it('a voter, a candidate, the host and a dead player all see the same seats and count', () => {
    for (const [me, host, canVote] of [
      ['p6', false, true],
      ['p2', false, false],
      ['p1', true, true],
      ['p5', false, false],
    ] as const) {
      const w = mountAs(me, host, { canVote })
      expect([1, 2, 3, 4, 5, 6, 7].map((s) => statusOf(w, s))).toEqual([
        'voted',
        'no-vote',
        'no-vote',
        'no-vote',
        'dead',
        'not-yet',
        'not-yet',
      ])
      expect(w.find('[data-testid="vote-count"]').text()).toMatch(/1\s*\/\s*3/)
    }
  })

  it('the host has no second, different count next to the reveal button', () => {
    const w = mountAs('p1', true)
    expect(w.find('[data-testid="sheriff-reveal-result"]').exists()).toBe(true)
    expect(w.find('.vote-progress-label').exists()).toBe(false)
    expect(w.findAll('[data-testid="vote-count"]')).toHaveLength(1)
  })

  it('outside the vote there is no status', () => {
    const w = mountAs('p6', false, { subPhase: 'SPEECH', votedPlayerIds: null, voterIds: null })
    expect(w.find('[data-testid="vote-status-grid"]').exists()).toBe(false)
  })
})

describe('Day vote — the same status, PK candidates do not vote', () => {
  let pinia: ReturnType<typeof createPinia>
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/', component: { template: '<div></div>' } }],
  })
  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
  })

  const voting = (over: Partial<VotingState>): VotingState => ({
    dayNumber: 2,
    subPhase: 'VOTING',
    phaseStarted: 0,
    phaseDeadline: 0,
    canVote: true,
    votedPlayerIds: ['p1'],
    votesSubmitted: 1,
    tallyRevealed: false,
    tally: [],
    ...over,
  })
  const mountAs = (myUserId: string, votingPhase: VotingState) =>
    mount(VotingPhase, {
      global: { plugins: [pinia, router] },
      props: { gameId: 1, votingPhase, players, myUserId, isHost: false },
    })

  it('round 1: everyone alive may vote; the dead player sees the same seats', () => {
    const v = voting({ voterIds: ['p1', 'p2', 'p3', 'p4', 'p6', 'p7'], totalVoters: 6 })
    for (const me of ['p6', 'p5']) {
      const w = mountAs(me, v)
      expect([1, 2, 4, 5, 6].map((s) => statusOf(w, s))).toEqual([
        'voted',
        'not-yet',
        'not-yet',
        'dead',
        'not-yet',
      ])
      expect(w.find('[data-testid="vote-count"]').text()).toMatch(/1\s*\/\s*6/)
    }
  })

  it('re-vote: the PK candidates are grey', () => {
    const w = mountAs(
      'p6',
      voting({
        subPhase: 'RE_VOTING',
        pkCandidates: ['p2', 'p3'],
        voterIds: ['p1', 'p4', 'p6', 'p7'],
        totalVoters: 4,
      }),
    )
    expect([2, 3, 4].map((s) => statusOf(w, s))).toEqual(['no-vote', 'no-vote', 'not-yet'])
  })
})
