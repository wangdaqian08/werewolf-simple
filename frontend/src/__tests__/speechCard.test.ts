/**
 * SpeechCard: the one card of the sheriff campaign, the day discussion and the PK speeches.
 * It draws the state and reports taps; these tests pin what each person sees in each state.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import SpeechCard from '@/components/SpeechCard.vue'
import { gameService } from '@/services/gameService'
import { walletService } from '@/services/walletService'
import { useGameStore } from '@/stores/gameStore'
import type {
  GameState,
  SpeechState,
  SpeechStatus,
  TimerState,
  VipLock,
  VoteInsight,
} from '@/types'

vi.mock('@/services/gameService', () => ({
  gameService: { unlockVoteInsight: vi.fn(), getState: vi.fn() },
}))
vi.mock('@/services/walletService', () => ({ walletService: { getWallet: vi.fn() } }))

const tid = (id: string) => `[data-testid="${id}"]`

// Seats 6 → 7 → 8 → 1; 8 is out. Seat 7 (u7) is speaking; the host is u1.
function speech(status: SpeechStatus = 'WAITING', currentIdx = 1): SpeechState {
  return {
    stage: 'DAY',
    status,
    currentIdx,
    currentSpeakerId: 'u7',
    order: [
      { userId: 'u6', seatIndex: 6, nickname: 'Tom', out: false },
      { userId: 'u7', seatIndex: 7, nickname: 'May', out: false },
      { userId: 'u8', seatIndex: 8, nickname: 'Wang', out: true },
      { userId: 'u1', seatIndex: 1, nickname: 'Ming', out: false },
    ],
  }
}
const IDLE: TimerState = { remainingMs: 0, durationMs: 0, running: false }
const RUNNING: TimerState = { remainingMs: 52_000, durationMs: 75_000, running: true }
const PAUSED: TimerState = { remainingMs: 31_000, durationMs: 75_000, running: false, paused: true }

type Viewer = 'host' | 'speaker' | 'other'
function card(viewer: Viewer, timer: TimerState = IDLE, s: SpeechState = speech()) {
  return mount(SpeechCard, {
    props: {
      speech: s,
      timer,
      presets: [75, 180],
      myUserId: viewer === 'speaker' ? 'u7' : viewer === 'host' ? 'u1' : 'u6',
      isHost: viewer === 'host',
    },
  })
}
const buttons = (w: ReturnType<typeof card>) =>
  w.findAll('button').map((b) => b.attributes('data-testid'))

beforeEach(() => {
  vi.useFakeTimers()
  setActivePinia(createPinia())
})
afterEach(() => vi.useRealTimers())

describe('SpeechCard — who sees which buttons', () => {
  it('waiting: the speaker and the host can start with a backend preset; others only wait', () => {
    for (const viewer of ['host', 'speaker'] as const) {
      const w = card(viewer)
      expect(buttons(w)).toEqual(['speech-start-75', 'speech-start-180'])
      expect(w.find(tid('speech-start-75')).text()).toContain('1:15')
      expect(w.find(tid('speech-start-180')).text()).toContain('3:00')
    }
    const other = card('other')
    expect(buttons(other)).toEqual([])
    expect(other.find(tid('speech-wait-start')).exists()).toBe(true)
    expect(other.find(tid('speech-card')).attributes('data-status')).toBe('WAITING')
  })

  it('running: the speaker can only pause; the host can pause or force-end; others have nothing', () => {
    expect(buttons(card('speaker', RUNNING))).toEqual(['speech-pause'])
    expect(buttons(card('host', RUNNING))).toEqual(['speech-pause', 'speech-end'])
    expect(buttons(card('other', RUNNING))).toEqual([])
  })

  it('paused: resume replaces pause; force-end stays host-only', () => {
    expect(buttons(card('speaker', PAUSED))).toEqual(['speech-resume'])
    expect(buttons(card('host', PAUSED))).toEqual(['speech-resume', 'speech-end'])
    expect(card('other', PAUSED).find(tid('speech-paused')).exists()).toBe(true)
  })

  it('reports each tap and never acts on its own', async () => {
    const waiting = card('speaker')
    await waiting.find(tid('speech-start-180')).trigger('click')
    expect(waiting.emitted('start')).toEqual([[180]])

    const running = card('speaker', RUNNING)
    await running.find(tid('speech-pause')).trigger('click')
    expect(running.emitted('pause')).toHaveLength(1)

    const paused = card('host', PAUSED)
    await paused.find(tid('speech-resume')).trigger('click')
    expect(paused.emitted('resume')).toHaveLength(1)
  })

  it('status follows the timer, which arrives before any state refetch', async () => {
    const w = card('other', IDLE, speech('WAITING'))
    await w.setProps({ timer: RUNNING })
    expect(w.find(tid('speech-card')).attributes('data-status')).toBe('RUNNING')
    await w.setProps({ timer: PAUSED })
    expect(w.find(tid('speech-card')).attributes('data-status')).toBe('PAUSED')
  })
})

describe('SpeechCard — force-end needs a second tap', () => {
  it('the first tap only asks; the second one ends', async () => {
    const w = card('host', RUNNING)
    await w.find(tid('speech-end')).trigger('click')
    expect(w.emitted('end')).toBeUndefined()
    expect(w.find(tid('speech-end')).exists()).toBe(false)

    await vi.advanceTimersByTimeAsync(500)
    await w.find(tid('speech-end-confirm')).trigger('click')
    expect(w.emitted('end')).toHaveLength(1)
  })

  it('a double tap is one tap: it does not end the speech', async () => {
    const w = card('host', RUNNING)
    await w.find(tid('speech-end')).trigger('click')
    await w.find(tid('speech-end-confirm')).trigger('click')
    expect(w.emitted('end')).toBeUndefined()
  })

  it('the question goes away by itself after 3 seconds', async () => {
    const w = card('host', RUNNING)
    await w.find(tid('speech-end')).trigger('click')
    await vi.advanceTimersByTimeAsync(3_100)
    expect(w.find(tid('speech-end-confirm')).exists()).toBe(false)
    expect(w.find(tid('speech-end')).exists()).toBe(true)
    expect(w.emitted('end')).toBeUndefined()
  })
})

describe('SpeechCard — the order strip', () => {
  it('marks finished, current, out and pending seats, and the viewer own seat', () => {
    const w = card('other', RUNNING)
    const state = (seat: number) =>
      w.find(tid(`speech-order-seat-${seat}`)).attributes('data-state')
    expect([6, 7, 8, 1].map(state)).toEqual(['done', 'current', 'out', 'pending'])
    expect(w.find(tid('speech-order-seat-6')).classes()).toContain('speech-n-me')
    expect(w.find(tid('speech-order-seat-7')).classes()).not.toContain('speech-n-me')
    expect(w.find(tid('speech-current-speaker')).attributes('data-seat')).toBe('7')
  })

  it('done: every seat is finished and no countdown is left', () => {
    const w = card('host', IDLE, speech('DONE', 4))
    expect(w.find(tid('speech-done')).exists()).toBe(true)
    expect(w.find(tid('phase-countdown')).exists()).toBe(false)
    expect(buttons(w)).toEqual([])
    expect(w.find(tid('speech-order-seat-1')).attributes('data-state')).toBe('done')
    expect(w.find(tid('speech-order-seat-8')).attributes('data-state')).toBe('out')
  })

  it('tells who just finished when the turn passes on', async () => {
    const w = card('other', RUNNING)
    await w.setProps({ timer: IDLE, speech: { ...speech('WAITING', 3), currentSpeakerId: 'u1' } })
    expect(w.find('.speech-tag-red').text()).toContain('7')
  })
})

describe('SpeechCard — countdown', () => {
  const digits = (w: ReturnType<typeof card>) =>
    w.findAll('.speech-dg').map((d) => d.findAll('span').slice(-1)[0]?.text())

  it('counts down locally from the server snapshot and turns urgent in the last 10 seconds', async () => {
    const w = card('other', { remainingMs: 12_000, durationMs: 75_000, running: true })
    expect(w.find(tid('phase-countdown')).attributes('data-remaining-ms')).toBe('12000')
    expect(w.find(tid('speech-card')).classes()).not.toContain('speech-urgent')

    await vi.advanceTimersByTimeAsync(3_000)
    expect(digits(w)).toEqual(['0', '0', '9'])
    expect(w.find(tid('speech-card')).classes()).toContain('speech-urgent')
  })

  it('a paused countdown shows what is left and does not move', async () => {
    const w = card('other', PAUSED)
    await vi.advanceTimersByTimeAsync(5_000)
    expect(digits(w)).toEqual(['0', '3', '1'])
    expect(w.find(tid('speech-card')).classes()).not.toContain('speech-urgent')
  })

  it('only the digits that changed roll', async () => {
    const w = card('other', { remainingMs: 52_000, durationMs: 75_000, running: true })
    await vi.advanceTimersByTimeAsync(1_000)
    const rolled = w.findAll('.speech-dg').map((d) => d.find('.speech-dg-in').exists())
    expect(rolled).toEqual([false, false, true]) // 0:52 → 0:51
  })

  it('digits that change together roll right to left, 90 ms apart', async () => {
    const w = card('other', { remainingMs: 61_000, durationMs: 75_000, running: true })
    await vi.advanceTimersByTimeAsync(1_200) // 1:01 → 1:00
    await vi.advanceTimersByTimeAsync(1_000) // 1:00 → 0:59: all three change
    expect(digits(w)).toEqual(['0', '5', '9'])
    const delays = w
      .findAll('.speech-dg')
      .map((d) => (d.element as HTMLElement).style.getPropertyValue('--d'))
    expect(delays).toEqual(['180ms', '90ms', '0ms'])
  })
})

describe('SpeechCard — choosing the day order', () => {
  const choosing: SpeechState = {
    stage: 'DAY',
    status: 'CHOOSING',
    order: [],
    currentIdx: 0,
    chooserUserId: 'u3',
  }
  const mountChoosing = (props: Record<string, unknown>) =>
    mount(SpeechCard, {
      props: {
        speech: choosing,
        timer: IDLE,
        myUserId: 'u3',
        isHost: false,
        slots: 5,
        lastSeat: 3,
        ...props,
      },
    })

  it('the chooser first sees what to do next, an empty first slot, grey dots and the sheriff last', () => {
    const w = mountChoosing({ canChoose: true, hint: '選 警左 或 警右' })
    expect(w.find(tid('speech-order-hint')).text()).toBe('選 警左 或 警右')
    const skeleton = w.find(tid('speech-order-skeleton'))
    expect(skeleton.find('.speech-slot').text()).toBe('?')
    expect(skeleton.findAll('.speech-ghost')).toHaveLength(3) // 5 speakers: the pick, 3 others, the sheriff
    expect(skeleton.findAll('.speech-n').slice(-1)[0]?.text()).toBe('3')
    // Two steps when the two orders are offered at once: pick a side, confirm.
    expect(w.findAll('.speech-steps i').map((i) => i.classes().join(''))).toEqual(['on', ''])
  })

  it('when a seat must be tapped first there are three steps, lit one after the other', () => {
    const steps = (props: Record<string, unknown>) =>
      mountChoosing({ canChoose: true, needTap: true, ...props })
        .findAll('.speech-steps i')
        .map((i) => i.classes().join(''))
    expect(steps({})).toEqual(['on', '', ''])
    expect(steps({ tapped: true })).toEqual(['ok', 'on', ''])
    expect(steps({ tapped: true, preview: [6, 7, 1, 2, 3] })).toEqual(['ok', 'ok', 'on'])
  })

  it('once an order is picked the preview shows it and the confirm step lights up', () => {
    const w = mountChoosing({ canChoose: true, preview: [6, 7, 1, 2, 3] })
    expect(
      w
        .find(tid('speech-order-preview'))
        .findAll('.speech-n')
        .map((n) => n.text()),
    ).toEqual(['6', '7', '1', '2', '3'])
    expect(w.find(tid('speech-order-skeleton')).exists()).toBe(false)
    expect(w.findAll('.speech-steps i').map((i) => i.classes().join(''))).toEqual(['ok', 'on'])
  })

  it('everyone else just waits for the sheriff, or for the host when there is none', () => {
    expect(mountChoosing({ myUserId: 'u5' }).find(tid('speech-wait-chooser')).text()).toContain('3')
    const noSheriff = mountChoosing({ myUserId: 'u5', lastSeat: null })
    expect(noSheriff.find(tid('speech-wait-chooser')).exists()).toBe(true)
    expect(noSheriff.find('.speech-steps').exists()).toBe(false)
  })
})

describe('SpeechCard — the buttons hold still until the server answers', () => {
  it('a second tap on start is not sent', async () => {
    const w = card('host')
    await w.find(tid('speech-start-75')).trigger('click')
    await w.find(tid('speech-start-180')).trigger('click')
    expect(w.emitted('start')).toEqual([[75]])
    // No answer came (the action was rejected): the buttons come back by themselves.
    await vi.advanceTimersByTimeAsync(2_100)
    expect(w.find(tid('speech-start-75')).attributes('disabled')).toBeUndefined()
  })

  it('the clock stopped but the next speaker is not here yet: start waits for the new state', async () => {
    const w = card('host', RUNNING)
    const seat = w.find(tid('speech-current-speaker')).attributes('data-seat')
    await w.setProps({ timer: IDLE })
    // Still the old speaker's turn on screen, not "next: <the one who just finished>".
    expect(w.find(tid('speech-start-75')).exists()).toBe(false)
    expect(w.find(tid('speech-wait-start')).exists()).toBe(false)
    expect(w.find(tid('speech-current-speaker')).attributes('data-seat')).toBe(seat)
    await w.setProps({ speech: speech('WAITING', 3) })
    expect(w.find(tid('speech-start-75')).attributes('disabled')).toBeUndefined()
  })

  it('the clock stop and the next speaker arrive in one update: start is free at once', async () => {
    const w = card('host', RUNNING)
    await w.setProps({ speech: speech('WAITING', 3), timer: IDLE })
    expect(w.find(tid('speech-start-75')).attributes('disabled')).toBeUndefined()
  })

  it('a start shows the preset at once, with no roll from 0:00', async () => {
    const w = card('host')
    await w.setProps({ timer: { remainingMs: 75_000, durationMs: 75_000, running: true } })
    expect(w.find(tid('phase-countdown')).text().replace(/\s/g, '')).toBe('1:15')
    expect(w.find('.speech-dg-out').exists()).toBe(false)
  })
})

// ── The VIP length: 3:00 only for a speaker who bought 本局VIP ─────────────────

describe('SpeechCard — the VIP lock', () => {
  const LOCK: VipLock = { seconds: [180], price: 150 }
  const UNLOCKED: VoteInsight = {
    available: true,
    unlocked: true,
    price: 150,
    rounds: 0,
    votes: null,
    allies: null,
    threats: null,
  }

  /** A signed-in player whose wallet on the server holds [balance], in game 7. */
  function signIn(balance = 500) {
    const exp = Math.floor(Date.now() / 1000) + 3600
    localStorage.setItem('jwt', `${btoa('{}')}.${btoa(JSON.stringify({ exp }))}.sig`)
    localStorage.setItem('userId', 'google:u7')
    setActivePinia(createPinia())
    vi.mocked(walletService.getWallet).mockResolvedValue({ balance, recent: [] })
    useGameStore().setState({
      gameId: 7,
      speech: speech(),
      timer: IDLE,
      timerPresetsSeconds: [75],
    } as unknown as GameState)
  }

  function vipCard(
    viewer: Viewer,
    presets: number[],
    vipLock: VipLock | null,
    s: SpeechState = speech(),
  ) {
    return mount(SpeechCard, {
      props: {
        speech: s,
        timer: IDLE,
        presets,
        vipLock,
        myUserId: viewer === 'speaker' ? 'u7' : viewer === 'host' ? 'u1' : 'u6',
        isHost: viewer === 'host',
      },
      global: { stubs: { BuyCreditsSheet: true } },
    })
  }
  const shortOfCoins = { response: { data: { code: 'INSUFFICIENT_CREDITS' } } }

  beforeEach(() => {
    vi.mocked(gameService.unlockVoteInsight).mockReset()
    vi.mocked(gameService.getState).mockReset()
    vi.mocked(gameService.getState).mockResolvedValue({
      gameId: 7,
      speech: speech(),
      timer: IDLE,
      timerPresetsSeconds: [75, 180],
      timerVipLock: null,
    } as unknown as GameState)
    signIn()
  })

  it('a class from the parent reaches the card: it keeps one root with the buy sheet inside', () => {
    const w = mount(SpeechCard, {
      props: {
        speech: speech(),
        timer: IDLE,
        presets: [75],
        vipLock: LOCK,
        myUserId: 'u7',
        isHost: false,
      },
      attrs: { class: 'sheriff-speech' },
    })
    expect(w.get(tid('speech-card')).classes()).toContain('sheriff-speech')
  })

  it('VIP lock - drawn only from what the backend sent', () => {
    const locked = vipCard('speaker', [75], LOCK)
    expect(buttons(locked)).toEqual(['speech-start-75', 'speech-vip-lock'])
    expect(locked.find(tid('speech-vip-lock')).text()).toContain('VIP')
    expect(locked.find(tid('speech-vip-lock')).text()).toContain('3:00')
    expect(buttons(vipCard('host', [75], null))).toEqual(['speech-start-75'])
    expect(buttons(vipCard('speaker', [75, 180], null))).toEqual([
      'speech-start-75',
      'speech-start-180',
    ])
    expect(buttons(vipCard('other', [75], null))).toEqual([])
    // Running: the lock is gone with the start buttons.
    const running = mount(SpeechCard, {
      props: {
        speech: speech(),
        timer: RUNNING,
        presets: [75],
        vipLock: LOCK,
        myUserId: 'u7',
        isHost: false,
      },
    })
    expect(running.find(tid('speech-vip-lock')).exists()).toBe(false)
  })

  it('VIP lock - one tap asks with the price and the two benefits, the second pays', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    const w = vipCard('speaker', [75], LOCK)
    expect(w.find(tid('speech-vip-gives')).exists()).toBe(false)

    await w.find(tid('speech-vip-lock')).trigger('click')
    expect(gameService.unlockVoteInsight).not.toHaveBeenCalled()
    expect(w.find(tid('speech-vip-lock')).text()).toBe('確認花費 150◈？')
    expect(w.find(tid('speech-vip-gives')).text()).toBe('本局VIP：對局傾向 ＋ 超長發言時長')

    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()
    expect(gameService.unlockVoteInsight).toHaveBeenCalledTimes(1)
    expect(gameService.unlockVoteInsight).toHaveBeenCalledWith(7)
  })

  it('VIP lock - bought while waiting: the state is read again, 3:00 is offered, nothing starts', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()

    expect(gameService.getState).toHaveBeenCalledWith('7')
    expect(useGameStore().state?.timerPresetsSeconds).toEqual([75, 180])
    // GameView hands the new state down.
    await w.setProps({ presets: [75, 180], vipLock: null })
    expect(buttons(w)).toEqual(['speech-start-75', 'speech-start-180'])
    expect(w.find(tid('speech-vip-now')).text()).toBe('✓ 你是本局VIP')
    expect(w.emitted('start')).toBeUndefined()
  })

  it('VIP lock - bought while waiting: a line tells me the host must reload the page to start the long speech for me', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    const w = vipCard('speaker', [75], LOCK)
    expect(w.find(tid('speech-vip-host-reload')).exists()).toBe(false)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()
    await w.setProps({ presets: [75, 180], vipLock: null })

    expect(w.find(tid('speech-vip-host-reload')).text()).toBe(
      '房主要刷新頁面，才能替你開始超長發言。',
    )
    // The turn passes: the line goes with it.
    await w.setProps({ speech: speech('WAITING', 2) })
    expect(w.find(tid('speech-vip-host-reload')).exists()).toBe(false)
  })

  it('VIP lock - paid but the state read fails: the lock stays, no VIP tag beside it, a tap again reads again', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    vi.mocked(gameService.getState).mockRejectedValueOnce(new Error('network'))
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()

    // The backend still sends the lock (GameView got no new state): only the lock shows.
    expect(w.find(tid('speech-vip-lock')).exists()).toBe(true)
    expect(w.find(tid('speech-vip-now')).exists()).toBe(false)
    // Two taps again: the unlock is free the second time (one payment per game) and the state is read again.
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()
    expect(gameService.getState).toHaveBeenCalledTimes(2)
  })

  it('VIP lock - too few coins: says how many are missing, 去充值 opens the buy sheet, still locked', async () => {
    signIn(110)
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue(shortOfCoins)
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()

    expect(w.find(tid('speech-vip-error')).text()).toContain('金幣不足，還差 ◈40')
    expect(w.find(tid('speech-vip-lock')).text()).toContain('VIP')
    expect(gameService.getState).not.toHaveBeenCalled()
    await w.find(tid('speech-vip-topup')).trigger('click')
    const sheet = w.findComponent({ name: 'BuyCreditsSheet' })
    expect(sheet.exists()).toBe(true)
    expect(sheet.props()).toMatchObject({ need: 150, inGame: true })
  })

  it('VIP lock - another refusal: a message and no 去充值', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue(new Error('network'))
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()

    expect(w.find(tid('speech-vip-error')).text()).toBe('解鎖失敗，請再試一次')
    expect(w.find(tid('speech-vip-topup')).exists()).toBe(false)
  })

  it('VIP lock - a slow purchase: the lock is off, 1:15 still starts', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockReturnValue(new Promise(() => {}))
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')

    expect(w.find(tid('speech-vip-lock')).attributes('disabled')).toBeDefined()
    await w.find(tid('speech-start-75')).trigger('click')
    expect(w.emitted('start')).toEqual([[75]])
  })

  it('VIP lock - a tap while paying sends nothing more', async () => {
    let pay: (v: typeof UNLOCKED) => void = () => {}
    vi.mocked(gameService.unlockVoteInsight).mockReturnValue(new Promise((r) => (pay = r)))
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    pay(UNLOCKED)
    await flushPromises()
    expect(gameService.unlockVoteInsight).toHaveBeenCalledTimes(1)
  })

  it('VIP lock - the turn passes while I confirm: the question and the error go', async () => {
    signIn(110)
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue(shortOfCoins)
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    await flushPromises()
    await w.find(tid('speech-vip-topup')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click') // asking again
    expect(w.find(tid('speech-vip-gives')).exists()).toBe(true)

    // The turn passes to seat 1; I am not the speaker, the backend sends no lock.
    await w.setProps({
      speech: { ...speech(), currentIdx: 3, currentSpeakerId: 'u1' },
      vipLock: null,
    })
    expect(w.find(tid('speech-vip-gives')).exists()).toBe(false)
    expect(w.find(tid('speech-vip-error')).exists()).toBe(false)
    expect(w.find(tid('speech-vip-lock')).exists()).toBe(false)
    expect(w.findComponent({ name: 'BuyCreditsSheet' }).exists()).toBe(true) // still usable

    // My turn comes back later, still not a VIP: it asks from the start again.
    await w.setProps({ speech: speech(), vipLock: LOCK })
    expect(w.find(tid('speech-vip-lock')).text()).toContain('VIP')
  })

  it('VIP lock - the card going away while paying throws nothing', async () => {
    let pay: (v: typeof UNLOCKED) => void = () => {}
    vi.mocked(gameService.unlockVoteInsight).mockReturnValue(new Promise((r) => (pay = r)))
    const w = vipCard('speaker', [75], LOCK)
    await w.find(tid('speech-vip-lock')).trigger('click')
    await w.find(tid('speech-vip-lock')).trigger('click')
    w.unmount()
    pay(UNLOCKED)
    await flushPromises()
    expect(gameService.getState).toHaveBeenCalledWith('7') // the purchase stands; the state follows it
  })
})
