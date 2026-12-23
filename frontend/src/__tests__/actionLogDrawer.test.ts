/**
 * Unit tests for ActionLogDrawer.vue
 *
 * Covers:
 * - SELF_DESTRUCT log entry is rendered as "X號 · nickname 自爆"
 * - The 💥 自爆 section appears with tag-red styling
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ActionLogDrawer from '@/components/ActionLogDrawer.vue'
import { gameService } from '@/services/gameService'
import type { ActionLogEntry } from '@/types'

vi.mock('@/services/gameService', () => ({
  gameService: {
    getActionLog: vi.fn(),
  },
}))

function makeEntry(
  eventType: ActionLogEntry['eventType'],
  payload: Record<string, unknown>,
): ActionLogEntry {
  return {
    id: 1,
    eventType,
    message: JSON.stringify(payload),
    targetUserId: null,
    createdAt: '2026-01-01T00:00:00Z',
  }
}

describe('ActionLogDrawer — SELF_DESTRUCT entry', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('renders a SELF_DESTRUCT entry as "X號 · nickname 自爆"', async () => {
    vi.mocked(gameService.getActionLog).mockResolvedValue([
      makeEntry('SELF_DESTRUCT', {
        dayNumber: 2,
        userId: 'u-wolf',
        nickname: 'Eric',
        seatIndex: 5,
      }),
    ])

    // Mount closed first so the watch fires when we set open=true
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })

    await wrapper.setProps({ open: true })

    // Wait for the async fetch to resolve
    await new Promise((r) => setTimeout(r, 0))
    await wrapper.vm.$nextTick()

    // The section title should appear
    expect(document.body.textContent).toContain('💥 自爆')

    // Seat badge
    expect(document.body.textContent).toContain('5號')

    // Nickname
    expect(document.body.textContent).toContain('Eric')

    // Tag label
    expect(document.body.textContent).toContain('自爆')

    wrapper.unmount()
  })

  it('does not render the 💥 自爆 section when there are no self-destruct entries', async () => {
    vi.mocked(gameService.getActionLog).mockResolvedValue([
      makeEntry('NIGHT_DEATH', {
        dayNumber: 2,
        userId: 'u1',
        nickname: 'Alice',
        seatIndex: 1,
      }),
    ])

    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })

    await wrapper.setProps({ open: true })
    await new Promise((r) => setTimeout(r, 0))
    await wrapper.vm.$nextTick()

    expect(document.body.textContent).not.toContain('💥 自爆')

    wrapper.unmount()
  })
})

describe('ActionLogDrawer — 白狼王 take', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('shows the player the White Wolf King took', async () => {
    vi.mocked(gameService.getActionLog).mockResolvedValue([
      makeEntry('SELF_DESTRUCT', {
        dayNumber: 2,
        userId: 'u-king',
        nickname: 'King',
        seatIndex: 5,
        takenUserId: 'u-eve',
        takenNickname: 'Eve',
        takenSeatIndex: 7,
      }),
    ])
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })
    await wrapper.setProps({ open: true })
    await new Promise((r) => setTimeout(r, 0))
    await wrapper.vm.$nextTick()

    expect(document.body.textContent).toContain('帶走')
    expect(document.body.textContent).toContain('7號')
    expect(document.body.textContent).toContain('Eve')
    wrapper.unmount()
  })
})

describe('ActionLogDrawer — shots (hunter / 黑狼王)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  const shot = (shooterSeat: number, shooter: string, targetSeat: number, target: string) =>
    makeEntry('HUNTER_SHOT', {
      dayNumber: 2,
      hunterUserId: `u-${shooter}`,
      hunterNickname: shooter,
      hunterSeatIndex: shooterSeat,
      targetUserId: `u-${target}`,
      targetNickname: target,
      targetSeatIndex: targetSeat,
    })

  it('a chain renders both shots of the day, without naming the shooter role', async () => {
    vi.mocked(gameService.getActionLog).mockResolvedValue([
      shot(2, 'King', 1, 'Hank'),
      shot(1, 'Hank', 4, 'Dora'),
    ])
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })
    await wrapper.setProps({ open: true })
    await new Promise((r) => setTimeout(r, 0))
    await wrapper.vm.$nextTick()

    // Spans render without spaces in happy-dom; compare with whitespace stripped.
    const rows = [...document.body.querySelectorAll('[data-testid="log-shot-row"]')].map((el) =>
      el.textContent?.replace(/\s+/g, ''),
    )
    expect(rows).toEqual(['2號King→擊中1號Hank', '1號Hank→擊中4號Dora'])
    expect(document.body.textContent).toContain('🔫 開槍')
    expect(document.body.textContent).not.toContain('獵人')
    wrapper.unmount()
  })

  it('locks page scroll only while open', async () => {
    vi.mocked(gameService.getActionLog).mockResolvedValue([])
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })
    expect(document.body.style.position).toBe('')
    await wrapper.setProps({ open: true })
    expect(document.body.style.position).toBe('fixed')
    await wrapper.setProps({ open: false })
    expect(document.body.style.position).toBe('')
    wrapper.unmount()
  })
})

describe('ActionLogDrawer — KNIGHT_DUEL entry', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('KNIGHT_DUEL event renders', async () => {
    vi.mocked(gameService.getActionLog).mockResolvedValue([
      makeEntry('KNIGHT_DUEL', {
        dayNumber: 2,
        knightUserId: 'u-k',
        knightNickname: 'Kay',
        knightSeatIndex: 4,
        targetUserId: 'u-t',
        targetNickname: 'Tom',
        targetSeatIndex: 6,
        targetIsWolf: true,
      }),
    ])
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })
    await wrapper.setProps({ open: true })
    await new Promise((r) => setTimeout(r, 0))
    await wrapper.vm.$nextTick()

    const section = document.body.querySelector('[data-testid="log-knight-duel"]')
    expect(section?.textContent).toContain('騎士決鬥')
    expect(section?.textContent).toContain('4號')
    expect(section?.textContent).toContain('Kay')
    expect(section?.textContent).toContain('6號')
    expect(section?.textContent).toContain('Tom')
    expect(section?.textContent).toContain('是狼人，出局')
    wrapper.unmount()
  })
})

describe('ActionLogDrawer — CHARM_DEATH entry (day 殉情)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('shows the 狼美人 going out and the player it took along', async () => {
    vi.mocked(gameService.getActionLog).mockResolvedValue([
      makeEntry('CHARM_DEATH', {
        dayNumber: 2,
        wolfBeautyUserId: 'u-b',
        beautyNickname: 'Bella',
        beautySeatIndex: 3,
        victimUserId: 'u-v',
        victimNickname: 'Vic',
        victimSeatIndex: 8,
      }),
    ])
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })
    await wrapper.setProps({ open: true })
    await new Promise((r) => setTimeout(r, 0))
    await wrapper.vm.$nextTick()

    const row = document.body.querySelector('[data-testid="log-charm-death"]')
    expect(row?.textContent).toContain('3號 · Bella（狼美人）出局，8號 · Vic殉情出局')
    wrapper.unmount()
  })
})

describe('ActionLogDrawer — every vote round of a day', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  const p = (seat: number, name: string) => ({
    userId: `u${seat}`,
    nickname: name,
    seatIndex: seat,
  })
  const row = (seat: number, name: string, voters: number[]) => ({
    ...p(seat, name),
    votes: voters.length,
    voters: voters.map((s) => p(s, `v${s}`)),
  })
  const sheriff = (winner: number | null, tally: unknown[], revote = false) =>
    makeEntry('SHERIFF_RESULT', {
      dayNumber: 1,
      winnerUserId: winner ? `u${winner}` : null,
      winnerNickname: winner ? 'Ming' : null,
      winnerSeatIndex: winner,
      tally,
      abstainCount: 0,
      abstainVoters: [],
      ...(revote ? { revote: true } : {}),
    })
  const exile = (out: number | null, tally: unknown[], revote = false) =>
    makeEntry('VOTE_RESULT', {
      dayNumber: 1,
      eliminatedUserId: out ? `u${out}` : null,
      eliminatedNickname: out ? 'Hua' : null,
      eliminatedSeatIndex: out,
      tally,
      abstainCount: 0,
      abstainVoters: [],
      ...(revote ? { revote: true } : {}),
    })

  async function openWith(entries: ActionLogEntry[]) {
    vi.mocked(gameService.getActionLog).mockResolvedValue(entries)
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })
    await wrapper.setProps({ open: true })
    await flushPromises()
    return wrapper
  }
  const texts = (id: string) =>
    Array.from(document.body.querySelectorAll(`[data-testid="${id}"]`)).map((e) =>
      (e.textContent ?? '').replace(/\s+/g, ' ').trim(),
    )

  it('shows the loading text until the log arrives', async () => {
    let answer: (v: ActionLogEntry[]) => void = () => {}
    vi.mocked(gameService.getActionLog).mockReturnValue(new Promise((r) => (answer = r)))
    const wrapper = mount(ActionLogDrawer, {
      props: { gameId: 42, open: false },
      attachTo: document.body,
    })
    await wrapper.setProps({ open: true })
    expect(document.body.textContent).toContain('加載中')
    answer([])
    await flushPromises()
    expect(document.body.textContent).not.toContain('加載中')
    wrapper.unmount()
  })

  it('a tied sheriff election shows both rounds, each labelled, round 1 as a tie', async () => {
    const wrapper = await openWith([
      sheriff(null, [row(5, 'Ming', [2, 4]), row(8, 'Hua', [3, 6])], true),
      sheriff(5, [row(5, 'Ming', [2, 4, 6]), row(8, 'Hua', [3])]),
    ])
    const rounds = texts('log-sheriff-round')
    expect(rounds).toHaveLength(2)
    expect(rounds[0]).toContain('第1輪')
    expect(rounds[0]).toContain('平票，進入第二輪')
    expect(rounds[0]).toContain('2號、4號')
    expect(rounds[1]).toContain('第2輪')
    expect(rounds[1]).toContain('Ming')
    expect(rounds[1]).toContain('2號、4號、6號')
    wrapper.unmount()
  })

  it('a tied exile day shows both vote rounds, each labelled', async () => {
    const wrapper = await openWith([
      exile(null, [row(3, 'Wang', [1, 2]), row(7, 'Hua', [4, 5])], true),
      exile(7, [row(7, 'Hua', [1, 4, 5])]),
    ])
    const rounds = texts('log-vote-round')
    expect(rounds).toHaveLength(2)
    expect(rounds[0]).toContain('第1輪')
    expect(rounds[0]).toContain('平票，進入第二輪')
    expect(rounds[0]).toContain('1號、2號')
    expect(rounds[1]).toContain('第2輪')
    expect(rounds[1]).toContain('Hua')
    wrapper.unmount()
  })

  it('a day with one vote round has no round label', async () => {
    const wrapper = await openWith([
      sheriff(5, [row(5, 'Ming', [2])]),
      exile(null, [row(3, 'Wang', [1]), row(7, 'Hua', [2])]),
    ])
    expect(texts('log-sheriff-round')).toHaveLength(1)
    expect(texts('log-vote-round')).toHaveLength(1)
    expect(texts('log-round-label')).toHaveLength(0)
    expect(document.body.textContent).toContain('無人出局')
    wrapper.unmount()
  })
})
