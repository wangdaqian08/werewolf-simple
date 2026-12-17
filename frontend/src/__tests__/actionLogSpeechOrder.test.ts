/** The action log shows the day's speech order as one line, and nothing for timer taps. */
import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ActionLogDrawer from '@/components/ActionLogDrawer.vue'
import { gameService } from '@/services/gameService'

describe('ActionLogDrawer — speech order', () => {
  it('shows the order of the day it was set on', async () => {
    vi.spyOn(gameService, 'getActionLog').mockResolvedValue([
      {
        id: 1,
        eventType: 'SPEECH_ORDER',
        message: JSON.stringify({ dayNumber: 2, seats: [6, 7, 1, 2, 3] }),
        targetUserId: null,
        createdAt: null,
      },
    ])
    const w = mount(ActionLogDrawer, {
      props: { gameId: 1, open: false },
      global: { stubs: { Teleport: true, Transition: false } },
    })
    await w.setProps({ open: true })
    await flushPromises()
    expect(w.find('[data-testid="log-speech-order"]').text()).toContain('6 → 7 → 1 → 2 → 3')
  })
})
