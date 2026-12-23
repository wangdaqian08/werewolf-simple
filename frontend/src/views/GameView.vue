<template>
  <!-- E2E observability: data-phase / data-phase-sub / data-day-number
       expose authoritative state so cross-browser tests can assert
       phase delivery via testid-style attributes instead of inferring
       phase from per-component CSS classes (which only cover the rough
       grouping NIGHT/DAY/VOTING). -->
  <div
    :class="{ 'night-mode': isNight }"
    class="game-wrap"
    data-testid="game-wrap"
    :data-phase="gameStore.state?.phase ?? ''"
    :data-phase-sub="
      gameStore.state?.nightPhase?.subPhase ??
      gameStore.state?.votingPhase?.subPhase ??
      gameStore.state?.dayPhase?.subPhase ??
      gameStore.state?.sheriffElection?.subPhase ??
      ''
    "
    :data-day-number="
      gameStore.state?.nightPhase?.dayNumber ?? gameStore.state?.dayPhase?.dayNumber ?? ''
    "
  >
    <!-- Floating mute/unmute toggle with expanding volume slider -->
    <VolumeControl />

    <div
      v-if="myPlayer?.removedByHost && gameStore.state?.phase !== 'GAME_OVER'"
      class="declared-out-banner"
      data-testid="you-declared-out"
    >
      {{ $t('game.youDeclaredOut') }}
    </div>

    <!-- Role Reveal phase -->
    <template v-if="gameStore.state?.phase === 'ROLE_REVEAL' && gameStore.state?.myRole">
      <RoleRevealCard
        v-if="!hasConfirmedRole"
        :role="gameStore.state.myRole"
        :teammates="gameStore.state.roleReveal?.teammates"
        :revealed="isRoleRevealed"
        @reveal="isRoleRevealed = true"
        @hide="isRoleRevealed = false"
        @confirm="handleRoleConfirm"
      >
        <template v-if="gameStore.state.myRolePick" #banner>
          <div
            class="role-pick-result"
            :class="gameStore.state.myRolePick.tookEffect ? 'hit' : 'miss'"
            data-testid="role-pick-result"
          >
            <strong>{{
              $t(
                gameStore.state.myRolePick.tookEffect
                  ? 'game.rolePickTookEffect'
                  : gameStore.state.myRolePick.noSeats
                    ? 'rolePick.noSeats'
                    : 'game.rolePickMissed',
              )
            }}</strong>
            {{
              $t(
                gameStore.state.myRolePick.tookEffect
                  ? 'game.rolePickSpent'
                  : 'game.rolePickRefunded',
                {
                  camp: $t(`rv.rolePickCamp.${gameStore.state.myRolePick.choice}`),
                  price: gameStore.state.myRolePick.price,
                },
              )
            }}
          </div>
        </template>
        <TaskLine v-if="gameStore.state.myTask" class="role-task" :task="gameStore.state.myTask" />
      </RoleRevealCard>
      <div v-else class="waiting-screen">
        <div class="waiting-icon">⏳</div>
        <div class="waiting-title">{{ $t('game.waitingOthers') }}</div>
        <div class="waiting-count" data-testid="role-confirm-count">
          {{
            $t('game.roleConfirmCount', {
              n: gameStore.state.roleReveal?.confirmedCount ?? 1,
              total: gameStore.state.roleReveal?.totalCount ?? '?',
            })
          }}
        </div>
        <!-- Host: who has / hasn't confirmed, so the host knows whom to wait for -->
        <RoleConfirmList
          v-if="isHost"
          :players="gameStore.state.players"
          :confirmed-user-ids="gameStore.state.roleReveal?.confirmedUserIds ?? []"
        />
        <button
          v-if="
            isHost &&
            gameStore.state.roleReveal?.confirmedCount === gameStore.state.roleReveal?.totalCount
          "
          class="btn btn-primary"
          style="margin-top: 1.5rem"
          :class="{ 'is-loading': actionPending }"
          :disabled="actionPending"
          data-testid="start-night"
          @click="handleStartNight"
        >
          {{ $t('game.startNight') }}
        </button>
        <!-- Host: declare out a player who left before confirming their role -->
        <div v-if="isHost" style="margin-top: 1.5rem">
          <ActionMenu
            phase="ROLE_REVEAL"
            :is-alive="true"
            :is-host="true"
            :players="gameStore.state.players"
            :my-user-id="userStore.userId ?? ''"
            @declare-out="handleDeclareOut"
          />
        </div>
      </div>
    </template>

    <!-- Sheriff Election phase -->
    <template
      v-else-if="gameStore.state?.phase === 'SHERIFF_ELECTION' && gameStore.state?.sheriffElection"
    >
      <SheriffElection
        :key="`sheriff-${gameStore.state.sheriffElection.subPhase}-${gameStore.state.sheriffElection.pkCandidates ? 2 : 1}`"
        :role-history="gameStore.state?.roleHistory ?? null"
        :my-task="gameStore.state?.myTask ?? null"
        :mentor="gameStore.state?.mixedBlood?.mentor ?? null"
        :wolf-teammates="gameStore.state?.wolfTeammates ?? []"
        :election="gameStore.state.sheriffElection"
        :my-user-id="userStore.userId ?? ''"
        :is-host="isHost"
        :players="gameStore.state.players"
        :timer="gameStore.state?.timer ?? null"
        :timer-presets="gameStore.state?.timerPresetsSeconds ?? []"
        :timer-vip-lock="gameStore.state?.timerVipLock ?? null"
        :speech="gameStore.state?.speech ?? null"
        :my-role="gameStore.state?.myRole"
        :is-alive="
          gameStore.state?.players.find((p) => p.userId === userStore.userId)?.isAlive ?? false
        "
        :action-pending="actionPending"
        @run="handleSheriffRun"
        @pass="handleSheriffPass"
        @withdraw="handleSheriffWithdraw"
        @quit="handleSheriffQuit"
        @vote="handleSheriffVote"
        @abstain="handleSheriffAbstain"
        @set-speech-order="handleSheriffSetSpeechOrder"
        @reveal-result="handleSheriffRevealResult"
        @end-result="handleSheriffEndResult"
        @appoint="handleSheriffAppoint"
        @self-destruct="handleSelfDestruct"
        @declare-out="handleDeclareOut"
        @speech-start="handleSpeechStart"
        @speech-pause="handleSpeechPause"
        @speech-resume="handleSpeechResume"
        @speech-end="handleSpeechEnd"
      />
    </template>

    <!-- Night phase -->
    <template v-else-if="gameStore.state?.phase === 'NIGHT' && gameStore.state?.nightPhase">
      <NightPhase
        :key="`night-${gameStore.state.nightPhase.subPhase}-${gameStore.state.dayNumber}`"
        :night-phase="gameStore.state.nightPhase"
        :players="gameStore.state.players"
        :my-user-id="userStore.userId ?? ''"
        :my-role="gameStore.state.myRole"
        :action-pending="actionPending"
        :witch-self-save-allowed="gameStore.state.witchSelfSaveAllowed"
        :no-kill-allowed="gameStore.state.noKillAllowed ?? false"
        :guard-skip-allowed="gameStore.state.guardSkipAllowed ?? false"
        :rejection-count="nightRejections"
        :narration="nightNarration"
        :mentor="gameStore.state.mixedBlood?.mentor ?? null"
        :is-host="isHost"
        @resume-night="handleResumeNight"
        @select-player="handleNightSelect"
        @confirm="handleNightConfirm"
        @wolf-skip="handleWolfSkip"
        @guard-skip="handleGuardSkip"
        @witch-antidote="handleWitchAntidote"
        @witch-pass-antidote="handleWitchPassAntidote"
        @witch-poison="handleWitchPoison"
        @witch-pass-poison="handleWitchPassPoison"
        @witch-skip="handleWitchSkip"
        @night-action="handleNightAction"
      />
    </template>

    <!-- Voting phase -->
    <template v-else-if="gameStore.state?.phase === 'DAY_VOTING' && gameStore.state?.votingPhase">
      <VotingPhase
        :key="`voting-${gameStore.state.votingPhase.subPhase}-${gameStore.state.dayNumber}`"
        :role-history="gameStore.state?.roleHistory ?? null"
        :my-task="gameStore.state?.myTask ?? null"
        :mentor="gameStore.state?.mixedBlood?.mentor ?? null"
        :wolf-teammates="gameStore.state?.wolfTeammates ?? []"
        :game-id="Number(route.params.gameId)"
        :voting-phase="gameStore.state.votingPhase"
        :players="gameStore.state.players"
        :my-user-id="userStore.userId ?? ''"
        :is-host="isHost"
        :my-role="gameStore.state?.myRole"
        :is-alive="
          gameStore.state?.players.find((p) => p.userId === userStore.userId)?.isAlive ?? false
        "
        :current-sheriff-user-id="gameStore.state?.sheriffUserId ?? null"
        :timer="gameStore.state?.timer ?? null"
        :timer-presets="gameStore.state?.timerPresetsSeconds ?? []"
        :timer-vip-lock="gameStore.state?.timerVipLock ?? null"
        :speech="gameStore.state?.speech ?? null"
        :vote-history="gameStore.state?.voteHistory"
        :action-pending="actionPending"
        :game-settings="gameStore.state?.gameSettings ?? null"
        @select-player="handleVotingSelect"
        @vote="handleVotingVote"
        @skip="handleVotingSkip"
        @unvote="handleVotingUnvote"
        @reveal-voting="handleVotingReveal"
        @continue-voting="handleVotingContinue"
        @hunter-shoot="handleHunterShoot"
        @hunter-pass="handleHunterPass"
        @pass-badge="handlePassBadge"
        @destroy-badge="handleDestroyBadge"
        @self-destruct="handleSelfDestruct"
        @declare-out="handleDeclareOut"
        @speech-start="handleSpeechStart"
        @speech-pause="handleSpeechPause"
        @speech-resume="handleSpeechResume"
        @speech-end="handleSpeechEnd"
      />
    </template>

    <!-- Day phase -->
    <template v-else-if="gameStore.state?.phase === 'DAY_DISCUSSION' && gameStore.state?.dayPhase">
      <DayPhase
        :key="`${gameStore.state.dayPhase.subPhase}-${gameStore.state.dayPhase.dayNumber}`"
        :role-history="gameStore.state?.roleHistory ?? null"
        :my-task="gameStore.state?.myTask ?? null"
        :mentor="gameStore.state?.mixedBlood?.mentor ?? null"
        :wolf-teammates="gameStore.state?.wolfTeammates ?? []"
        :game-id="Number(route.params.gameId)"
        :day-phase="gameStore.state.dayPhase"
        :players="gameStore.state.players"
        :my-user-id="userStore.userId ?? ''"
        :is-host="isHost"
        :timer="gameStore.state?.timer ?? null"
        :timer-presets="gameStore.state?.timerPresetsSeconds ?? []"
        :timer-vip-lock="gameStore.state?.timerVipLock ?? null"
        :speech="gameStore.state?.speech ?? null"
        :my-role="gameStore.state?.myRole"
        :is-alive="
          gameStore.state?.players.find((p) => p.userId === userStore.userId)?.isAlive ?? false
        "
        :day-skip-voting="gameStore.state?.daySkipVoting ?? false"
        :knight-duel-used="gameStore.state?.knightDuelUsed ?? false"
        :sheriff-user-id="gameStore.state?.sheriffUserId ?? null"
        :action-pending="actionPending"
        :game-settings="gameStore.state?.gameSettings ?? null"
        @reveal-result="handleRevealResult"
        @start-vote="handleStartVote"
        @vote="handleDayVote"
        @skip="handleDaySkip"
        @self-destruct="handleSelfDestruct"
        @knight-duel="handleKnightDuel"
        @declare-out="handleDeclareOut"
        @continue-to-night="handleVotingContinue"
        @pass-badge="handlePassBadge"
        @destroy-badge="handleDestroyBadge"
        @hunter-shoot="handleHunterShoot"
        @hunter-pass="handleHunterPass"
        @set-speech-order="handleSetDaySpeechOrder"
        @speech-start="handleSpeechStart"
        @speech-pause="handleSpeechPause"
        @speech-resume="handleSpeechResume"
        @speech-end="handleSpeechEnd"
      />
    </template>

    <!-- Other game phases -->
    <template v-else>
      <!-- Phase header -->
      <header class="game-header">
        <div class="phase-label">{{ phaseLabel }}</div>
        <div class="day-badge">Day {{ gameStore.state?.dayNumber ?? 1 }}</div>
      </header>

      <!-- Player grid -->
      <section v-if="gameStore.state" class="player-grid">
        <PlayerSlot
          v-for="player in gameStore.state.players"
          :key="player.userId"
          :seat="player.seatIndex"
          :nickname="player.nickname"
          :avatar="player.avatar"
          :variant="playerSlotVariant(player)"
        >
          <template v-if="player.isSheriff" #top>
            <div class="sheriff-badge">⭐</div>
          </template>
          <template v-if="!player.isAlive" #overlay>
            <div class="slot-overlay dead-overlay">✕</div>
          </template>
        </PlayerSlot>
      </section>

      <!-- Event log -->
      <section v-if="gameStore.state?.events?.length" class="event-log">
        <div v-for="(event, i) in visibleEvents" :key="i" class="event-item">
          {{ event.message }}
        </div>
      </section>

      <!-- Action panel — rendered by backend phase -->
      <footer class="action-panel">
        <p class="action-hint">{{ actionHint }}</p>
      </footer>
    </template>

    <!-- Debug panel (mock mode only) -->
    <div v-if="isMock" class="debug-panel">
      <div class="debug-title">🛠 Debug — Role Reveal</div>
      <div class="debug-btns">
        <button class="debug-btn" data-testid="debug-role-reveal" @click="debugStartGame">
          Role Reveal
        </button>
        <button class="debug-btn" data-testid="debug-skip-sheriff" @click="debugSkipRole">
          Skip → Sheriff
        </button>
        <button class="debug-btn" data-testid="debug-skip-night" @click="debugSkipToNight">
          Skip → Night
        </button>
        <button class="debug-btn" data-testid="debug-confirm-all" @click="debugConfirmAll">
          All Confirmed
        </button>
      </div>
      <div class="debug-title" style="margin-top: 0.5rem">🛠 Debug — Day Scenarios</div>
      <div class="debug-btns" data-testid="debug-day-scenario-btns">
        <button
          class="debug-btn"
          data-testid="debug-scenario-host-hidden"
          @click="debugScenario('HOST_HIDDEN')"
        >
          Host·Hidden
        </button>
        <button
          class="debug-btn"
          data-testid="debug-scenario-host-revealed"
          @click="debugScenario('HOST_REVEALED')"
        >
          Host·Revealed
        </button>
        <button class="debug-btn" data-testid="debug-scenario-dead" @click="debugScenario('DEAD')">
          Dead
        </button>
        <button
          class="debug-btn"
          data-testid="debug-scenario-alive-hidden"
          @click="debugScenario('ALIVE_HIDDEN')"
        >
          Alive·Hidden
        </button>
        <button
          class="debug-btn"
          data-testid="debug-scenario-alive-revealed"
          @click="debugScenario('ALIVE_REVEALED')"
        >
          Alive·Revealed
        </button>
        <button
          class="debug-btn"
          data-testid="debug-scenario-guest"
          @click="debugScenario('GUEST')"
        >
          Guest
        </button>
      </div>
      <div class="debug-title" style="margin-top: 0.5rem">🛠 Debug — Day Phase</div>
      <div class="debug-btns" data-testid="debug-day-btns">
        <button class="debug-btn" data-testid="debug-day-hidden" @click="debugDay('HIDDEN')">
          Hidden
        </button>
        <button class="debug-btn" data-testid="debug-day-revealed" @click="debugDay('REVEALED')">
          Revealed
        </button>
      </div>
      <div class="debug-title" style="margin-top: 0.5rem">🛠 Debug — Night Screens</div>
      <div class="debug-btns">
        <button
          class="debug-btn"
          data-testid="debug-night-werewolf"
          @click="debugNight('WEREWOLF')"
        >
          Werewolf
        </button>
        <button
          class="debug-btn"
          data-testid="debug-night-seer-pick"
          @click="debugNight('SEER_PICK')"
        >
          Seer: Pick
        </button>
        <button
          class="debug-btn"
          data-testid="debug-night-seer-result"
          @click="debugNight('SEER_RESULT')"
        >
          Seer: Result
        </button>
        <button class="debug-btn" data-testid="debug-night-witch" @click="debugNight('WITCH')">
          Witch
        </button>
        <button class="debug-btn" data-testid="debug-night-guard" @click="debugNight('GUARD')">
          Guard
        </button>
        <button class="debug-btn" data-testid="debug-night-waiting" @click="debugNight('WAITING')">
          Waiting
        </button>
        <button class="debug-btn" data-testid="debug-night-dead" @click="debugNight('DEAD')">
          Dead Night
        </button>
        <button
          class="debug-btn debug-btn-exit"
          data-testid="debug-night-advance"
          @click="debugNightAdvance"
        >
          → Day
        </button>
      </div>
      <div class="debug-title" style="margin-top: 0.5rem">🛠 Debug — Voting Screens</div>
      <div class="debug-btns" data-testid="debug-voting-btns">
        <button class="debug-btn" data-testid="debug-voting" @click="debugVoting('DAY_VOTING')">
          Voting
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-voted"
          @click="debugVoting('VOTING_VOTED')"
        >
          Voted
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-revealed"
          @click="debugVoting('VOTING_REVEALED')"
        >
          Revealed
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-hunter"
          @click="debugVoting('HUNTER_SHOOT')"
        >
          Hunter
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-badge-handover"
          @click="debugVoting('BADGE_HANDOVER')"
        >
          Badge: Pick
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-badge-sheriff"
          @click="debugVoting('BADGE_SHERIFF')"
        >
          Badge: Sheriff
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-badge-burned"
          @click="debugVoting('BADGE_BURNED')"
        >
          Badge: Burned
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-no-history"
          @click="debugVoting('VOTING_NO_HISTORY')"
        >
          No History
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-no-data"
          @click="debugVoting('VOTING_NO_DATA')"
        >
          No Data
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-idiot-reveal"
          @click="debugVoting('IDIOT_REVEAL')"
        >
          Idiot Reveal
        </button>
        <button
          class="debug-btn"
          data-testid="debug-voting-re-voting"
          @click="debugVoting('RE_VOTING')"
        >
          Re-Vote
        </button>
        <button
          class="debug-btn debug-btn-exit"
          data-testid="debug-voting-advance"
          @click="debugVotingAdvance"
        >
          → Night
        </button>
      </div>
      <div class="debug-title" style="margin-top: 0.5rem">🛠 Debug — Game Over</div>
      <div class="debug-btns">
        <button
          class="debug-btn debug-btn-exit"
          data-testid="debug-game-over-village"
          @click="debugGameOver('VILLAGER')"
        >
          → Village Wins
        </button>
        <button
          class="debug-btn debug-btn-exit"
          data-testid="debug-game-over-wolf"
          @click="debugGameOver('WEREWOLF')"
        >
          → Wolf Wins
        </button>
      </div>
      <div class="debug-title" style="margin-top: 0.5rem">🛠 Debug — Sheriff Screens</div>
      <div class="debug-btns" data-testid="debug-sheriff-btns">
        <button
          class="debug-btn"
          data-testid="debug-sheriff-signup"
          @click="debugSheriff('SIGNUP')"
        >
          Sign-up
        </button>
        <button
          class="debug-btn"
          data-testid="debug-sheriff-speech-candidate"
          @click="debugSheriff('SPEECH_CANDIDATE')"
        >
          Speech: Me
        </button>
        <button
          class="debug-btn"
          data-testid="debug-sheriff-speech-audience"
          @click="debugSheriff('SPEECH_AUDIENCE')"
        >
          Speech: Watch
        </button>
        <button
          class="debug-btn"
          data-testid="debug-sheriff-voting"
          @click="debugSheriff('VOTING')"
        >
          Voting
        </button>
        <button
          class="debug-btn"
          data-testid="debug-sheriff-result"
          @click="debugSheriff('RESULT')"
        >
          Result
        </button>
        <button class="debug-btn" data-testid="debug-sheriff-tied" @click="debugSheriff('TIED')">
          Tied
        </button>
        <button
          class="debug-btn"
          data-testid="debug-sheriff-revote-speech"
          @click="debugSheriff('REVOTE_SPEECH')"
        >
          Round 2: Speech
        </button>
        <button
          class="debug-btn"
          data-testid="debug-sheriff-revote"
          @click="debugSheriff('REVOTE')"
        >
          Round 2: Vote
        </button>
        <button
          class="debug-btn debug-btn-exit"
          data-testid="debug-sheriff-exit"
          @click="debugExitSheriff"
        >
          ← Day
        </button>
      </div>
      <template
        v-if="
          gameStore.state?.phase === 'SHERIFF_ELECTION' &&
          gameStore.state?.sheriffElection?.subPhase === 'SIGNUP'
        "
      >
        <div class="debug-title" style="margin-top: 0.5rem">Candidates</div>
        <div class="debug-btns">
          <button class="debug-btn" @click="debugCandidateRun('u2', 'Alice', '😊')">+ Alice</button>
          <button class="debug-btn" @click="debugCandidateRemove('u2')">− Alice</button>
          <button class="debug-btn" @click="debugCandidateRun('u3', 'Bob', '🎭')">+ Bob</button>
          <button class="debug-btn" @click="debugCandidateRemove('u3')">− Bob</button>
          <button class="debug-btn" @click="debugCandidateRun('u6', 'Tom', '🐯')">+ Tom</button>
          <button class="debug-btn" @click="debugCandidateRemove('u6')">− Tom</button>
        </div>
      </template>
    </div>
  </div>
</template>

<script lang="ts" setup>
import { t } from '@/i18n'
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/userStore'
import { nightNarrationKey } from '@/utils/nightNarration'
import { useGameStore } from '@/stores/gameStore'
import { useRoomStore } from '@/stores/roomStore'
import { gameService } from '@/services/gameService'
import {
  createStompClient,
  disconnectStomp,
  getStompClient,
  subscribeToTopic,
} from '@/services/stompClient'
import http from '@/services/http'
import PlayerSlot from '@/components/PlayerSlot.vue'
import VolumeControl from '@/components/VolumeControl.vue'
import RoleRevealCard from '@/components/RoleRevealCard.vue'
import TaskLine from '@/components/TaskLine.vue'
import RoleConfirmList from '@/components/RoleConfirmList.vue'
import ActionMenu from '@/components/ActionMenu.vue'
import SheriffElection from '@/components/SheriffElection.vue'
import DayPhase from '@/components/DayPhase.vue'
import NightPhase from '@/components/NightPhase.vue'
import VotingPhase from '@/components/VotingPhase.vue'
import { useNavigationGuard } from '@/composables/useNavigationGuard'
import { useAudioService } from '@/composables/useAudioService'
import { useConnectionLifecycle } from '@/composables/useConnectionLifecycle'
import { useWakeLock } from '@/composables/useWakeLock'
import { audioService } from '@/services/audioService'
import type { GamePlayer, OrderSide } from '@/types'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const gameStore = useGameStore()
const roomStore = useRoomStore()

// Initialize audio service (installs phase + sub-phase BGM watchers).
useAudioService()

const isMock = import.meta.env.VITE_MOCK === 'true'
const hasConfirmedRole = ref(false)
const isRoleRevealed = ref(false)
const actionPending = ref(false)
// Night turn actions the backend rejected for a real reason (see NightPhase.rejectionCount).
const nightRejections = ref(0)
const SPEECH_CLOCK_ACTIONS = new Set([
  'SPEECH_START',
  'SPEECH_PAUSE',
  'SPEECH_RESUME',
  'SPEECH_END',
  'DAY_SET_SPEECH_ORDER',
])
const NIGHT_TURN_ACTIONS = new Set([
  'WOLF_KILL',
  'WOLF_SKIP',
  'SEER_CHECK',
  'SEER_CONFIRM',
  'WITCH_ACT',
  'GUARD_PROTECT',
  'GUARD_SKIP',
  'MECH_LEARN',
  'MECH_CHECK',
  'MECH_POISON',
  'MECH_PROTECT',
  'MECH_SKIP',
  'MECH_CONFIRM',
  'MEDIUM_CHECK',
  'MEDIUM_CONFIRM',
  'GRAVEKEEPER_CONFIRM',
  'GARGOYLE_CHECK',
  'GARGOYLE_SKIP',
  'GARGOYLE_CONFIRM',
  'WOLF_BEAUTY_CHARM',
  'WOLF_BEAUTY_SKIP',
  'MIXED_BLOOD_PICK',
])

// Wraps gameService.submitAction to always include the gameId from the route
async function action(req: Omit<import('@/types').GameActionRequest, 'gameId'>) {
  actionPending.value = true
  try {
    const gameId = Number(route.params.gameId)
    const res = await gameService.submitAction({ ...req, gameId })
    if (res && !res.success && res.message) {
      // Concurrent WOLF_KILL races (two wolves both clicking confirm at the
      // same moment) and repeats of any confirmed night turn (double tap,
      // retry) are swallowed silently — the UI is already correct and showing
      // an error would just confuse the player.
      //
      // BUT: a WOLF_SELECT rejection after a teammate has already confirmed
      // the kill DOES need to be visible. The lock (PR #88) means the second
      // wolf's selection is silently discarded; without an error toast they
      // wouldn't know why their re-pick didn't take effect, and might keep
      // clicking thinking the UI is broken.
      const isHarmlessKillRace =
        req.actionType !== 'WOLF_SELECT' && res.message.includes('already confirmed')
      // Two people pressed a countdown button at once: the first one won, and the
      // card already shows the result. No error for the other one.
      const isSpeechRace = SPEECH_CLOCK_ACTIONS.has(req.actionType)
      if (isHarmlessKillRace || isSpeechRace) {
        console.info('[GameView] Action silently rejected:', res.message)
      } else {
        if (NIGHT_TURN_ACTIONS.has(req.actionType)) nightRejections.value++
        console.error('[GameView] Action failed:', res.message)
        ElMessage({ message: res.message, type: 'error', duration: 3000 })
      }
      // If the action failed due to phase mismatch, refresh the state
      // …and after a lost countdown race, in case this client missed the winner's event.
      if (isSpeechRace || res.message.includes('phase') || res.message.includes('Phase')) {
        const state = await gameService.getState(gameId.toString())
        gameStore.setState(state)
      }
    }
    return res
  } finally {
    actionPending.value = false
  }
}

// The host's phone is the room's speaker; the narration line lets the host read the night aloud without sound.
const nightNarration = computed(() =>
  isHost.value
    ? nightNarrationKey([
        ...(gameStore.state?.audioReplayBuffer ?? []),
        gameStore.state?.audioSequence,
      ])
    : undefined,
)

const isHost = computed(() => {
  const hostId = gameStore.state?.hostId ?? roomStore.room?.hostId
  return hostId === userStore.userId
})

// Default mute for non-host players on every page load.
//
// Apply once when the game phase has loaded — gating on `phase` (not just
// `hostId`) means the trigger only fires after the full game payload from
// /api/game/{id}/state has populated the store, not on intermediate STOMP
// frames or partial room data. hostId and phase land together in that
// response, so the check is redundant on the happy path but documents the
// "wait for game state to be detected" intent and is robust to any future
// path that sets hostId without phase.
//
// VolumeControl subscribes to audioService.onMuteChange (see VolumeControl.vue)
// so its icon reflects this setMuted call regardless of mount order.
let appliedDefaultMute = false
watch(
  () => [userStore.userId, gameStore.state?.hostId, gameStore.state?.phase] as const,
  ([uid, hostId, phase]) => {
    if (appliedDefaultMute) return
    if (!uid || !hostId || !phase) return
    appliedDefaultMute = true
    audioService.setMuted(uid !== hostId)
  },
  { immediate: true },
)

useNavigationGuard()

// Keep the screen on for the duration of the game; mobile players hold their
// phones for 15+ minutes between meaningful taps, far past any default timeout.
useWakeLock()

// On tab resume / network resume, force a fresh STOMP connection so the
// existing `onConnect` reconnect handler refetches authoritative state. Closes
// the "stuck UI after backgrounding" gap that heartbeats alone can't reach.
useConnectionLifecycle({
  onResume: () => {
    const client = getStompClient()
    if (client?.active) {
      client.forceDisconnect()
    }
  },
})

const isNight = computed(() => gameStore.state?.phase === 'NIGHT')

const phaseLabel = computed(() => {
  switch (gameStore.state?.phase) {
    case 'SHERIFF_ELECTION':
      return t('game.phase.sheriff')
    case 'DAY_DISCUSSION':
      return t('game.phase.day')
    case 'DAY_VOTING':
      return t('game.phase.voting')
    case 'NIGHT':
      return t('game.phase.night')
    case 'GAME_OVER':
      return t('game.phase.over')
    default:
      return ''
  }
})

const actionHint = computed(() => {
  switch (gameStore.state?.phase) {
    case 'SHERIFF_ELECTION':
      return 'Waiting for sheriff election...'
    case 'DAY_DISCUSSION':
      return 'Listen to discussions...'
    case 'DAY_VOTING':
      return 'Tap a player to vote'
    case 'NIGHT':
      return 'Night falls... close your eyes'
    default:
      return ''
  }
})

const visibleEvents = computed(() => (gameStore.state?.events ?? []).slice(-5).reverse())

function playerSlotVariant(player: GamePlayer) {
  if (!player.isAlive) return 'dead' as const
  if (player.userId === userStore.userId) return 'me' as const
  return 'alive' as const
}

async function handleRoleConfirm() {
  hasConfirmedRole.value = true
  await action({ actionType: 'CONFIRM_ROLE' })
  // Re-fetch state so confirmedCount is accurate even if the RoleConfirmed
  // STOMP event arrived before the subscription was established.
  const updated = await gameService.getState(route.params.gameId as string)
  gameStore.setState(updated)
}

async function handleStartNight() {
  await action({ actionType: 'START_NIGHT' })
}

watch(
  () => gameStore.state?.phase,
  (phase) => {
    if (phase !== 'ROLE_REVEAL') {
      hasConfirmedRole.value = false
      isRoleRevealed.value = false
    }
  },
)

// Reactive redirect to /result when the game ends. There's already a STOMP
// listener in onMounted that catches `GameOver` events, but that path is
// event-only — if the event is delayed, dropped, or arrives during a state
// fetch race, the user (and our E2E tests) can be left on the previous
// NIGHT/VOTE_RESULT screen indefinitely. A reactive watch on phase=GAME_OVER
// is the safety net: any source that updates state.phase (STOMP event,
// initial state fetch on reconnect, refreshState() after VoteTally, etc.)
// triggers the redirect.
watch(
  () => gameStore.state?.phase,
  (phase) => {
    if (phase === 'GAME_OVER') {
      const gameId = route.params.gameId as string
      // Avoid double-pushing if we're already on /result/<id>
      if (!route.path.startsWith('/result/')) {
        router.push({ name: 'result', params: { gameId } })
      }
    }
  },
)

async function handleSheriffRun() {
  await action({ actionType: 'SHERIFF_CAMPAIGN' })
}
async function handleSheriffPass() {
  await action({ actionType: 'SHERIFF_PASS' })
}
async function handleSheriffWithdraw() {
  await action({ actionType: 'SHERIFF_QUIT' })
}
async function handleSheriffQuit() {
  await action({ actionType: 'SHERIFF_QUIT_CAMPAIGN' })
}
async function handleSheriffVote(userId: string) {
  await action({ actionType: 'SHERIFF_VOTE', targetId: userId })
}
async function handleSheriffAbstain() {
  await action({ actionType: 'SHERIFF_ABSTAIN' })
}
async function handleSheriffSetSpeechOrder(startUserId: string, direction: string) {
  await action({
    actionType: 'SHERIFF_SET_SPEECH_ORDER',
    targetId: startUserId,
    payload: { direction },
  })
}
async function handleSheriffRevealResult() {
  await action({ actionType: 'SHERIFF_REVEAL_RESULT' })
}
async function handleSheriffEndResult() {
  await action({ actionType: 'SHERIFF_END_RESULT' })
}
async function handleSheriffAppoint(userId: string) {
  await action({ actionType: 'SHERIFF_APPOINT', targetId: userId })
}
async function handleRevealResult() {
  await action({ actionType: 'REVEAL_NIGHT_RESULT' })
}
async function handleStartVote() {
  const currentPhase = gameStore.state?.phase
  const currentSubPhase = gameStore.state?.dayPhase?.subPhase

  if (currentPhase !== 'DAY_DISCUSSION') {
    ElMessage({
      message: t('game.badPhase', { phase: currentPhase }),
      type: 'error',
      duration: 5000,
    })
    // Refresh state to sync with backend
    const gameId = route.params.gameId as string
    const state = await gameService.getState(gameId)
    gameStore.setState(state)
    return
  }

  if (currentSubPhase !== 'RESULT_REVEALED') {
    ElMessage({
      message: t('game.revealFirst'),
      type: 'error',
      duration: 5000,
    })
    return
  }

  await action({ actionType: 'DAY_ADVANCE' })
}
async function handleDayVote(targetId: string) {
  await action({ actionType: 'DAY_VOTE', targetId })
}
async function handleDaySkip() {
  await action({ actionType: 'DAY_SKIP' })
}

// Speech countdown and order. The backend decides who may press what; a rejected countdown
// tap (someone else was first) just leaves the screen as it is, see action().
async function handleSpeechStart(durationSeconds: number) {
  await action({ actionType: 'SPEECH_START', payload: { durationSeconds } })
}
async function handleSpeechPause() {
  await action({ actionType: 'SPEECH_PAUSE' })
}
async function handleSpeechResume() {
  await action({ actionType: 'SPEECH_RESUME' })
}
async function handleSpeechEnd() {
  await action({ actionType: 'SPEECH_END' })
}
async function handleSetDaySpeechOrder(firstUserId: string, side: OrderSide) {
  await action({
    actionType: 'DAY_SET_SPEECH_ORDER',
    targetId: firstUserId,
    payload: { side },
  })
}

async function handleNightSelect(userId: string) {
  // Wolf selection is shared with teammates in real-time; other roles select locally only
  if (gameStore.state?.nightPhase?.subPhase === 'WEREWOLF_PICK') {
    await action({ actionType: 'WOLF_SELECT', targetId: userId })
  }
}
async function handleWolfSkip() {
  await action({ actionType: 'WOLF_SKIP' })
}
async function handleNightAction(actionType: string, targetId?: string) {
  const res = await action({ actionType, targetId })
  // The 混血兒 pick is private (nothing is broadcast), so re-read our own state to show the confirm card.
  if (actionType === 'MIXED_BLOOD_PICK' && res?.success) {
    const timerSeqAtFetch = gameStore.timerSeq
    const state = await gameService.getState(String(route.params.gameId))
    gameStore.setState(state, { timerSeqAtFetch })
  }
}
async function handleGuardSkip() {
  await action({ actionType: 'GUARD_SKIP' })
}
async function refreshState(): Promise<void> {
  const timerSeqAtFetch = gameStore.timerSeq
  const state = await gameService.getState(String(route.params.gameId))
  gameStore.setState(state, { timerSeqAtFetch })
}

async function handleNightConfirm(targetId?: string) {
  //console.log('[GameView] handleNightConfirm called with targetId:', targetId)
  const subPhase = gameStore.state?.nightPhase?.subPhase
  //console.log('[GameView] handleNightConfirm subPhase:', subPhase)
  switch (subPhase) {
    case 'WEREWOLF_PICK':
      if (targetId) await action({ actionType: 'WOLF_KILL', targetId })
      break
    case 'MECH_WOLF_PICK':
    case 'GARGOYLE_RESULT': {
      // The last wolf's kill, within its own turn. Nothing is broadcast, so re-read our own state
      // whatever the answer: after a lost response, or "Kill already confirmed" (dropped silently by
      // action()), the kill grid would otherwise stay up with no way to end the turn.
      if (!targetId) break
      try {
        await action({ actionType: 'WOLF_KILL', targetId })
      } finally {
        // A failed read only logs: tapping confirm again retries the kill, and this read with it.
        await refreshState().catch((e) => console.error('[GameView] state read failed', e))
      }
      break
    }
    case 'SEER_PICK':
      if (targetId) await action({ actionType: 'SEER_CHECK', targetId })
      break
    case 'SEER_RESULT':
      await action({ actionType: 'SEER_CONFIRM' })
      break
    case 'WITCH_ACT':
      // Witch confirm - submit all decisions to advance phase
      //console.log('[GameView] handleNightConfirm calling trySubmitWitchAct')
      await trySubmitWitchAct()
      break
    case 'GUARD_PICK':
      if (targetId) await action({ actionType: 'GUARD_PROTECT', targetId })
      break
    default:
    //console.log('[GameView] handleNightConfirm unknown subPhase:', subPhase)
  }
}

// Witch decisions - now submits immediately after each action
const witchUseAntidote = ref<boolean | undefined>(undefined)
const witchPoisonTargetId = ref<string | null | undefined>(undefined)

async function handleWitchAntidote() {
  witchUseAntidote.value = true
  witchPoisonTargetId.value = null // Automatically not using poison
  await trySubmitWitchAct()
}

async function handleWitchPassAntidote() {
  witchUseAntidote.value = false
  witchPoisonTargetId.value = null // Automatically not using poison
  await trySubmitWitchAct()
}

async function handleWitchPoison(targetId: string) {
  witchUseAntidote.value = false // Automatically not using antidote
  witchPoisonTargetId.value = targetId
  await trySubmitWitchAct()
}

async function handleWitchPassPoison() {
  witchUseAntidote.value = false
  witchPoisonTargetId.value = null
  await trySubmitWitchAct()
}

async function handleWitchSkip() {
  // When witch has no items, just skip the phase
  await action({
    actionType: 'WITCH_ACT',
    payload: { useAntidote: false, poisonTargetUserId: null },
  })
}

async function trySubmitWitchAct() {
  const nightPhase = gameStore.state?.nightPhase
  if (!nightPhase) {
    return
  }

  // Allow submission as soon as any decision is made
  const hasDecision =
    witchUseAntidote.value !== undefined || witchPoisonTargetId.value !== undefined
  if (!hasDecision) {
    return
  }

  const payload: Record<string, unknown> = {
    useAntidote: witchUseAntidote.value ?? false,
    poisonTargetUserId: witchPoisonTargetId.value,
  }
  await action({ actionType: 'WITCH_ACT', payload })
  witchUseAntidote.value = undefined
  witchPoisonTargetId.value = undefined
}

async function handleVotingSelect(_userId: string) {
  // Selection is local UI state only — no backend call needed
}
async function handleVotingVote(targetId: string) {
  await action({ actionType: 'SUBMIT_VOTE', targetId })
}
async function handleVotingSkip() {
  await action({ actionType: 'SUBMIT_VOTE' }) // no targetId = abstain
}
async function handleVotingUnvote() {
  await action({ actionType: 'VOTING_UNVOTE' })
}
async function handleVotingReveal() {
  await action({ actionType: 'VOTING_REVEAL_TALLY' })
}
async function handleVotingContinue() {
  await action({ actionType: 'VOTING_CONTINUE' })
}
async function handleHunterShoot(userId: string) {
  await action({ actionType: 'HUNTER_SHOOT', targetId: userId })
}
async function handleHunterPass() {
  // A pass is private (nothing is broadcast), so re-read our own state to close the shot screen.
  const res = await action({ actionType: 'HUNTER_PASS' })
  if (res?.success) gameStore.setState(await gameService.getState(String(route.params.gameId)))
}
async function handlePassBadge(userId: string) {
  await action({ actionType: 'BADGE_PASS', targetId: userId })
}
async function handleDestroyBadge() {
  await action({ actionType: 'BADGE_DESTROY' })
}
async function handleSelfDestruct(targetId?: string) {
  await action({ actionType: 'WOLF_SELF_DESTRUCT', targetId })
}

async function handleKnightDuel(targetId: string) {
  await action({ actionType: 'KNIGHT_DUEL', targetId })
}

async function handleDeclareOut(targetId: string) {
  await action({ actionType: 'HOST_DECLARE_OUT', targetId })
}

async function handleResumeNight() {
  await action({ actionType: 'HOST_RESUME_NIGHT' })
}

const myPlayer = computed(() => gameStore.state?.players.find((p) => p.userId === userStore.userId))

async function debugVoting(scenario: string) {
  await http.post('/debug/voting/scenario', { scenario })
}
async function debugVotingAdvance() {
  await http.post('/debug/voting/advance')
}

async function debugGameOver(winner: string) {
  await http.post('/debug/game/over', { winner })
}

async function debugNight(scenario: string) {
  await http.post('/debug/night/scenario', { scenario })
}
async function debugNightAdvance() {
  await http.post('/debug/night/advance')
}

async function debugStartGame() {
  await http.post('/debug/game/start')
}
async function debugSkipRole() {
  await http.post('/debug/role/skip')
}
async function debugSkipToNight() {
  await http.post('/debug/role/skip-night')
}
async function debugConfirmAll() {
  await http.post('/debug/role/confirm-all')
}

async function debugScenario(scenario: string) {
  await http.post('/debug/day/scenario', { scenario })
}

async function debugDay(preset: string) {
  await http.post('/debug/day/phase', { preset })
}

async function debugSheriff(preset: string) {
  await http.post('/debug/sheriff/phase', { preset })
}
async function debugExitSheriff() {
  await http.post('/debug/sheriff/exit')
}
async function debugCandidateRun(userId: string, nickname: string, avatar: string) {
  await http.post('/debug/sheriff/candidate', { userId, nickname, avatar, action: 'RUN' })
}
async function debugCandidateRemove(userId: string) {
  await http.post('/debug/sheriff/candidate', { userId, action: 'REMOVE' })
}

onMounted(async () => {
  const gameId = route.params.gameId as string

  try {
    await refreshState()
  } catch {
    router.push({ name: 'lobby' })
    return
  }

  // If the game ended before we mounted (or the player reloaded after GameOver),
  // jump to the result screen instead of rendering the blank fallback view.
  if (gameStore.state?.phase === 'GAME_OVER') {
    router.push({ name: 'result', params: { gameId } })
    return
  }

  if (userStore.token) {
    const client = createStompClient(userStore.token)
    client.onConnect = () => {
      subscribeToTopic(`/topic/game/${gameId}`, async (msg: { body: string }) => {
        const data = JSON.parse(msg.body)
        // Diagnostic: every STOMP frame leaves a trace before any branch
        // dispatch. Pairs with backend [broadcastAudio] log so missing-audio
        // regressions can be classified as "never reached frontend" vs
        // "reached frontend but not handled".
        console.log(
          '[stomp] received',
          data.type,
          data.audioSequence?.audioFiles ?? data.subPhase ?? data.phase ?? '',
        )
        // Mock sends full state snapshots; real backend sends typed domain events
        if (data.type === 'GAME_STATE_UPDATE') {
          gameStore.setState(data.payload)
        }
        if (data.type === 'GAME_EVENT') {
          gameStore.addEvent(data.payload)
        }
        // Real backend: the host declared a player out (they left the game)
        if (data.type === 'PlayerDeclaredOut') {
          ElMessage({
            message: t('game.declaredOut', {
              seat: t('common.seatDot', { n: data.seatIndex, name: data.nickname }),
            }),
            type: 'warning',
            duration: 4000,
          })
        }
        // Real backend: a player confirmed their role → count them and mark them confirmed
        if (data.type === 'RoleConfirmed') {
          gameStore.markRoleConfirmed(data.userId)
        }
        // Real backend: phase transition → re-fetch full state (covers ROLE_REVEAL→NIGHT, etc.)
        if (data.type === 'PhaseChanged') {
          // Normalize phase name for backward compatibility
          const normalizedPhase = normalizePhaseName(data.phase)

          // Small delay to ensure backend transaction has committed before we read state
          await new Promise((r) => setTimeout(r, 100))
          // A host timer start/stop can land while this GET is in flight (its
          // snapshot predates the timer commit); setState keeps the newer timer.
          const timerSeqAtFetch = gameStore.timerSeq
          let state = await gameService.getState(gameId)
          // Retry once if the fetched state doesn't match the event yet (slow-runner
          // commit race). Compare BOTH the phase AND the effective sub-phase, so a
          // sub-phase change *within* a phase (e.g. DAY_DISCUSSION RESULT_HIDDEN →
          // RESULT_REVEALED / BADGE_HANDOVER) also re-fetches.
          const fetchedSub =
            state.nightPhase?.subPhase ??
            state.votingPhase?.subPhase ??
            state.dayPhase?.subPhase ??
            state.sheriffElection?.subPhase ??
            null
          if (
            (normalizedPhase && state.phase !== normalizedPhase) ||
            (data.subPhase && fetchedSub !== data.subPhase)
          ) {
            await new Promise((r) => setTimeout(r, 300))
            state = await gameService.getState(gameId)
          }
          // Normalize state phase for consistency
          if (state) {
            state.phase = normalizePhaseName(state.phase) as any
          }
          // Audio is managed by AudioSequence events - don't touch audioSequence here
          gameStore.setState(state, { timerSeqAtFetch })
        }
        // Real backend: the night loop stalled or the host restarted it → re-fetch nightPhase.stalled
        if (data.type === 'NightLoopStatus') {
          gameStore.setState(await gameService.getState(gameId))
        }
        // Real backend: night sub-phase advanced (e.g. WAITING → WEREWOLF_PICK) → re-fetch state
        if (data.type === 'NightSubPhaseChanged') {
          // Small delay to ensure backend transaction has committed before we read state
          await new Promise((r) => setTimeout(r, 100))
          let state = await gameService.getState(gameId)
          // If fetched state doesn't match the event, retry once
          if (data.subPhase && state.nightPhase?.subPhase !== data.subPhase) {
            await new Promise((r) => setTimeout(r, 300))
            state = await gameService.getState(gameId)
          }
          // Audio is managed by AudioSequence events - don't touch audioSequence here
          gameStore.setState(state)
        }
        // Real backend: audio sequence from backend
        if (data.type === 'AudioSequence') {
          const state = gameStore.state
          if (state) {
            gameStore.setState({
              ...state,
              audioSequence: data.audioSequence,
            })
          }
        }
        // OpenEyes / CloseEyes are informational events from the night orchestrator.
        // Audio is driven exclusively by AudioSequence events (backend-calculated).
        // Handling audio here would duplicate what AudioSequence already plays.
        if (data.type === 'OpenEyes' || data.type === 'CloseEyes') {
          console.log(`[night] ${data.type} for role ${data.role}`)
        }
        // New event-driven approach: RoleAction event
        if (data.type === 'RoleAction') {
          // Handle role action prompt (for future UI enhancements)
          console.log('RoleAction received:', data)
          // This can be used to show action prompts for the current player
        }
        // Real backend: night result (kills) → re-fetch state
        if (data.type === 'NightResult') {
          await refreshState()
        }
        // A player died (vote / hunter / poison / etc.) → re-fetch so isAlive flips
        if (data.type === 'PlayerEliminated') {
          await refreshState()
        }
        // Hunter fired → target death + chain reactions land in state
        if (data.type === 'HunterShot') {
          await refreshState()
        }
        // 殉情 (day): the victim dies silently → re-fetch for the banner state
        if (data.type === 'PlayerCharmDeath') {
          await refreshState()
        }
        // Sheriff badge transferred or destroyed → re-fetch updated sheriff state
        if (data.type === 'BadgeHandover') {
          await refreshState()
        }
        // Sheriff elected (winner or host appointment) → re-fetch to get updated sheriff state
        if (data.type === 'SheriffElected') {
          await refreshState()
        }
        // Idiot revealed → re-fetch to get updated canVote/idiotRevealed player state
        if (data.type === 'IdiotRevealed') {
          await refreshState()
        }
        // Vote cast → re-fetch so votedPlayerIds/votesSubmitted updates for all viewers
        if (data.type === 'VoteSubmitted') {
          await refreshState()
        }
        // Vote tally revealed → re-fetch to get updated subPhase and tally
        // This is the main event that should trigger UI update; PhaseChanged is also sent but VoteTally is more complete
        if (data.type === 'VoteTally') {
          await refreshState()
        }
        // Timer update from host: update timer state in store directly (no state refetch needed)
        if (data.type === 'TimerUpdated') {
          gameStore.setTimer({
            remainingMs: data.remainingMs,
            durationMs: data.durationMs,
            running: data.running,
            paused: data.paused ?? false,
          })
        }
        // Both mock (GAME_OVER) and real backend (GameOver) navigate to result
        if (data.type === 'GAME_OVER' || data.type === 'GameOver') {
          router.push({ name: 'result', params: { gameId } })
        }
      })
      // Private channel for role-specific info (night actions, etc.)
      subscribeToTopic('/user/queue/private', async (msg: { body: string }) => {
        const data = JSON.parse(msg.body)
        if (data.type === 'RoleAssigned') {
          gameStore.setMyRole(data.role)
        } else if (data.type === 'WolfSelectionChanged') {
          gameStore.updateNightPhaseSelection(data.selectedTargetUserId)
        } else if (
          data.type === 'SeerResult' ||
          data.type === 'MediumResult' ||
          data.type === 'MechWolfResult' ||
          data.type === 'GargoyleResult'
        ) {
          // Refetch picks up nightPhase.seerCheckedUserId + seerResultIsWerewolf
          await refreshState()
        } else {
          gameStore.addEvent(data)
        }
      })
      // The broker does not replay: resync AFTER subscribing, on every connect (the first
      // one too), so nothing sent during the handshake or a disconnect is lost.
      refreshState().catch(() => {
        /* user can still recover via refresh */
      })
    }
    client.activate()
  }
})

onUnmounted(() => {
  disconnectStomp()
})

// ── Backward compatibility helpers ────────────────────────────────────────────────
/**
 * Map old phase names to new ones for backward compatibility
 */
function normalizePhaseName(phase: string | undefined): string {
  if (!phase) return phase || ''
  const phaseMap: Record<string, string> = {
    DAY_DISCUSSION: 'DAY_DISCUSSION',
    DAY_VOTING: 'DAY_VOTING',
  }
  return phaseMap[phase] || phase
}
</script>

<style scoped>
/* Audio control lives in VolumeControl.vue. */

.game-wrap {
  display: flex;
  flex-direction: column;
  min-height: 100dvh;
  background: var(--bg);
  transition: background 0.5s;
}

.night-mode {
  background: var(--ink);
  color: #f5f0e8;
}

.game-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 1rem 1.25rem;
  border-bottom: 1px solid rgba(255, 255, 255, 0.1);
}

.phase-label {
  font-family: 'Noto Serif SC', serif;
  font-size: 1rem;
  font-weight: 600;
}

.day-badge {
  font-size: 0.75rem;
  background: var(--red);
  color: #fff;
  padding: 0.25rem 0.625rem;
  border-radius: 1rem;
}

.player-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(85px, 47%), 1fr));
  gap: 0.625rem;
  padding: 1rem;
  flex: 1;
}

.dead-overlay {
  font-size: 1.5rem;
  color: var(--muted);
}

.event-log {
  padding: 0 1rem;
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
  max-height: 120px;
  overflow-y: auto;
}

.event-item {
  font-size: 0.8rem;
  color: var(--muted);
  padding: 0.25rem 0;
  border-bottom: 1px solid var(--border-l);
}

.action-panel {
  padding: 1rem 1rem var(--fab-clearance);
  border-top: 1px solid var(--border-l);
  background: var(--paper);
  min-height: 80px;
}

.night-mode .action-panel {
  background: rgba(255, 255, 255, 0.05);
  border-top-color: rgba(255, 255, 255, 0.1);
}

.action-hint {
  text-align: center;
  color: var(--muted);
  font-size: 0.875rem;
  margin: 0;
}

/* Waiting screen (after role confirmed) */
.declared-out-banner {
  position: fixed;
  top: env(safe-area-inset-top, 0);
  left: 0;
  right: 0;
  z-index: 200;
  padding: 6px 16px;
  background: var(--red, #b5251a);
  color: #fff;
  font-size: 14px;
  text-align: center;
}
.waiting-screen {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 100dvh;
  gap: 0.75rem;
  background: var(--bg);
  padding: 2rem 1.5rem;
  text-align: center;
}

/* Band at the top of the role card: the negative margins cancel .role-card's padding. */
.role-pick-result {
  align-self: stretch;
  margin: -3.5rem -1.5rem 1.25rem;
  padding: 0.625rem 1rem;
  border-radius: calc(1rem - 1px) calc(1rem - 1px) 0 0;
  font-size: 0.8125rem;
  line-height: 1.5;
}

.role-pick-result strong {
  display: block;
  font-size: 1rem;
  font-weight: 700;
}

.role-pick-result.hit {
  background: #e6efe7;
  color: var(--green);
}

.role-pick-result.miss {
  background: #f6ecd8;
  color: #6f5018;
}

.waiting-icon {
  font-size: 3rem;
  margin-bottom: 0.5rem;
}

.waiting-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.25rem;
  font-weight: 600;
  color: var(--text);
}

.waiting-subtitle {
  font-size: 0.875rem;
  color: var(--muted);
}

.waiting-count {
  font-size: 1rem;
  color: var(--gold);
  font-weight: 500;
  margin-top: 0.5rem;
}

/* Debug panel */
.debug-panel {
  border: 1px dashed var(--border);
  border-radius: 0.375rem;
  padding: 0.625rem 0.75rem;
  background: rgba(160, 120, 48, 0.04);
  margin: 0.5rem 1rem 0.75rem;
}

.debug-title {
  font-size: 0.625rem;
  letter-spacing: 0.1em;
  color: var(--gold);
  text-transform: uppercase;
  margin-bottom: 0.5rem;
}

.debug-btns {
  display: flex;
  flex-wrap: wrap;
  gap: 0.375rem;
}

.debug-btn {
  background: none;
  border: 1px solid var(--border);
  border-radius: 0.25rem;
  padding: 0.25rem 0.625rem;
  font-size: 0.625rem;
  color: var(--muted);
  cursor: pointer;
  font-family: inherit;
}

.debug-btn:hover {
  border-color: var(--gold);
  color: var(--gold);
}

.debug-btn-exit {
  margin-left: auto;
}
</style>
