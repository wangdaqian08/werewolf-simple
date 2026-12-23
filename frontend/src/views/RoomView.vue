<template>
  <div class="room-wrap">
    <!-- Back + language, one row inside the page column -->
    <div v-if="!showSetup" class="top-row">
      <button class="back-btn" data-testid="room-leave-btn" @click="handleLeave">
        {{ $t('room.leave') }}
      </button>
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
          <template v-if="canKick(seat)" #overlay>
            <button
              v-if="canKick(seat)"
              class="kick-btn"
              :data-testid="`kick-player-${seat}`"
              :aria-label="`Kick ${playerAtSeat(seat)?.nickname}`"
              @click.stop="handleKickPlayer(playerAtSeat(seat)?.userId)"
            >
              ×
            </button>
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

      <!-- Perk panel: my cards (×N) and 購買. Nobody sees another player's cards. -->
      <section
        v-if="isWaiting && (perks.length || perkError)"
        class="perk-panel"
        data-testid="perk-panel"
      >
        <div class="perk-panel-title">
          <span>{{ $t('account.perks') }}</span>
          <span v-if="userStore.credits !== null" class="perk-balance" data-testid="perk-balance"
            >◈ {{ userStore.credits }}</span
          >
        </div>
        <p class="perk-sub">{{ $t('room.perkSub') }}</p>
        <p v-if="perksOff" class="perk-off-note" data-testid="perks-off-note">
          {{ $t('room.perksOffNote') }}
        </p>
        <div v-for="perk in perks" :key="perk.perkCode" class="perk-row" :class="{ dim: perksOff }">
          <span class="perk-info">
            <span class="perk-name"
              >{{ perkName(perk.perkCode, perk.name) }} · ◈{{ perk.priceCredits }}</span
            >
            <span class="perk-desc">{{ perkDesc(perk.perkCode, perk.description) }}</span>
          </span>
          <span
            class="perk-count"
            :class="{ zero: !counts[perk.perkCode] }"
            :data-testid="`perk-count-${perk.perkCode}`"
            >×{{ counts[perk.perkCode] ?? 0 }}</span
          >
          <button
            type="button"
            class="perk-buy"
            :data-testid="`perk-buy-${perk.perkCode}`"
            :disabled="perksOff || perkBusy || iAmReady"
            @click="handleBuyPerk(perk.perkCode)"
          >
            {{ $t('room.perkBuy') }}
          </button>
        </div>
        <p v-if="perkBought" class="perk-done" data-testid="perk-success">
          {{ $t('room.perkBought') }}
        </p>
        <div
          v-if="perkError"
          class="perk-error-row"
          :class="{ short: perkTopUp !== null || perkUnconfirmed }"
        >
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
        <div v-if="iAmReady && !perksOff && inventory" class="perk-using" data-testid="perk-using">
          <span>{{ $t('room.perkUsing', { cards: usingText }) }}</span>
          <span class="perk-using-hint">{{ $t('room.perkUsingHint') }}</span>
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
          :disabled="!canStart || needsRolePick || perkBusy"
          class="btn btn-primary"
          data-testid="start-game-btn"
          @click="handleStartGame"
        >
          {{ $t('room.startGame') }}
        </button>
        <!-- Guest: ready toggle (disabled until a seat number is picked,
             and while a perk request is on its way) -->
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
          <button
            v-else
            class="btn btn-outline"
            data-testid="undo-ready-btn"
            @click="handleReady(false)"
          >
            {{ $t('room.undoReady') }}
          </button>
        </template>
      </div>
    </div>
    <BuyCreditsSheet v-if="buyFor !== null" :need="buyFor" @close="buyFor = null" />
    <PerkChooseSheet
      v-if="sheetFor"
      :perks="perks"
      :counts="counts"
      :chosen="inventory?.chosen ?? []"
      :busy="choosing"
      :error="sheetError"
      :confirm-label="sheetFor === 'start' ? $t('room.startGame') : $t('perkSheet.confirmReady')"
      @confirm="handleConfirmPerks"
      @close="sheetFor = null"
    />
  </div>
</template>

<script lang="ts" setup>
import { i18n, t } from '@/i18n'
import axios from 'axios'
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import http from '@/services/http'
import BuyCreditsSheet from '@/components/BuyCreditsSheet.vue'
import RolePickPanel from '@/components/RolePickPanel.vue'
import PerkChooseSheet from '@/components/PerkChooseSheet.vue'
import type { Perk, PerkInventory, RolePickChoice, RolePickView, RoomPlayer } from '@/types'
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
import { perkDesc, perkName } from '@/utils/perkText'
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
// My cards, always as the server last answered (mount, buy, choose, 準備).
const inventory = ref<PerkInventory | null>(null)
const perkBusy = ref(false)
const perkError = ref('')
const perkBought = ref(false) // 「購買成功」 after the server's answer
const perkUnconfirmed = ref(false) // no answer twice: shown in the box, like the prototype
// Set after a too-few-coins refusal: the price the 去充值 button buys for.
const perkTopUp = ref<number | null>(null)
// The price the buy sheet was opened for; null = closed.
const buyFor = ref<number | null>(null)
// The choose sheet is open for 準備 or for 開始遊戲; null = closed.
const sheetFor = ref<'ready' | 'start' | null>(null)
const sheetError = ref('')
const choosing = ref(false)

const isWaiting = computed(() => roomStore.room?.status === 'WAITING')
const perksOff = computed(() => roomStore.room?.config.perksAllowed === false)
const perksEnabled = computed(() => isWaiting.value && !perksOff.value)
// The host turned perks off: a buy message no longer applies (the prototype clears it too).
watch(perksOff, (off) => {
  if (!off) return
  perkBought.value = false
  perkUnconfirmed.value = false
  perkError.value = ''
  perkTopUp.value = null
})

// A chosen card is still mine until the game uses it, so it counts.
const counts = computed<Record<string, number>>(() => {
  const inv = inventory.value
  if (!inv) return {}
  return Object.fromEntries(
    perks.value.map((p) => [
      p.perkCode,
      (inv.owned[p.perkCode] ?? 0) + (inv.chosen.includes(p.perkCode) ? 1 : 0),
    ]),
  )
})
const usingText = computed(() => {
  const names = (inventory.value?.chosen ?? []).map((c) =>
    perkName(c, perks.value.find((p) => p.perkCode === c)?.name ?? c),
  )
  return names.length ? names.join(' ＋ ') : t('room.perkUsingNone')
})

// Perk failures carry a stable code; show its translation, never the backend's English text.
function perkErrorMessage(err: unknown): string {
  const code = axios.isAxiosError(err)
    ? (err.response?.data as { code?: string } | undefined)?.code
    : undefined
  const key = `room.perkErrors.${code}`
  return code && i18n.global.te(key) ? t(key) : t('room.actionFailed')
}

// Role-pick failures carry a stable code; show its translation, never the backend's English text.
function rolePickErrorMessage(err: unknown): string {
  const code = axios.isAxiosError(err)
    ? (err.response?.data as { code?: string } | undefined)?.code
    : undefined
  const key = `rolePick.errors.${code}`
  return code && i18n.global.te(key) ? t(key) : t('room.actionFailed')
}

// One id per buy. A buy with no answer may have gone through, so its retry sends the same id and
// the server charges once; any answer ends the buy. Kept in sessionStorage so a reload keeps it,
// per player, so another login in the same tab never takes or ends it.
const BUY_IDS_KEY = `perkBuyIds:${userStore.userId}`
const buyIds: Record<string, string> = readBuyIds()
// Storage may hold anything or refuse to work; a buy must never depend on it.
function readBuyIds(): Record<string, string> {
  try {
    const v: unknown = JSON.parse(sessionStorage.getItem(BUY_IDS_KEY) ?? '{}')
    if (!v || typeof v !== 'object' || Array.isArray(v)) return {}
    return Object.fromEntries(Object.entries(v).filter(([, id]) => typeof id === 'string'))
  } catch {
    return {}
  }
}
function saveBuyIds() {
  try {
    if (Object.keys(buyIds).length) sessionStorage.setItem(BUY_IDS_KEY, JSON.stringify(buyIds))
    else sessionStorage.removeItem(BUY_IDS_KEY)
  } catch {
    // storage blocked or full: only the memory across a reload is lost
  }
}

// No answer (network, timeout) or a 5xx (a gateway may have cut a buy that went through).
const outcomeUnknown = (err: unknown) =>
  !axios.isAxiosError(err) || !err.response || err.response.status >= 500

async function handleBuyPerk(perkCode: string) {
  if (!roomStore.room) return
  const roomId = roomStore.room.roomId
  perkError.value = ''
  perkBought.value = false
  perkUnconfirmed.value = false
  perkTopUp.value = null
  perkBusy.value = true
  // randomUUID exists only on https and localhost; a dev build on a LAN address has no crypto.randomUUID.
  const requestId = (buyIds[perkCode] ??=
    crypto.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(36).slice(2)}`)
  saveBuyIds()
  const send = () => roomService.buyPerk(roomId, perkCode, requestId)
  try {
    // No answer: ask again at once with the same id; the server answers without charging twice.
    inventory.value = await send().catch((err) =>
      outcomeUnknown(err) ? send() : Promise.reject(err),
    )
    delete buyIds[perkCode]
    saveBuyIds()
    perkBought.value = true
    await userStore.refreshWallet()
  } catch (err) {
    if (outcomeUnknown(err)) {
      perkError.value = t('room.perkUnconfirmed')
      perkUnconfirmed.value = true
      await Promise.all([
        roomService.getPerkInventory(roomId).then(
          (v) => (inventory.value = v),
          () => {},
        ),
        userStore.refreshWallet(),
      ])
      return
    }
    delete buyIds[perkCode]
    saveBuyIds()
    perkError.value = (await shortfallMessage(err, perkCode)) ?? perkErrorMessage(err)
  } finally {
    perkBusy.value = false
  }
}

// 準備 / 開始遊戲: read my cards fresh; with a card, the sheet saves the choice first.
async function beginWithPerks(then: 'ready' | 'start') {
  if (!roomStore.room) return
  if (perksOff.value) return finish(then)
  perkError.value = ''
  perkBought.value = false
  perkUnconfirmed.value = false
  perkTopUp.value = null
  perkBusy.value = true
  try {
    if (!perks.value.length) perks.value = await roomService.getPerks()
    inventory.value = await roomService.getPerkInventory(roomStore.room.roomId)
  } catch {
    perkError.value = t('room.perkLoadFailed')
    return
  } finally {
    perkBusy.value = false
  }
  if (Object.values(counts.value).some((n) => n > 0)) {
    sheetError.value = ''
    sheetFor.value = then
  } else {
    await finish(then)
  }
}

async function handleConfirmPerks(codes: string[]) {
  if (!roomStore.room || choosing.value) return
  choosing.value = true
  sheetError.value = ''
  try {
    inventory.value = await roomService.choosePerks(roomStore.room.roomId, codes)
  } catch (err) {
    sheetError.value = perkErrorMessage(err)
    return
  } finally {
    choosing.value = false
  }
  const then = sheetFor.value
  sheetFor.value = null
  if (then) await finish(then)
}

async function finish(then: 'ready' | 'start') {
  if (then === 'ready') await sendReady(true)
  else if (roomStore.room) await gameService.startGame(Number(roomStore.room.roomId))
}

// A too-few-coins refusal: how many are missing, from the balance the server has now.
async function shortfallMessage(err: unknown, perkCode: string): Promise<string | null> {
  const code = axios.isAxiosError(err)
    ? (err.response?.data as { code?: string } | undefined)?.code
    : undefined
  if (code !== 'INSUFFICIENT_CREDITS') return null
  if (!(await userStore.refreshWallet())) return t('buy.shortUnknown')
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

function handleReady(ready: boolean) {
  return ready ? beginWithPerks('ready') : sendReady(false)
}

async function sendReady(ready: boolean) {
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
  await beginWithPerks('start')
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

  // Perk catalog, my cards and balance for the perk panel; non-fatal if any fails.
  if (isWaiting.value) {
    try {
      perks.value = await roomService.getPerks()
      inventory.value = await roomService.getPerkInventory(roomId)
    } catch {
      /* panel hidden or without counts; 準備 reads the cards again */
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
  border-radius: 14px;
  padding: 12px;
  background: #f3ece0;
  margin-bottom: 0.75rem;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.perk-panel-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--gold);
  display: flex;
  justify-content: space-between;
  align-items: baseline;
}

.perk-balance {
  color: var(--gold);
  font-weight: 700;
}

.perk-sub {
  margin: 0;
  font-size: 12px;
  color: var(--muted);
}

.perk-off-note {
  margin: 0;
  font-size: 13px;
  color: var(--muted);
  background: #ebe4d6;
  border-radius: 8px;
  padding: 8px 10px;
}

.perk-row {
  display: flex;
  align-items: center;
  gap: 10px;
  background: var(--card);
  border: 1px solid var(--border-l);
  border-radius: 10px;
  padding: 9px 10px;
}

.perk-row.dim {
  opacity: 0.55;
}

.perk-info {
  display: block;
  flex: 1;
  min-width: 0;
}

.perk-name {
  display: block;
  font-size: 15px;
  font-weight: 700;
  color: var(--text);
}

.perk-desc {
  display: block;
  font-size: 12px;
  color: var(--muted);
}

.perk-count {
  font-size: 12px;
  font-weight: 700;
  color: var(--green);
  background: #e7f1ea;
  border-radius: 999px;
  padding: 2px 8px;
  white-space: nowrap;
}

.perk-count.zero {
  color: var(--muted);
  background: #eee8dc;
}

.perk-buy {
  border: 1px solid var(--gold);
  background: #fff;
  color: var(--gold);
  border-radius: 999px;
  padding: 6px 12px;
  font-family: inherit;
  font-size: 14px;
  font-weight: 700;
  white-space: nowrap;
  min-height: 36px;
  cursor: pointer;
}

.perk-buy:disabled {
  opacity: 0.45;
  filter: grayscale(1);
  cursor: not-allowed;
}

.perk-using {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  background: #fbf5e6;
  border: 1px solid #ecd9a6;
  border-radius: 10px;
  padding: 8px 10px;
  font-size: 14px;
}

.perk-using-hint {
  font-size: 12px;
  color: var(--muted);
  white-space: nowrap;
}

.perk-btn {
  width: auto;
  padding: 0.375rem 0.625rem;
  font-size: 0.6875rem;
  white-space: nowrap;
  flex-shrink: 0;
}

.perk-error {
  color: var(--red);
  font-size: 0.6875rem;
  margin: 0.375rem 0 0;
}

.perk-done {
  margin: 0.375rem 0 0;
  background: #e7f1ea;
  border: 1px solid #c5dccb;
  border-radius: 10px;
  padding: 8px 10px;
  color: var(--green);
  font-size: 14px;
  font-weight: 700;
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
