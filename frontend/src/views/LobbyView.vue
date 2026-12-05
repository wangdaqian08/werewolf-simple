<template>
  <div class="lobby-wrap">
    <button
      v-if="userStore.isLoggedIn"
      class="account-menu-btn"
      data-testid="account-menu-btn"
      :aria-label="$t('lobby.account')"
      @click="router.push('/account')"
    >
      ☰
    </button>
    <button
      class="account-menu-btn help-btn"
      :class="{ 'help-btn-next': userStore.isLoggedIn }"
      data-testid="help-btn"
      :aria-label="$t('common.help')"
      @click="router.push({ name: 'help' })"
    >
      ?
    </button>
    <div class="lobby-card">
      <InstallToHomeScreenPrompt />

      <h1 class="title">{{ $t('lobby.title') }}</h1>
      <p v-if="$i18n.locale === 'zh'" class="subtitle">{{ $t('lobby.subtitle') }}</p>

      <!-- Quick rejoin: shown when the player has an active room (e.g. they
           closed or backgrounded the app mid-game). #7 -->
      <button
        v-if="activeRoom"
        class="btn btn-gold rejoin-btn"
        data-testid="rejoin-room-btn"
        @click="handleRejoin"
      >
        {{ $t('lobby.rejoin', { code: activeRoom.roomCode }) }}
      </button>

      <p v-if="!userStore.isLoggedIn && resumePath" class="resume-hint" data-testid="resume-hint">
        {{ $t('lobby.resumeHint') }}
      </p>

      <!-- Logged-in identity card ─────────────────────────────────────── -->
      <div v-if="userStore.isLoggedIn" class="identity" data-testid="signed-in-as">
        <div class="identity-avatar" :class="{ 'has-image': !!safeAvatarUrl }">
          <img v-if="safeAvatarUrl" :src="safeAvatarUrl" alt="" @error="onAvatarError" />
          <span v-else>{{ (userStore.nickname ?? '?').charAt(0) }}</span>
        </div>
        <div class="identity-text">
          <div class="signed-as">{{ $t('lobby.gameNickname') }}</div>
          <input
            v-model="displayNameInput"
            class="identity-name-input"
            data-testid="display-name-input"
            maxlength="32"
            type="text"
            :placeholder="userStore.nickname ?? ''"
          />
          <div v-if="userStore.credits !== null" class="credits-chip" data-testid="credits-chip">
            {{ $t('lobby.credits', { n: userStore.credits }) }}
            <button class="buy-link" data-testid="buy-credits-toggle" @click="showBuy = !showBuy">
              {{ $t('lobby.buy') }}
            </button>
            <div
              v-if="userStore.credits < 0"
              class="negative-hint"
              data-testid="lobby-negative-hint"
            >
              {{ $t('account.negativeBalance') }}
            </div>
          </div>
        </div>
        <button class="logout-link" data-testid="logout-link" @click="handleLogout">
          {{ $t('lobby.logout') }}
        </button>
      </div>

      <!-- Buy credits sheet (Stripe Checkout). Guests can't buy — their
           identity is forgeable; earned credits only. -->
      <div v-if="userStore.isLoggedIn && showBuy" class="buy-sheet" data-testid="buy-sheet">
        <p v-if="userStore.isGuest" class="buy-guest-note">
          {{ $t('lobby.guestBuy') }}
        </p>
        <template v-else>
          <button
            v-for="p in products"
            :key="p.productKey"
            class="buy-row"
            :data-testid="`buy-${p.productKey}`"
            :disabled="buying"
            @click="handleBuy(p.productKey)"
          >
            <span class="buy-name">{{ p.name }}</span>
            <span class="buy-credits"
              >◈ {{ p.credits
              }}<template v-if="p.bonusCredits"> +{{ p.bonusCredits }}</template></span
            >
            <span class="buy-price">{{ formatMoney(p.priceCents, p.currency) }}</span>
          </button>
          <i18n-t
            keypath="lobby.purchaseTerms"
            tag="p"
            class="buy-terms"
            data-testid="buy-terms-line"
          >
            <template #terms>
              <a href="/terms.html" target="_blank" rel="noopener" data-testid="buy-terms-link">{{
                $t('lobby.termsLink')
              }}</a>
            </template>
            <template #refunds>
              <a
                href="/refunds.html"
                target="_blank"
                rel="noopener"
                data-testid="buy-refunds-link"
                >{{ $t('lobby.refundsLink') }}</a
              >
            </template>
          </i18n-t>
          <p v-if="buyError" class="error-msg">{{ buyError }}</p>
        </template>
      </div>

      <!-- OAuth buttons (only when not logged in) ───────────────────────── -->
      <div v-if="!userStore.isLoggedIn && hasAnyOAuth" class="oauth-section">
        <button
          v-if="providers.google"
          class="btn btn-oauth-google"
          data-testid="oauth-google"
          :disabled="loading"
          @click="signInWithGoogle"
        >
          <svg
            class="oauth-logo"
            viewBox="0 0 24 24"
            xmlns="http://www.w3.org/2000/svg"
            aria-hidden="true"
          >
            <path
              d="M22.5 12.27c0-.86-.08-1.68-.22-2.47H12v4.68h5.94c-.26 1.4-1.05 2.59-2.24 3.39v2.82h3.62c2.12-1.96 3.34-4.84 3.34-8.42z"
              fill="#4285F4"
            />
            <path
              d="M12 23c3.02 0 5.55-1 7.4-2.71l-3.62-2.82c-1 .67-2.27 1.07-3.78 1.07-2.91 0-5.37-1.96-6.25-4.6H1.99v2.9C3.83 20.51 7.65 23 12 23z"
              fill="#34A853"
            />
            <path
              d="M5.75 13.94c-.22-.67-.35-1.39-.35-2.13s.13-1.46.35-2.13V6.78H1.99A11 11 0 0 0 1 12c0 1.78.43 3.46 1.19 4.94l3.56-3z"
              fill="#FBBC05"
            />
            <path
              d="M12 5.27c1.64 0 3.11.56 4.27 1.67l3.21-3.21C17.55 1.92 15.02 1 12 1 7.65 1 3.83 3.49 1.99 6.78l3.76 2.9c.88-2.64 3.34-4.6 6.25-4.6z"
              fill="#EA4335"
            />
          </svg>
          {{ $t('lobby.google') }}
        </button>

        <button
          v-if="providers.wechat"
          class="btn btn-oauth-wechat"
          data-testid="oauth-wechat"
          :disabled="loading"
          @click="signInWithWechat"
        >
          <svg
            class="oauth-logo"
            viewBox="0 0 24 24"
            xmlns="http://www.w3.org/2000/svg"
            aria-hidden="true"
          >
            <path
              d="M8.5 4C4.36 4 1 6.92 1 10.5c0 2.06 1.13 3.9 2.88 5.07L3 18l2.62-1.4c.85.21 1.74.32 2.69.32h.42c-.27-.74-.41-1.52-.41-2.34 0-3.42 3.21-6.2 7.18-6.2.21 0 .41.01.62.03C15.39 5.74 12.27 4 8.5 4z"
              fill="#fff"
            />
            <path
              d="M22 14.5c0-2.96-2.84-5.36-6.36-5.36-3.61 0-6.46 2.4-6.46 5.36 0 2.96 2.85 5.36 6.46 5.36.78 0 1.53-.11 2.23-.31L20.18 21l-.5-1.91C21.04 18.04 22 16.36 22 14.5z"
              fill="#fff"
            />
          </svg>
          {{ $t('lobby.wechat') }}
        </button>

        <div class="oauth-divider">{{ $t('lobby.or') }}</div>
      </div>

      <!-- Authenticated → straight to Create / Join ─────────────────────── -->
      <div v-if="userStore.isLoggedIn" class="actions">
        <button
          :class="{ 'is-loading': loading }"
          :disabled="loading"
          class="btn btn-primary"
          data-testid="create-room-btn"
          @click="handleCreateRoom"
        >
          {{ $t('lobby.createRoom') }}
        </button>
        <div class="divider">{{ $t('lobby.or') }}</div>
        <div class="join-row">
          <input
            v-model="roomCode"
            class="input input-code"
            data-testid="room-code-input"
            maxlength="3"
            inputmode="numeric"
            :placeholder="$t('lobby.roomCodePh')"
            type="text"
          />
          <button
            :class="{ 'is-loading': loading }"
            :disabled="loading || !roomCode.trim()"
            class="btn btn-secondary join-btn"
            data-testid="join-room-btn"
            @click="handleJoinRoom"
          >
            {{ $t('lobby.join') }}
          </button>
        </div>
      </div>

      <!-- Guest section. Collapsed under a toggle when at least one OAuth
           provider is enabled (encourages OAuth); shown directly otherwise
           so users aren't forced through an unnecessary click. ─────────── -->
      <div v-else class="guest-section">
        <button
          v-if="hasAnyOAuth"
          class="guest-toggle"
          data-testid="guest-toggle"
          type="button"
          @click="showGuest = !showGuest"
        >
          {{ showGuest ? $t('lobby.hideGuest') : $t('lobby.continueGuest') }}
        </button>

        <div v-if="!hasAnyOAuth || showGuest" class="guest-form">
          <div class="field">
            <label>{{ $t('lobby.nickname') }}</label>
            <input
              v-model="nickname"
              class="input"
              data-testid="nickname-input"
              maxlength="32"
              :placeholder="$t('lobby.nicknamePh')"
              type="text"
              @keyup.enter="handleCreateRoom"
            />
          </div>

          <button
            v-if="resumePath"
            :class="{ 'is-loading': loading }"
            :disabled="loading || !nickname.trim()"
            class="btn btn-gold resume-btn"
            data-testid="resume-login-btn"
            @click="handleResumeLogin"
          >
            {{ $t('lobby.resumeLogin') }}
          </button>

          <div class="actions">
            <button
              :class="{ 'is-loading': loading }"
              :disabled="loading || !nickname.trim()"
              class="btn btn-primary"
              data-testid="create-room-btn"
              @click="handleCreateRoom"
            >
              {{ $t('lobby.createRoom') }}
            </button>
            <div class="divider">{{ $t('lobby.or') }}</div>
            <div class="join-row">
              <input
                v-model="roomCode"
                class="input input-code"
                data-testid="room-code-input"
                maxlength="3"
                inputmode="numeric"
                :placeholder="$t('lobby.roomCodePh')"
                type="text"
              />
              <button
                :class="{ 'is-loading': loading }"
                :disabled="loading || !nickname.trim() || !roomCode.trim()"
                class="btn btn-secondary join-btn"
                data-testid="join-room-btn"
                @click="handleJoinRoom"
              >
                {{ $t('lobby.join') }}
              </button>
            </div>
          </div>
        </div>
      </div>

      <p v-if="error" class="error-msg" data-testid="lobby-error">{{ error }}</p>

      <Leaderboard v-if="userStore.isLoggedIn" />

      <nav class="lobby-legal" data-testid="lobby-legal">
        <a href="/terms.html" target="_blank" rel="noopener" data-testid="legal-terms">{{
          $t('lobby.legal.terms')
        }}</a>
        ·
        <a href="/privacy.html" target="_blank" rel="noopener" data-testid="legal-privacy">{{
          $t('lobby.legal.privacy')
        }}</a>
        ·
        <a href="/refunds.html" target="_blank" rel="noopener" data-testid="legal-refunds">{{
          $t('lobby.legal.refunds')
        }}</a>
        ·
        <a href="mailto:wangdaqian08@gmail.com" data-testid="legal-contact">{{
          $t('lobby.legal.contact')
        }}</a>
      </nav>
    </div>
  </div>
</template>

<script lang="ts" setup>
import { t } from '@/i18n'
import axios from 'axios'
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/userStore'
import { useRoomStore } from '@/stores/roomStore'
import { roomService } from '@/services/roomService'
import { clearResume, peekResume } from '@/services/sessionResume'
import { userService } from '@/services/userService'
import { paymentService, type CreditProduct } from '@/services/paymentService'
import { formatMoney } from '@/utils/money'
import { buildGoogleAuthUrl, generateOAuthState } from '@/utils/oauth'
import type { JoinRoomRequest, ProvidersResponse, Room } from '@/types'
import InstallToHomeScreenPrompt from '@/components/InstallToHomeScreenPrompt.vue'
import Leaderboard from '@/components/Leaderboard.vue'

const router = useRouter()
const userStore = useUserStore()
const roomStore = useRoomStore()

// Set when the login expired: where the player was, and who they were.
const resume = peekResume()
const resumePath = ref(resume?.path ?? null)

const nickname = ref(userStore.nickname ?? resume?.nickname ?? '')
// An invite link (/?room=123, from ShareButton) fills in the code.
const room = useRoute().query.room
const roomCode = ref(typeof room === 'string' ? room : '')
const loading = ref(false)
const error = ref('')
const showGuest = ref(!!resume?.guest)
const providers = ref<ProvidersResponse>({ google: null, wechat: null, guest: true })
const avatarFailed = ref(false)

// #7: the active room this player can jump back into (set on mount via the
// backend lookup) so closing/backgrounding the app isn't a dead end.
const activeRoom = ref<Room | null>(null)

// Buy-credits sheet
const showBuy = ref(false)
const products = ref<CreditProduct[]>([])
const buying = ref(false)
const buyError = ref('')

watch(showBuy, async (open) => {
  if (open && products.value.length === 0 && !userStore.isGuest) {
    try {
      products.value = await paymentService.getProducts()
    } catch {
      buyError.value = t('lobby.loadProductsFail')
    }
  }
})

async function handleBuy(productKey: string) {
  buyError.value = ''
  buying.value = true
  try {
    // Redirect to Stripe Checkout (hosted page); we return to /pay/result.
    window.location.href = await paymentService.createCheckout(productKey)
  } catch (e: unknown) {
    if (axios.isAxiosError(e)) {
      buyError.value =
        (e.response?.data as { error?: string } | undefined)?.error ?? t('lobby.payUnavailable')
    } else {
      buyError.value = t('lobby.payUnavailable')
    }
    buying.value = false
  }
}

// Per-room nickname override input. Pre-filled with the OAuth-provided
// nickname so it looks normal; only treated as an override when the user
// actually changes the value.
const displayNameInput = ref(userStore.displayName ?? userStore.nickname ?? '')

watch(displayNameInput, (val) => {
  const trimmed = val.trim()
  // Equal to the OAuth nickname or empty → no override (let backend fall
  // back to User.nickname). Anything else is the user's per-room handle.
  if (trimmed.length === 0 || trimmed === (userStore.nickname ?? '')) {
    userStore.setDisplayName(null)
  } else {
    userStore.setDisplayName(trimmed)
  }
})

const safeAvatarUrl = computed(() => {
  const url = userStore.avatarUrl
  if (!url || avatarFailed.value) return null
  return url.startsWith('https://') ? url : null
})

const hasAnyOAuth = computed(() => !!providers.value.google || !!providers.value.wechat)

function onAvatarError() {
  avatarFailed.value = true
}

onMounted(async () => {
  // Back from an OAuth login (or already logged in) with a pending resume.
  if (resumeIfPending()) return
  try {
    providers.value = await userService.getProviders()
  } catch {
    // Backend down / 404 — keep guest-only fallback. Don't surface this to
    // the user; the guest flow still works.
  }
  await refreshActiveRoom()
  await userStore.refreshWallet()
})

// Look up the player's active room so the lobby can offer a one-tap rejoin.
// Only meaningful when a session already exists (logged-in or returning guest).
async function refreshActiveRoom() {
  if (!userStore.isLoggedIn) return
  try {
    activeRoom.value = await roomService.getActiveRoom()
  } catch {
    // Best-effort — absence of the rejoin button is a safe fallback.
  }
}

/** Logged in again after the login expired: go back to where the player was. */
function resumeIfPending(): boolean {
  const path = resumePath.value
  if (!path || !userStore.isLoggedIn) return false
  clearResume()
  resumePath.value = null
  void router.replace(path)
  return true
}

/** The player chose to do something else: drop the pending resume. */
function dropResume() {
  clearResume()
  resumePath.value = null
}

async function handleResumeLogin() {
  error.value = ''
  loading.value = true
  try {
    await ensureGuestSession()
    resumeIfPending()
  } catch (e: unknown) {
    error.value = e instanceof Error ? e.message : t('lobby.connectFailed')
  } finally {
    loading.value = false
  }
}

function handleRejoin() {
  if (activeRoom.value) {
    router.push({ name: 'room', params: { roomId: activeRoom.value.roomId } })
  }
}

async function ensureGuestSession() {
  if (userStore.isLoggedIn) return
  if (!nickname.value.trim()) throw new Error('Nickname required')
  try {
    await userStore.login(nickname.value.trim())
  } catch (e: unknown) {
    // Surface the backend's nickname reason as a plain Error so the join
    // handler doesn't relabel this 400 as "Room not found".
    const reason = axios.isAxiosError(e)
      ? (e.response?.data as { error?: string } | undefined)?.error
      : undefined
    throw reason ? new Error(reason) : e
  }
}

async function handleCreateRoom() {
  dropResume()
  error.value = ''
  loading.value = true
  try {
    await ensureGuestSession()
    router.push({ name: 'create-room' })
  } catch (e: unknown) {
    error.value = e instanceof Error ? e.message : t('lobby.connectFailed')
  } finally {
    loading.value = false
  }
}

async function handleJoinRoom() {
  if (!roomCode.value.trim()) return
  dropResume()
  error.value = ''
  loading.value = true
  try {
    await ensureGuestSession()
    const req: JoinRoomRequest = { roomCode: roomCode.value.trim().toUpperCase() }
    if (userStore.displayName) req.nickname = userStore.displayName
    const room = await roomService.joinRoom(req)
    roomStore.setRoom(room)
    router.push({ name: 'room', params: { roomId: room.roomId } })
  } catch (e: unknown) {
    if (
      axios.isAxiosError(e) &&
      (e.response?.data as { code?: string } | undefined)?.code === 'REFUND_PENDING'
    ) {
      error.value = t('lobby.refundPending')
    } else if (
      axios.isAxiosError(e) &&
      (e.response?.status === 404 || e.response?.status === 400)
    ) {
      // Show the real reason ("Room is full", …); a missing room keeps the hint.
      const reason = (e.response.data as { error?: string } | undefined)?.error
      error.value =
        reason && reason !== 'Room not found' ? reason : 'Room not found. Check the code.'
    } else {
      error.value = e instanceof Error ? e.message : t('lobby.joinFailed')
    }
  } finally {
    loading.value = false
  }
}

async function handleLogout() {
  await userStore.logout()
  // Reset local form state.
  nickname.value = ''
  roomCode.value = ''
  showGuest.value = false
  avatarFailed.value = false
  displayNameInput.value = ''
}

function signInWithGoogle() {
  if (!providers.value.google) return
  const state = generateOAuthState()
  const redirectUri = `${window.location.origin}/auth/callback/google`
  window.location.href = buildGoogleAuthUrl({
    state,
    redirectUri,
    clientId: providers.value.google.clientId,
  })
}

function signInWithWechat() {
  if (!providers.value.wechat) return
  const state = generateOAuthState()
  const redirectUri = `${window.location.origin}/auth/callback/wechat`
  // WeChat 网页授权: appid + redirect + scope=snsapi_login + state.
  // Anchor #wechat_redirect required by WeChat's docs.
  const params = new URLSearchParams({
    appid: providers.value.wechat.appId,
    redirect_uri: redirectUri,
    response_type: 'code',
    scope: 'snsapi_login',
    state,
  })
  window.location.href = `https://open.weixin.qq.com/connect/qrconnect?${params.toString()}#wechat_redirect`
}
</script>

<style scoped>
.lobby-wrap {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100dvh;
  padding: 1.5rem;
  background: var(--bg);
}

/* ☰ entry to the /account page — icon button sized like other secondary
   controls (44px touch target; 88px applies to primary actions only). */
.account-menu-btn {
  position: absolute;
  top: 1rem;
  left: 1rem;
  width: 44px;
  height: 44px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--paper);
  border: 1px solid var(--border);
  border-radius: 0.5rem;
  color: var(--muted);
  font-size: 1.125rem;
  font-family: inherit;
  cursor: pointer;
  transition: color 0.15s;
}

.account-menu-btn:hover {
  color: var(--text);
}

/* Sits beside ☰ (top-left); the language flag owns the top-right corner. */
.help-btn-next {
  left: calc(1rem + 44px + 0.5rem);
}

.lobby-card {
  background: var(--paper);
  border: 1px solid var(--border);
  border-radius: 1rem;
  padding: 2rem 1.5rem;
  width: 100%;
  max-width: 360px;
}

.title {
  font-family: 'Noto Serif SC', serif;
  font-size: 2rem;
  color: var(--red);
  text-align: center;
  margin: 0 0 0.25rem;
}

.subtitle {
  text-align: center;
  color: var(--muted);
  font-size: 0.875rem;
  margin: 0 0 1.5rem;
  letter-spacing: 0.1em;
}

/* ── identity ───────────────────────────────────────────────────────── */
.identity {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  background: var(--card);
  border: 1px solid var(--border-l);
  border-radius: 0.75rem;
  padding: 0.75rem;
  margin-bottom: 1rem;
}

.identity-avatar {
  width: 44px;
  height: 44px;
  flex-shrink: 0;
  border-radius: 50%;
  background: var(--paper);
  border: 1px solid var(--border);
  display: flex;
  align-items: center;
  justify-content: center;
  font-family: 'Noto Serif SC', serif;
  font-size: 1.25rem;
  color: var(--gold);
  overflow: hidden;
}

.identity-avatar.has-image {
  background: transparent;
}

.identity-avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.identity-text {
  flex: 1;
  min-width: 0;
}

.signed-as {
  font-size: 0.75rem;
  color: var(--muted);
  letter-spacing: 0.05em;
}

.identity-name-input {
  font-family: 'Noto Serif SC', serif;
  font-size: 1rem;
  color: var(--text);
  background: transparent;
  border: none;
  border-bottom: 1px dashed transparent;
  padding: 0.125rem 0;
  min-height: 44px;
  width: 100%;
  outline: none;
  transition: border-color 0.15s;
}

.identity-name-input:hover,
.identity-name-input:focus {
  border-bottom-color: var(--border);
}

.identity-name-input::placeholder {
  color: var(--muted);
  opacity: 0.6;
}

.credits-chip {
  font-size: 0.75rem;
  color: var(--gold);
  margin-top: 0.125rem;
  letter-spacing: 0.05em;
}

.negative-hint {
  color: var(--red);
}

.buy-link {
  background: transparent;
  border: none;
  color: var(--gold);
  font-size: 0.75rem;
  cursor: pointer;
  padding: 0 0.375rem;
  min-height: 44px;
  min-width: 44px;
  text-decoration: underline;
  font-family: inherit;
}

/* ── Buy credits sheet ──────────────────────────────────────────────── */
.buy-sheet {
  background: var(--card);
  border: 1px solid var(--border-l);
  border-radius: 0.75rem;
  padding: 0.75rem;
  margin-bottom: 1rem;
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
}

.buy-terms {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--muted);
  text-align: center;
}

.buy-terms a,
.lobby-legal a {
  color: var(--muted);
  text-decoration: underline;
}

.lobby-legal {
  margin-top: 16px;
  font-size: 12px;
  color: var(--muted);
  text-align: center;
}

.buy-guest-note {
  font-size: 0.75rem;
  color: var(--muted);
  margin: 0;
  text-align: center;
}

.buy-row {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  background: var(--paper);
  border: 1px solid var(--border);
  border-radius: 0.5rem;
  padding: 0.625rem 0.75rem;
  font-family: inherit;
  font-size: 0.875rem;
  color: var(--text);
  cursor: pointer;
  min-height: 44px;
}

.buy-row:hover:not(:disabled) {
  border-color: var(--gold);
}

.buy-row:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.buy-name {
  flex: 1;
  text-align: left;
}

.buy-credits {
  color: var(--gold);
  font-weight: 600;
}

.buy-price {
  color: var(--muted);
  min-width: 3.5rem;
  text-align: right;
}

.logout-link {
  background: transparent;
  border: none;
  color: var(--muted);
  font-size: 0.75rem;
  cursor: pointer;
  padding: 0.25rem 0.5rem;
  min-height: 44px;
  min-width: 44px;
  text-decoration: underline;
}

.logout-link:hover {
  color: var(--red);
}

/* ── OAuth section ──────────────────────────────────────────────────── */
.oauth-section {
  display: flex;
  flex-direction: column;
  gap: 0.625rem;
  margin-bottom: 1rem;
}

.btn-oauth-google,
.btn-oauth-wechat {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 0.625rem;
  border-radius: 0.5rem;
  padding: 0.75rem 1rem;
  font-family: inherit;
  font-size: 0.9375rem;
  font-weight: 500;
  cursor: pointer;
  transition:
    opacity 0.15s,
    background 0.15s;
  min-height: 48px;
  border: 1px solid var(--border);
  width: 100%;
}

.btn-oauth-google {
  background: #ffffff;
  color: #1a140c;
}

.btn-oauth-google:hover:not(:disabled) {
  background: #f8f8f8;
}

.btn-oauth-wechat {
  background: #1aad19;
  color: #ffffff;
  border-color: #1aad19;
}

.btn-oauth-wechat:hover:not(:disabled) {
  background: #199c19;
}

.btn-oauth-google:disabled,
.btn-oauth-wechat:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.oauth-logo {
  width: 20px;
  height: 20px;
  flex-shrink: 0;
}

.oauth-divider {
  text-align: center;
  color: var(--muted);
  font-size: 0.75rem;
  margin: 0.25rem 0 0;
}

/* ── Guest section ──────────────────────────────────────────────────── */
.guest-section {
  margin-top: 0.5rem;
}

.guest-toggle {
  display: block;
  width: 100%;
  background: transparent;
  border: none;
  color: var(--muted);
  font-size: 0.875rem;
  font-family: inherit;
  cursor: pointer;
  padding: 0.5rem;
  text-decoration: underline;
}

.guest-toggle:hover {
  color: var(--text);
}

.guest-form {
  margin-top: 0.75rem;
}

/* ── Form (shared) ──────────────────────────────────────────────────── */
.field {
  display: flex;
  flex-direction: column;
  gap: 0.375rem;
  margin-bottom: 1rem;
}

.field label {
  font-size: 0.875rem;
  color: var(--muted);
}

.input {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 0.5rem;
  padding: 0.625rem 0.75rem;
  font-size: 1rem;
  font-family: inherit;
  color: var(--text);
  outline: none;
  width: 100%;
  transition: border-color 0.15s;
}

.input:focus {
  border-color: var(--red);
}

.actions {
  display: flex;
  flex-direction: column;
  gap: 0.625rem;
}

.divider {
  text-align: center;
  color: var(--muted);
  font-size: 0.75rem;
}

.join-row {
  display: flex;
  gap: 0.5rem;
}

.input-code {
  flex: 1;
  text-transform: uppercase;
  letter-spacing: 0.15em;
  font-weight: 600;
}

.join-btn {
  width: auto;
  padding: 0 1rem;
  white-space: nowrap;
}

.error-msg {
  color: var(--red);
  font-size: 0.875rem;
  text-align: center;
  margin-top: 0.75rem;
}

.resume-hint {
  color: var(--gold);
  font-size: 0.875rem;
  text-align: center;
  margin-bottom: 0.75rem;
}

.resume-btn {
  width: 100%;
  margin-bottom: 0.75rem;
}
</style>
