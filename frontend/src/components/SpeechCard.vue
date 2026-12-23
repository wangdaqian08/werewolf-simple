<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import type { SpeechState, SpeechStatus, TimerState, VipLock } from '@/types'
import SpeechIcon from '@/components/SpeechIcon.vue'
import BuyCreditsSheet from '@/components/BuyCreditsSheet.vue'
import { useVipUnlock } from '@/composables/useVipUnlock'
import { useGameStore } from '@/stores/gameStore'

// The speech card of the sheriff campaign, the day discussion and the PK speeches: who
// speaks, the countdown, the order. It only draws the state and reports taps; the backend
// decides whose turn it is and whether a tap is allowed. The one exception is the VIP lock:
// a speaker who is not a VIP buys 本局VIP here, through the same buy as the notes sheet.
const props = withDefaults(
  defineProps<{
    speech: SpeechState
    timer: TimerState | null
    presets?: number[]
    /** From the backend, to a speaker who is not a VIP: the VIP lengths, locked, and the price. */
    vipLock?: VipLock | null
    myUserId: string
    isHost: boolean
    /** Choosing the day order: I am the one who sets it. */
    canChoose?: boolean
    /** Choosing: the next thing to do, as the card's title. */
    hint?: string
    /** Choosing: a seat must be tapped before the two orders are offered; [tapped] once it is. */
    needTap?: boolean
    tapped?: boolean
    /** Choosing: the seats in the order of the option I picked, or null before one is picked. */
    preview?: number[] | null
    /** Choosing: how many speakers there will be, and the seat that always comes last (the sheriff). */
    slots?: number
    lastSeat?: number | null
  }>(),
  {
    presets: () => [],
    vipLock: null,
    canChoose: false,
    hint: '',
    needTap: false,
    tapped: false,
    preview: null,
    slots: 0,
    lastSeat: null,
  },
)

const emit = defineEmits<{
  start: [seconds: number]
  pause: []
  resume: []
  end: []
}>()

const URGENT_THRESHOLD_MS = 10_000
const END_CONFIRM_MS = 3_000
const END_ARM_MS = 400
const HOLD_MS = 2_000

const ending = ref(false)
// RUNNING / PAUSED follow the timer, which arrives by its own event before any state refetch.
const status = computed<SpeechStatus>(() => {
  if (props.speech.status === 'CHOOSING' || props.speech.status === 'DONE')
    return props.speech.status
  // Time is up but the next speaker is not here yet: still this speaker's turn, at 0:00.
  if (props.timer?.running || ending.value) return 'RUNNING'
  if (props.timer?.paused) return 'PAUSED'
  return 'WAITING'
})

const current = computed(() => props.speech.order[props.speech.currentIdx] ?? null)
const isSpeaker = computed(() => current.value?.userId === props.myUserId)
const canAct = computed(() => props.isHost || isSpeaker.value)
const chooserSeat = computed(() => props.lastSeat != null)

// ── Countdown: snapshot + local tick, like the server sent it ────────────────
const snapshotRemainingMs = ref(props.timer?.remainingMs ?? 0)
const snapshotAt = ref(Date.now())
const localRemaining = ref(props.timer?.remainingMs ?? 0)
let intervalId = 0

// The buttons hold still between a tap (or the clock stopping) and the server's answer, so a
// double tap is not sent twice and nobody starts the next speaker's clock on the old screen.
// The time limit is only a way out when no answer comes.
const hold = ref(false)
let holdTimer = 0
function holdButtons() {
  release()
  hold.value = true
  holdTimer = window.setTimeout(() => (hold.value = false), HOLD_MS)
}
function release() {
  hold.value = false
  ending.value = false
  if (holdTimer) clearTimeout(holdTimer)
  holdTimer = 0
}
onUnmounted(release)
function act(send: () => void) {
  if (hold.value) return
  holdButtons()
  send()
}
// A new snapshot is shown as it is; only the ticking rolls the digits.
let plainDigits = false
let speechJustChanged = false

function stopTicking() {
  if (intervalId) clearInterval(intervalId)
  intervalId = 0
}

watch(
  () =>
    [
      props.timer?.remainingMs ?? 0,
      props.timer?.running ?? false,
      props.timer?.paused ?? false,
    ] as const,
  ([remaining, running, paused], old) => {
    // Clock stopped: the next speaker arrives with the state refetch that follows.
    // (If that state came in the same update, there is nothing to wait for.)
    if (old && (old[1] || old[2]) && !running && !paused && !speechJustChanged) {
      holdButtons()
      ending.value = true
    } else release()
    plainDigits = true
    void nextTick(() => (plainDigits = false))
    snapshotRemainingMs.value = remaining
    snapshotAt.value = Date.now()
    localRemaining.value = remaining
    stopTicking()
    if (running) {
      intervalId = window.setInterval(() => {
        localRemaining.value = Math.max(
          0,
          snapshotRemainingMs.value - (Date.now() - snapshotAt.value),
        )
      }, 200)
    }
  },
  { immediate: true },
)
onUnmounted(stopTicking)
watch(
  () => props.speech,
  () => {
    speechJustChanged = true
    void nextTick(() => (speechJustChanged = false))
    release()
  },
)

const urgent = computed(
  () =>
    status.value === 'RUNNING' &&
    localRemaining.value > 0 &&
    localRemaining.value <= URGENT_THRESHOLD_MS,
)

function fmt(ms: number): string {
  const s = Math.ceil(ms / 1000)
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}
const label = computed(() => fmt(localRemaining.value))

// ── Rolling digits ───────────────────────────────────────────────────────────
// Only the digits that changed roll: the old one out downward, the new one in from above
// a moment later. When several change at once (1:00 → 0:59) they go right to left, 90 ms
// apart, like an odometer. `ver` re-keys the spans so the CSS animation restarts.
interface Cell {
  colon: boolean
  cur: string
  prev: string
  ver: number
  delay: number
}
const STAGGER_MS = 90
const cells = ref<Cell[]>([])
watch(
  label,
  (t, old) => {
    if (plainDigits || !old || old.length !== t.length || cells.value.length !== t.length) {
      cells.value = t
        .split('')
        .map((c) => ({ colon: c === ':', cur: c, prev: '', ver: 0, delay: 0 }))
      return
    }
    let step = 0
    for (let i = t.length - 1; i >= 0; i--) {
      const cell = cells.value[i]
      const next = t.charAt(i)
      if (!cell || cell.colon || cell.cur === next) continue
      cells.value[i] = {
        colon: false,
        cur: next,
        prev: cell.cur,
        ver: cell.ver + 1,
        delay: step++ * STAGGER_MS,
      }
    }
  },
  { immediate: true },
)

// ── The VIP lock: first tap asks with the price, the second pays; nothing starts by itself ──
const gameStore = useGameStore()
const vip = useVipUnlock(() => Number(gameStore.state?.gameId ?? 0))
const vipConfirming = vip.confirming
const vipBuying = vip.buying
const vipError = vip.error
const vipTopUp = vip.topUpPrice
// Bought on this card: say so until the speech starts or the turn passes.
const vipNow = ref(false)
// The price the buy sheet was opened for; null = closed.
const buyFor = ref<number | null>(null)
async function onVip() {
  if (await vip.tap(props.vipLock?.price ?? null)) vipNow.value = true
}

// ── Force-end needs a second tap; it sits next to Pause and cannot be undone ──
const confirmingEnd = ref(false)
let confirmTimer = 0
// A double tap is one tap: the confirm button is dead for a moment after it appears.
const arming = ref(false)
function onEnd() {
  if (!confirmingEnd.value) {
    confirmingEnd.value = true
    arming.value = true
    window.setTimeout(() => (arming.value = false), END_ARM_MS)
    confirmTimer = window.setTimeout(() => (confirmingEnd.value = false), END_CONFIRM_MS)
    return
  }
  clearEndConfirm()
  act(() => emit('end'))
}
function clearEndConfirm() {
  confirmingEnd.value = false
  if (confirmTimer) clearTimeout(confirmTimer)
  confirmTimer = 0
}
onUnmounted(clearEndConfirm)

// ── "Seat N finished" under the next speaker, until that one starts ──────────
const endedSeat = ref<number | null>(null)
watch(
  () => props.speech.currentIdx,
  (idx, old) => {
    clearEndConfirm()
    vip.reset()
    vipNow.value = false
    endedSeat.value =
      old !== undefined && idx > old ? (props.speech.order[old]?.seatIndex ?? null) : null
  },
)
watch(status, (s) => {
  if (s === 'RUNNING') {
    endedSeat.value = null
    vipNow.value = false
  }
  if (s !== 'RUNNING' && s !== 'PAUSED') clearEndConfirm()
})

function seatState(idx: number, out: boolean): 'out' | 'current' | 'done' | 'pending' {
  if (out) return 'out'
  if (status.value === 'DONE' || idx < props.speech.currentIdx) return 'done'
  return idx === props.speech.currentIdx ? 'current' : 'pending'
}
</script>

<template>
  <section
    :class="['speech', `speech-${status.toLowerCase()}`, { 'speech-urgent': urgent }]"
    data-testid="speech-card"
    :data-status="status"
    :data-stage="speech.stage"
  >
    <!-- Choosing the day order -->
    <template v-if="status === 'CHOOSING'">
      <div class="speech-label"><span class="speech-dot" />{{ $t('speech.order') }}</div>
      <template v-if="canChoose">
        <div class="speech-who" data-testid="speech-order-hint">{{ hint }}</div>
        <!-- The steps, shown by shape and motion: tap a seat (only when one is needed), pick a side, confirm. -->
        <div class="speech-steps" aria-hidden="true">
          <template v-if="needTap">
            <i :class="tapped ? 'ok' : 'on'"><SpeechIcon name="tap" /></i>
            <u :class="{ ok: tapped }" />
          </template>
          <i :class="preview ? 'ok' : !needTap || tapped ? 'on' : ''"><SpeechIcon name="sort" /></i>
          <u :class="{ ok: preview }" />
          <i :class="{ on: preview }"><SpeechIcon name="check" /></i>
        </div>
        <div v-if="preview" class="speech-order" data-testid="speech-order-preview">
          <template v-for="(seat, i) in preview" :key="seat">
            <SpeechIcon v-if="i > 0" name="arrow" class="speech-arrow" />
            <span :class="['speech-n', { 'speech-n-current': i === 0 }]">{{ seat }}</span>
          </template>
        </div>
        <div v-else class="speech-order" data-testid="speech-order-skeleton">
          <span class="speech-n speech-slot">?</span>
          <template v-for="i in Math.max(0, slots - 1 - (lastSeat != null ? 1 : 0))" :key="i">
            <SpeechIcon name="arrow" class="speech-arrow" />
            <span class="speech-n speech-ghost" />
          </template>
          <template v-if="lastSeat != null">
            <SpeechIcon name="arrow" class="speech-arrow" />
            <span class="speech-n">{{ lastSeat }}</span>
          </template>
        </div>
      </template>
      <div v-else class="speech-who" data-testid="speech-wait-chooser">
        {{
          $t('speech.waitChooser', {
            who: chooserSeat ? $t('speech.sheriffSeat', { n: lastSeat }) : $t('speech.host'),
          })
        }}
      </div>
    </template>

    <!-- Every speech is over -->
    <template v-else-if="status === 'DONE'">
      <div class="speech-label"><span class="speech-dot" />{{ $t('speech.order') }}</div>
      <div class="speech-who" data-testid="speech-done">{{ $t('speech.done') }}</div>
    </template>

    <!-- A speaker: waiting to start, running or paused -->
    <template v-else-if="current">
      <div class="speech-label">
        <span class="speech-dot" />{{
          status === 'WAITING' ? $t('speech.next') : $t('speech.speaking')
        }}
      </div>
      <div
        :key="current.userId"
        class="speech-who speech-enter"
        data-testid="speech-current-speaker"
        :data-seat="current.seatIndex"
      >
        <b>{{ $t('common.seat', { n: current.seatIndex }) }}</b> · {{ current.nickname }}
      </div>
      <div
        :key="status === 'WAITING' ? 'idle' : current.userId"
        :class="['speech-time', { 'speech-enter': status !== 'WAITING' }]"
        data-testid="phase-countdown"
        :data-remaining-ms="status === 'WAITING' ? 0 : localRemaining"
        role="timer"
        :aria-label="status === 'WAITING' ? undefined : label"
      >
        <template v-if="status === 'WAITING'">–:––</template>
        <template v-for="(cell, i) in cells" v-else :key="i">
          <span v-if="cell.colon" class="speech-colon">:</span>
          <span v-else class="speech-dg" :style="{ '--d': `${cell.delay}ms` }">
            <span v-if="cell.ver > 0" :key="`o${cell.ver}`" class="speech-dg-out">{{
              cell.prev
            }}</span>
            <span :key="`i${cell.ver}`" :class="{ 'speech-dg-in': cell.ver > 0 }">{{
              cell.cur
            }}</span>
          </span>
        </template>
      </div>

      <div class="speech-status" aria-live="polite">
        <span v-if="status === 'WAITING' && endedSeat != null" class="speech-tag speech-tag-red">
          {{ $t('speech.ended', { n: endedSeat }) }}
        </span>
        <span
          v-if="status === 'WAITING' && !canAct"
          class="speech-tag"
          data-testid="speech-wait-start"
        >
          <SpeechIcon name="clock" />{{ $t('speech.waitStart', { n: current.seatIndex }) }}
        </span>
        <span v-if="status === 'PAUSED'" class="speech-tag" data-testid="speech-paused">
          <SpeechIcon name="pause" />{{ $t('speech.paused') }}
        </span>
        <span
          v-if="status === 'WAITING' && vipNow && !vipLock"
          class="speech-tag speech-tag-green"
          data-testid="speech-vip-now"
          >{{ $t('speech.vipNow') }}</span
        >
      </div>

      <div v-if="canAct" class="speech-btns">
        <template v-if="status === 'WAITING'">
          <button
            v-for="seconds in presets"
            :key="seconds"
            type="button"
            class="btn btn-gold speech-btn"
            :data-testid="`speech-start-${seconds}`"
            :disabled="hold"
            @click="act(() => emit('start', seconds))"
          >
            <SpeechIcon name="play" />{{ $t('speech.start') }}
            <span class="speech-btn-time">{{ fmt(seconds * 1000) }}</span>
          </button>
          <button
            v-if="vipLock"
            type="button"
            :class="['btn speech-btn', vipConfirming ? 'btn-gold' : 'speech-btn-vip']"
            data-testid="speech-vip-lock"
            :disabled="vipBuying"
            @click="onVip"
          >
            <template v-if="vipConfirming || vipBuying">{{
              $t('notes.unlockConfirm', { n: vipLock.price })
            }}</template>
            <template v-else>
              🔒 {{ $t('speech.vipLocked') }}
              <span class="speech-btn-time">{{
                vipLock.seconds.map((s) => fmt(s * 1000)).join(' / ')
              }}</span>
            </template>
          </button>
        </template>
        <button
          v-else-if="status === 'RUNNING'"
          type="button"
          class="btn btn-secondary speech-btn"
          data-testid="speech-pause"
          :disabled="hold"
          @click="act(() => emit('pause'))"
        >
          <SpeechIcon name="pause" />{{ $t('speech.pause') }}
        </button>
        <button
          v-else
          type="button"
          class="btn btn-gold speech-btn"
          data-testid="speech-resume"
          :disabled="hold"
          @click="act(() => emit('resume'))"
        >
          <SpeechIcon name="play" />{{ $t('speech.resume') }}
        </button>
        <button
          v-if="isHost && status !== 'WAITING'"
          type="button"
          :class="['btn speech-btn', confirmingEnd ? 'btn-primary' : 'speech-btn-end']"
          :data-testid="confirmingEnd ? 'speech-end-confirm' : 'speech-end'"
          :disabled="hold || (confirmingEnd && arming)"
          @click="onEnd"
        >
          <SpeechIcon :name="confirmingEnd ? 'check' : 'end'" />
          {{ confirmingEnd ? $t('speech.endConfirm') : $t('speech.end') }}
        </button>
      </div>
    </template>

    <!-- The host's card learns of the purchase only when the host's page reads the state again. -->
    <div
      v-if="status === 'WAITING' && vipNow && !vipLock && !isHost"
      class="speech-vip-note"
      data-testid="speech-vip-host-reload"
    >
      {{ $t('speech.vipHostReload') }}
    </div>
    <template v-if="vipLock && canAct && status === 'WAITING'">
      <div v-if="vipConfirming || vipBuying" class="speech-vip-note" data-testid="speech-vip-gives">
        {{ $t('notes.vipGives') }}
      </div>
      <div v-else-if="vipError" class="speech-vip-err">
        <span data-testid="speech-vip-error">{{ vipError }}</span>
        <button
          v-if="vipTopUp !== null"
          type="button"
          class="speech-vip-topup"
          data-testid="speech-vip-topup"
          @click="buyFor = vipTopUp"
        >
          {{ $t('buy.topUp') }}
        </button>
      </div>
    </template>

    <!-- The order: current = gold pill, finished = grey strike, out = red ✕, me = red dot -->
    <div v-if="speech.order.length" class="speech-order" data-testid="speech-order">
      <template v-for="(seat, i) in speech.order" :key="seat.userId">
        <SpeechIcon v-if="i > 0" name="arrow" class="speech-arrow" />
        <span
          :class="[
            'speech-n',
            `speech-n-${seatState(i, seat.out)}`,
            { 'speech-n-me': seat.userId === myUserId },
          ]"
          :data-testid="`speech-order-seat-${seat.seatIndex}`"
          :data-state="seatState(i, seat.out)"
        >
          {{ seat.seatIndex }}<SpeechIcon v-if="seat.out" name="x" class="speech-x" />
        </span>
      </template>
    </div>
    <!-- Teleports to body; inside the section so the card keeps one root (a parent's class falls through). -->
    <BuyCreditsSheet v-if="buyFor !== null" :need="buyFor" in-game @close="buyFor = null" />
  </section>
</template>

<style scoped>
.speech {
  position: relative;
  margin: 2px 14px 8px;
  padding: 12px 14px 10px;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  box-shadow:
    0 1px 2px rgba(42, 31, 20, 0.05),
    0 4px 14px rgba(42, 31, 20, 0.06);
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  column-gap: 10px;
  align-items: center;
  overflow: hidden;
}
/* The left edge shows the state at a glance: gold while running, red in the last 10 s. */
.speech::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 4px;
  background: var(--border-l);
  transition: background 0.3s;
}
.speech-running::before {
  background: var(--gold);
}
.speech-urgent::before {
  background: var(--red);
}

.speech-label {
  grid-column: 1;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  letter-spacing: 2px;
  color: var(--muted);
}
.speech-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  border: 1.5px solid var(--muted);
}
.speech-running .speech-dot {
  background: var(--gold);
  border-color: var(--gold);
  animation: speech-ring 1.6s ease-out infinite;
}
.speech-urgent .speech-dot {
  background: var(--red);
  border-color: var(--red);
}
.speech-paused .speech-dot {
  background: var(--muted);
}

.speech-who {
  grid-column: 1;
  min-width: 0;
  overflow-wrap: anywhere;
  font-family: 'Noto Serif SC', serif;
  font-weight: 700;
  font-size: 20px;
  line-height: 1.3;
  color: var(--text);
}
.speech-who b {
  color: var(--gold);
  font-weight: 900;
}

.speech-time {
  grid-column: 2;
  grid-row: 1 / 3;
  display: flex;
  align-items: center;
  font-family: 'Noto Serif SC', serif;
  font-weight: 900;
  font-size: 56px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  color: var(--ink);
  transition: color 0.3s;
}
.speech-waiting .speech-time {
  color: var(--border);
  font-family: 'Noto Sans SC', sans-serif;
  font-weight: 400;
  font-size: 40px;
  letter-spacing: 3px;
}
.speech-paused .speech-time {
  color: var(--muted);
}
.speech-urgent .speech-time {
  color: var(--red);
  animation: speech-pulse 1s ease-in-out infinite;
}
.speech-colon {
  display: inline-block;
  width: 0.32em;
  text-align: center;
  transform: translateY(-0.06em);
}
.speech-running .speech-colon {
  animation: speech-blink 1s ease-in-out infinite;
}
.speech-enter {
  animation: speech-enter 0.35s cubic-bezier(0.2, 0.8, 0.3, 1) both;
}

/* Rolling digits: 0.2 s out, then 0.2 s in starting 0.12 s later, so the two digits are on
   screen together for only 0.08 s. --d staggers digits that change at the same time. */
.speech-dg {
  position: relative;
  display: inline-block;
  overflow: hidden;
  height: 1em;
  width: 0.6em;
  text-align: center;
}
.speech-dg span {
  display: block;
  height: 1em;
}
.speech-dg-out {
  position: absolute;
  inset: 0;
  animation: speech-roll-out 0.2s var(--d, 0ms) ease-in forwards;
}
.speech-dg-in {
  animation: speech-roll-in 0.2s calc(var(--d, 0ms) + 0.12s) cubic-bezier(0.2, 0.9, 0.3, 1.1) both;
}

.speech-status,
.speech-btns,
.speech-order,
.speech-steps + .speech-order {
  grid-column: 1 / -1;
}
.speech-status {
  font-size: 13px;
  color: var(--muted);
}
.speech-status:empty {
  display: none;
}
.speech-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin: 4px 6px 0 0;
  border: 1px solid var(--border);
  border-radius: 999px;
  padding: 1px 10px;
  background: var(--paper);
}
.speech-tag-red {
  color: var(--red);
  border-color: rgba(181, 37, 26, 0.35);
  background: rgba(181, 37, 26, 0.06);
}

.speech-btns {
  display: flex;
  gap: 8px;
  margin-top: 10px;
}
.speech-btn {
  flex: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 46px;
  border-radius: 10px;
  font-size: 16px;
  font-weight: 700;
}
.speech-btn-time {
  font-family: 'Noto Serif SC', serif;
  font-size: 15px;
  font-variant-numeric: tabular-nums;
  opacity: 0.92;
}
/* The VIP length, locked: the gold family, outlined and dashed. */
.speech-btn-vip {
  background: #fff;
  color: var(--gold);
  border: 1px dashed var(--gold);
}
.speech-tag-green {
  color: var(--green);
  border-color: rgba(45, 106, 63, 0.35);
  background: rgba(45, 106, 63, 0.06);
}
.speech-vip-note,
.speech-vip-err {
  grid-column: 1 / -1;
  margin-top: 8px;
  font-size: 13px;
}
.speech-vip-note {
  color: var(--muted);
  text-align: center;
}
/* Same look as the shortfall line under the notes lock. */
.speech-vip-err {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  background: #fbeeeb;
  border: 1px solid #efcfc9;
  border-radius: 10px;
  padding: 8px 10px;
  font-size: 14px;
  color: var(--red);
}
.speech-vip-topup {
  border: 0;
  background: var(--gold);
  color: #fff;
  border-radius: 999px;
  padding: 8px 16px;
  font-size: 15px;
  font-weight: 700;
  white-space: nowrap;
  min-height: 40px;
  cursor: pointer;
}
.speech-btn-end {
  background: #fff;
  color: var(--red);
  border: 1px solid rgba(181, 37, 26, 0.4);
}

.speech-order {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  align-items: center;
  row-gap: 4px;
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed var(--border-l);
  font-family: 'Noto Serif SC', serif;
  font-size: 15px;
  font-weight: 700;
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
  color: var(--text);
}
.speech-n {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 24px;
}
.speech-arrow {
  width: 13px;
  height: 13px;
  margin: 0 2px;
  color: var(--border);
}
.speech-n-done {
  color: var(--border);
  text-decoration: line-through;
  text-decoration-thickness: 2px;
}
.speech-n-current {
  min-width: 32px;
  padding: 0 9px;
  border-radius: 999px;
  background: var(--gold);
  color: #fff;
  font-size: 16px;
  font-weight: 900;
  box-shadow: 0 2px 6px rgba(160, 120, 48, 0.35);
}
.speech-n-out {
  color: var(--red);
  opacity: 0.8;
}
.speech-x {
  width: 9px;
  height: 9px;
  align-self: flex-start;
  margin: 3px 0 0 1px;
  stroke-width: 3.4;
}
.speech-n-me::after {
  content: '';
  position: absolute;
  left: 50%;
  bottom: -4px;
  width: 5px;
  height: 5px;
  margin-left: -2.5px;
  border-radius: 50%;
  background: var(--red);
}
.speech-slot {
  min-width: 32px;
  padding: 0 9px;
  border-radius: 999px;
  border: 2px dashed var(--gold);
  color: var(--gold);
  animation: speech-ring 1.4s ease-in-out infinite;
}
.speech-ghost {
  width: 12px;
  height: 12px;
  min-width: 0;
  border-radius: 50%;
  background: var(--border-l);
}

.speech-steps {
  grid-column: 2;
  grid-row: 1 / 3;
  display: flex;
  align-items: center;
}
.speech-steps i {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: 1.5px solid var(--border-l);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 16px;
  color: var(--border);
  background: #fff;
}
.speech-steps i.on {
  border-color: var(--gold);
  background: rgba(160, 120, 48, 0.12);
  color: var(--gold);
  animation: speech-ring 1.4s ease-in-out infinite;
}
.speech-steps i.ok {
  border-color: var(--gold);
  background: var(--gold);
  color: #fff;
}
.speech-steps u {
  width: 12px;
  height: 1.5px;
  background: var(--border-l);
}
.speech-steps u.ok {
  background: var(--gold);
}

@keyframes speech-pulse {
  50% {
    opacity: 0.6;
  }
}
@keyframes speech-blink {
  50% {
    opacity: 0.25;
  }
}
@keyframes speech-enter {
  from {
    opacity: 0;
    transform: translateY(6px);
  }
}
@keyframes speech-roll-in {
  from {
    transform: translateY(-100%);
  }
}
@keyframes speech-roll-out {
  to {
    transform: translateY(100%);
  }
}
@keyframes speech-ring {
  0% {
    box-shadow: 0 0 0 0 rgba(160, 120, 48, 0.5);
  }
  70%,
  100% {
    box-shadow: 0 0 0 9px rgba(160, 120, 48, 0);
  }
}
@media (prefers-reduced-motion: reduce) {
  .speech-dg-in,
  .speech-dg-out,
  .speech-enter,
  .speech-slot,
  .speech-steps i.on,
  .speech-running .speech-dot,
  .speech-running .speech-colon,
  .speech-urgent .speech-time {
    animation: none;
  }
  .speech-dg-out {
    display: none;
  }
}
</style>
