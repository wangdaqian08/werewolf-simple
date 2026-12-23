import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { defineComponent } from 'vue'
import { mount } from '@vue/test-utils'
import { useGameStore } from '@/stores/gameStore'
import type { GameState } from '@/types'
import { useAudioService } from '@/composables/useAudioService'

// GameView leaves for the result page when the game ends. A night that ends the game sends its last
// close-eyes cue ("守卫请闭眼", 2.0–2.4 s) only audioCooldownMs (2 s) before GameOver,
// so stopping all audio on that unmount cut the cue in the middle.

const mockStopAll = vi.fn()
const mockStopBgm = vi.fn()
const mockIsAudioBlocked = vi.fn().mockReturnValue(false)
// Where the router is going when GameView unmounts.
const { currentRoute } = vi.hoisted(() => ({ currentRoute: { value: { name: 'game' as string } } }))

vi.mock('@/router', () => ({ default: { currentRoute } }))

vi.mock('@/services/audioService', () => ({
  audioService: {
    playSequential: vi.fn(),
    clearQueue: vi.fn(),
    stopAll: () => mockStopAll(),
    stopBgm: () => mockStopBgm(),
    isAudioBlocked: () => mockIsAudioBlocked(),
    isMuted: () => false,
    isQueueActive: () => false,
    startBgm: vi.fn(),
    setBgmLevel: vi.fn(),
    onMuteChange: () => () => {},
  },
}))

const Host = defineComponent({
  setup() {
    useAudioService()
    return () => null
  },
})

function stateIn(phase: GameState['phase']): GameState {
  return { gameId: 'g1', phase, dayNumber: 2, players: [], events: [] }
}

describe('useAudioService — leaving the game page', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
    mockIsAudioBlocked.mockReturnValue(false)
    currentRoute.value = { name: 'game' }
  })

  it('a game that ended lets the playing cue finish after the page goes away', () => {
    const gameStore = useGameStore()
    gameStore.setState(stateIn('NIGHT'))
    const wrapper = mount(Host)

    gameStore.setState(stateIn('GAME_OVER'))
    currentRoute.value = { name: 'result' }
    wrapper.unmount()

    expect(mockStopAll).not.toHaveBeenCalled()
    expect(mockStopBgm).toHaveBeenCalled()
  })

  it('the GameOver event moves to the result page before the state says GAME_OVER: the cue still finishes', () => {
    const gameStore = useGameStore()
    gameStore.setState(stateIn('NIGHT'))
    const wrapper = mount(Host)

    currentRoute.value = { name: 'result' }
    wrapper.unmount()

    expect(mockStopAll).not.toHaveBeenCalled()
  })

  it('leaving a game that is still running stops all narration', () => {
    const gameStore = useGameStore()
    gameStore.setState(stateIn('NIGHT'))
    const wrapper = mount(Host)

    currentRoute.value = { name: 'lobby' }
    wrapper.unmount()

    expect(mockStopAll).toHaveBeenCalledTimes(1)
    expect(mockStopBgm).toHaveBeenCalled()
  })

  it('a game that ended with its cue still waiting for a tap drops the cue', () => {
    const gameStore = useGameStore()
    gameStore.setState(stateIn('NIGHT'))
    const wrapper = mount(Host)
    mockIsAudioBlocked.mockReturnValue(true)

    gameStore.setState(stateIn('GAME_OVER'))
    currentRoute.value = { name: 'result' }
    wrapper.unmount()

    // Otherwise the first tap on the result page would play "守卫请闭眼".
    expect(mockStopAll).toHaveBeenCalledTimes(1)
  })
})
