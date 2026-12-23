import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { defineComponent } from 'vue'
import { mount } from '@vue/test-utils'
import { useGameStore } from '@/stores/gameStore'
import { audioService } from '@/services/audioService'
import { useAudioService } from '@/composables/useAudioService'

// The real audioService, not a mock: iOS refuses the night background music (started by a server
// push, on a new element each night) while the primed narration plays. isAudioBlocked() is then
// true for the whole night, and it must not make the end of the game cut the last cue.

const { currentRoute } = vi.hoisted(() => ({ currentRoute: { value: { name: 'game' as string } } }))
vi.mock('@/router', () => ({ default: { currentRoute } }))

interface FakeAudio {
  src: string
  pause: ReturnType<typeof vi.fn>
}
const audios: FakeAudio[] = []
const notAllowed = () => Object.assign(new Error('play() blocked'), { name: 'NotAllowedError' })

vi.stubGlobal(
  'Audio',
  vi.fn().mockImplementation(function (src = '') {
    const el = {
      src,
      currentTime: 0,
      play: vi.fn(() =>
        src.includes('/audio/bgm/') ? Promise.reject(notAllowed()) : Promise.resolve(),
      ),
      pause: vi.fn(),
    }
    audios.push(el)
    return el
  }),
)

const Host = defineComponent({
  setup() {
    useAudioService()
    return () => null
  },
})

describe('useAudioService — leaving the game page, background music refused', () => {
  beforeEach(() => {
    localStorage.clear()
    setActivePinia(createPinia())
    currentRoute.value = { name: 'game' }
  })

  it('a game that ended while only the background music waits for a tap lets the playing cue finish', async () => {
    // The host tapped earlier in the session (unmute counts as a tap).
    audioService.toggleMute()
    audioService.toggleMute()
    useGameStore().setState({
      gameId: 'g1',
      phase: 'NIGHT',
      dayNumber: 2,
      players: [],
      events: [],
      bgmTrack: 'suspicion.mp3',
    })
    const wrapper = mount(Host)
    await Promise.resolve()
    await Promise.resolve()
    expect(audioService.isAudioBlocked(), 'the refused music waits for a tap').toBe(true)

    audioService.playSequential(['guard_close_eyes.mp3'])
    const cue = audios.find((a) => a.src.includes('guard_close_eyes'))

    currentRoute.value = { name: 'result' }
    wrapper.unmount()

    expect(cue?.pause).toBeDefined()
    expect(cue?.pause).not.toHaveBeenCalled()
    expect(audioService.isAudioBlocked(), 'the waiting music is dropped').toBe(false)
  })
})
