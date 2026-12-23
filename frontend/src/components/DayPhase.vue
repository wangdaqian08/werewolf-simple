<template>
  <div class="day-wrap" data-testid="day-wrap">
    <header class="day-header">
      <div class="day-pill">{{ $t('day.pill', { n: dayPhase.dayNumber }) }}</div>
      <LanguageToggle inline />
    </header>

    <!-- Speeches: who speaks, the countdown, the order (or choosing the order) -->
    <SpeechCard
      v-if="speech"
      :speech="speech"
      :timer="timer ?? null"
      :presets="timerPresets"
      :vip-lock="timerVipLock"
      :my-user-id="myUserId"
      :is-host="isHost"
      :can-choose="choosing"
      :preview="pickedId ? previewSeats(pickedDir) : null"
      :slots="aliveBySeat.length"
      :last-seat="sheriffSeat"
      @start="(s) => emit('speech-start', s)"
      @pause="emit('speech-pause')"
      @resume="emit('speech-resume')"
      @end="emit('speech-end')"
    />

    <!-- Toolbar row: my-role-chip on left, log-fab + Action on right -->
    <div class="below-arch-row">
      <button
        v-if="myRole"
        class="toolbar-btn my-role-chip my-role-locked"
        data-testid="my-role-chip"
        @click="showRoleCard = true"
      >
        <span class="toolbar-icon" aria-hidden="true">🔒</span>
        <span>{{ $t('day.tapToReveal') }}</span>
      </button>
      <div v-else />
      <div class="right-stack">
        <button
          v-if="dayPhase.subPhase !== 'RESULT_HIDDEN'"
          class="toolbar-btn log-fab"
          :aria-label="$t('common.gameLog')"
          data-testid="log-fab"
          @click="showLog = true"
        >
          <span class="toolbar-icon" aria-hidden="true">📋</span>
          <span>{{ $t('common.gameLog') }}</span>
        </button>
        <button
          class="toolbar-btn log-fab"
          :aria-label="$t('common.roomInfo')"
          data-testid="settings-fab"
          @click="showSettings = true"
        >
          <span class="toolbar-icon" aria-hidden="true">ℹ️</span>
          <span>{{ $t('common.roomInfo') }}</span>
        </button>
        <ActionMenu
          v-if="myRole"
          phase="DAY_DISCUSSION"
          :sub-phase="dayPhase.subPhase"
          :day-skip-voting="daySkipVoting"
          :my-role="myRole"
          :is-alive="isAlive ?? false"
          :players="players"
          :my-user-id="myUserId"
          :is-host="isHost"
          :knight-duel-used="knightDuelUsed"
          :can-set-speech-order="canProxyOrder"
          @set-speech-order="hostPicks = true"
          @self-destruct="(target) => emit('self-destruct', target)"
          @knight-duel="(target) => emit('knight-duel', target)"
          @declare-out="(target) => emit('declare-out', target)"
        />
      </div>
    </div>

    <!-- Fixed-height banner area — always rendered so grid position stays consistent -->
    <div class="banner-area">
      <!-- Self-destruct (自爆): a wolf blew themselves up this day. Shown in the
           death-banner area for every viewer, independent of the reveal sub-phase
           below, so the 自爆 result is always visible until the next night. -->
      <div v-if="selfDestruct" class="banner banner-kill" data-testid="day-banner-self-destruct">
        <span class="banner-avatar">💥</span>
        <div class="banner-kill-text">
          <span
            class="banner-kill-red"
            :data-testid="`day-self-destruct-seat-${selfDestruct.seatIndex}`"
            >{{
              $t('common.seatDot', { n: selfDestruct.seatIndex, name: selfDestruct.nickname })
            }}</span
          >
          <span class="banner-kill-muted">{{ $t('day.selfDestructed') }}</span>
          <template v-if="selfDestruct.takenSeatIndex != null">
            <span class="banner-kill-muted">{{ $t('day.tookAlong') }}</span>
            <span
              class="banner-kill-red"
              :data-testid="`day-self-destruct-taken-seat-${selfDestruct.takenSeatIndex}`"
              >{{
                $t('common.seatDot', {
                  n: selfDestruct.takenSeatIndex,
                  name: selfDestruct.takenNickname,
                })
              }}</span
            >
          </template>
        </div>
      </div>

      <!-- 殉情: built from state (never from event order) -->
      <div v-if="charmDeath" class="banner banner-kill" data-testid="charm-death-banner">
        <span class="banner-avatar">🌹</span>
        <div class="banner-kill-text">
          <span class="banner-kill-red">{{
            $t('day.charmDeath', {
              beauty: $t('common.seatDot', {
                n: charmDeath.beautySeatIndex,
                name: charmDeath.beautyNickname,
              }),
              victim: $t('common.seatDot', {
                n: charmDeath.victimSeatIndex,
                name: charmDeath.victimNickname,
              }),
            })
          }}</span>
        </div>
      </div>

      <!-- Knight duel (決鬥): public, camp only — never which wolf (K9). -->
      <div v-if="knightDuel" class="banner banner-kill" data-testid="day-banner-knight-duel">
        <span class="banner-avatar">⚔️</span>
        <div class="banner-kill-text">
          <span
            class="banner-kill-red"
            :data-testid="`day-knight-duel-knight-seat-${knightDuel.knightSeatIndex}`"
            >{{
              $t('common.seatDot', {
                n: knightDuel.knightSeatIndex,
                name: knightDuel.knightNickname,
              })
            }}</span
          >
          <span class="banner-kill-muted">{{ $t('day.knightDuel') }}</span>
          <span
            class="banner-kill-red"
            :data-testid="`day-knight-duel-target-seat-${knightDuel.targetSeatIndex}`"
            >{{
              $t('common.seatDot', {
                n: knightDuel.targetSeatIndex,
                name: knightDuel.targetNickname,
              })
            }}</span
          >
          <span class="banner-kill-muted">{{
            knightDuel.targetIsWolf ? $t('day.knightDuelWolf') : $t('day.knightDuelGood')
          }}</span>
        </div>
      </div>

      <!-- Private shot (hunter / 黑狼王): only the shooter's own state says
           canShoot, so only the shooter sees this. Everyone else sees the
           ordinary day; the chance ends when the host moves on. -->
      <template v-if="isHunterNightShoot">
        <div
          v-if="killedPlayers.length > 0"
          class="banner banner-kill"
          data-testid="day-banner-kill"
        >
          <span class="banner-avatar">💀</span>
          <div class="banner-kill-text">
            <span class="banner-kill-muted">{{ $t('day.lastNight') }}</span>
            <template v-for="(killed, idx) in killedPlayers" :key="killed.killedPlayerId">
              <span v-if="idx > 0" class="banner-kill-muted">{{ $t('common.listSep') }}</span>
              <span
                class="banner-kill-red"
                :data-testid="`day-killed-seat-${killed.killedSeatIndex}`"
                >{{
                  $t('common.seatDot', { n: killed.killedSeatIndex, name: killed.killedNickname })
                }}</span
              >
            </template>
            <span class="banner-kill-muted">{{ $t('day.eliminated') }}</span>
          </div>
        </div>
        <!-- Shared by the hunter and the 黑狼王: never name the shooter's role. -->
        <div class="banner banner-gold" data-testid="day-hunter-night-banner">
          <span class="banner-avatar">🔫</span>
          <div>
            <div class="banner-title">{{ $t('day.yourShot') }}</div>
            <div class="banner-sub">{{ $t('day.shotSub') }}</div>
          </div>
        </div>
      </template>

      <!-- Badge handover (sheriff killed at night): show this on top of the
           normal reveal banners. The dying sheriff sees the heir prompt; all
           other viewers see a "waiting for sheriff" hint. -->
      <template v-else-if="isBadgeHandover">
        <div
          v-if="killedPlayers.length > 0"
          class="banner banner-kill"
          data-testid="day-banner-kill"
        >
          <span class="banner-avatar">💀</span>
          <div class="banner-kill-text">
            <span class="banner-kill-muted">{{ $t('day.lastNight') }}</span>
            <template v-for="(killed, idx) in killedPlayers" :key="killed.killedPlayerId">
              <span v-if="idx > 0" class="banner-kill-muted">{{ $t('common.listSep') }}</span>
              <span
                class="banner-kill-red"
                :data-testid="`day-killed-seat-${killed.killedSeatIndex}`"
                >{{
                  $t('common.seatDot', { n: killed.killedSeatIndex, name: killed.killedNickname })
                }}</span
              >
            </template>
            <span class="banner-kill-muted">{{ $t('day.eliminated') }}</span>
          </div>
        </div>
        <div
          v-if="isDyingSheriff"
          class="banner banner-gold"
          data-testid="day-badge-eliminated-banner"
        >
          <span class="banner-avatar">⭐</span>
          <div>
            <div class="banner-title">{{ $t('day.eliminated2') }}</div>
            <div class="banner-sub">{{ $t('day.chooseBadgeHeir') }}</div>
          </div>
        </div>
        <div v-else class="banner banner-info" data-testid="day-badge-wait-banner">
          <span class="banner-avatar">⭐</span>
          <div>
            <div class="banner-title">{{ $t('day.sheriffPassing') }}</div>
            <div v-if="$i18n.locale === 'zh'" class="banner-sub">Sheriff is choosing an heir…</div>
          </div>
        </div>
      </template>

      <template v-else-if="viewRole === 'DEAD'">
        <div class="banner banner-info" data-testid="day-banner-self-eliminated">
          <span class="banner-icon">☑</span>
          <div>
            <div class="banner-title">{{ $t('day.youEliminatedLastNight') }}</div>
          </div>
        </div>
        <div
          v-if="dayPhase.subPhase === 'RESULT_REVEALED' && killedPlayers.length > 0"
          class="banner banner-kill"
          data-testid="day-banner-kill"
        >
          <span class="banner-avatar">💀</span>
          <div class="banner-kill-text">
            <span class="banner-kill-muted">{{ $t('day.lastNight') }}</span>
            <template v-for="(killed, idx) in killedPlayers" :key="killed.killedPlayerId">
              <span v-if="idx > 0" class="banner-kill-muted">{{ $t('common.listSep') }}</span>
              <span
                class="banner-kill-red"
                :data-testid="`day-killed-seat-${killed.killedSeatIndex}`"
                >{{
                  $t('common.seatDot', { n: killed.killedSeatIndex, name: killed.killedNickname })
                }}</span
              >
            </template>
            <span class="banner-kill-muted">{{ $t('day.eliminated') }}</span>
          </div>
        </div>
      </template>

      <template
        v-else-if="
          (viewRole === 'ALIVE' || viewRole === 'HOST') && dayPhase.subPhase === 'RESULT_REVEALED'
        "
      >
        <div
          v-if="killedPlayers.length > 0"
          class="banner banner-kill"
          data-testid="day-banner-kill"
        >
          <span class="banner-avatar">💀</span>
          <div class="banner-kill-text">
            <span class="banner-kill-muted">{{ $t('day.lastNight') }}</span>
            <template v-for="(killed, idx) in killedPlayers" :key="killed.killedPlayerId">
              <span v-if="idx > 0" class="banner-kill-muted">{{ $t('common.listSep') }}</span>
              <span
                class="banner-kill-red"
                :data-testid="`day-killed-seat-${killed.killedSeatIndex}`"
                >{{
                  $t('common.seatDot', { n: killed.killedSeatIndex, name: killed.killedNickname })
                }}</span
              >
            </template>
            <span class="banner-kill-muted">{{ $t('day.eliminated') }}</span>
          </div>
        </div>
        <div v-else class="banner banner-info" data-testid="day-banner-peaceful">
          <span class="banner-icon">❤️</span>
          <div>
            <div class="banner-title">{{ $t('day.peacefulNight') }}</div>
          </div>
        </div>
      </template>
    </div>

    <!-- Private notes: tap another player to write, or open the overview -->
    <div v-if="canNote" class="notes-bar">
      <!-- While the order is chosen a seat tap picks the first speaker, so the tap hint would lie. -->
      <span class="notes-hint">{{ choosing ? '' : $t('notes.hint') }}</span>
      <button class="notes-all" data-testid="notes-all" @click="openNotes(null)">
        📒 {{ $t(hasInsight ? 'notes.overviewTitle' : 'notes.mine')
        }}{{ notedIds.length ? ` ${notedIds.length}` : '' }}
      </button>
    </div>

    <!-- Player grid: 4 columns, room-mode compact cards -->
    <section class="player-grid">
      <PlayerSlot
        v-for="player in players"
        :key="player.userId"
        :self="player.userId === myUserId"
        :seat="player.seatIndex"
        :nickname="player.nickname"
        :avatar="player.avatar"
        :variant="slotVariant(player)"
        :class="{
          'seat-pickable': pickable(player),
          'seat-pulse': pickable(player) && !pickedId,
          'seat-picked': choosing && player.userId === pickedId,
        }"
        :data-testid="`day-slot-${player.seatIndex}`"
        :data-pickable="pickable(player) || undefined"
        mode="room"
        @click="onTap(player)"
      >
        <template #badge>
          <div v-if="player.isSheriff" class="sheriff-badge">⭐</div>
          <div
            v-if="notedIds.includes(player.userId)"
            class="note-mark"
            :data-testid="`note-mark-${player.seatIndex}`"
          >
            ✎
          </div>
        </template>
        <template
          v-if="!player.isAlive && (dayPhase.subPhase === 'RESULT_REVEALED' || isBadgeHandover)"
          #overlay
        >
          <div class="slot-overlay dead-overlay">✕</div>
        </template>
      </PlayerSlot>
    </section>

    <!-- Action log drawer -->
    <ActionLogDrawer :game-id="gameId" :open="showLog" @close="showLog = false" />
    <PlayerNotesSheet
      v-if="canNote"
      :game-id="gameId"
      :open="showNotes"
      :target-user-id="notesTarget"
      :players="players"
      :day-number="dayPhase.dayNumber"
      @close="showNotes = false"
      @select="openNotes"
      @noted="(ids) => (notedIds = ids)"
      @available="(v) => (hasInsight = v)"
    />
    <GameSettingsModal
      :settings="gameSettings"
      :open="showSettings"
      @close="showSettings = false"
    />

    <!-- Footer -->
    <footer class="day-footer" :class="{ 'day-footer-order': choosing }">
      <!-- Private shot: only the shooter sees shoot/pass. It comes before the
           badge handover and the host controls, since the shooter may be the
           dying sheriff or the host. -->
      <template v-if="isHunterNightShoot">
        <div class="vote-actions">
          <button
            class="btn btn-danger vote-btn"
            data-testid="day-hunter-night-shoot"
            :class="{ 'is-loading': actionPending }"
            :disabled="!hunterSelectedId || actionPending"
            @click="hunterSelectedId && emit('hunterShoot', hunterSelectedId)"
          >
            {{ $t('day.shoot') }}
          </button>
          <button
            class="btn btn-secondary skip-btn"
            data-testid="day-hunter-night-pass"
            :class="{ 'is-loading': actionPending }"
            :disabled="actionPending"
            @click="emit('hunterPass')"
          >
            {{ $t('day.pass') }}
          </button>
        </div>
      </template>

      <!-- BADGE_HANDOVER (sheriff killed at night): dying sheriff sees
           pass/destroy; everyone else (including host) waits. Takes precedence
           over the regular host/dead/alive footer templates because the dying
           sheriff may also be the host. -->
      <template v-else-if="isBadgeHandover">
        <template v-if="isDyingSheriff">
          <div class="vote-actions">
            <button
              class="btn btn-gold vote-btn"
              data-testid="day-badge-pass"
              :class="{ 'is-loading': actionPending }"
              :disabled="!badgeSelectedId || actionPending"
              @click="badgeSelectedId && emit('passBadge', badgeSelectedId)"
            >
              {{ $t('day.passBadge') }}
            </button>
            <button
              class="btn btn-secondary skip-btn"
              data-testid="day-badge-destroy"
              :class="{ 'is-loading': actionPending }"
              :disabled="actionPending"
              @click="emit('destroyBadge')"
            >
              {{ $t('day.destroyBadge') }}
            </button>
          </div>
        </template>
        <template v-else>
          <p class="footer-hint">{{ $t('day.waitingForSheriffTo') }}</p>
        </template>
      </template>

      <!-- Choosing the day order: one row beside the sound button, so the seats stay in view.
           Each direction button shows how its sequence starts; the card shows all of it. -->
      <template v-else-if="choosing">
        <div class="vote-actions">
          <button
            v-for="dir in ['ASC', 'DESC'] as const"
            :key="dir"
            class="btn btn-secondary order-dir"
            :class="{ 'order-dir-on': !!pickedId && pickedDir === dir }"
            :data-testid="`day-order-${dir.toLowerCase()}`"
            :aria-label="$t(dir === 'ASC' ? 'speech.asc' : 'speech.desc')"
            :aria-pressed="!!pickedId && pickedDir === dir"
            :disabled="!pickedId"
            @click="pickedDir = dir"
          >
            <SpeechIcon :name="dir === 'ASC' ? 'up' : 'down'" />
            {{ pickedId ? `${previewSeats(dir).slice(0, 2).join('→')}⋯` : '?→⋯' }}
          </button>
          <button
            class="btn btn-gold order-confirm"
            :class="{ 'is-loading': actionPending, 'seat-pulse': !!pickedId && !actionPending }"
            data-testid="day-order-confirm"
            :disabled="!pickedId || actionPending"
            @click="pickedId && emit('set-speech-order', pickedId, pickedDir)"
          >
            <SpeechIcon name="check" /> {{ $t('speech.confirm') }}
          </button>
        </div>
      </template>

      <template v-else-if="viewRole === 'HOST'">
        <div v-if="dayPhase.subPhase === 'RESULT_HIDDEN'" class="vote-actions">
          <button
            class="btn btn-primary vote-btn"
            data-testid="day-reveal-result"
            :class="{ 'is-loading': actionPending }"
            :disabled="actionPending"
            @click="emit('revealResult')"
          >
            {{ $t('day.result') }}
          </button>
        </div>
        <div v-else-if="dayPhase.subPhase === 'RESULT_REVEALED'" class="vote-actions">
          <!-- When a wolf self-destructed, skip voting and go to night -->
          <button
            v-if="daySkipVoting"
            class="btn btn-primary vote-btn"
            data-testid="day-enter-night"
            :class="{ 'is-loading': actionPending }"
            :disabled="actionPending"
            @click="emit('continueToNight')"
          >
            {{ $t('day.night') }}
          </button>
          <button
            v-else
            class="btn btn-gold vote-btn"
            data-testid="day-start-vote"
            :class="{ 'is-loading': actionPending }"
            :disabled="actionPending || !speechDone"
            @click="emit('startVote')"
          >
            {{ $t('day.startVote') }}
            <small v-if="!speechDone" class="start-vote-after">{{ $t('speech.voteAfter') }}</small>
          </button>
        </div>
      </template>

      <template v-else-if="viewRole === 'DEAD'">
        <button class="btn btn-secondary" disabled>{{ $t('day.votingDisabled') }}</button>
      </template>

      <template v-else-if="viewRole === 'ALIVE'">
        <template v-if="dayPhase.subPhase === 'RESULT_HIDDEN'">
          <p class="footer-hint">{{ $t('day.waitingForHostTo') }}</p>
        </template>
        <template v-else>
          <p class="footer-hint">
            {{ speech && !speechDone ? $t('speech.inProgress') : $t('day.waitingForHostTo2') }}
          </p>
        </template>
      </template>

      <template v-else>
        <p class="footer-hint">{{ $t('day.waitingForHostTo') }}</p>
      </template>
    </footer>

    <RoleCardSheet
      v-if="showRoleCard && myRole"
      :role="myRole"
      :player="myPlayer"
      :teammates="teammatePlayers"
      :history="roleHistory ?? null"
      :task="myTask ?? null"
      :mentor="mentor"
      in-game
      @close="showRoleCard = false"
    />
  </div>
</template>

<script lang="ts">
// GameView rebuilds this component on every sub-phase change. What the notes sheet last told
// us is kept per game here, so the marks, the count and the button name do not blink off and on.
const notesSeen = new Map<number, { noted: string[]; available: boolean }>()
</script>

<script lang="ts" setup>
import LanguageToggle from '@/components/LanguageToggle.vue'
import { computed, ref, watch } from 'vue'
import type {
  DayPhaseState,
  GamePlayer,
  GameSettings,
  PlayerRole,
  SpeechState,
  TimerState,
  RoleHistory as RoleHistoryData,
  MyTask,
  VipLock,
} from '@/types'
import PlayerSlot from '@/components/PlayerSlot.vue'
import RoleCardSheet from '@/components/RoleCardSheet.vue'
import ActionLogDrawer from '@/components/ActionLogDrawer.vue'
import PlayerNotesSheet from '@/components/PlayerNotesSheet.vue'
import GameSettingsModal from '@/components/GameSettingsModal.vue'
import ActionMenu from '@/components/ActionMenu.vue'
import SpeechCard from '@/components/SpeechCard.vue'
import SpeechIcon from '@/components/SpeechIcon.vue'

const props = defineProps<{
  gameId: number
  dayPhase: DayPhaseState
  players: GamePlayer[]
  myUserId: string
  isHost: boolean
  timer?: TimerState | null
  /** The speech card state; null before the reveal and on a day with no vote. */
  speech?: SpeechState | null
  roleHistory?: RoleHistoryData | null
  myTask?: MyTask | null
  /** 混血兒 only: my 榜樣, for the role card. */
  mentor?: { userId: string; seatIndex: number; nickname: string } | null
  wolfTeammates?: string[]
  timerPresets?: number[]
  timerVipLock?: VipLock | null
  myRole?: PlayerRole
  isAlive?: boolean
  daySkipVoting?: boolean
  knightDuelUsed?: boolean
  sheriffUserId?: string | null
  actionPending?: boolean
  gameSettings?: GameSettings | null
}>()

const isBadgeHandover = computed(() => props.dayPhase.subPhase === 'BADGE_HANDOVER')
const isDyingSheriff = computed(
  () => isBadgeHandover.value && !!props.sheriffUserId && props.sheriffUserId === props.myUserId,
)
const badgeSelectedId = ref<string | null>(null)
function onBadgeTap(player: GamePlayer) {
  if (!isDyingSheriff.value) return
  if (!player.isAlive) return
  if (player.userId === props.myUserId) return
  badgeSelectedId.value = player.userId
}

// A dead shooter's private day-reveal shot: canShoot is set on its own state only.
const isHunterNightShoot = computed(() => !!props.dayPhase.canShoot)
const hunterSelectedId = ref<string | null>(null)
function onHunterTap(player: GamePlayer) {
  if (!isHunterNightShoot.value) return
  if (!player.isAlive) return
  if (player.userId === props.myUserId) return
  hunterSelectedId.value = player.userId
}

const showLog = ref(false)

// Private notes: only a player of this game has them.
const canNote = computed(() => props.players.some((p) => p.userId === props.myUserId))
const showNotes = ref(false)
const notesTarget = ref<string | null>(null)
const notedIds = ref<string[]>(notesSeen.get(props.gameId)?.noted ?? [])
const hasInsight = ref(notesSeen.get(props.gameId)?.available ?? false)
watch([notedIds, hasInsight], ([noted, available]) =>
  notesSeen.set(props.gameId, { noted, available }),
)
function openNotes(userId: string | null) {
  notesTarget.value = userId
  showNotes.value = true
}
const showSettings = ref(false)
const showRoleCard = ref(false)
const myPlayer = computed(() => props.players.find((p) => p.userId === props.myUserId))
const teammatePlayers = computed(() =>
  props.players.filter((p) => props.wolfTeammates?.includes(p.userId)),
)

const emit = defineEmits<{
  revealResult: []
  startVote: []
  vote: [targetId: string]
  skip: []
  'self-destruct': [targetUserId?: string]
  'declare-out': [targetUserId: string]
  'knight-duel': [targetUserId: string]
  continueToNight: []
  passBadge: [userId: string]
  destroyBadge: []
  hunterShoot: [targetId: string]
  hunterPass: []
  'set-speech-order': [startUserId: string, direction: 'ASC' | 'DESC']
  'speech-start': [seconds: number]
  'speech-pause': []
  'speech-resume': []
  'speech-end': []
}>()

// ── Choosing the day speech order ────────────────────────────────────────────
// The backend builds and checks the order; this only lets the chooser pick a seat and a
// direction, and previews the result. The sheriff chooses; the host may do it instead
// (行動 → 代選發言順序) when the sheriff does not.
const hostPicks = ref(false)
const pickedId = ref<string | null>(null)
const pickedDir = ref<'ASC' | 'DESC'>('ASC')
const orderAwaited = computed(() => props.speech?.status === 'CHOOSING')
// A private shot or the badge handover owns the seats and the footer first.
const choosing = computed(
  () =>
    orderAwaited.value &&
    !isHunterNightShoot.value &&
    !isBadgeHandover.value &&
    (props.speech?.chooserUserId === props.myUserId || (props.isHost && hostPicks.value)),
)
const canProxyOrder = computed(
  () =>
    orderAwaited.value &&
    props.isHost &&
    !choosing.value &&
    !isHunterNightShoot.value &&
    !isBadgeHandover.value,
)
const speechDone = computed(() => props.speech?.status === 'DONE')
const aliveBySeat = computed(() =>
  props.players.filter((p) => p.isAlive).sort((a, b) => a.seatIndex - b.seatIndex),
)
const aliveSheriff = computed(() => aliveBySeat.value.find((p) => p.userId === props.sheriffUserId))
const sheriffSeat = computed(() => aliveSheriff.value?.seatIndex ?? null)

function pickable(player: GamePlayer) {
  return choosing.value && player.isAlive && player.userId !== aliveSheriff.value?.userId
}

/** Preview only: the seats in the order the pick would give (the sheriff last). */
function previewSeats(dir: 'ASC' | 'DESC'): number[] {
  const ring = dir === 'ASC' ? aliveBySeat.value : [...aliveBySeat.value].reverse()
  const i = ring.findIndex((p) => p.userId === pickedId.value)
  if (i < 0) return []
  const run = [...ring.slice(i), ...ring.slice(0, i)]
  const sheriff = aliveSheriff.value
  const order = sheriff ? [...run.filter((p) => p !== sheriff), sheriff] : run
  return order.map((p) => p.seatIndex)
}

// The picked seat went out (declared out, shot, duel) before the confirm: pick again.
watch(
  () => props.players.find((p) => p.userId === pickedId.value),
  (picked) => {
    if (pickedId.value && !(picked && pickable(picked))) pickedId.value = null
  },
)
watch(orderAwaited, (open) => {
  if (!open) {
    pickedId.value = null
    hostPicks.value = false
  }
})

type ViewRole = 'HOST' | 'DEAD' | 'ALIVE' | 'GUEST'

const viewRole = computed<ViewRole>(() => {
  if (props.isHost) return 'HOST'
  const me = props.players.find((p) => p.userId === props.myUserId)
  if (!me) return 'GUEST'
  if (!me.isAlive) return 'DEAD'
  return 'ALIVE'
})

// Selection is local UI state — server is notified but not authoritative for display
const localSelected = ref<string | undefined>(props.dayPhase.selectedPlayerId)

// Reset when a new action phase begins
watch(
  () => props.dayPhase.subPhase,
  () => {
    localSelected.value = undefined
    hunterSelectedId.value = null
  },
)

const killedIds = computed(
  () => props.dayPhase.nightResult?.killedPlayers?.map((k) => k.killedPlayerId) ?? [],
)

const killedPlayers = computed(() => props.dayPhase.nightResult?.killedPlayers ?? [])

// The wolf who self-destructed (自爆) this day — surfaced in the death-banner
// area alongside any night kills. Cleared server-side at night-init.
const charmDeath = computed(() => props.dayPhase.charmDeath ?? null)
const selfDestruct = computed(() => props.dayPhase.selfDestruct ?? null)
// The knight's duel this day (public, camp only). Cleared server-side at night-init.
const knightDuel = computed(() => props.dayPhase.knightDuel ?? null)

function isKilledAndVisible(player: GamePlayer) {
  return killedIds.value.includes(player.userId) && props.dayPhase.subPhase === 'RESULT_REVEALED'
}

function slotVariant(player: GamePlayer) {
  if (isHunterNightShoot.value) {
    if (!player.isAlive) return 'dead' as const
    if (player.userId === hunterSelectedId.value) return 'selected' as const
    return 'alive' as const
  }
  if (isBadgeHandover.value) {
    if (!player.isAlive) return 'dead' as const
    if (player.userId === badgeSelectedId.value) return 'selected' as const
    return 'alive' as const
  }
  if (props.dayPhase.subPhase === 'RESULT_REVEALED') {
    if (isKilledAndVisible(player)) return 'killed' as const
    if (!player.isAlive) return 'dead' as const
    // In RESULT_REVEALED phase, no player should be selected (waiting for host to start vote)
    return 'alive' as const
  }
  if (props.dayPhase.subPhase === 'RESULT_HIDDEN') {
    // In RESULT_HIDDEN phase, no player should be selected (waiting for host to reveal result)
    return 'alive' as const
  }
  if (player.userId === localSelected.value) return 'selected' as const
  return 'alive' as const
}

function onTap(player: GamePlayer) {
  if (pickable(player)) {
    pickedId.value = player.userId
    return
  }
  if (isHunterNightShoot.value) {
    onHunterTap(player)
    return
  }
  if (isBadgeHandover.value) {
    onBadgeTap(player)
    return
  }
  if (canNote.value && player.userId !== props.myUserId) openNotes(player.userId)
}
</script>

<style scoped>
/* The row sits to the left of the floating sound button instead of above its clearance. */
.day-footer-order {
  padding: 0.625rem 5.25rem calc(0.875rem + env(safe-area-inset-bottom)) 1rem;
}
.order-dir,
.order-confirm {
  flex: 1 1 0;
  min-width: 0;
  height: 3rem;
  padding: 0 0.375rem;
  white-space: nowrap;
}
.order-confirm {
  flex-grow: 1.1;
}
.order-dir {
  font-size: 0.9375rem;
  font-family: 'Noto Serif SC', serif;
  font-variant-numeric: tabular-nums;
}
.order-dir-on {
  background: var(--ink);
  color: var(--paper);
  border-color: var(--ink);
}
.start-vote-after {
  font-weight: 500;
  font-size: 0.75rem;
  margin-left: 0.375rem;
}
.notes-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 16px 8px;
}
.notes-hint {
  flex: 1;
  font-size: 13px;
  color: var(--muted);
}
.notes-all {
  border: 1px solid var(--border);
  background: var(--card);
  border-radius: 999px;
  padding: 6px 12px;
  font-size: 13px;
  font-weight: 700;
  color: var(--text);
  white-space: nowrap;
  cursor: pointer;
}
.note-mark {
  position: absolute;
  top: 3px;
  left: 4px;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: var(--red);
  color: #fff;
  font-size: 11px;
  display: grid;
  place-items: center;
}

.day-wrap {
  display: flex;
  flex-direction: column;
  min-height: 100dvh;
  background: var(--bg);
}

.banner-info {
  background: rgba(138, 122, 101, 0.08);
  border: 1px solid var(--border-l);
}

.banner-icon {
  font-size: 1rem;
  color: var(--muted);
  flex-shrink: 0;
}

.banner-kill-text {
  font-size: 0.75rem;
  font-weight: 500;
  display: flex;
  gap: 0.25rem;
  flex-wrap: wrap;
  align-items: baseline;
}

.banner-kill-muted {
  color: var(--muted);
}

.banner-kill-red {
  color: var(--red);
  font-weight: 600;
}

.below-arch-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 6px;
  padding: 0 0.875rem 0.5rem;
}

/* Toolbar buttons sit in one row (wrapping on narrow phones) so the seat
   grid and the footer action stay above the fold. */
.right-stack {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 6px;
}
</style>
