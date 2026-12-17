/**
 * PlayerNotesSheet.vue: private notes per player per day, and the paid 投票記錄 block.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import PlayerNotesSheet from '@/components/PlayerNotesSheet.vue'
import { gameService } from '@/services/gameService'
import zh from '@/i18n/locales/zh'
import type { GamePlayer, VoteInsight } from '@/types'

vi.mock('@/services/gameService', () => ({
  gameService: {
    getNotes: vi.fn(),
    saveNote: vi.fn(),
    getVoteInsight: vi.fn(),
    unlockVoteInsight: vi.fn(),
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
}
const UNLOCKED: VoteInsight = {
  available: true,
  unlocked: true,
  price: 150,
  rounds: 2,
  votes: {
    u3: [
      { context: 'SHERIFF_ELECTION', dayNumber: 1, votedMe: true },
      { context: 'ELIMINATION', dayNumber: 1, votedMe: true },
    ],
  },
}

async function open(targetUserId: string | null, dayNumber = 2) {
  const wrapper = mount(PlayerNotesSheet, {
    props: { gameId: 7, open: false, targetUserId, players, dayNumber },
    global: {
      plugins: [createI18n({ legacy: false, locale: 'zh', messages: { zh } })],
      stubs: { Teleport: true, Transition: false },
    },
  })
  await flushPromises()
  await wrapper.setProps({ open: true })
  await flushPromises()
  return wrapper
}

describe('PlayerNotesSheet', () => {
  beforeEach(() => {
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

    expect(gameService.saveNote).toHaveBeenCalledWith(7, 'u8', 'follows seat 3')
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

    expect(gameService.saveNote).toHaveBeenCalledWith(7, 'u8', 'about seat 8')
    expect(gameService.saveNote).toHaveBeenCalledTimes(1)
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
    expect(rows).toContain('共投過你 2 次')
    expect(rows).toContain('警長競選')
  })

  it('too few coins: says so and stays locked', async () => {
    vi.mocked(gameService.unlockVoteInsight).mockRejectedValue({
      response: { data: { code: 'INSUFFICIENT_CREDITS' } },
    })
    const w = await open('u3')
    await w.get('[data-testid="insight-toggle"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await w.get('[data-testid="insight-unlock"]').trigger('click')
    await flushPromises()

    expect(w.get('[data-testid="insight-error"]').text()).toBe('金幣不足')
    expect(w.find('[data-testid="insight-rows"]').exists()).toBe(false)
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
