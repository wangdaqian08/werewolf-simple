<template>
  <Teleport to="body">
    <Transition name="fade">
      <div v-if="open" class="notes-backdrop" @click="close" />
    </Transition>

    <Transition name="slide-up">
      <div v-if="open" class="notes-sheet" data-testid="notes-sheet">
        <div class="sheet-head">
          <button
            v-if="target && fromOverview"
            class="sheet-back"
            data-testid="notes-back"
            @click="back"
          >
            ‹ {{ $t('notes.back') }}
          </button>
          <h2 class="sheet-title" data-testid="notes-title">
            {{
              target
                ? $t('common.seatNick', { n: target.seatIndex, name: target.nickname })
                : insight?.available
                  ? $t('notes.overviewTitle')
                  : $t('notes.mine')
            }}
          </h2>
          <button class="sheet-close" data-testid="notes-close" @click="close">✕</button>
        </div>

        <div class="sheet-body">
          <!-- One player: their votes on me (paid) + my notes on them -->
          <template v-if="target">
            <div v-if="insight?.available" class="insight" data-testid="insight">
              <button
                class="insight-toggle"
                data-testid="insight-toggle"
                @click="expanded = !expanded"
              >
                <span>🗳 {{ $t('notes.insightTitle') }}</span>
                <span class="paid-tag">{{ $t('notes.paidOnly') }}</span>
                <span v-if="!insight.unlocked" class="insight-lock">🔒 {{ insight.price }}◈</span>
                <span class="chev">{{ expanded ? '▾' : '▸' }}</span>
              </button>

              <div
                v-if="expanded && insight.unlocked"
                class="insight-body"
                data-testid="insight-rows"
              >
                <div v-if="targetVotes.length === 0" class="empty">{{ $t('notes.noVotes') }}</div>
                <template v-else>
                  <div class="insight-sum" data-testid="insight-sum">
                    {{ $t('notes.exiledYouTimes', { n: exileHits }) }}
                  </div>
                  <div v-if="targetAllies" class="insight-allies" data-testid="insight-allies">
                    {{ $t('notes.allies', { list: targetAllies }) }}
                  </div>
                  <div
                    v-for="(v, i) in targetVotes"
                    :key="i"
                    class="vote-row"
                    data-testid="insight-vote"
                  >
                    <span class="vote-ctx">{{ voteLabel(v) }}</span>
                    <span :class="voteClass(v)">{{ voteText(v) }}</span>
                  </div>
                </template>
              </div>

              <InsightLock
                v-if="expanded && !insight.unlocked"
                :question="$t('notes.lure')"
                :price="insight.price"
                :rounds="insight.rounds"
                :confirming="confirming"
                :buying="buying"
                :error="buyError"
                :top-up="topUpPrice !== null"
                @unlock="onUnlock"
                @top-up="buyFor = topUpPrice"
              />
            </div>

            <div
              v-for="n in earlierNotes"
              :key="n.dayNumber"
              class="old-note"
              data-testid="note-earlier"
            >
              <div class="day-label">{{ $t('day.pill', { n: n.dayNumber }) }}</div>
              <div class="old-text">{{ n.text }}</div>
              <!-- what he said that day (my note) next to what he did (his vote); paid -->
              <div
                v-if="voteOnDay(n.dayNumber)"
                class="note-vote"
                :data-testid="`note-vote-${n.dayNumber}`"
              >
                {{ $t('notes.thatDayVote', { vote: voteOnDay(n.dayNumber) }) }}
                <span class="paid-tag">{{ $t('notes.paidOnly') }}</span>
              </div>
            </div>

            <div>
              <div class="day-label today">{{ $t('notes.today', { n: dayNumber }) }}</div>
              <textarea
                v-model="draft"
                class="note-input"
                data-testid="note-input"
                :maxlength="MAX_LENGTH"
                :placeholder="$t('notes.placeholder')"
                @input="scheduleSave"
              />
              <div v-if="saveFailed" class="saved save-failed" data-testid="note-save-failed">
                {{ $t('notes.saveFailed') }}
              </div>
              <div v-else class="saved" data-testid="note-saved">
                {{ saved ? $t('notes.saved') : '' }}
              </div>
            </div>
          </template>

          <!-- Overview: every note, by player then by day -->
          <template v-else>
            <!-- Paid part first, under its own heading; then my notes under theirs -->
            <template v-if="insight?.available">
              <div class="sec-title">
                {{ $t('notes.threats') }}<span class="paid-tag">{{ $t('notes.paidOnly') }}</span>
              </div>
              <div class="threats" data-testid="threats">
                <InsightLock
                  v-if="!insight.unlocked"
                  :question="$t('notes.lureThreats')"
                  :price="insight.price"
                  :rounds="insight.rounds"
                  :confirming="confirming"
                  :buying="buying"
                  :error="buyError"
                  :top-up="topUpPrice !== null"
                  @unlock="onUnlock"
                  @top-up="buyFor = topUpPrice"
                />
                <div v-else-if="threats.length === 0" class="empty threats-empty">
                  {{ $t('notes.noThreats') }}
                </div>
                <div
                  v-for="x in insight.unlocked ? threats : []"
                  :key="x.player.userId"
                  class="threat-row"
                  :data-testid="`threat-${x.player.seatIndex}`"
                  @click="pick(x.player.userId)"
                >
                  <span>{{
                    $t('common.seatNick', { n: x.player.seatIndex, name: x.player.nickname })
                  }}</span>
                  <b>{{ $t('notes.threatItem', { n: x.count }) }} ›</b>
                </div>
              </div>
              <div class="sec-title">{{ $t('notes.mine') }}</div>
            </template>
            <div v-if="byPlayer.length === 0" class="empty" data-testid="notes-empty">
              {{ $t('notes.empty') }}
            </div>
            <div
              v-for="g in byPlayer"
              :key="g.player.userId"
              class="all-item"
              :data-testid="`notes-player-${g.player.seatIndex}`"
              @click="pick(g.player.userId)"
            >
              <h3 class="all-name">
                {{ $t('common.seatNick', { n: g.player.seatIndex, name: g.player.nickname }) }}
                <small>{{ $t('notes.view') }} ›</small>
              </h3>
              <div v-for="n in g.notes" :key="n.dayNumber" class="all-line">
                <b>{{ $t('day.pill', { n: n.dayNumber }) }}</b
                >{{ n.text }}
              </div>
            </div>
          </template>
        </div>
      </div>
    </Transition>
  </Teleport>
  <BuyCreditsSheet v-if="buyFor !== null" :need="buyFor" in-game @close="buyFor = null" />
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useScrollLock } from '@/composables/useScrollLock'
import BuyCreditsSheet from '@/components/BuyCreditsSheet.vue'
import InsightLock from '@/components/InsightLock.vue'
import { gameService } from '@/services/gameService'
import { useUserStore } from '@/stores/userStore'
import type { GamePlayer, InsightVote, PlayerNote, VoteInsight } from '@/types'

// Same limit as the backend (werewolf.notes.max-length); the backend is the one that enforces it.
const MAX_LENGTH = 200

const props = defineProps<{
  gameId: number
  open: boolean
  /** The player the notes are about; null shows the overview of all notes. */
  targetUserId: string | null
  players: GamePlayer[]
  dayNumber: number
}>()
const emit = defineEmits<{
  close: []
  /** Show this player's page; null = back to the overview. */
  select: [userId: string | null]
  noted: [userIds: string[]]
  /** Whether this game has the paid vote block (false in a room with perks off). */
  available: [value: boolean]
}>()
useScrollLock(() => props.open)

const { t } = useI18n()
const userStore = useUserStore()

// My notes = the list the backend last sent, with my own saves of this mount laid over it.
// The saves win, so a list that arrives late, out of order or not at all can never hide or undo one.
const serverNotes = ref<PlayerNote[]>([])
const mySaves = ref(new Map<string, PlayerNote>())
const slot = (targetUserId: string, dayNumber: number) => `${targetUserId}|${dayNumber}`
const notes = computed(() => {
  const merged = new Map(serverNotes.value.map((n) => [slot(n.targetUserId, n.dayNumber), n]))
  for (const [key, note] of mySaves.value) merged.set(key, note)
  return [...merged.values()].filter((n) => n.text.trim())
})
const insight = ref<VoteInsight | null>(null)
const expanded = ref(false)
// True while a player page was opened from the overview: it then has a way back.
const fromOverview = ref(false)
function pick(userId: string) {
  fromOverview.value = true
  emit('select', userId)
}
const confirming = ref(false)
const buying = ref(false)
const buyError = ref('')
// Set after a too-few-coins refusal: the price 去充值 buys for.
const topUpPrice = ref<number | null>(null)
// The price the buy sheet was opened for; null = closed.
const buyFor = ref<number | null>(null)
const draft = ref('')
const saved = ref(false)
const saveFailed = ref(false)
// dirty: the box holds text the backend does not have yet.
let dirty = false
let saveTimer: ReturnType<typeof setTimeout> | undefined
let lastSave: Promise<void> = Promise.resolve()

const target = computed(() => props.players.find((p) => p.userId === props.targetUserId) ?? null)
const targetVotes = computed(() => insight.value?.votes?.[props.targetUserId ?? ''] ?? [])
const exileHits = computed(
  () => targetVotes.value.filter((v) => v.votedMe && v.context === 'ELIMINATION').length,
)
const nameOf = (userId: string) => {
  const p = props.players.find((x) => x.userId === userId)
  return p ? t('common.seatNick', { n: p.seatIndex, name: p.nickname }) : ''
}
const targetAllies = computed(() =>
  (insight.value?.allies?.[props.targetUserId ?? ''] ?? [])
    .map((a) => t('notes.allyItem', { name: nameOf(a.userId), n: a.rounds }))
    .join(t('common.listSep')),
)
const threats = computed(() =>
  (insight.value?.threats ?? []).flatMap((x) => {
    const player = props.players.find((p) => p.userId === x.userId)
    return player ? [{ player, count: x.count }] : []
  }),
)
/** His exile vote(s) on that day, as text, both rounds of a tie; empty when locked or he cast none. */
function voteOnDay(dayNumber: number) {
  return targetVotes.value
    .filter((x) => x.context === 'ELIMINATION' && x.dayNumber === dayNumber)
    .map(voteText)
    .join(' → ')
}
const earlierNotes = computed(() =>
  notes.value
    .filter((n) => n.targetUserId === props.targetUserId && n.dayNumber < props.dayNumber)
    .sort((a, b) => a.dayNumber - b.dayNumber),
)
const byPlayer = computed(() =>
  props.players
    .map((player) => ({
      player,
      notes: notes.value
        .filter((n) => n.targetUserId === player.userId)
        .sort((a, b) => a.dayNumber - b.dayNumber),
    }))
    .filter((g) => g.notes.length > 0),
)

function voteText(v: InsightVote) {
  if (v.votedMe) return t('notes.votedYou')
  return v.targetUserId
    ? t('notes.votedFor', { name: nameOf(v.targetUserId) })
    : t('notes.abstained')
}
// A sheriff vote for me is support, an exile vote for me is a threat.
function voteClass(v: InsightVote) {
  if (!v.votedMe) return 'vote-miss'
  return v.context === 'ELIMINATION' ? 'vote-hit' : 'vote-support'
}

function voteLabel(v: InsightVote) {
  const label =
    v.context === 'SHERIFF_ELECTION'
      ? t('notes.sheriffVote')
      : t('notes.exileVote', { n: v.dayNumber })
  return v.round ? `${label} · ${t('log.round', { n: v.round })}` : label
}

watch(notes, (list) => emit('noted', [...new Set(list.map((n) => n.targetUserId))]))

function fillDraft() {
  draft.value =
    notes.value.find(
      (n) => n.targetUserId === props.targetUserId && n.dayNumber === props.dayNumber,
    )?.text ?? ''
}

// Runs at mount (for the avatar marks) and at every open, so a failed or stale load heals itself.
let notesAsk = 0
async function loadNotes() {
  const ask = ++notesAsk
  try {
    const list = await gameService.getNotes(props.gameId)
    if (ask !== notesAsk) return // an older answer than the one I already have
    serverNotes.value = list
  } catch {
    return // keep what I have; the next open asks again
  }
  // The sheet may be open already (slow network): show today's note, unless I typed meanwhile.
  if (!dirty) fillDraft()
}

function resetDraft() {
  expanded.value = false
  confirming.value = false
  buyError.value = ''
  topUpPrice.value = null
  saved.value = false
  saveFailed.value = false
  fillDraft()
}

/** Sends unsaved text. False = the backend did not take it; the text stays in the box and stays dirty. */
async function flushSave(targetUserId = props.targetUserId): Promise<boolean> {
  clearTimeout(saveTimer)
  if (!dirty || !targetUserId) return true
  const dayNumber = props.dayNumber // the day this text belongs to, read before any wait
  // One save at a time: this one starts when the one before has ended, so the backend gets
  // them in the order I typed them.
  const before = lastSave
  let done: () => void = () => {}
  lastSave = new Promise<void>((resolve) => (done = resolve))
  await before
  if (!dirty) {
    done()
    return true // the save before this one already sent this text
  }
  const text = draft.value
  try {
    await gameService.saveNote(props.gameId, targetUserId, text, dayNumber)
  } catch {
    saveFailed.value = true
    return false
  } finally {
    done()
  }
  if (text === draft.value) dirty = false
  saveFailed.value = false
  mySaves.value = new Map(mySaves.value).set(slot(targetUserId, dayNumber), {
    targetUserId,
    dayNumber,
    text,
  })
  saved.value = true
  return true
}

function scheduleSave() {
  dirty = true
  saved.value = false
  clearTimeout(saveTimer)
  saveTimer = setTimeout(() => flushSave(), 500)
}

// Leaving the page (close or back): a failed save keeps it open once, with a message;
// the next tap gives the text up and leaves.
async function leave(then: () => void) {
  const failedBefore = saveFailed.value
  // A loop, because text typed while a save was on its way is still unsaved when that save ends.
  while (dirty) {
    if (await flushSave()) continue
    if (!failedBefore) return
    break
  }
  dirty = false
  then()
}
const close = () => leave(() => emit('close'))
const back = () => leave(() => emit('select', null))

// First tap asks, second tap pays.
async function onUnlock() {
  if (!confirming.value) {
    confirming.value = true
    return
  }
  buying.value = true
  buyError.value = ''
  topUpPrice.value = null
  try {
    const unlocked = await gameService.unlockVoteInsight(props.gameId)
    insightAsk++ // a view asked for before the purchase is out of date now
    insight.value = unlocked
    userStore.refreshWallet()
  } catch (err: unknown) {
    const code = (err as { response?: { data?: { code?: string } } }).response?.data?.code
    buyError.value =
      (code === 'INSUFFICIENT_CREDITS' && (await shortfall())) || t('notes.unlockFailed')
  } finally {
    buying.value = false
    confirming.value = false
  }
}

// A too-few-coins refusal: how many are missing, from the balance the server has now.
async function shortfall(): Promise<string | null> {
  const price = insight.value?.price
  if (!(await userStore.refreshWallet())) return t('buy.shortUnknown')
  if (price == null || userStore.credits === null || price <= userStore.credits) return null
  topUpPrice.value = price
  return t('buy.short', { n: price - userStore.credits })
}

// Only the answer to the newest question counts; a failed one keeps the view I already have.
let insightAsk = 0
async function loadInsight() {
  const ask = ++insightAsk
  try {
    const view = await gameService.getVoteInsight(props.gameId)
    if (ask !== insightAsk) return
    insight.value = view
  } catch {
    if (ask !== insightAsk) return
  }
  emit('available', !!insight.value?.available)
}

onMounted(() => {
  loadNotes()
  loadInsight()
})

// The day view is rebuilt when the host changes the sub-phase: send unsaved text before it goes.
onBeforeUnmount(() => {
  flushSave() // through the same queue, so it cannot overtake a save already on its way
})

watch(
  () => [props.open, props.targetUserId] as const,
  async ([isOpen], old) => {
    // Switching player with unsaved text: save it for the player it was written on.
    if (old?.[0] && old[1]) {
      await flushSave(old[1])
      dirty = false
    }
    if (!isOpen) {
      fromOverview.value = false
      return
    }
    if (!props.targetUserId) fromOverview.value = false
    resetDraft()
    loadNotes()
    await loadInsight()
  },
)
</script>

<style scoped>
.notes-backdrop {
  position: fixed;
  inset: 0;
  background: rgba(26, 20, 12, 0.4);
  z-index: 200;
}
.notes-sheet {
  position: fixed;
  bottom: 0;
  left: 0;
  right: 0;
  max-height: 88vh;
  background: var(--paper, #f5f0e8);
  border-radius: 18px 18px 0 0;
  z-index: 201;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.sheet-head {
  display: flex;
  align-items: center;
  padding: 14px 16px 10px;
  flex-shrink: 0;
}
.sheet-title {
  flex: 1;
  font-family: 'Noto Serif SC', serif;
  font-size: 18px;
  font-weight: 700;
  color: var(--text, #1a140c);
}
.sheet-close {
  background: none;
  border: none;
  font-size: 20px;
  color: var(--muted, #8a7a65);
  min-width: 44px;
  min-height: 44px;
  cursor: pointer;
}
.sheet-body {
  overflow-y: auto;
  padding: 0 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.insight {
  background: var(--card, #fff);
  border: 1px solid var(--border-l, #ddd6c6);
  border-radius: 12px;
  overflow: hidden;
}
.insight-toggle {
  width: 100%;
  border: 0;
  background: none;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px;
  font-size: 15px;
  font-weight: 700;
  color: var(--text, #1a140c);
  text-align: left;
  cursor: pointer;
}
.insight-lock {
  font-size: 12px;
  font-weight: 500;
  color: var(--gold, #a07830);
}
.chev {
  margin-left: auto;
  color: var(--muted, #8a7a65);
}
.insight-body {
  position: relative;
  padding: 0 12px 12px;
}
.insight-sum {
  font-size: 14px;
  padding: 2px 0 8px;
}
.vote-row {
  display: flex;
  justify-content: space-between;
  padding: 8px 0;
  border-top: 1px solid var(--border-l, #ddd6c6);
  font-size: 14px;
}
.vote-ctx {
  color: var(--muted, #8a7a65);
}
.vote-hit {
  color: var(--red, #b5251a);
  font-weight: 700;
}
.vote-miss {
  color: var(--text, #1a140c);
}
.vote-support {
  color: var(--gold, #a07830);
  font-weight: 700;
}
.insight-allies,
.note-vote {
  font-size: 13px;
  color: var(--muted, #8a7a65);
  padding-bottom: 8px;
}
.note-vote {
  padding: 4px 0 0;
}
.paid-tag {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #fdf3dc;
  color: var(--gold, #a07830);
  font-size: 11px;
  font-weight: 700;
  white-space: nowrap;
}
.sheet-back {
  border: 0;
  background: none;
  color: var(--muted, #8a7a65);
  font-size: 14px;
  min-height: 44px;
  padding: 0 8px 0 0;
  cursor: pointer;
}
.sec-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--muted, #8a7a65);
}
.threats-empty {
  padding: 10px 12px;
}
.threats {
  background: var(--card, #fff);
  border: 1px solid var(--border-l, #ddd6c6);
  border-radius: 12px;
  overflow: hidden;
}
.threat-row {
  display: flex;
  justify-content: space-between;
  padding: 9px 12px;
  border-top: 1px solid var(--border-l, #ddd6c6);
  font-size: 14px;
  cursor: pointer;
  color: var(--text, #1a140c);
}
.threat-row b {
  color: var(--red, #b5251a);
}
.empty {
  font-size: 13px;
  color: var(--muted, #8a7a65);
  padding: 6px 0 2px;
}
.day-label {
  font-size: 12px;
  color: var(--muted, #8a7a65);
  margin-bottom: 4px;
}
.day-label.today {
  color: var(--red, #b5251a);
  font-weight: 700;
}
.old-text {
  background: var(--card, #fff);
  border-left: 3px solid var(--border, #ccc2b0);
  border-radius: 6px;
  padding: 8px 10px;
  font-size: 14px;
  line-height: 1.5;
  white-space: pre-wrap;
  color: var(--text, #1a140c);
}
.note-input {
  width: 100%;
  min-height: 96px;
  border: 1px solid var(--border, #ccc2b0);
  border-radius: 10px;
  background: var(--card, #fff);
  padding: 10px;
  font: inherit;
  font-size: 16px;
  line-height: 1.5;
  resize: none;
  color: var(--text, #1a140c);
}
.note-input:focus {
  outline: 2px solid var(--gold, #a07830);
  outline-offset: 1px;
}
.saved {
  font-size: 12px;
  color: var(--green, #2d6a3f);
  height: 16px;
  text-align: right;
}
.save-failed {
  color: var(--red, #b5251a);
}
.all-item {
  background: var(--card, #fff);
  border: 1px solid var(--border-l, #ddd6c6);
  border-radius: 12px;
  padding: 10px 12px;
  cursor: pointer;
}
.all-name {
  font-family: 'Noto Serif SC', serif;
  font-size: 15px;
  margin-bottom: 6px;
  display: flex;
  justify-content: space-between;
  color: var(--text, #1a140c);
}
.all-name small {
  font-weight: 400;
  color: var(--muted, #8a7a65);
}
.all-line {
  font-size: 14px;
  line-height: 1.5;
  padding: 4px 0;
  border-top: 1px solid var(--border-l, #ddd6c6);
  white-space: pre-wrap;
  color: var(--text, #1a140c);
}
.all-line b {
  color: var(--muted, #8a7a65);
  font-weight: 500;
  font-size: 12px;
  margin-right: 6px;
}
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s ease;
}
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
.slide-up-enter-active,
.slide-up-leave-active {
  transition: transform 0.25s ease;
}
.slide-up-enter-from,
.slide-up-leave-to {
  transform: translateY(100%);
}
</style>
