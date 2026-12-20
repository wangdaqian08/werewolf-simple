/**
 * PlayerNotesSheet.vue: private notes per player per day, and the paid 本局VIP block (對局傾向).
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import PlayerNotesSheet from '@/components/PlayerNotesSheet.vue'
import { gameService } from '@/services/gameService'
import { walletService } from '@/services/walletService'
import { useUserStore } from '@/stores/userStore'
import { useGameStore } from '@/stores/gameStore'
import zh from '@/i18n/locales/zh'
import type { GamePlayer, GameState, VoteInsight } from '@/types'

vi.mock('@/services/gameService', () => ({
  gameService: {
    getNotes: vi.fn(),
    saveNote: vi.fn(),
    getVoteInsight: vi.fn(),
    unlockVoteInsight: vi.fn(),
    getState: vi.fn(),
  },
}))
vi.mock('@/services/walletService', () => ({ walletService: { getWallet: vi.fn() } }))

const players = [
  { userId: 'me', nickname: 'Me', seatIndex: 1, isAlive: true },
  { userId: 'u3', nickname: 'Wang', seatIndex: 3, isAlive: true },
  { userId: 'u8', nickname: 'Hu', seatIndex: 8, isAlive: true },
] as GamePlayer[]

const LOCKED: VoteInsight = {
  available: true,
  unlocked: false,
  price: 150,
  rounds: 2,
  votes: null,
  allies: null,
  threats: null,
}
// u3: voted me in the sheriff election (support), voted u8 on day 1, abstained on day 2.
const UNLOCKED: VoteInsight = {
  available: true,
  unlocked: true,
  price: 150,
  rounds: 3,
  votes: {
    u3: [
      { context: 'SHERIFF_ELECTION', dayNumber: 1, targetUserId: 'me', votedMe: true },
      { context: 'ELIMINATION', dayNumber: 1, targetUserId: 'u8', votedMe: false },
      { context: 'ELIMINATION', dayNumber: 2, targetUserId: null, votedMe: false },
    ],
    u8: [{ context: 'ELIMINATION', dayNumber: 1, targetUserId: 'me', votedMe: true }],
  },
  allies: { u3: [{ userId: 'u8', rounds: 2 }] },
  threats: [{ userId: 'u8', count: 1 }],
}

async function open(targetUserId: string | null, dayNumber = 2) {
  const wrapper = mount(PlayerNotesSheet, {
    props: { gameId: 7, open: false, targetUserId, players, dayNumber },
    global: {
      plugins: [createI18n({ legacy: false, locale: 'zh', messages: { zh } })],
      stubs: { Teleport: true, Transition: false, BuyCreditsSheet: true },
    },
  })
  await flushPromises()
  await wrapper.setProps({ open: true })
  await flushPromises()
  return wrapper
}

/** A signed-in player whose wallet on the server holds [balance]. */
function signIn(balance: number) {
  const exp = Math.floor(Date.now() / 1000) + 3600
  localStorage.setItem('jwt', `${btoa('{}')}.${btoa(JSON.stringify({ exp }))}.sig`)
  localStorage.setItem('userId', 'google:me')
  localStorage.setItem('nickname', 'Me')
  setActivePinia(createPinia())
  vi.mocked(walletService.getWallet).mockResolvedValue({ balance, recent: [] })
}

describe('PlayerNotesSheet', () => {
  beforeEach(() => {
    localStorage.clear()
    setActivePinia(createPinia())
    vi.clearAllMocks()
    vi.mocked(gameService.getNotes).mockResolvedValue([
      { targetUserId: 'u3', dayNumber: 1, text: 'claims seer' },
    ])
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(LOCKED)
    vi.mocked(gameService.saveNote).mockResolvedValue()
  })

  it('shows the note of an earlier day read-only and an empty box for today', async () => {
    const w = await open('u3')

    expect(w.get('[data-testid="note-earlier"]').text()).toContain('第 1 天')
    expect(w.get('[data-testid="note-earlier"]').text()).toContain('claims seer')
    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe('')
  })

  it('saves what I type when the sheet closes, and reports who has notes', async () => {
    const w = await open('u8')

    await w.get('[data-testid="note-input"]').setValue('follows seat 3')
    await w.get('[data-testid="notes-close"]').trigger('click')
    await flushPromises()

    expect(gameService.saveNote).toHaveBeenCalledWith(7, 'u8', 'follows seat 3', 2)
    expect(w.emitted('noted')?.slice(-1)[0]).toEqual([['u3', 'u8']])
    expect(w.emitted('close')).toHaveLength(1)
  })

  it('a failed save keeps the sheet open with a message; the next close gives up', async () => {
    vi.mocked(gameService.saveNote).mockRejectedValue(new Error('offline'))
    const w = await open('u8')
    await w.get('[data-testid="note-input"]').setValue('lost?')

    await w.get('[data-testid="notes-close"]').trigger('click')
    await flushPromises()
    expect(w.emitted('close')).toBeUndefined()
    expect(w.get('[data-testid="note-save-failed"]').text()).toContain('保存失敗')
    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe('lost?')

    await w.get('[data-testid="notes-close"]').trigger('click')
    await flushPromises()
    expect(w.emitted('close')).toHaveLength(1)
  })

  it('back with a failed save stays on the player page with a message; the next tap gives up', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    vi.mocked(gameService.saveNote).mockRejectedValue(new Error('offline'))
    const w = await open(null)
    await w.get('[data-testid="threat-8"]').trigger('click')
    await w.setProps({ targetUserId: 'u8' })
    await flushPromises()
    await w.get('[data-testid="note-input"]').setValue('lost?')

    await w.get('[data-testid="notes-back"]').trigger('click')
    await flushPromises()
    expect(w.emitted('select')).toEqual([['u8']]) // no back yet
    expect(w.get('[data-testid="note-save-failed"]').text()).toContain('保存失敗')
    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe('lost?')

    await w.get('[data-testid="notes-back"]').trigger('click')
    await flushPromises()
    expect(w.emitted('select')?.slice(-1)[0]).toEqual([null])
  })

  it('slow network: a notes list that arrives after I saved does not wipe what I wrote', async () => {
    let arrive: (v: { targetUserId: string; dayNumber: number; text: string }[]) => void = () => {}
    vi.mocked(gameService.getNotes).mockReturnValue(new Promise((r) => (arrive = r)))
    const w = await open('u3')
    await w.get('[data-testid="note-input"]').setValue('typed before the list came')
    await w.get('[data-testid="notes-close"]').trigger('click') // saves
    await flushPromises()
    await w.setProps({ open: false })

    arrive([]) // the old, empty list lands now
    await flushPromises()
    await w.setProps({ open: true })
    await flushPromises()

    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe(
      'typed before the list came',
    )
    expect(w.emitted('noted')?.slice(-1)[0]).toEqual([['u3']])
  })

  it("slow network: a sheet opened before the notes arrive still gets today's note", async () => {
    let arrive: (v: { targetUserId: string; dayNumber: number; text: string }[]) => void = () => {}
    vi.mocked(gameService.getNotes).mockReturnValue(new Promise((r) => (arrive = r)))
    const w = await open('u3')
    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe('')

    arrive([{ targetUserId: 'u3', dayNumber: 2, text: 'written before the reload' }])
    await flushPromises()

    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe(
      'written before the reload',
    )
    expect(gameService.saveNote).not.toHaveBeenCalled()
  })

  it('switching player saves the unsaved text for the player it was written on', async () => {
    const w = await open('u8')
    await w.get('[data-testid="note-input"]').setValue('about seat 8')

    await w.setProps({ targetUserId: 'u3' })
    await flushPromises()

    expect(gameService.saveNote).toHaveBeenCalledWith(7, 'u8', 'about seat 8', 2)
    expect(gameService.saveNote).toHaveBeenCalledTimes(1)
  })

  it('a notes list that arrives after I saved is merged: earlier notes show, my save stays', async () => {
    let arrive: (v: { targetUserId: string; dayNumber: number; text: string }[]) => void = () => {}
    vi.mocked(gameService.getNotes).mockReturnValue(new Promise((r) => (arrive = r)))
    const w = await open('u3')
    await w.get('[data-testid="note-input"]').setValue('today, typed first')
    await w.get('[data-testid="notes-close"]').trigger('click')
    await flushPromises()

    // the list from before my save: an earlier note on u3, one on u8, and an old text for today
    arrive([
      { targetUserId: 'u3', dayNumber: 1, text: 'claims seer' },
      { targetUserId: 'u8', dayNumber: 1, text: 'quiet' },
      { targetUserId: 'u3', dayNumber: 2, text: 'older text for today' },
    ])
    await flushPromises()

    expect(w.get('[data-testid="note-earlier"]').text()).toContain('claims seer')
    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe(
      'today, typed first',
    )
    expect(w.emitted('noted')?.slice(-1)[0]).toEqual([['u3', 'u8']])
  })

  it('a notes list that arrives while I am typing does not replace what I type', async () => {
    let arrive: (v: { targetUserId: string; dayNumber: number; text: string }[]) => void = () => {}
    vi.mocked(gameService.getNotes).mockReturnValue(new Promise((r) => (arrive = r)))
    const w = await open('u3')
    await w.get('[data-testid="note-input"]').setValue('half a sentence') // not saved yet

    arrive([{ targetUserId: 'u3', dayNumber: 2, text: 'what the server had' }])
    await flushPromises()

    expect((w.get('[data-testid="note-input"]').element as HTMLTextAreaElement).value).toBe(
      'half a sentence',
    )
  })

  it('two saves never overlap: the second waits for the first, so they cannot arrive out of order', async () => {
    let firstDone: () => void = () => {}
    vi.mocked(gameService.saveNote)
      .mockReturnValueOnce(new Promise<void>((r) => (firstDone = r)))
      .mockResolvedValue()
    const w = await open('u8')
    const box = w.get('[data-testid="note-input"]')

    await box.setValue('x')
    w.get('[data-testid="notes-close"]').trigger('click') // first save starts, still in flight
    await flushPromises()
    await box.setValue('xy')
    w.get('[data-testid="notes-close"]').trigger('click') // second save must wait
    await flushPromises()
    expect(gameService.saveNote).toHaveBeenCalledTimes(1)

    firstDone()
    await flushPromises()
    expect(gameService.saveNote).toHaveBeenCalledTimes(2)
    expect(vi.mocked(gameService.saveNote).mock.calls[1]).toEqual([7, 'u8', 'xy', 2])
  })

  it('a notes load that failed at mount is tried again when the sheet opens', async () => {
    vi.mocked(gameService.getNotes)
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValue([{ targetUserId: 'u3', dayNumber: 1, text: 'claims seer' }])
    const w = await open('u3')

    expect(w.get('[data-testid="note-earlier"]').text()).toContain('claims seer')
  })

  it('the day view going away sends the text I have not saved yet', async () => {
    const w = await open('u8')
    await w.get('[data-testid="note-input"]').setValue('typed, then the host moved on')

    w.unmount()
    await flushPromises()

    expect(gameService.saveNote).toHaveBeenCalledWith(7, 'u8', 'typed, then the host moved on', 2)
  })

  it('a view asked for before the purchase cannot lock the block again', async () => {
    let lateLocked: (v: VoteInsight) => void = () => {}
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    // a second question is still on its way when I pay
    vi.mocked(gameService.getVoteInsight).mockReturnValue(new Promise((r) => (lateLocked = r)))
    await w.setProps({ open: false })
    await w.setProps({ open: true })
    await flushPromises()
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(true)

    lateLocked(LOCKED)
    await flushPromises()

    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(true)
    expect(w.find('[data-testid="insight-locked"]').exists()).toBe(false)
  })

  it('a failed vote-view load keeps the view I already have', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open('u3')
    vi.mocked(gameService.getVoteInsight).mockRejectedValue(new Error('offline'))
    await w.setProps({ open: false })
    await w.setProps({ open: true })
    await flushPromises()

    await w.get('[data-testid="insight-toggle"]').trigger('click')
    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(true)
  })

  it('a save carries the day the text was written on, also when it is sent at teardown', async () => {
    const w = await open('u8', 3)
    await w.get('[data-testid="note-input"]').setValue('written on day three')

    w.unmount() // the host starts the night: this save can arrive after the day number went up
    await flushPromises()

    expect(gameService.saveNote).toHaveBeenCalledWith(7, 'u8', 'written on day three', 3)
  })

  it('typing saves by itself after a short pause and says so', async () => {
    vi.useFakeTimers()
    try {
      const w = await open('u8')
      await w.get('[data-testid="note-input"]').setValue('no close tap')
      expect(gameService.saveNote).not.toHaveBeenCalled()

      await vi.advanceTimersByTimeAsync(600)

      expect(gameService.saveNote).toHaveBeenCalledWith(7, 'u8', 'no close tap', 2)
      expect(w.get('[data-testid="note-saved"]').text()).toBe('已保存 ✓')
    } finally {
      vi.useRealTimers()
    }
  })

  it('a slow save keeps the sheet open until the text is stored', async () => {
    let stored: () => void = () => {}
    vi.mocked(gameService.saveNote).mockReturnValue(new Promise<void>((r) => (stored = r)))
    const w = await open('u8')
    await w.get('[data-testid="note-input"]').setValue('slow')

    w.get('[data-testid="notes-close"]').trigger('click')
    await flushPromises()
    expect(w.emitted('close')).toBeUndefined()

    stored()
    await flushPromises()
    expect(w.emitted('close')).toHaveLength(1)
  })

  it('text typed while a save is on its way is saved too before the sheet closes', async () => {
    let firstDone: () => void = () => {}
    vi.mocked(gameService.saveNote)
      .mockReturnValueOnce(new Promise<void>((r) => (firstDone = r)))
      .mockResolvedValue()
    const w = await open('u8')
    const box = w.get('[data-testid="note-input"]')
    await box.setValue('ab')

    w.get('[data-testid="notes-close"]').trigger('click') // saves 'ab', slow
    await flushPromises()
    await box.setValue('abc') // typed during the request
    firstDone()
    await flushPromises()

    expect(vi.mocked(gameService.saveNote).mock.calls.map((c) => c[2])).toEqual(['ab', 'abc'])
    expect(w.emitted('close')).toHaveLength(1)
  })

  it('the save at teardown waits for a save already on its way', async () => {
    let firstDone: () => void = () => {}
    vi.mocked(gameService.saveNote)
      .mockReturnValueOnce(new Promise<void>((r) => (firstDone = r)))
      .mockResolvedValue()
    const w = await open('u8')
    const box = w.get('[data-testid="note-input"]')
    await box.setValue('a')
    w.get('[data-testid="notes-close"]').trigger('click') // first save in flight
    await flushPromises()
    await box.setValue('ab')

    w.unmount()
    await flushPromises()
    expect(gameService.saveNote).toHaveBeenCalledTimes(1) // not two at once

    firstDone()
    await flushPromises()
    expect(vi.mocked(gameService.saveNote).mock.calls.map((c) => c[2])).toEqual(['a', 'ab'])
  })

  it('two note lists out of order: the one asked for last wins', async () => {
    const resolvers: ((v: { targetUserId: string; dayNumber: number; text: string }[]) => void)[] =
      []
    vi.mocked(gameService.getNotes).mockImplementation(() => new Promise((r) => resolvers.push(r)))
    const w = await open('u3') // asks twice: at mount, then at open

    resolvers[1]!([{ targetUserId: 'u3', dayNumber: 1, text: 'newer list' }])
    await flushPromises()
    resolvers[0]!([{ targetUserId: 'u3', dayNumber: 1, text: 'older list' }])
    await flushPromises()

    expect(w.get('[data-testid="note-earlier"]').text()).toContain('newer list')
  })

  it('the vote view is slow: the notes work, and the block appears when it arrives', async () => {
    let arrive: (v: VoteInsight) => void = () => {}
    vi.mocked(gameService.getVoteInsight).mockReturnValue(new Promise((r) => (arrive = r)))
    const w = await open('u3')
    expect(w.find('[data-testid="insight"]').exists()).toBe(false)
    expect(w.get('[data-testid="note-earlier"]').text()).toContain('claims seer')

    arrive(LOCKED)
    await flushPromises()
    expect(w.find('[data-testid="insight"]').exists()).toBe(true)
  })

  it('the locked block header carries the VIP專享 tag and the price', async () => {
    const w = await open('u3')
    const head = w.get('[data-testid="insight-toggle"]').text()
    expect(head).toContain('VIP專享')
    expect(head).toContain('150◈')
    // The lock says what one purchase gives.
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    expect(w.get('[data-testid="insight-unlock"]').text()).toBe('150◈ 成為本局VIP')
    expect(w.get('[data-testid="insight-vip-gives"]').text()).toBe(
      '本局VIP：對局傾向 ＋ 超長發言時長',
    )
  })

  it('the unlock button cannot be tapped again while the payment is on its way', async () => {
    let paid: (v: VoteInsight) => void = () => {}
    vi.mocked(gameService.unlockVoteInsight).mockReturnValue(new Promise((r) => (paid = r)))
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click') // pays
    await flushPromises()

    expect(w.get('[data-testid="insight-unlock"]').attributes('disabled')).toBeDefined()
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    expect(gameService.unlockVoteInsight).toHaveBeenCalledTimes(1)

    w.unmount() // torn down while the payment is on its way: nothing throws
    paid(UNLOCKED)
    await flushPromises()
  })

  it('closing and opening again asks first once more: one tap never pays', async () => {
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click') // asked, not paid
    await w.setProps({ open: false })
    await w.setProps({ open: true })
    await flushPromises()

    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(gameService.unlockVoteInsight).not.toHaveBeenCalled()
  })

  it('unlock reads the game state again, so my speech card offers the VIP length at once', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    // It is my turn to speak (u1, the viewer).
    const myTurn = {
      stage: 'DAY',
      status: 'WAITING',
      order: [],
      currentIdx: 0,
      currentSpeakerId: 'u1',
    }
    useGameStore().setState({
      gameId: 7,
      speech: myTurn,
      timerPresetsSeconds: [75],
      timerVipLock: { seconds: [180], price: 150 },
    } as unknown as GameState)
    vi.mocked(gameService.getState).mockResolvedValue({
      gameId: 7,
      speech: myTurn,
      timerPresetsSeconds: [75, 180],
      timerVipLock: null,
    } as unknown as GameState)
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(gameService.getState).toHaveBeenCalledWith('7')
    expect(useGameStore().state?.timerPresetsSeconds).toEqual([75, 180])
  })

  it('unlock refreshes the coin balance', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    const refresh = vi.spyOn(useUserStore(), 'refreshWallet').mockResolvedValue(true)
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(refresh).toHaveBeenCalledTimes(1)
  })

  it('unlock refused for another reason: a message, and still locked', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue({
      response: { data: { code: 'GAME_OVER' } },
    })
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(w.get('[data-testid="insight-error"]').text()).toBe('解鎖失敗，請再試一次')
    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(false)
  })

  it('an unlock whose answer was lost: opening again shows what the backend has', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue(new Error('network')) // charged, answer lost
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="insight-error"]').exists()).toBe(true)

    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    await w.setProps({ open: false })
    await w.setProps({ open: true })
    await flushPromises()
    await w.get('[data-testid="insight-toggle"]').trigger('click')

    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(true)
  })

  it('an exile vote on me shows as a threat, in the threat colour', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open('u8', 3)
    await w.get('[data-testid="insight-toggle"]').trigger('click')

    const vote = w.get('[data-testid="insight-vote"]')
    expect(vote.text()).toContain('投了你')
    expect(vote.find('.vote-hit').exists()).toBe(true)
    expect(w.get('[data-testid="insight-sum"]').text()).toBe('放逐票投過你 1 次')
  })

  it('unpaid: shows the lure and no real vote rows', async () => {
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')

    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(false)
    expect(w.get('[data-testid="insight-locked"]').text()).toContain('他是否言行一致，對我有威脅？')
    expect(w.get('[data-testid="insight-unlock"]').text()).toContain('150◈')
  })

  it('unpaid: says how many vote rounds are on record, and hides the line when there are none', async () => {
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    expect(w.get('[data-testid="insight-rounds"]').text()).toBe('已有 2 輪投票記錄')

    vi.mocked(gameService.getVoteInsight).mockResolvedValue({ ...LOCKED, rounds: 0 })
    const none = await open('u3')
    await none.get('[data-testid="insight-toggle"]').trigger('click')
    expect(none.find('[data-testid="insight-rounds"]').exists()).toBe(false)
  })

  it('pays only on the second tap, then shows the real votes', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')

    await w.get('[data-testid="insight-unlock"]').trigger('click')
    expect(gameService.unlockVoteInsight).not.toHaveBeenCalled()
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(gameService.unlockVoteInsight).toHaveBeenCalledWith(7)
    const rows = w.get('[data-testid="insight-rows"]').text()
    expect(rows).toContain('警長競選')
  })

  it('unlocked: the full vote path, exile votes on me counted apart from sheriff support', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open('u3', 3)
    await w.get('[data-testid="insight-toggle"]').trigger('click')

    expect(w.get('[data-testid="insight-sum"]').text()).toBe('放逐票投過你 0 次')
    const votes = w.findAll('[data-testid="insight-vote"]')
    expect(votes.map((v) => v.text())).toEqual([
      '警長競選投了你 ●',
      '第1天 放逐投 8號 Hu',
      '第2天 放逐棄票',
    ])
    expect(votes[0]!.find('.vote-support').exists()).toBe(true)
    expect(w.get('[data-testid="insight-allies"]').text()).toBe('最常同票：8號 Hu · 2 輪')
  })

  it('unlocked: my note of a day shows his vote of that day next to it', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open('u3', 3)

    expect(w.get('[data-testid="note-earlier"]').text()).toContain('claims seer')
    expect(w.get('[data-testid="note-vote-1"]').text()).toBe('當天投票：投 8號 Hu VIP專享')
  })

  it('a day with two rounds labels each vote with its round and the note line lists both', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue({
      ...UNLOCKED,
      votes: {
        u3: [
          {
            context: 'SHERIFF_ELECTION',
            dayNumber: 1,
            targetUserId: 'u8',
            votedMe: false,
            round: 1,
          },
          {
            context: 'SHERIFF_ELECTION',
            dayNumber: 1,
            targetUserId: 'me',
            votedMe: true,
            round: 2,
          },
          { context: 'ELIMINATION', dayNumber: 1, targetUserId: 'u8', votedMe: false, round: 1 },
          { context: 'ELIMINATION', dayNumber: 1, targetUserId: 'me', votedMe: true, round: 2 },
        ],
      },
    })
    const w = await open('u3', 3)

    expect(w.get('[data-testid="note-vote-1"]').text()).toBe(
      '當天投票：投 8號 Hu → 投了你 ● VIP專享',
    )
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    expect(w.findAll('[data-testid="insight-vote"]').map((v) => v.text())).toEqual([
      '警長競選 · 第1輪投 8號 Hu',
      '警長競選 · 第2輪投了你 ●',
      '第1天 放逐 · 第1輪投 8號 Hu',
      '第1天 放逐 · 第2輪投了你 ●',
    ])
  })

  it('locked: no vote is shown next to a note', async () => {
    const w = await open('u3', 3)
    expect(w.find('[data-testid="note-vote-1"]').exists()).toBe(false)
  })

  it('overview, unlocked: two headed parts - the paid ranking, then my notes', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open(null)

    expect(w.get('[data-testid="notes-title"]').text()).toBe('筆記與票型')
    const heads = w.findAll('.sec-title').map((h) => h.text())
    expect(heads).toEqual(['最針對你VIP專享', '我的筆記'])
    expect(w.get('[data-testid="threat-8"]').text()).toContain('投你 1 次')
    expect(w.get('[data-testid="notes-player-3"]').text()).toContain('claims seer')
  })

  it('overview, unlocked and nobody voted to exile me: says so', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue({ ...UNLOCKED, threats: [] })
    const w = await open(null)
    expect(w.get('[data-testid="threats"]').text()).toBe('還沒有人用放逐票投你')
  })

  it('overview, locked: the ranking part is a lure with the unlock button, no real rows', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open(null)

    const locked = w.get('[data-testid="insight-locked"]').text()
    expect(locked).toContain('誰最針對你？')
    expect(locked).toContain('已有 2 輪投票記錄')
    expect(w.find('[data-testid^="threat-"]').exists()).toBe(false)

    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="threat-8"]').text()).toContain('投你 1 次')
  })

  it('a room with perks off: the overview is only my notes, under its old name', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue({ ...LOCKED, available: false })
    const w = await open(null)

    expect(w.get('[data-testid="notes-title"]').text()).toBe('我的筆記')
    expect(w.find('[data-testid="threats"]').exists()).toBe(false)
    expect(w.findAll('.sec-title')).toHaveLength(0)
    expect(w.emitted('available')?.slice(-1)[0]).toEqual([false])
  })

  it('a player page opened from the overview has a way back; one opened from the grid has none', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue(UNLOCKED)
    const w = await open(null)
    await w.get('[data-testid="threat-8"]').trigger('click')
    expect(w.emitted('select')).toEqual([['u8']])
    await w.setProps({ targetUserId: 'u8' })
    await flushPromises()

    await w.get('[data-testid="notes-back"]').trigger('click')
    expect(w.emitted('select')?.slice(-1)[0]).toEqual([null])

    const direct = await open('u3')
    expect(direct.find('[data-testid="notes-back"]').exists()).toBe(false)
  })

  it('too few coins: says how many are missing from the server balance and stays locked', async () => {
    signIn(5)
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue({
      response: { data: { code: 'INSUFFICIENT_CREDITS' } },
    })
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(w.get('[data-testid="insight-error"]').text()).toBe('金幣不足，還差 ◈145')
    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(false)
  })

  it('too few coins, and the balance read fails: says so, with no number and no 去充值', async () => {
    signIn(5)
    useUserStore().credits = 5 // read earlier, out of date now
    vi.mocked(walletService.getWallet).mockRejectedValue(new Error('offline'))
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue({
      response: { data: { code: 'INSUFFICIENT_CREDITS' } },
    })
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(w.get('[data-testid="insight-error"]').text()).toBe('金幣不足（暫時無法讀取餘額）')
    expect(w.find('[data-testid="insight-topup"]').exists()).toBe(false)
  })

  it('too few coins: 去充值 opens the buy sheet for the price, in game mode', async () => {
    signIn(5)
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue({
      response: { data: { code: 'INSUFFICIENT_CREDITS' } },
    })
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()
    expect(w.findComponent({ name: 'BuyCreditsSheet' }).exists()).toBe(false)

    await w.get('[data-testid="insight-topup"]').trigger('click')
    const sheet = w.findComponent({ name: 'BuyCreditsSheet' })
    expect(sheet.props('need')).toBe(150)
    expect(sheet.props('inGame')).toBe(true)
    sheet.vm.$emit('close')
    await flushPromises()
    expect(w.findComponent({ name: 'BuyCreditsSheet' }).exists()).toBe(false)
  })

  it('too few coins, but the server balance now covers the price: asks to try again, no 去充值', async () => {
    signIn(500)
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue({
      response: { data: { code: 'INSUFFICIENT_CREDITS' } },
    })
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-testid="insight-error"]').text()).toBe('解鎖失敗，請再試一次')
    expect(w.find('[data-testid="insight-topup"]').exists()).toBe(false)
  })

  it('other unlock failures show no 去充值', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue(new Error('network'))
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-testid="insight-topup"]').exists()).toBe(false)
  })

  it('back from a top-up: the usual two taps unlock and show the view at once', async () => {
    signIn(5)
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValueOnce({
      response: { data: { code: 'INSUFFICIENT_CREDITS' } },
    })
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    // Paid on Stripe; the backend now has the coins and charges on the next unlock.
    vi.mocked(gameService.unlockVoteInsight).mockResolvedValue(UNLOCKED)
    await w.setProps({ open: false })
    await w.setProps({ open: true })
    await flushPromises()
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    expect(w.find('[data-testid="insight-error"]').exists()).toBe(false)
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(gameService.unlockVoteInsight).toHaveBeenCalledTimes(2)
    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(true)
  })

  it('hides the vote block when the room has perks off', async () => {
    vi.mocked(gameService.getVoteInsight).mockResolvedValue({ ...LOCKED, available: false })
    const w = await open('u3')

    expect(w.find('[data-testid="insight"]').exists()).toBe(false)
  })

  it('overview lists every note by player and opens a player on tap', async () => {
    const w = await open(null)

    expect(w.get('[data-testid="notes-player-3"]').text()).toContain('claims seer')
    await w.get('[data-testid="notes-player-3"]').trigger('click')
    expect(w.emitted('select')).toEqual([['u3']])
  })
})
