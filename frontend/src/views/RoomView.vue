<template>
  <div class="room-wrap">
    <!-- Back + language, one row inside the page column -->
    <div v-if="!showSetup" class="top-row">
      <button class="back-btn" @click="handleLeave">{{ $t('room.leave') }}</button>
      <LanguageToggle inline />
    </div>

    <!-- Loading -->
    <div v-if="loading" class="loading">{{ $t('room.loading') }}</div>

    <!-- Host: players & roles (page 2 of creation, or "edit" from the room) -->
    <RoomSetupPanel
      v-else-if="showSetup && roomStore.room"
      :room="roomStore.room"
      @done="closeSetup"
    />

    <div v-else-if="roomStore.room" class="room-card">
      <!-- Title -->
      <div :class="canStart ? 'room-title-ready' : ''" class="room-title">
        {{ canStart ? $t('room.titleReady') : $t('room.titleWaiting') }}
      </div>

      <!-- Room code -->
      <div class="code-card">
        <div class="code-lbl">{{ $t('setup.roomCode') }}</div>
        <div class="code-num" data-testid="room-code">{{ roomStore.room.roomCode }}</div>
        <ShareButton :room-code="roomStore.room.roomCode" />
      </div>

      <!-- Player count + ready breakdown -->
      <div class="player-count">
        <span class="count-ready">{{ displayReadyCount }}</span>
        <span>{{ $t('room.ofPlayers', { n: roomStore.room.config.totalPlayers }) }}</span>
        <template v-if="notReadyGuestCount > 0">
          <span class="count-sep">·</span>
          <span class="count-wait">{{
            $t('room.notReady', { n: notReadyGuestCount }, notReadyGuestCount)
          }}</span>
        </template>
      </div>

      <!-- Role composition (visible to all players) -->
      <RoleComposition
        :total-players="roomStore.room.config.totalPlayers"
        :wolf-count="resolvedWolfCount"
        :roles="roomStore.room.config.roles"
      />
      <button
        v-if="isHost"
        class="btn btn-gold"
        data-testid="edit-board-btn"
        @click="router.push({ query: { setup: '1' } })"
      >
        ✏️ {{ $t('room.editBoard') }}
      </button>

      <!-- Player grid (4/3/2 columns based on nickname length) -->
      <section :class="gridClass">
        <PlayerSlot
          v-for="seat in totalSeats"
          :key="seat"
          :seat="seat"
          :data-testid="`room-seat-${seat}`"
          :nickname="playerAtSeat(seat)?.nickname"
          :avatar="playerAtSeat(seat)?.avatar"
          :variant="slotVariant(seat)"
          mode="room"
          @click="handleSeatClick(seat)"
        >
          <!-- Text, not just the seat tint, so a not-ready seat reads without colour -->
          <template v-if="isNotReadyAt(seat)" #badge>
            <span class="not-ready-tag" :data-testid="`not-ready-tag-${seat}`">{{
              $t('room.notReadyTag')
            }}</span>
          </template>
          <!--
            Host-only: × button on every occupied non-host seat.
            Stops click propagation so the surrounding seat-click (seat
            select / claim) doesn't fire. Available only during the
            WAITING stage; the button isn't rendered after Start Game
            because the room view isn't shown then.
          -->
          <template v-if="canKick(seat) || hasPerkAtSeat(seat)" #overlay>
            <button
              v-if="canKick(seat)"
              class="kick-btn"
              :data-testid="`kick-player-${seat}`"
              :aria-label="`Kick ${playerAtSeat(seat)?.nickname}`"
              @click.stop="handleKickPlayer(playerAtSeat(seat)?.userId)"
            >
              ×
            </button>
            <!-- Perk activations are public to the whole room (fairness rule) -->
            <span
              v-if="hasPerkAtSeat(seat)"
              class="perk-badge"
              :data-testid="`perk-badge-${seat}`"
              :title="perkAtSeat(seat)?.perkName"
              >🛡</span
            >
          </template>
        </PlayerSlot>
      </section>

      <!-- Joined but no seat yet: listed so a player who closed the app before
           sitting is visible, and the host can kick them to free the place. -->
      <section v-if="unseatedPlayers.length" class="unseated" data-testid="unseated-list">
        <div class="unseated-title">{{ $t('room.notSeated') }}</div>
        <div
          v-for="p in unseatedPlayers"
          :key="p.userId"
          class="unseated-row"
          data-testid="unseated-player"
        >
          <span class="unseated-name">{{ p.nickname }}</span>
          <button
            v-if="canKickPlayer(p)"
            class="unseated-kick"
            :data-testid="`kick-unseated-${p.userId}`"
            :aria-label="`Kick ${p.nickname}`"
            @click="handleKickPlayer(p.userId)"
          >
            ×
          </button>
        </div>
      </section>

      <!-- 点将卡: pick a camp before Ready (private; gates Ready + host Start) -->
      <RolePickPanel
        v-if="perksEnabled && rolePick"
        :view="rolePick"
        :balance="userStore.credits"
        :locked="iAmReady"
        :busy="rolePickBusy"
        :immunity-price="immunityPrice"
        @choose="handleChooseRolePick"
        @top-up="buyFor = $event"
      />
      <div
        v-if="perksEnabled && rolePickLoadFailed"
        class="perk-error"
        data-testid="role-pick-load-error"
      >
        {{ $t('rolePick.loadFailed') }}
        <button
          type="button"
          class="btn btn-outline perk-btn"
          data-testid="role-pick-retry"
          :disabled="rolePickLoading"
          @click="loadRolePick"
        >
          {{ $t('rolePick.retry') }}
        </button>
      </div>
      <p v-if="rolePickError" class="perk-error" data-testid="role-pick-error">
        {{ rolePickError }}
      </p>

      <!-- Perk panel: catalog + activation (visible pre-game when host allows perks) -->
      <section v-if="perksEnabled && perks.length" class="perk-panel" data-testid="perk-panel">
        <div class="perk-panel-title">
          <span>{{ $t('account.perks') }} · {{ $t('room.perkOnePerPlayer') }}</span>
          <span v-if="userStore.credits !== null" class="perk-balance"
            >◈ {{ userStore.credits }}</span
          >
        </div>
        <button
          v-for="perk in perks"
          :key="perk.perkCode"
          type="button"
          class="perk-row perk-card"
          :class="{
            selected: iHold(perk.perkCode),
            taken: holderOf(perk.perkCode) && !iHold(perk.perkCode),
          }"
          :data-testid="`perk-card-${perk.perkCode}`"
          :aria-pressed="iHold(perk.perkCode)"
          :disabled="perkBusy || (!!holderOf(perk.perkCode) && !iHold(perk.perkCode))"
          @click="
            iHold(perk.perkCode)
              ? handleWithdrawPerk(perk.perkCode)
              : handleActivatePerk(perk.perkCode)
          "
        >
          <span class="perk-info">
            <span class="perk-name">{{ perk.name }} · ◈{{ perk.priceCredits }}</span>
            <span class="perk-desc">{{ perk.description }}</span>
            <span v-if="holderOf(perk.perkCode) && !iHold(perk.perkCode)" class="perk-holder">
              {{ $t('room.perkTaken', { name: holderNickname(perk.perkCode) }) }}
            </span>
          </span>
          <span v-if="iHold(perk.perkCode)" class="perk-check" aria-hidden="true">
            <svg
              width="11"
              height="11"
              viewBox="0 0 12 12"
              fill="none"
              stroke="#fff"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            >
              <path d="M2.5 6.2l2.3 2.3 4.7-5" />
            </svg>
          </span>
        </button>
        <div v-if="perkError" class="perk-error-row" :class="{ short: perkTopUp !== null }">
          <p class="perk-error" data-testid="perk-error">{{ perkError }}</p>
          <button
            v-if="perkTopUp !== null"
            type="button"
            class="perk-topup"
            data-testid="perk-topup"
            @click="buyFor = perkTopUp"
          >
            {{ $t('buy.topUp') }}
          </button>
        </div>
      </section>

      <!-- Debug panel (mock mode only) -->
      <div v-if="isMock" class="debug-panel">
        <div class="debug-title">🛠 Debug — Toggle Ready</div>
        <div class="debug-list">
          <div v-for="p in roomStore.room.players" :key="p.userId" class="debug-row">
            <span class="debug-name">{{ p.nickname }}</span>
            <span
              :class="p.status === 'READY' ? 'debug-ready' : 'debug-not-ready'"
              class="debug-status"
            >
              {{ p.status === 'READY' ? 'Ready' : 'Not Ready' }}
            </span>
            <button class="debug-btn" @click="debugToggleReady(p.userId, p.status !== 'READY')">
              {{ p.status === 'READY' ? 'Undo' : 'Ready' }}
            </button>
          </div>
        </div>
        <div class="debug-divider" />
        <button class="debug-btn" @click="debugAddPlayer">+ Add Player</button>
        <div class="debug-divider" />
        <button class="debug-btn debug-start-btn" @click="handleStartGame">
          ▶ Debug: Launch Game
        </button>
      </div>

      <!-- Status bar -->
      <div v-if="needsRolePick" class="status-bar status-neutral" data-testid="role-pick-status">
        {{ $t('rolePick.status') }}
      </div>
      <div v-if="isHost" :class="canStart ? 'status-ok' : 'status-wait'" class="status-bar">
        <template v-if="canStart">{{ $t('room.allReady') }}</template>
        <template v-else>{{
          $t('room.hostWaiting', {
            ready: displayReadyCount,
            total: roomStore.room.config.totalPlayers,
          })
        }}</template>
      </div>
      <div v-else class="status-bar" :class="iAmReady ? 'status-ok' : 'status-neutral'">
        <template v-if="iAmReady">{{
          $t('room.youReady', {
            ready: displayReadyCount,
            total: roomStore.room.config.totalPlayers,
          })
        }}</template>
        <template v-else>{{
          $t('room.playersReady', {
            ready: displayReadyCount,
            total: roomStore.room.config.totalPlayers,
          })
        }}</template>
      </div>

      <!-- Action button -->
      <div class="room-footer">
        <!-- Host: start game -->
        <button
          v-if="isHost"
          :disabled="!canStart || needsRolePick"
          class="btn btn-primary"
          data-testid="start-game-btn"
          @click="handleStartGame"
        >
          {{ $t('room.startGame') }}
        </button>
        <!-- Guest: ready toggle (disabled until a seat number is picked;
             also while a perk request is unresolved — decision 5: you can't
             ready up mid-activation, resolve or withdraw the choice first) -->
        <template v-else>
          <button
            v-if="!iAmReady"
            class="btn btn-gold"
            data-testid="ready-btn"
            :disabled="!hasPickedSeat || perkBusy || needsRolePick"
            @click="handleReady(true)"
          >
            {{ $t('room.ready') }}
          </button>
          <button v-else class="btn btn-outline" @click="handleReady(false)">
            {{ $t('room.undoReady') }}
          </button>
        </template>
      </div>
    </div>
    <BuyCreditsSheet v-if="buyFor !== null" :need="buyFor" @close="buyFor = null" />
  </div>
</template>

<script lang="ts" setup>
import { i18n, t } from '@/i18n'
import axios from 'axios'
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import http from '@/services/http'
import BuyCreditsSheet from '@/components/BuyCreditsSheet.vue'
import RolePickPanel from '@/components/RolePickPanel.vue'
import type { Perk, PerkActivation, RolePickChoice, RolePickView, RoomPlayer } from '@/types'
import { useRoute, useRouter } from 'vue-router'
import { storeToRefs } from 'pinia'
import { useUserStore } from '@/stores/userStore'
import { useRoomStore } from '@/stores/roomStore'
import { roomService } from '@/services/roomService'
import { gameService } from '@/services/gameService'
import {
  createStompClient,
  disconnectStomp,
  getStompClient,
  subscribeToTopic,
} from '@/services/stompClient'
import PlayerSlot from '@/components/PlayerSlot.vue'
import RoleComposition from '@/components/RoleComposition.vue'
import RoomSetupPanel from '@/components/RoomSetupPanel.vue'
import ShareButton from '@/components/ShareButton.vue'
import LanguageToggle from '@/components/LanguageToggle.vue'
import { wolfBounds } from '@/utils/wolfBounds'
import { useNavigationGuard } from '@/composables/useNavigationGuard'
import { useRoomStatus } from '@/composables/useRoomStatus'
import { useConnectionLifecycle } from '@/composables/useConnectionLifecycle'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const roomStore = useRoomStore()

const isMock = import.meta.env.VITE_MOCK === 'true'

useNavigationGuard()

const loading = ref(true)

const { room } = storeToRefs(roomStore)

// Backend always sends wolfCount on freshly-created rooms; fall back to the
// canonical default for legacy snapshots and mock-mode fixtures that omit it.
const resolvedWolfCount = computed(() => {
  const cfg = roomStore.room?.config
  if (!cfg) return 0
  return cfg.wolfCount ?? wolfBounds(cfg.totalPlayers).default
})

// Adapt grid columns to the longest nickname present
const gridClass = computed(() => {
  const names = roomStore.room?.players.map((p) => p.nickname ?? '') ?? []
  const veryLong = names.filter((n) => n.length > 10).length
  const long = names.filter((n) => n.length > 6).length
  if (veryLong >= 3) return 'player-grid player-grid-2'
  if (long >= 3) return 'player-grid player-grid-3'
  return 'player-grid'
})
const { userId } = storeToRefs(userStore)

const {
  isHost,
  iAmReady,
  totalSeats,
  displayReadyCount,
  notReadyGuestCount,
  canStart,
  hasPickedSeat,
  canSelectSeat,
  playerAtSeat,
  slotVariant,
  isNotReadyAt,
} = useRoomStatus(room, userId)

// ?setup=1 opens the players & roles panel (host only); replace so Back doesn't reopen it.
const showSetup = computed(() => isHost.value && route.query.setup === '1')
const closeSetup = () => router.replace({ query: {} })

// ── Perks ───────────────────────────────────────────────────────────────────
const perks = ref<Perk[]>([])
const perkBusy = ref(false)
const perkError = ref('')
// Set after a too-few-coins refusal: the price the 去充值 button buys for.
const perkTopUp = ref<number | null>(null)
// The price the buy sheet was opened for; null = closed.
const buyFor = ref<number | null>(null)

const perksEnabled = computed(
  () => roomStore.room?.status === 'WAITING' && roomStore.room?.config.perksAllowed !== false,
)
const perkActivations = computed<PerkActivation[]>(() => roomStore.room?.perkActivations ?? [])

function holderOf(perkCode: string): PerkActivation | undefined {
  return perkActivations.value.find((a) => a.perkCode === perkCode)
}

function iHold(perkCode: string): boolean {
  return holderOf(perkCode)?.userId === userStore.userId
}

function holderNickname(perkCode: string): string {
  const holder = holderOf(perkCode)
  if (!holder) return ''
  if (holder.userId === userStore.userId) return t('common.me')
  return roomStore.room?.players.find((p) => p.userId === holder.userId)?.nickname ?? holder.userId
}

function perkAtSeat(seat: number): PerkActivation | undefined {
  const player = playerAtSeat(seat)
  if (!player) return undefined
  return perkActivations.value.find((a) => a.userId === player.userId)
}

function hasPerkAtSeat(seat: number): boolean {
  return !!perkAtSeat(seat)
}

function perkErrorMessage(err: unknown): string {
  if (axios.isAxiosError(err)) {
    const msg = (err.response?.data as { error?: string } | undefined)?.error
    if (msg) return msg
  }
  return t('room.actionFailed')
}

// Role-pick failures carry a stable code; show its translation, never the backend's English text.
function rolePickErrorMessage(err: unknown): string {
  const code = axios.isAxiosError(err)
    ? (err.response?.data as { code?: string } | undefined)?.code
    : undefined
  const key = `rolePick.errors.${code}`
  return code && i18n.global.te(key) ? t(key) : t('room.actionFailed')
}

async function handleActivatePerk(perkCode: string) {
  if (!roomStore.room) return
  perkError.value = ''
  perkTopUp.value = null
  perkBusy.value = true
  try {
    await roomService.activatePerk(roomStore.room.roomId, perkCode)
    await loadRolePick() // frozen chip
    // PERK_UPDATE lands via STOMP; refresh balance for the panel chip.
    await userStore.refreshWallet()
  } catch (err) {
    perkError.value = (await shortfallMessage(err, perkCode)) ?? perkErrorMessage(err)
  } finally {
    perkBusy.value = false
  }
}

// A too-few-coins refusal: how many are missing, from the balance the server has now.
async function shortfallMessage(err: unknown, perkCode: string): Promise<string | null> {
  const code = axios.isAxiosError(err)
    ? (err.response?.data as { code?: string } | undefined)?.code
    : undefined
  if (code !== 'INSUFFICIENT_CREDITS') return null
  await userStore.refreshWallet()
  const price = perks.value.find((p) => p.perkCode === perkCode)?.priceCredits
  if (price === undefined || userStore.credits === null || price <= userStore.credits) return null
  perkTopUp.value = price
  return t('buy.short', { n: price - userStore.credits })
}

// ── 点将卡 (role pick) ───────────────────────────────────────────────────────
const rolePick = ref<RolePickView | null>(null)
const rolePickBusy = ref(false)
const rolePickError = ref('')
const rolePickLoadFailed = ref(false)
const rolePickLoading = ref(false)
let rolePickSeq = 0 // bumped by each choose; a GET issued before it is stale
const needsRolePick = computed(() => perksEnabled.value && rolePick.value?.choice == null)
const FIRST_NIGHT_PERKS = ['NIGHT1_IMMUNITY', 'NIGHT1_KNIFE_IMMUNITY', 'NIGHT1_POISON_IMMUNITY']
const immunityPrice = computed(
  () =>
    perks.value.find((p) => FIRST_NIGHT_PERKS.includes(p.perkCode) && iHold(p.perkCode))
      ?.priceCredits ?? null,
)

async function loadRolePick() {
  if (!roomStore.room || !perksEnabled.value) return
  const seq = rolePickSeq
  rolePickLoading.value = true
  try {
    const v = await roomService.getRolePick(roomStore.room.roomId)
    if (seq === rolePickSeq) rolePick.value = v
    rolePickLoadFailed.value = false
  } catch {
    rolePickLoadFailed.value = true // gate stays closed; the load-error row offers a retry
  } finally {
    rolePickLoading.value = false
  }
}

async function handleChooseRolePick(choice: RolePickChoice) {
  if (!roomStore.room) return
  rolePickError.value = ''
  rolePickBusy.value = true
  rolePickSeq++
  try {
    rolePick.value = await roomService.chooseRolePick(roomStore.room.roomId, choice)
    rolePickSeq++
    await userStore.refreshWallet()
  } catch (err) {
    rolePickError.value = rolePickErrorMessage(err)
  } finally {
    rolePickBusy.value = false
  }
}

// The host may edit the board (seat counts per camp change) while we wait.
watch(() => {
  const c = roomStore.room?.config
  return c && JSON.stringify([c.totalPlayers, c.wolfCount, c.roles])
}, loadRolePick)

async function handleWithdrawPerk(perkCode: string) {
  if (!roomStore.room) return
  perkError.value = ''
  perkTopUp.value = null
  perkBusy.value = true
  try {
    await roomService.withdrawPerk(roomStore.room.roomId, perkCode)
    await loadRolePick()
    await userStore.refreshWallet()
  } catch (err) {
    perkError.value = perkErrorMessage(err)
  } finally {
    perkBusy.value = false
  }
}

async function handleSeatClick(seat: number) {
  if (!canSelectSeat(seat)) return
  await roomService.claimSeat(seat, roomStore.room!.roomId)
  // Optimistic update: real backend would push ROOM_UPDATE via STOMP
  if (userStore.userId) {
    roomStore.updateSeatIndex(userStore.userId, seat)
  }
}

// Host can kick anyone but themselves, seated or not. Backend also
// validates this server-side; the predicate just controls whether the
// × button renders so the host doesn't see the option on themselves.
function canKickPlayer(player: RoomPlayer): boolean {
  return isHost.value && player.userId !== userStore.userId && !player.isHost
}

function canKick(seat: number): boolean {
  const player = playerAtSeat(seat)
  return !!player && canKickPlayer(player)
}

const unseatedPlayers = computed(
  () => roomStore.room?.players.filter((p) => p.seatIndex == null) ?? [],
)

async function handleKickPlayer(targetUserId: string | undefined) {
  if (!roomStore.room || !targetUserId) return
  try {
    await roomService.kickPlayer(roomStore.room.roomId, targetUserId)
    // STOMP PLAYER_KICKED + ROOM_UPDATE will land via the topic subscription;
    // local store updates from there. No optimistic update — keeps the
    // single source of truth on the server.
  } catch (err) {
    console.error('[RoomView] kick failed', err)
  }
}

async function handleReady(ready: boolean) {
  await roomService.setReady(ready, roomStore.room!.roomId)
  if (userStore.userId) {
    roomStore.updateMyStatus(userStore.userId, ready ? 'READY' : 'NOT_READY')
  }
}

async function handleLeave() {
  const roomId = roomStore.room?.roomId
  try {
    if (roomId) await roomService.leaveRoom(roomId)
  } catch (e) {
    console.warn('[RoomView] leaveRoom failed; leaving locally anyway', e)
  }

  roomStore.clearRoom()
  disconnectStomp()
  router.push({ name: 'lobby' })
}

async function debugToggleReady(userId: string, ready: boolean) {
  await http.post('/debug/ready', { userId, ready })
}

async function debugAddPlayer() {
  await http.post('/debug/room/add-player')
}

async function handleStartGame() {
  if (isMock) {
    await http.post('/debug/game/start')
    return
  }
  if (!roomStore.room) return
  await gameService.startGame(Number(roomStore.room.roomId))
}

// Re-fetch room status on resume/reconnect. Redirect if a game has started,
// otherwise re-sync the WAITING-room player list: the STOMP SimpleBroker does
// NOT replay events sent while our socket was down, so a ready/seat ROOM_UPDATE
// that landed during a disconnect window would otherwise be lost forever and the
// host's ready count / Start button would go stale. Only called from the
// reconnect (onConnect) and resume (useConnectionLifecycle) paths — never on a
// fresh mount — so adopting the server-authoritative player list here is safe.
async function checkActiveGame() {
  if (!roomStore.room) return
  try {
    const room = await roomService.getRoom(roomStore.room.roomId)
    if (room.status === 'IN_GAME' && room.activeGameId) {
      router.push({ name: 'game', params: { gameId: room.activeGameId } })
    } else if (room.status === 'WAITING') {
      roomStore.updatePlayers(room.players)
      roomStore.updateConfig(room.config)
      roomStore.updatePerkActivations(room.perkActivations ?? [])
    }
  } catch {
    /* room may have been deleted — ignore, user can still leave manually */
  }
}

useConnectionLifecycle({
  onResume: () => {
    // iOS Safari may have frozen the WebSocket while we were backgrounded.
    // Force-reconnect so the auto-reconnect path fires `onConnect`, which
    // re-subscribes and calls checkActiveGame for us. If the client is
    // already inactive (initial mount, post-leave), just probe room state.
    const client = getStompClient()
    if (client?.active) {
      client.forceDisconnect()
    } else {
      void checkActiveGame()
    }
  },
})

onMounted(async () => {
  const roomId = route.params.roomId as string
  // Always re-read: a cached room can be from before a game (all READY, or IN_GAME → loop).
  try {
    const room = await roomService.getRoom(roomId)
    roomStore.setRoom(room)
  } catch {
    router.push({ name: 'lobby' })
    return
  }
  loading.value = false

  // Perk catalog + balance for the perk panel; non-fatal if either fails.
  if (perksEnabled.value) {
    try {
      perks.value = await roomService.getPerks()
    } catch {
      /* panel simply stays hidden */
    }
    void userStore.refreshWallet()
    await loadRolePick()
  }

  // Trigger 1 — on mount: if the room already has an active game (page refresh
  // after missing the GAME_STARTED event), redirect immediately.
  if (roomStore.room?.status === 'IN_GAME' && roomStore.room.activeGameId) {
    router.push({ name: 'game', params: { gameId: roomStore.room.activeGameId } })
    return
  }

  if (userStore.token && roomStore.room) {
    const client = createStompClient(userStore.token)
    let isFirstConnect = true
    client.onConnect = () => {
      // Trigger 2 — STOMP reconnect: broker does not replay missed events.
      // Re-check room status on every reconnect to catch a GAME_STARTED we missed.
      if (!isFirstConnect) {
        checkActiveGame()
      }
      isFirstConnect = false

      subscribeToTopic(`/topic/room/${roomStore.room!.roomId}`, (msg: { body: string }) => {
        const data = JSON.parse(msg.body)
        if (data.type === 'ROOM_UPDATE') {
          roomStore.updatePlayers(data.payload.players)
          if (data.payload.config) roomStore.updateConfig(data.payload.config)
          if (data.payload.hostId) roomStore.setHostId(data.payload.hostId)
        }
        if (data.type === 'PERK_UPDATE') {
          roomStore.updatePerkActivations(data.payload.perkActivations)
        }
        if (data.type === 'GAME_STARTED') {
          router.push({ name: 'game', params: { gameId: data.payload.gameId } })
        }
        if (data.type === 'PLAYER_KICKED') {
          // If THIS browser was the kicked player, clear local state and
          // bounce to lobby. The backend has already deleted our row, so
          // any further STOMP/HTTP calls would fail anyway. Other players'
          // browsers ignore this event; the trailing ROOM_UPDATE will
          // refresh their player list.
          if (data.payload.userId === userStore.userId) {
            roomStore.clearRoom()
            disconnectStomp()
            router.push({ name: 'lobby' })
          }
        }
      })
    }
    client.activate()
  }
})

onUnmounted(() => {
  disconnectStomp()
})
</script>

<style scoped>
.room-wrap {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  min-height: 100dvh;
  background: var(--bg);
  padding: 2rem 1rem 1.5rem;
}

.top-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}
.back-btn {
  background: none;
  border: none;
  color: var(--muted);
  font-size: 0.8125rem;
  cursor: pointer;
  font-family: inherit;
  padding: 0;
  min-height: 44px;
  min-width: 44px;
  align-self: flex-start;
  margin-bottom: 0.25rem;
  white-space: nowrap;
}

.room-card {
  background: var(--paper);
  border: 1px solid var(--border);
  border-radius: 1rem;
  padding: 1rem;
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
  flex: 1;
}

.loading {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 1;
  color: var(--muted);
}

.room-title {
  font-size: 1.0625rem;
  font-weight: 500;
  color: var(--text);
  transition: color 0.3s;
}

.room-title-ready {
  color: var(--green);
}

/* Room code block */
.code-card {
  background: var(--card);
  border: 1px solid var(--border-l);
  border-radius: 0.375rem;
  padding: 0.375rem 0.75rem;
  text-align: center;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 0.5rem;
}

.code-lbl {
  font-size: 0.625rem;
  letter-spacing: 0.1em;
  color: var(--muted);
  text-transform: uppercase;
}

.code-num {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.25rem;
  font-weight: 700;
  letter-spacing: 0.25em;
  color: var(--red);
}

/* Player count */
.player-count {
  font-size: 0.6875rem;
  color: var(--muted);
  display: flex;
  align-items: center;
  gap: 0.375rem;
}

.count-sep {
  color: var(--border);
}
.count-ready {
  color: var(--green);
  font-weight: 500;
}
.count-wait {
  color: var(--muted);
}
.not-ready-tag {
  font-size: 0.75rem;
  font-weight: 700;
  color: var(--red);
  line-height: 1.3;
}

/* Grid: 4 columns (default) / 3 / 2 based on nickname length */
.player-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 0.5rem;
  /* Room for the kick × that sits on each card's top-right corner. */
  padding: 0.5rem 0.5rem 0 0;
  margin-bottom: 0.75rem;
  flex: 1;
}

/* Let the kick × sit outside the card instead of on the seat number; the
   name already clips itself (ellipsis), so the card need not. */
.player-grid > .slot-room {
  overflow: visible;
}
.player-grid-3 {
  grid-template-columns: repeat(3, 1fr);
}
.player-grid-2 {
  grid-template-columns: repeat(2, 1fr);
}

/* Status bar */
.status-bar {
  font-size: 0.6875rem;
  padding: 0.5rem 0.625rem;
  border-radius: 0.375rem;
  margin-bottom: 0.75rem;
}

.status-ok {
  background: rgba(45, 106, 63, 0.06);
  border: 1px solid rgba(45, 106, 63, 0.2);
  color: var(--green);
}

.status-wait {
  background: rgba(45, 106, 63, 0.06);
  border: 1px solid rgba(45, 106, 63, 0.2);
  color: var(--muted);
}

.status-neutral {
  background: var(--paper);
  border: 1px solid var(--border-l);
  color: var(--muted);
  text-align: center;
}

/* Footer */
.room-footer {
  margin-top: auto;
}

/* Debug panel */
.debug-panel {
  border: 1px dashed var(--border);
  border-radius: 0.375rem;
  padding: 0.625rem 0.75rem;
  background: rgba(160, 120, 48, 0.04);
}

.debug-title {
  font-size: 0.625rem;
  letter-spacing: 0.1em;
  color: var(--gold);
  text-transform: uppercase;
  margin-bottom: 0.5rem;
}

.debug-list {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}

.debug-row {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  font-size: 0.75rem;
}

.debug-name {
  flex: 1;
  color: var(--text);
}

.debug-status {
  font-size: 0.625rem;
  min-width: 4rem;
  text-align: right;
}

.debug-ready {
  color: var(--green);
}

.debug-not-ready {
  color: var(--muted);
}

.debug-btn {
  background: none;
  border: 1px solid var(--border);
  border-radius: 0.25rem;
  padding: 0.125rem 0.5rem;
  font-size: 0.625rem;
  color: var(--muted);
  cursor: pointer;
  font-family: inherit;
}

.debug-btn:hover {
  border-color: var(--gold);
  color: var(--gold);
}

.debug-divider {
  height: 1px;
  background: var(--border-l);
  margin: 0.375rem 0;
}

.debug-start-btn {
  width: 100%;
  text-align: center;
  color: var(--red);
  border-color: rgba(181, 37, 26, 0.3);
}

.debug-start-btn:hover {
  border-color: var(--red);
  color: var(--red);
}

/* ── Perk panel ──────────────────────────────────────────────────────── */
.perk-panel {
  border: 1px solid var(--border-l);
  border-radius: 0.375rem;
  padding: 0.625rem 0.75rem;
  background: rgba(160, 120, 48, 0.04);
  margin-bottom: 0.75rem;
}

.perk-panel-title {
  font-size: 0.625rem;
  letter-spacing: 0.1em;
  color: var(--gold);
  text-transform: uppercase;
  margin-bottom: 0.5rem;
  display: flex;
  justify-content: space-between;
}

.perk-balance {
  color: var(--gold);
  font-weight: 600;
}

.perk-row {
  display: flex;
  align-items: center;
  gap: 0.5rem;
}

.perk-info {
  display: block;
  flex: 1;
  min-width: 0;
}

.perk-name {
  display: block;
  font-size: 0.75rem;
  font-weight: 600;
  color: var(--text);
}

.perk-desc {
  display: block;
  font-size: 0.625rem;
  color: var(--muted);
  margin-top: 0.125rem;
}

.perk-holder {
  display: block;
  font-size: 0.625rem;
  color: var(--green);
  margin-top: 0.125rem;
}

.perk-btn {
  width: auto;
  padding: 0.375rem 0.625rem;
  font-size: 0.6875rem;
  white-space: nowrap;
  flex-shrink: 0;
}

.perk-card {
  all: unset;
  box-sizing: border-box;
  position: relative;
  display: block;
  width: 100%;
  min-height: 44px;
  padding: 8px 32px 8px 10px;
  border: 1px solid var(--border-l);
  border-radius: 6px;
  background: var(--card);
  cursor: pointer;
  text-align: left;
}

.perk-card + .perk-card {
  margin-top: 0.5rem;
}

.perk-card:focus-visible {
  outline: 2px solid var(--gold);
  outline-offset: 2px;
}

.perk-card.selected {
  border: 1.5px solid var(--gold);
  background: #fbf6ea;
}

.perk-card.taken {
  background: var(--paper);
  cursor: not-allowed;
}

.perk-card.taken .perk-name,
.perk-card.taken .perk-desc {
  color: #a39885;
}

.perk-check {
  position: absolute;
  top: 8px;
  right: 8px;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: var(--gold);
  display: flex;
  align-items: center;
  justify-content: center;
}

.perk-error {
  color: var(--red);
  font-size: 0.6875rem;
  margin: 0.375rem 0 0;
}

.perk-error-row.short {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  background: #fbeeeb;
  border: 1px solid #efcfc9;
  border-radius: 10px;
  padding: 8px 10px;
}

.perk-error-row.short .perk-error {
  font-size: 14px;
  margin: 0;
}

.perk-topup {
  border: 0;
  background: var(--gold);
  color: #fff;
  border-radius: 999px;
  padding: 8px 16px;
  font-family: inherit;
  font-size: 15px;
  font-weight: 700;
  white-space: nowrap;
  min-height: 40px;
  cursor: pointer;
}

/* Shield badge on a seat tile for players holding an active perk. */
.perk-badge {
  position: absolute;
  top: 0.125rem;
  left: 0.125rem;
  font-size: 0.75rem;
  line-height: 1;
  z-index: 1;
}

/* Host-only kick button overlaid on a player's seat card. */
.unseated {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.375rem;
  margin-bottom: 0.75rem;
}
.unseated-title {
  width: 100%;
  font-size: 0.75rem;
  color: var(--muted);
}
.unseated-row {
  display: flex;
  align-items: center;
  gap: 0.25rem;
  padding: 0.25rem 0.25rem 0.25rem 0.625rem;
  border: 1px dashed var(--border);
  border-radius: 999px;
  background: var(--card);
}
.unseated-name {
  font-size: 0.8125rem;
  color: var(--text);
}
.unseated-kick {
  width: 1.75rem;
  height: 1.75rem;
  border-radius: 50%;
  border: 1px solid var(--border);
  background: var(--paper);
  color: var(--red);
  font-size: 1rem;
  line-height: 1;
  cursor: pointer;
  font-family: inherit;
}

.kick-btn {
  position: absolute;
  top: -0.5rem;
  right: -0.5rem;
  width: 1.5rem;
  height: 1.5rem;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  border: 1px solid var(--border);
  background: var(--card);
  color: var(--muted);
  font-size: 0.875rem;
  line-height: 1;
  font-family: inherit;
  cursor: pointer;
  padding: 0;
  z-index: 1;
}
/* Larger tap area than the visible ×; kept under 44px since a kick is
   immediate and the rest of the card is a seat. */
.kick-btn::after {
  content: '';
  position: absolute;
  inset: -8px;
}

.kick-btn:hover {
  border-color: var(--red);
  color: var(--red);
}
</style>
