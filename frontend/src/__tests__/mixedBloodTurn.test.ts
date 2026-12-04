import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import MixedBloodTurn from '@/components/MixedBloodTurn.vue'
import type { GamePlayer } from '@/types'

const P = (seatIndex: number, nickname: string, isAlive = true): GamePlayer => ({
  userId: `u${seatIndex}`,
  nickname,
  seatIndex,
  isAlive,
  isSheriff: false,
})
const players = [P(1, 'Ann'), P(2, 'Bob'), P(3, 'Cy', false), P(4, 'Di')]

const mountTurn = (mentor: { userId: string; seatIndex: number; nickname: string } | null = null) =>
  mount(MixedBloodTurn, { props: { players, myUserId: 'u1', mentor } })

describe('MixedBloodTurn', () => {
  it('disables my own seat and dead seats; there is no skip button', () => {
    const w = mountTurn()
    expect(w.find('[data-testid="mixed-blood-target-1"]').attributes('disabled')).toBeDefined()
    expect(w.find('[data-testid="mixed-blood-target-1"]').text()).toContain('你自己')
    expect(w.find('[data-testid="mixed-blood-target-3"]').attributes('disabled')).toBeDefined()
    expect(w.find('[data-testid="mixed-blood-target-2"]').attributes('disabled')).toBeUndefined()
    expect(w.findAll('button').length).toBe(players.length + 1)
  })

  it('confirm is disabled until a seat is picked, then emits the pick', async () => {
    const w = mountTurn()
    const confirm = w.find('[data-testid="mixed-blood-confirm"]')
    expect(confirm.attributes('disabled')).toBeDefined()
    await w.find('[data-testid="mixed-blood-target-4"]').trigger('click')
    expect(confirm.attributes('disabled')).toBeUndefined()
    await confirm.trigger('click')
    expect(w.emitted('action')![0]).toEqual(['MIXED_BLOOD_PICK', 'u4'])
  })

  it('confirm stays disabled while the pick is being sent, so a double tap sends it once', async () => {
    const w = mount(MixedBloodTurn, {
      props: { players, myUserId: 'u1', mentor: null, actionPending: true },
    })
    await w.find('[data-testid="mixed-blood-target-2"]').trigger('click')
    const confirm = w.find('[data-testid="mixed-blood-confirm"]')
    expect(confirm.attributes('disabled')).toBeDefined()
    expect(confirm.classes()).toContain('is-loading')
    await w.setProps({ actionPending: false })
    expect(confirm.attributes('disabled')).toBeUndefined()
  })

  it('shows the confirm card instead of the grid once the mentor is known', () => {
    const w = mountTurn({ userId: 'u2', seatIndex: 2, nickname: 'Bob' })
    expect(w.find('[data-testid="mixed-blood-picked"]').text()).toContain('你的榜樣：2號 · Bob')
    expect(w.find('[data-testid="mixed-blood-target-2"]').exists()).toBe(false)
    expect(w.find('[data-testid="mixed-blood-confirm"]').exists()).toBe(false)
  })
})
