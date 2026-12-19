import { onMounted, onUnmounted } from 'vue'

// Set for the one unload that goes to Stripe; any other unload still warns.
let bypassNextUnload = false

/** Lets the next unload pass without the "Leave site?" warning. */
export function allowNextUnload() {
  bypassNextUnload = true
}

/** Leaves for the Stripe Checkout URL the backend returned, with no leave-page warning. */
export function leaveForPayment(url: string) {
  allowNextUnload()
  window.location.href = url
}

/**
 * Prevents accidental browser back/forward navigation and page refresh.
 * Use in views where leaving mid-session would disrupt gameplay (Room, Game).
 */
export function useNavigationGuard() {
  function blockPopState() {
    history.pushState(null, '', location.href)
  }

  function handleBeforeUnload(e: BeforeUnloadEvent) {
    if (bypassNextUnload) {
      bypassNextUnload = false
      return
    }
    e.preventDefault()
    // Chrome requires returnValue to be set; Safari and Firefox respect preventDefault()
    e.returnValue = ''
  }

  onMounted(() => {
    bypassNextUnload = false // a bypass left by a page with no guard (lobby) does not carry over
    // Push current URL so the first back-press is intercepted by popstate
    history.pushState(null, '', location.href)
    window.addEventListener('popstate', blockPopState)
    window.addEventListener('beforeunload', handleBeforeUnload)
  })

  onUnmounted(() => {
    window.removeEventListener('popstate', blockPopState)
    window.removeEventListener('beforeunload', handleBeforeUnload)
  })
}
