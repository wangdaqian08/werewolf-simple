/**
 * The room/game leave-page warning. The trip to Stripe turns it off for that one
 * unload only; every other unload (refresh, tab close) still warns.
 */
import { afterEach, describe, expect, it } from 'vitest'
import { defineComponent, h } from 'vue'
import { mount, type VueWrapper } from '@vue/test-utils'
import { allowNextUnload, useNavigationGuard } from '@/composables/useNavigationGuard'

const Guarded = defineComponent({
  setup() {
    useNavigationGuard()
    return () => h('div')
  },
})

/** True when the page would ask "Leave site?". */
function unloadWarns(): boolean {
  const e = new Event('beforeunload', { cancelable: true })
  window.dispatchEvent(e)
  return e.defaultPrevented
}

let wrappers: VueWrapper[] = []
function mountGuarded() {
  const w = mount(Guarded)
  wrappers.push(w)
  return w
}

describe('useNavigationGuard', () => {
  afterEach(() => {
    wrappers.forEach((w) => w.unmount())
    wrappers = []
  })

  it('a normal unload still warns', () => {
    mountGuarded()
    expect(unloadWarns()).toBe(true)
  })

  it('the Stripe bypass is used once and the warning comes back', () => {
    mountGuarded()
    allowNextUnload()
    expect(unloadWarns()).toBe(false)
    expect(unloadWarns()).toBe(true)
  })

  it('unmount removes the bypass with the listener', () => {
    const first = mountGuarded()
    allowNextUnload()
    first.unmount()
    wrappers = []
    mountGuarded()
    expect(unloadWarns()).toBe(true)
  })

  it('a bypass left by a page with no guard does not carry over', () => {
    allowNextUnload() // e.g. a lobby checkout whose navigation never happened
    mountGuarded()
    expect(unloadWarns()).toBe(true)
  })
})
