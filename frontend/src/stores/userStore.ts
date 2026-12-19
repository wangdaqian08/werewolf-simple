import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { userService } from '@/services/userService'
import { walletService } from '@/services/walletService'
import type { OAuthProvider } from '@/types'
import { saveResume } from '@/services/sessionResume'

function isTokenExpired(token: string): boolean {
  try {
    const [, part] = token.split('.')
    if (!part) return true
    // JWT segments are base64url; atob only accepts the standard alphabet.
    const payload = JSON.parse(atob(part.replace(/-/g, '+').replace(/_/g, '/')))
    return payload.exp * 1000 < Date.now()
  } catch {
    return true
  }
}

// Drop persisted session if the stored JWT is already expired, so the store
// never boots into a half-valid "looks logged in but every request 401s" state.
function loadPersistedSession() {
  const token = localStorage.getItem('jwt')
  if (token && isTokenExpired(token)) {
    // Expired while the app was closed: keep the nickname so logging in again is one tap.
    saveResume({
      nickname: localStorage.getItem('nickname') ?? undefined,
      guest: !!localStorage.getItem('userId')?.startsWith('guest:'),
    })
    localStorage.removeItem('jwt')
    localStorage.removeItem('userId')
    localStorage.removeItem('nickname')
    localStorage.removeItem('avatarUrl')
    return { token: null, userId: null, nickname: null, avatarUrl: null }
  }
  return {
    token,
    userId: localStorage.getItem('userId'),
    nickname: localStorage.getItem('nickname'),
    avatarUrl: localStorage.getItem('avatarUrl'),
  }
}

export const useUserStore = defineStore('user', () => {
  // All four values are persisted so they survive page refresh
  const persisted = loadPersistedSession()
  const token = ref<string | null>(persisted.token)
  const userId = ref<string | null>(persisted.userId)
  const nickname = ref<string | null>(persisted.nickname)
  const avatarUrl = ref<string | null>(persisted.avatarUrl)

  // Per-room nickname override (Option A from the OAuth follow-up). Lives in
  // sessionStorage — survives a Lobby → CreateRoom navigation refresh, but
  // resets when the tab/window closes (which matches the "this game session"
  // semantics). Backend stores it on RoomPlayer.display_name; the User row's
  // nickname is left intact so the next OAuth login re-syncs from provider.
  const displayName = ref<string | null>(sessionStorage.getItem('displayName'))

  const isLoggedIn = computed(() => !!token.value && !!userId.value && !isTokenExpired(token.value))

  // Guest accounts (nickname login) get a forgeable "guest:" userId — they can
  // play and earn credits but cannot make real-money purchases.
  const isGuest = computed(() => !!userId.value?.startsWith('guest:'))

  // Credit balance; null until the first refreshWallet() resolves.
  const credits = ref<number | null>(null)

  // True when the balance was read now; false keeps the old value (a refusal must not count on it).
  async function refreshWallet(): Promise<boolean> {
    if (!isLoggedIn.value) {
      credits.value = null
      return false
    }
    try {
      const wallet = await walletService.getWallet()
      credits.value = wallet.balance
      return true
    } catch {
      return false // non-fatal — balance chip just stays hidden
    }
  }

  function hasValidSession(nick: string): boolean {
    return !!token.value && nickname.value === nick && !isTokenExpired(token.value)
  }

  function applySession(t: string, uid: string, nick: string, avatar: string | null | undefined) {
    token.value = t
    userId.value = uid
    nickname.value = nick
    avatarUrl.value = avatar ?? null
    localStorage.setItem('jwt', t)
    localStorage.setItem('userId', uid)
    localStorage.setItem('nickname', nick)
    if (avatar) localStorage.setItem('avatarUrl', avatar)
    else localStorage.removeItem('avatarUrl')
    // Drop any leftover override from a previous session — the new account
    // gets a fresh display-name slate, defaulting to the provider nickname
    // until the user types something.
    clearDisplayName()
  }

  function setDisplayName(value: string | null) {
    const trimmed = value?.trim() ?? ''
    if (trimmed.length === 0) {
      displayName.value = null
      sessionStorage.removeItem('displayName')
    } else {
      displayName.value = trimmed
      sessionStorage.setItem('displayName', trimmed)
    }
  }

  function clearDisplayName() {
    displayName.value = null
    sessionStorage.removeItem('displayName')
  }

  async function login(nick: string) {
    if (hasValidSession(nick)) return
    const res = await userService.login(nick)
    applySession(res.token, res.user.userId, res.user.nickname, res.user.avatarUrl)
  }

  async function loginWithCode(provider: OAuthProvider, code: string) {
    const res =
      provider === 'google'
        ? await userService.loginWithGoogle(code)
        : await userService.loginWithWechat(code)
    applySession(res.token, res.user.userId, res.user.nickname, res.user.avatarUrl)
  }

  // Wipe both in-memory refs and persisted storage. Called from logout() and
  // from the 401 interceptor when the backend rejects an expired token.
  function clearSession() {
    credits.value = null
    token.value = null
    userId.value = null
    nickname.value = null
    avatarUrl.value = null
    localStorage.removeItem('jwt')
    localStorage.removeItem('userId')
    localStorage.removeItem('nickname')
    localStorage.removeItem('avatarUrl')
    clearDisplayName()
  }

  async function logout() {
    try {
      await userService.logout()
    } finally {
      clearSession()
    }
  }

  return {
    token,
    userId,
    nickname,
    avatarUrl,
    displayName,
    isLoggedIn,
    isGuest,
    credits,
    refreshWallet,
    login,
    loginWithCode,
    logout,
    clearSession,
    setDisplayName,
  }
})
