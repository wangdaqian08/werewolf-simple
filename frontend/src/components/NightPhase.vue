<template>
  <div class="nw">
    <!-- ── Header ──────────────────────────────────────────────────────── -->
    <header class="nh">
      <div class="nh-moon">🌙</div>
      <div class="nh-title">
        {{ subPhase === 'SEER_RESULT' ? $t('night.seerResult') : $t('night.falls') }}
      </div>
      <div class="nh-round">
        {{ $t('night.round', { n: nightPhase.dayNumber }) }}
      </div>
    </header>

    <!-- ── Night loop stalled: the host restarts it ──────────────────── -->
    <div v-if="nightPhase.stalled" class="banner-area" data-testid="night-stalled">
      <div class="banner banner-kill">
        <span class="banner-icon">⚠️</span>
        <div class="stalled-body">
          <div class="srh-title">
            {{ isHost ? $t('night.stalled.host') : $t('night.stalled.player') }}
          </div>
          <button
            v-if="isHost"
            class="btn btn-primary stalled-btn"
            data-testid="night-resume"
            :disabled="actionPending"
            :class="{ 'is-loading': actionPending }"
            @click="emit('resumeNight')"
          >
            {{ $t('night.stalled.resume') }}
          </button>
        </div>
      </div>
    </div>

    <!-- ── Role badge (hidden for WAITING) ────────────────────────────── -->
    <div v-if="isMyTurn && meta" class="rb">
      <span class="rb-emoji">{{ meta.emoji }}</span>
      <div class="rb-body">
        <div class="rb-names">
          {{ roleName(myRole) }}
          <span v-if="roleTag(myRole)" :class="`rb-tag rb-tag-${meta.team}`">{{
            roleTag(myRole)
          }}</span>
        </div>
        <div class="rb-sub">{{ badgeSub }}</div>
      </div>
    </div>

    <!-- ── Host narration strip, on the host's own turn ─────────────────── -->
    <div
      v-if="narration && isMyTurn && !hasActed"
      class="narration-strip"
      data-testid="night-narration"
    >
      {{ $t(`night.narration.${narration}`) }}
    </div>

    <!-- ── Dead player banner ─────────────────────────────────────────── -->
    <div v-if="me && !me.isAlive" class="banner-area">
      <div class="banner banner-info">
        <span class="banner-icon"> 👤 </span>
        <div>
          <div class="srh-title">{{ $t('night.youOut') }}</div>
        </div>
      </div>
    </div>

    <!-- ── WEREWOLF_PICK (and a lone wolf's kill at MECH_WOLF_PICK / GARGOYLE_RESULT) ── -->
    <template v-if="showKillGrid && me?.isAlive && !hasActed">
      <!-- The last wolf, the gargoyle, kills after its check (先验后刀): its result stays in view. -->
      <GargoyleTurn
        v-if="subPhase === 'GARGOYLE_RESULT'"
        result-only
        :sub-phase="subPhase"
        :gargoyle="nightPhase.gargoyle"
        :players="players"
        :my-user-id="myUserId"
      />
      <div v-if="nightPhase.teammates?.length" class="team-row">
        <span class="tr-label">{{ $t('night.teammates') }}</span>
        <span v-for="(mate, i) in nightPhase.teammates" :key="mate" class="tr-name">
          {{ mate }}<template v-if="i < nightPhase.teammates!.length - 1"> · </template>
        </span>
      </div>
      <div class="pick-hint">{{ $t('night.pickHint') }}</div>
      <section class="player-grid">
        <PlayerSlot
          v-for="p in players"
          :key="p.userId"
          :self="p.userId === myUserId"
          mode="room"
          :seat="p.seatIndex"
          :nickname="p.nickname"
          :avatar="p.avatar ?? '👤'"
          :variant="wolfVariantFn(p)"
          :aria-disabled="!isWolfTargetFn(p) ? 'true' : undefined"
          @click="isWolfTargetFn(p) && selectPlayer(p.userId)"
        >
          <template v-if="p.isSheriff" #badge>
            <div class="sheriff-badge">⭐</div>
          </template>
          <template v-if="!p.isAlive" #overlay>
            <div class="slot-overlay np-dead-x">✕</div>
          </template>
        </PlayerSlot>
      </section>
      <footer class="nf">
        <button
          v-if="noKillAllowed && !loneKill"
          class="btn btn-secondary nf-btn"
          data-testid="wolf-skip-kill"
          :class="{ 'is-loading': actionPending }"
          :disabled="actionPending"
          @click="confirmWolfSkip"
        >
          {{ $t('night.noKill') }}
        </button>
        <button
          class="btn btn-danger nf-btn"
          data-testid="wolf-confirm-kill"
          :class="{ 'is-loading': actionPending }"
          :disabled="!effectivePhase.selectedTargetId || actionPending"
          @click="confirmWolfKill"
        >
          {{ $t('night.confirmAttack') }}
        </button>
      </footer>
    </template>

    <!-- ── SEER_PICK ──────────────────────────────────────────────────── -->
    <template v-else-if="subPhase === 'SEER_PICK' && myRole === 'SEER' && me?.isAlive">
      <div class="pick-hint">{{ $t('night.selectAPlayerTo') }}</div>
      <section class="player-grid">
        <PlayerSlot
          v-for="p in players"
          :key="p.userId"
          :self="p.userId === myUserId"
          mode="room"
          :seat="p.seatIndex"
          :nickname="p.nickname"
          :avatar="p.avatar ?? '👤'"
          :variant="seerVariantFn(p)"
          :aria-disabled="!isSeerTargetFn(p) ? 'true' : undefined"
          @click="isSeerTargetFn(p) && selectPlayer(p.userId)"
        >
          <template v-if="p.isSheriff" #badge>
            <div class="sheriff-badge">⭐</div>
          </template>
          <template v-if="!p.isAlive" #overlay>
            <div class="slot-overlay np-dead-x">✕</div>
          </template>
        </PlayerSlot>
      </section>
      <footer class="nf">
        <button
          class="btn btn-danger nf-btn"
          data-testid="seer-check"
          :class="{ 'is-loading': actionPending }"
          :disabled="!effectivePhase.selectedTargetId || actionPending"
          @click="emit('confirm', localSelected)"
        >
          {{ $t('night.check') }}
        </button>
      </footer>
    </template>

    <!-- ── SEER_RESULT ────────────────────────────────────────────────── -->
    <template
      v-else-if="
        subPhase === 'SEER_RESULT' &&
        myRole === 'SEER' &&
        nightPhase.seerResult &&
        me?.isAlive &&
        !hasActed
      "
    >
      <div class="sr-wrap">
        <div
          :class="[
            'sr-card',
            nightPhase.seerResult.isWerewolf === null
              ? 'sr-blocked'
              : nightPhase.seerResult.isWerewolf
                ? 'sr-wolf'
                : 'sr-village',
          ]"
          data-testid="seer-result-card"
          :data-alignment="
            nightPhase.seerResult.isWerewolf === null
              ? 'blocked'
              : nightPhase.seerResult.isWerewolf
                ? 'wolf'
                : 'village'
          "
          :data-checked-seat="nightPhase.seerResult.checkedSeatIndex"
        >
          <div class="sr-player">
            {{
              $t('common.seatDot', {
                n: nightPhase.seerResult.checkedSeatIndex,
                name: nightPhase.seerResult.checkedNickname,
              })
            }}
          </div>
          <div class="sr-verdict">
            {{
              nightPhase.seerResult.isWerewolf === null
                ? $t('night.isBlocked')
                : nightPhase.seerResult.isWerewolf
                  ? $t('night.isWolf')
                  : $t('night.isGood')
            }}
          </div>
        </div>
        <div class="sr-hist">
          <div class="srh-title">{{ $t('night.history') }}</div>
          <template v-if="nightPhase.seerResult.history.length">
            <div
              v-for="h in nightPhase.seerResult.history"
              :key="`${h.round}-${h.nickname}`"
              class="srh-row"
            >
              <span class="srh-round">{{ $t('night.round', { n: h.round }) }}</span>
              <span class="srh-sep">·</span>
              <span class="srh-name">{{ h.nickname }}</span>
              <span class="srh-arrow">→</span>
              <span
                :class="
                  h.isWerewolf === null ? 'srh-blocked' : h.isWerewolf ? 'srh-wolf' : 'srh-ok'
                "
              >
                {{
                  h.isWerewolf === null
                    ? $t('night.histBlocked')
                    : h.isWerewolf
                      ? $t('night.histWolf')
                      : $t('night.histGood')
                }}
              </span>
            </div>
          </template>
          <div v-else class="srh-empty">{{ $t('night.noHistory') }}</div>
        </div>
        <footer class="nf" style="margin-top: auto">
          <button
            class="btn btn-secondary nf-btn"
            data-testid="seer-done"
            :class="{ 'is-loading': actionPending }"
            :disabled="actionPending"
            @click="confirmSeerDone"
          >
            {{ $t('night.done') }}
          </button>
        </footer>
      </div>
    </template>

    <!-- ── WITCH_ACT ───────────────────────────────────────────────────── -->
    <template
      v-else-if="subPhase === 'WITCH_ACT' && myRole === 'WITCH' && me?.isAlive && !hasActed"
    >
      <!-- Antidote — always visible when witch has it; grayed out after decision -->
      <div
        v-if="nightPhase.hasAntidote"
        :class="['w-section', nightPhase.antidoteDecided && 'ws-decided']"
      >
        <div class="ws-hdr">
          <span class="ws-pill ws-pill-green">{{ $t('night.antidote1') }}</span>
        </div>
        <p v-if="nightPhase.attackedPlayerId" class="ws-desc">
          <i18n-t keypath="night.attackedAsk" tag="span">
            <template #who>
              <span class="ws-killed">
                {{
                  $t('common.seatTight', {
                    n: nightPhase.attackedSeatIndex,
                    name: nightPhase.attackedNickname,
                  })
                }}
              </span>
            </template>
          </i18n-t>
        </p>
        <p v-else class="ws-desc" data-testid="witch-no-victim">
          {{ $t('night.noOneWasAttacked') }}
        </p>
        <p
          v-if="witchSelfSaveBlocked"
          class="ws-desc ws-blocked-note"
          data-testid="witch-self-save-blocked"
        >
          {{ witchSelfSaveAllowed ? $t('night.selfSaveFirst') : $t('night.selfSaveOff') }}
        </p>
        <div class="ws-row">
          <button
            v-if="nightPhase.attackedPlayerId && !witchSelfSaveBlocked"
            class="btn btn-primary ws-btn"
            data-testid="witch-antidote"
            :class="{ 'is-loading': actionPending }"
            :disabled="!!nightPhase.antidoteDecided || actionPending"
            @click="confirmWitchAntidote"
          >
            {{ $t('night.useAntidote') }}
          </button>
          <button
            class="btn btn-secondary ws-btn"
            data-testid="switch-pass-antidote"
            :class="{ 'is-loading': actionPending }"
            :disabled="!!nightPhase.antidoteDecided || actionPending"
            @click="confirmWitchPassAntidote"
          >
            {{ $t('night.pass') }}
          </button>
        </div>
      </div>

      <!-- Poison — always visible when witch has it; grayed out after decision -->
      <div
        v-if="nightPhase.hasPoison"
        :class="['w-section', nightPhase.poisonDecided && 'ws-decided']"
      >
        <div class="ws-hdr">
          <span class="ws-pill ws-pill-red">{{ $t('night.poison1') }}</span>
        </div>
        <p class="ws-desc">{{ $t('night.poisonAsk') }}</p>
        <template v-if="poisonMode && !nightPhase.poisonDecided">
          <section class="player-grid player-grid-sm">
            <PlayerSlot
              v-for="p in players"
              :key="p.userId"
              :self="p.userId === myUserId"
              mode="room"
              :seat="p.seatIndex"
              :nickname="p.nickname"
              :avatar="p.avatar ?? '👤'"
              :variant="poisonVariantFn(p)"
              :aria-disabled="!isPoisonTargetFn(p) ? 'true' : undefined"
              @click="isPoisonTargetFn(p) && selectPlayer(p.userId)"
            >
              <template v-if="p.isSheriff" #badge>
                <div class="sheriff-badge">⭐</div>
              </template>
              <template v-if="!p.isAlive" #overlay>
                <div class="slot-overlay np-dead-x">✕</div>
              </template>
            </PlayerSlot>
          </section>
          <div class="ws-row">
            <button
              class="btn btn-primary ws-btn"
              data-testid="witch-poison-confirm"
              :class="{ 'is-loading': actionPending }"
              :disabled="!effectivePhase.selectedTargetId || actionPending"
              @click="confirmWitchPoison(effectivePhase.selectedTargetId!)"
            >
              {{ $t('night.confirmPoison') }}
            </button>
            <button
              class="btn btn-secondary ws-btn"
              data-testid="poison-mode-cancel"
              @click="poisonMode = false"
            >
              {{ $t('common.cancel') }}
            </button>
          </div>
        </template>
        <div v-else class="ws-row">
          <button
            class="btn btn-danger ws-btn"
            data-testid="use-poison"
            :class="{ 'is-loading': actionPending }"
            :disabled="!!nightPhase.poisonDecided || actionPending"
            @click="poisonMode = true"
          >
            {{ $t('night.usePoison') }}
          </button>
          <button
            class="btn btn-secondary ws-btn"
            data-testid="switch-pass-poison"
            :class="{ 'is-loading': actionPending }"
            :disabled="!!nightPhase.poisonDecided || actionPending"
            @click="confirmWitchPassPoison"
          >
            {{ $t('night.dontUse') }}
          </button>
        </div>
      </div>

      <!-- No items available - show done button -->
      <div v-if="!nightPhase.hasAntidote && !nightPhase.hasPoison" class="w-section">
        <div class="ws-hdr">
          <span class="ws-pill">{{ $t('night.witch') }}</span>
        </div>
        <p class="ws-desc">{{ $t('night.noItems') }}</p>
        <div class="ws-row">
          <button
            class="btn btn-primary ws-btn"
            data-testid="witch-skip"
            :class="{ 'is-loading': actionPending }"
            :disabled="actionPending"
            @click="confirmWitchSkip"
          >
            {{ $t('night.done2') }}
          </button>
        </div>
      </div>
    </template>

    <!-- ── GUARD_PICK ──────────────────────────────────────────────────── -->
    <template
      v-else-if="subPhase === 'GUARD_PICK' && myRole === 'GUARD' && me?.isAlive && !hasActed"
    >
      <div class="pick-hint">
        {{ $t('night.protectHint') }}
        <span v-if="nightPhase.previousGuardTargetId" class="guard-note">
          {{
            $t('night.prevGuard', {
              who: $t('common.seatTight', {
                n: prevGuardPlayer?.seatIndex,
                name: prevGuardPlayer?.nickname,
              }),
            })
          }}
        </span>
      </div>
      <section class="player-grid">
        <PlayerSlot
          v-for="p in players"
          :key="p.userId"
          :self="p.userId === myUserId"
          mode="room"
          :seat="p.seatIndex"
          :nickname="p.nickname"
          :avatar="p.avatar ?? '👤'"
          :variant="guardVariantFn(p)"
          :data-prev-guard="p.userId === nightPhase.previousGuardTargetId ? 'true' : undefined"
          :aria-disabled="!isGuardTargetFn(p) ? 'true' : undefined"
          @click="isGuardTargetFn(p) && selectPlayer(p.userId)"
        >
          <template v-if="p.isSheriff" #badge>
            <div class="sheriff-badge">⭐</div>
          </template>
          <template v-if="!p.isAlive" #overlay>
            <div class="slot-overlay np-dead-x">✕</div>
          </template>
        </PlayerSlot>
      </section>
      <footer class="nf">
        <button
          v-if="guardSkipAllowed"
          class="btn btn-secondary nf-btn"
          data-testid="guard-skip"
          :class="{ 'is-loading': actionPending }"
          :disabled="actionPending"
          @click="confirmGuardSkip"
        >
          {{ $t('night.noProtect') }}
        </button>
        <!-- Guard confirm is RED per design -->
        <button
          class="btn btn-danger nf-btn"
          data-testid="guard-confirm-protect"
          :class="{ 'is-loading': actionPending }"
          :disabled="!effectivePhase.selectedTargetId || actionPending"
          @click="confirmGuardProtect"
        >
          {{ $t('night.confirmProtect') }}
        </button>
      </footer>
    </template>

    <!-- ── GARGOYLE_* / WOLF_BEAUTY_PICK / MECH_WOLF_* / MEDIUM_* / GRAVEKEEPER_RESULT ── -->
    <GargoyleTurn
      v-else-if="
        (subPhase === 'GARGOYLE_PICK' || subPhase === 'GARGOYLE_RESULT') &&
        myRole === 'GARGOYLE' &&
        me?.isAlive &&
        !hasActed
      "
      :sub-phase="subPhase"
      :gargoyle="nightPhase.gargoyle"
      :players="players"
      :my-user-id="myUserId"
      :action-pending="actionPending"
      @action="sendNightAction"
    />
    <!-- Its choice ends the turn; once the server has it (result), a reload shows closed eyes. -->
    <WolfBeautyTurn
      v-else-if="
        subPhase === 'WOLF_BEAUTY_PICK' &&
        myRole === 'WOLF_BEAUTY' &&
        me?.isAlive &&
        !hasActed &&
        !nightPhase.wolfBeauty?.result
      "
      :wolf-beauty="nightPhase.wolfBeauty"
      :players="players"
      :my-user-id="myUserId"
      :action-pending="actionPending"
      @action="sendNightAction"
    />
    <!-- Night 1 only: the pick, then the confirm card (read from the server) until the night ends. -->
    <MixedBloodTurn
      v-else-if="
        myRole === 'MIXED_BLOOD' &&
        me?.isAlive &&
        (subPhase === 'MIXED_BLOOD_PICK' || (mentor && nightPhase.dayNumber === 1))
      "
      :players="players"
      :my-user-id="myUserId"
      :mentor="mentor ?? null"
      :action-pending="actionPending"
      @action="sendNightAction"
    />
    <MechWolfTurn
      v-else-if="
        (subPhase === 'MECH_WOLF_PICK' || subPhase === 'MECH_WOLF_RESULT') &&
        myRole === 'MECHANICAL_WOLF' &&
        me?.isAlive &&
        !hasActed
      "
      :sub-phase="subPhase"
      :mech-wolf="nightPhase.mechWolf"
      :players="players"
      :my-user-id="myUserId"
      :action-pending="actionPending"
      @action="sendNightAction"
    />
    <MediumTurn
      v-else-if="
        (subPhase === 'MEDIUM_PICK' || subPhase === 'MEDIUM_RESULT') &&
        myRole === 'MEDIUM' &&
        me?.isAlive &&
        !hasActed
      "
      :sub-phase="subPhase"
      :medium-result="nightPhase.mediumResult"
      :players="players"
      :my-user-id="myUserId"
      :action-pending="actionPending"
      @action="sendNightAction"
    />
    <GravekeeperTurn
      v-else-if="
        subPhase === 'GRAVEKEEPER_RESULT' && myRole === 'GRAVEKEEPER' && me?.isAlive && !hasActed
      "
      :gravekeeper-result="nightPhase.gravekeeperResult"
      :day-number="nightPhase.dayNumber"
      :action-pending="actionPending"
      @action="sendNightAction"
    />

    <!-- ── Sleep screen — non-actor during any active phase ──────────── -->
    <template v-else-if="subPhase !== 'WAITING'">
      <div class="sleep-screen">
        <div class="ss-emoji">🌙</div>
        <div class="ss-title" data-testid="sleep-screen-title">
          <span v-if="narration" data-testid="night-narration">{{
            $t(`night.narration.${narration}`)
          }}</span>
          <template v-else>{{
            me && !me.isAlive ? $t('night.falls') : $t('night.closeEyes')
          }}</template>
        </div>
        <div v-if="$i18n.locale === 'zh'" class="ss-en">
          {{
            narration
              ? $t(`night.narration.${narration}`, {}, { locale: 'en' })
              : me && !me.isAlive
                ? $t('night.comingEn', {}, { locale: 'en' })
                : $t('night.inProgressEn', {}, { locale: 'en' })
          }}
        </div>
        <div class="ss-sub">
          {{ me && !me.isAlive ? $t('night.everyoneClose') : $t('night.waitingOthers') }}
        </div>
      </div>
    </template>

    <!-- ── WAITING ────────────────────────────────────────────────────── -->
    <template v-else-if="subPhase === 'WAITING'">
      <div class="sleep-screen">
        <div class="ss-emoji">🌙</div>
        <div class="ss-title" data-testid="sleep-screen-title">
          <span v-if="narration" data-testid="night-narration">{{
            $t(`night.narration.${narration}`)
          }}</span>
          <template v-else>{{ $t('night.beginning') }}</template>
        </div>
        <div v-if="$i18n.locale === 'zh'" class="ss-en">
          {{
            narration
              ? $t(`night.narration.${narration}`, {}, { locale: 'en' })
              : $t('night.beginningEn', {}, { locale: 'en' })
          }}
        </div>
        <div class="ss-sub">{{ $t('night.everyoneClose') }}</div>
      </div>
    </template>
  </div>
</template>

<script lang="ts" setup>
import { t } from '@/i18n'
import { roleName, roleTag } from '@/utils/roleDefinitions'
import { computed, ref, watch } from 'vue'

import type { GamePlayer, NightPhaseState, PlayerRole } from '@/types'
import PlayerSlot from '@/components/PlayerSlot.vue'
import MechWolfTurn from '@/components/MechWolfTurn.vue'
import MediumTurn from '@/components/MediumTurn.vue'
import GravekeeperTurn from '@/components/GravekeeperTurn.vue'
import GargoyleTurn from '@/components/GargoyleTurn.vue'
import WolfBeautyTurn from '@/components/WolfBeautyTurn.vue'
import MixedBloodTurn from '@/components/MixedBloodTurn.vue'
import {
  guardVariant,
  isGuardTarget,
  isPoisonTarget,
  isSeerTarget,
  isWolfTarget,
  poisonVariant,
  seerVariant,
  wolfVariant,
} from '@/utils/nightPhaseHelpers'

const props = withDefaults(
  defineProps<{
    nightPhase: NightPhaseState
    players: GamePlayer[]
    myUserId: string
    myRole?: PlayerRole
    actionPending?: boolean
    witchSelfSaveAllowed?: boolean
    noKillAllowed?: boolean
    guardSkipAllowed?: boolean
    // Bumped by the parent when the backend rejects this player's night action.
    rejectionCount?: number
    // Host only: `night.narration.*` key of the line being narrated (see nightNarration.ts).
    narration?: string
    // 混血兒 only: my 榜樣 once picked (state.mixedBlood.mentor).
    mentor?: { userId: string; seatIndex: number; nickname: string } | null
    // Only the host may restart a stalled night (HOST_RESUME_NIGHT).
    isHost?: boolean
  }>(),
  {
    // Vue 3 coerces a missing boolean prop to `false`, but the safe default
    // here is `true` — self-save was the historical behavior; only the new
    // room-config opt-in disables it. Pin the default so callers that omit
    // the prop (older mocks, tests, demo data) don't accidentally block
    // self-save for every witch.
    witchSelfSaveAllowed: true,
    mentor: null,
  },
)

// The backend decides (night-1-only rule + room toggle); the prop fallback serves
// payloads without the flag (mock mode).
const witchSelfSaveBlocked = computed(
  () =>
    props.nightPhase.selfSaveBlocked ??
    (!props.witchSelfSaveAllowed && props.nightPhase.attackedPlayerId === props.myUserId),
)

const emit = defineEmits<{
  selectPlayer: [userId: string]
  confirm: [targetId?: string]
  wolfSkip: []
  guardSkip: []
  witchAntidote: []
  witchPassAntidote: []
  witchPoison: [targetId: string]
  witchPassPoison: []
  witchSkip: []
  nightAction: [type: string, targetUserId?: string]
  resumeNight: []
}>()

const subPhase = computed(() => props.nightPhase.subPhase)
const poisonMode = ref(false)

// ── Optimistic "I've acted" flag ───────────────────────────────────────────
// When the current player clicks their final night-action button (confirm kill,
// confirm seer result, confirm guard, confirm skip), flip this to true so the
// role-specific template hides itself and the sleep-screen fallback renders
// immediately — no need to wait for the backend's NightSubPhaseChanged
// round-trip. The component remounts on the next sub-phase (the `:key` in
// GameView.vue includes subPhase + dayNumber), so hasActed resets naturally.
// Intentionally NOT applied to SEER_PICK (the click advances to SEER_RESULT,
// which is a different screen on the same component — showing sleep in between
// would flash for the seer). The gargoyle's, the mechanical wolf's and the medium's picks are
// exempt for the same reason; only their CONFIRM clicks set it. The 狼美人 has no result screen, so its charm or skip ends the turn.
const hasActed = ref(false)
// A rejected action did not use up the turn: show the controls again.
watch(
  () => props.rejectionCount,
  () => {
    hasActed.value = false
  },
)

// The last wolf, a lone wolf (mechanical wolf or gargoyle), must kill (no 空刀) in its own turn before its skill.
const loneKill = computed(
  () =>
    (subPhase.value === 'MECH_WOLF_PICK' || subPhase.value === 'GARGOYLE_RESULT') &&
    props.nightPhase.loneKillPending === true,
)
const showKillGrid = computed(
  () =>
    (subPhase.value === 'WEREWOLF_PICK' && props.nightPhase.wolfKiller === true) || loneKill.value,
)

function confirmWolfKill() {
  // A lone wolf's kill does not end its turn: its skill comes next (the refetched state shows it).
  if (!loneKill.value) hasActed.value = true
  emit('confirm', localSelected.value)
}
function confirmWolfSkip() {
  hasActed.value = true
  emit('wolfSkip')
}
function confirmSeerDone() {
  hasActed.value = true
  emit('confirm')
}
function confirmGuardProtect() {
  hasActed.value = true
  emit('confirm', localSelected.value)
}
function confirmGuardSkip() {
  hasActed.value = true
  emit('guardSkip')
}
function sendNightAction(type: string, targetUserId?: string) {
  // Only the CONFIRM actions end the turn; a pick advances to the RESULT screen, so (like the seer) it must not flash eyes-closed.
  if (
    type === 'WOLF_BEAUTY_CHARM' ||
    type === 'WOLF_BEAUTY_SKIP' ||
    type === 'GARGOYLE_CONFIRM' ||
    type === 'MECH_CONFIRM' ||
    type === 'MEDIUM_CONFIRM' ||
    type === 'GRAVEKEEPER_CONFIRM'
  )
    hasActed.value = true
  emit('nightAction', type, targetUserId)
}
function confirmWitchSkip() {
  hasActed.value = true
  emit('witchSkip')
}

// Each witch button click submits a COMPLETE WITCH_ACT (the GameView
// handlers fix the other potion to "not used" when one is chosen — see
// handleWitchAntidote / handleWitchPassAntidote / handleWitchPoison /
// handleWitchPassPoison in GameView.vue). The witch's turn ends in one
// click, same as wolf / seer / guard / hunter. Hide the UI immediately
// to prevent a second click from racing the night-loop with a stale
// WITCH_ACT during the inter-role-gap window.
function confirmWitchAntidote() {
  hasActed.value = true
  emit('witchAntidote')
}
function confirmWitchPassAntidote() {
  hasActed.value = true
  emit('witchPassAntidote')
}
function confirmWitchPoison(targetId: string) {
  hasActed.value = true
  emit('witchPoison', targetId)
}
function confirmWitchPassPoison() {
  hasActed.value = true
  emit('witchPassPoison')
}

// Current player (me)
const me = computed(() => props.players.find((p) => p.userId === props.myUserId))

// True only when the current sub-phase is this player's active turn
const isMyTurn = computed(() => {
  const sp = subPhase.value
  const role = props.myRole
  // Dead players cannot take turns
  if (!me.value?.isAlive) return false
  if (!role) return false
  if (sp === 'WEREWOLF_PICK') return props.nightPhase.wolfKiller === true
  if (sp === 'SEER_PICK' || sp === 'SEER_RESULT') return role === 'SEER'
  if (sp === 'WITCH_ACT') return role === 'WITCH'
  if (sp === 'GUARD_PICK') return role === 'GUARD'
  if (sp === 'MECH_WOLF_PICK' || sp === 'MECH_WOLF_RESULT') return role === 'MECHANICAL_WOLF'
  if (sp === 'MEDIUM_PICK' || sp === 'MEDIUM_RESULT') return role === 'MEDIUM'
  if (sp === 'GRAVEKEEPER_RESULT') return role === 'GRAVEKEEPER'
  if (sp === 'GARGOYLE_PICK' || sp === 'GARGOYLE_RESULT') return role === 'GARGOYLE'
  if (sp === 'WOLF_BEAUTY_PICK') return role === 'WOLF_BEAUTY'
  if (sp === 'MIXED_BLOOD_PICK') return role === 'MIXED_BLOOD'
  return false
})

// Selection is local UI state — server is notified but not authoritative for display
const localSelected = ref<string | undefined>(props.nightPhase.selectedTargetId)

// Reset when a new action phase begins
watch(subPhase, () => {
  localSelected.value = undefined
})

// A wolf teammate's pick arrives via WolfSelectionChanged / state refresh: show it.
watch(
  () => props.nightPhase.selectedTargetId,
  (id) => {
    if (id) localSelected.value = id
  },
)

const effectivePhase = computed(() => ({
  ...props.nightPhase,
  selectedTargetId: localSelected.value,
}))

function selectPlayer(userId: string) {
  localSelected.value = userId
  emit('selectPlayer', userId)
}

// ── Role metadata ─────────────────────────────────────────────────────────────

interface RoleMeta {
  emoji: string
  team: 'wolf' | 'village' | 'special'
}

const ROLE_META: Record<PlayerRole, RoleMeta> = {
  WEREWOLF: { emoji: '🐺', team: 'wolf' },
  VILLAGER: { emoji: '🌾', team: 'village' },
  MIXED_BLOOD: { emoji: '🧬', team: 'village' },
  SEER: { emoji: '🔭', team: 'special' },
  WITCH: { emoji: '🔮', team: 'special' },
  HUNTER: { emoji: '🏹', team: 'special' },
  GUARD: { emoji: '🛡️', team: 'special' },
  IDIOT: { emoji: '🃏', team: 'special' },
  WHITE_WOLF_KING: { emoji: '👑', team: 'wolf' },
  BLACK_WOLF_KING: { emoji: '🖤', team: 'wolf' },
  MECHANICAL_WOLF: { emoji: '🤖', team: 'wolf' },
  MEDIUM: { emoji: '👁️', team: 'special' },
  KNIGHT: { emoji: '⚔️', team: 'special' },
  GRAVEKEEPER: { emoji: '⚰️', team: 'special' },
  GARGOYLE: { emoji: '🗿', team: 'wolf' },
  WOLF_BEAUTY: { emoji: '🌹', team: 'wolf' },
}

const meta = computed(() => (props.myRole ? ROLE_META[props.myRole] : null))

const badgeSub = computed(() => {
  const role = props.myRole
  switch (subPhase.value) {
    case 'WEREWOLF_PICK':
      return props.nightPhase.wolfKiller === true ? t('night.badge.wolf') : t('night.badge.closed')
    case 'SEER_PICK':
      return role === 'SEER' ? t('night.badge.seer') : t('night.badge.closed')
    case 'SEER_RESULT':
      return role === 'SEER' ? t('night.badge.seerDone') : t('night.badge.closed')
    case 'WITCH_ACT':
      return role === 'WITCH' ? t('night.badge.witch') : t('night.badge.closed')
    case 'GUARD_PICK':
      return role === 'GUARD' ? t('night.badge.guard') : t('night.badge.closed')
    case 'MECH_WOLF_PICK':
      return role === 'MECHANICAL_WOLF' ? t('night.badge.mech') : t('night.badge.closed')
    case 'MECH_WOLF_RESULT':
      return role === 'MECHANICAL_WOLF' ? t('night.badge.mechDone') : t('night.badge.closed')
    case 'MEDIUM_PICK':
      return role === 'MEDIUM' ? t('night.badge.medium') : t('night.badge.closed')
    case 'MEDIUM_RESULT':
      return role === 'MEDIUM' ? t('night.badge.mediumDone') : t('night.badge.closed')
    case 'GRAVEKEEPER_RESULT':
      return role === 'GRAVEKEEPER' ? t('night.badge.gravekeeper') : t('night.badge.closed')
    case 'GARGOYLE_PICK':
      return role === 'GARGOYLE' ? t('night.badge.gargoyle') : t('night.badge.closed')
    case 'GARGOYLE_RESULT':
      return role === 'GARGOYLE' ? t('night.badge.gargoyleDone') : t('night.badge.closed')
    case 'WOLF_BEAUTY_PICK':
      if (role !== 'WOLF_BEAUTY') return t('night.badge.closed')
      return props.nightPhase.wolfBeauty?.canCharm
        ? t('night.badge.wolfBeauty')
        : t('night.wolfBeauty.firstNight')
    case 'MIXED_BLOOD_PICK':
      return role === 'MIXED_BLOOD' ? t('night.badge.mixedBlood') : t('night.badge.closed')
    default:
      return ''
  }
})

// ── Previous guard target ────────────────────────────────────────────────────

const prevGuardPlayer = computed(() =>
  props.players.find((p) => p.userId === props.nightPhase.previousGuardTargetId),
)

// ── Slot variant / target wrappers (bind props) ──────────────────────────────

const wolfVariantFn = (p: GamePlayer) => wolfVariant(p, effectivePhase.value, props.myUserId)
const isWolfTargetFn = (p: GamePlayer) =>
  isWolfTarget(p, props.myUserId, props.nightPhase.wolfBeautyUserId)
const seerVariantFn = (p: GamePlayer) => seerVariant(p, effectivePhase.value, props.myUserId)
const isSeerTargetFn = (p: GamePlayer) => isSeerTarget(p, props.myUserId)
const guardVariantFn = (p: GamePlayer) => guardVariant(p, effectivePhase.value)
const isGuardTargetFn = (p: GamePlayer) => isGuardTarget(p, props.nightPhase)
const poisonVariantFn = (p: GamePlayer) => poisonVariant(p, effectivePhase.value, props.myUserId)
const isPoisonTargetFn = (p: GamePlayer) => isPoisonTarget(p, props.myUserId)
</script>

<style scoped>
/* ── Wrapper ─────────────────────────────────────────────────────────────── */
.nw {
  display: flex;
  flex-direction: column;
  min-height: 100dvh;
  background: var(--ink);
  color: var(--paper);
}

/* ── Header ──────────────────────────────────────────────────────────────── */
.nh {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 3rem 1.25rem 0.625rem;
  gap: 0.2rem;
}

.nh-moon {
  font-size: 1.75rem;
  line-height: 1;
  margin-bottom: 0.2rem;
}

.nh-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.375rem;
  font-weight: 700;
  color: var(--paper);
  display: flex;
  align-items: baseline;
  gap: 0.5rem;
}

.nh-en {
  font-size: 0.6875rem;
  font-family: 'Noto Sans SC', sans-serif;
  font-weight: 400;
  color: rgba(245, 240, 232, 0.5);
  letter-spacing: 0.05em;
}

.nh-round {
  font-size: 0.75rem;
  color: rgba(245, 240, 232, 0.4);
  letter-spacing: 0.04em;
}

/* ── Role badge ──────────────────────────────────────────────────────────── */
.rb {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  margin: 0.375rem 0.875rem 0;
  background: rgba(245, 240, 232, 0.06);
  border: 1px solid rgba(245, 240, 232, 0.1);
  border-radius: 0.625rem;
  padding: 0.625rem 0.875rem;
}

.rb-emoji {
  font-size: 1.625rem;
  flex-shrink: 0;
}

.rb-body {
  display: flex;
  flex-direction: column;
  gap: 0.125rem;
}

.rb-names {
  font-size: 0.875rem;
  font-weight: 600;
  color: var(--paper);
  display: flex;
  align-items: center;
  gap: 0.5rem;
}

.rb-tag {
  font-size: 0.5625rem;
  letter-spacing: 0.15em;
  font-weight: 700;
  padding: 0.15rem 0.4rem;
  border-radius: 0.25rem;
}

/* Wolf: bright red */
.rb-tag-wolf {
  background: rgba(181, 37, 26, 0.4);
  color: #ff8a85;
  border: 1px solid rgba(181, 37, 26, 0.7);
}

/* Village: green */
.rb-tag-village {
  background: rgba(45, 106, 63, 0.35);
  color: #7dda96;
  border: 1px solid rgba(45, 106, 63, 0.6);
}

/* Special (Seer/Witch/Guard/Hunter): gold */
.rb-tag-special {
  background: rgba(160, 120, 48, 0.4);
  color: #e8c070;
  border: 1px solid rgba(160, 120, 48, 0.7);
}

.rb-sub {
  font-size: 0.6875rem;
  color: rgba(245, 240, 232, 0.48);
}

/* ── Team row (werewolf teammates) ───────────────────────────────────────── */
.team-row {
  display: flex;
  align-items: center;
  gap: 0.25rem;
  padding: 0.375rem 0.875rem 0;
  font-size: 0.75rem;
}

.tr-label {
  color: rgba(245, 240, 232, 0.45);
  flex-shrink: 0;
}

.tr-name {
  color: #7eb8f7; /* teammate blue */
  font-weight: 600;
}

/* ── Pick hint ───────────────────────────────────────────────────────────── */
.pick-hint {
  font-size: 0.75rem;
  color: rgba(245, 240, 232, 0.48);
  padding: 0.375rem 0.875rem 0.25rem;
  line-height: 1.5;
}

/* ── Night player grid ───────────────────────────────────────────────────── */

.player-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(85px, 47%), 1fr));
  column-gap: 0.5rem;
  row-gap: 0.375rem;
  align-content: start;
  padding: 0.375rem 0.875rem;
  flex: 1;
}

.player-grid-sm {
  flex: unset;
  margin-bottom: 0.5rem;
}

/* ── PlayerSlot night-mode overrides (via :deep) ─────────────────────────── */

/* Base room cell on dark background */
:deep(.slot-room) {
  color: var(--paper);
}

:deep(.slot-alive) {
  background: rgba(245, 240, 232, 0.06);
  border: 1px solid rgba(245, 240, 232, 0.12);
  cursor: pointer;
}

:deep(.slot-alive:hover) {
  border-color: rgba(181, 37, 26, 0.55);
  background: rgba(181, 37, 26, 0.12);
}

:deep(.slot-selected) {
  background: rgba(181, 37, 26, 0.18);
  border: 2px solid var(--red);
  box-shadow: 0 0 0 2px rgba(181, 37, 26, 0.18);
}

/* Teammate: blue highlight, still clickable */
:deep(.slot-teammate) {
  background: rgba(59, 130, 246, 0.18);
  border: 1px solid rgba(96, 165, 250, 0.6);
  cursor: pointer;
}

:deep(.slot-teammate:hover) {
  border-color: rgba(181, 37, 26, 0.55);
  background: rgba(181, 37, 26, 0.12);
}

:deep(.slot-dead) {
  background: rgba(245, 240, 232, 0.025);
  border: 1px solid rgba(245, 240, 232, 0.07);
  opacity: 0.28;
  cursor: default;
}

/* Self / non-targetable alive cell */
:deep(.slot-waiting) {
  background: rgba(245, 240, 232, 0.025);
  border: 1px solid rgba(245, 240, 232, 0.07);
  opacity: 0.5;
  cursor: default;
}

/* Prevent interaction on aria-disabled elements */
:deep([aria-disabled='true']) {
  pointer-events: none;
}

/* Avatar circle on dark background */
:deep(.av) {
  background: rgba(245, 240, 232, 0.08);
}

/* Seat index + name on dark background */
:deep(.slot-index) {
  color: rgba(245, 240, 232, 0.4);
  opacity: 1;
}

:deep(.av-name) {
  color: rgba(245, 240, 232, 0.75);
}

/* Dead overlay (slot #overlay) */
.np-dead-x {
  font-size: 1rem;
  color: rgba(245, 240, 232, 0.35);
  background: rgba(42, 31, 20, 0.45);
}

/* ── Footer ──────────────────────────────────────────────────────────────── */
.nf {
  padding: 0.625rem 0.875rem var(--fab-clearance);
  border-top: 1px solid rgba(245, 240, 232, 0.07);
  background: rgba(255, 255, 255, 0.025);
}

/* ── Seer result ─────────────────────────────────────────────────────────── */
.sr-wrap {
  flex: 1;
  display: flex;
  flex-direction: column;
}

.sr-card {
  margin: 0.625rem 0.875rem 0;
  border-radius: 0.625rem;
  padding: 1.125rem 1rem;
  text-align: center;
}

.sr-wolf {
  background: rgba(181, 37, 26, 0.22);
  border: 1px solid rgba(181, 37, 26, 0.5);
}

.sr-village {
  background: rgba(45, 106, 63, 0.22);
  border: 1px solid rgba(45, 106, 63, 0.5);
}

/* Blocked by 首夜免查: neutral, so it never reads as "good". */
.sr-blocked {
  background: rgba(138, 122, 101, 0.22);
  border: 1px solid rgba(138, 122, 101, 0.5);
}

.sr-player {
  font-size: 1rem;
  font-weight: 600;
  color: var(--paper);
  margin-bottom: 0.375rem;
}

.sr-verdict {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.125rem;
  font-weight: 700;
  color: var(--paper);
}

.sr-hist {
  margin: 0.625rem 0.875rem 0;
  background: rgba(245, 240, 232, 0.04);
  border: 1px solid rgba(245, 240, 232, 0.08);
  border-radius: 0.5rem;
  padding: 0.5rem 0.75rem;
}

.stalled-body {
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
}

.stalled-btn {
  min-height: 2.75rem;
}

.srh-title {
  font-size: 0.7625rem;
  letter-spacing: 0.1em;
  color: rgba(245, 240, 232, 0.35);
  text-transform: uppercase;
  margin-bottom: 0.375rem;
}

.srh-row {
  display: flex;
  align-items: center;
  gap: 0.3rem;
  font-size: 0.75rem;
  padding: 0.2rem 0;
  border-bottom: 1px solid rgba(245, 240, 232, 0.06);
  color: rgba(245, 240, 232, 0.6);
}

.srh-row:last-child {
  border-bottom: none;
}

.srh-round {
  color: rgba(245, 240, 232, 0.38);
  font-size: 0.6875rem;
  white-space: nowrap;
}

.srh-sep,
.srh-arrow {
  color: rgba(245, 240, 232, 0.2);
}

.srh-name {
  flex: 1;
  color: rgba(245, 240, 232, 0.85);
}

.srh-wolf {
  color: #ff8a85;
  font-weight: 600;
}

.srh-ok {
  color: #7dda96;
  font-weight: 600;
}

.srh-blocked {
  color: rgba(245, 240, 232, 0.7);
  font-weight: 600;
}

.srh-empty {
  font-size: 0.75rem;
  color: rgba(245, 240, 232, 0.3);
  text-align: center;
  padding: 0.25rem 0;
}

/* ── Witch ───────────────────────────────────────────────────────────────── */
.w-section {
  margin: 0.625rem 0.875rem 0;
  background: rgba(245, 240, 232, 0.04);
  border: 1px solid rgba(245, 240, 232, 0.09);
  border-radius: 0.625rem;
  padding: 0.75rem 0.875rem;
  transition: opacity 0.2s;
}

.ws-decided {
  opacity: 0.4;
  pointer-events: none;
}

.ws-hdr {
  margin-bottom: 0.4rem;
}

.ws-pill {
  font-size: 0.5625rem;
  letter-spacing: 0.12em;
  font-weight: 700;
  padding: 0.175rem 0.45rem;
  border-radius: 0.25rem;
}

.ws-pill-green {
  background: rgba(45, 106, 63, 0.35);
  color: #7dda96;
  border: 1px solid rgba(45, 106, 63, 0.5);
}

.ws-pill-red {
  background: rgba(181, 37, 26, 0.35);
  color: #ff8a85;
  border: 1px solid rgba(181, 37, 26, 0.5);
}

.ws-desc {
  font-size: 0.8125rem;
  color: rgba(245, 240, 232, 0.75);
  line-height: 1.5;
  margin: 0 0 0.625rem;
}

/* Attacked player name highlighted in red */
.ws-killed {
  color: #ff8a85;
  font-weight: 600;
}

.ws-row {
  display: flex;
  gap: 0.5rem;
}

.ws-btn {
  flex: 1;
}

/* ── Guard note (inline with pick-hint) ─────────────────────────────────── */
.guard-note {
  display: block;
  font-size: 0.6875rem;
  color: rgba(245, 240, 232, 0.38);
  margin-top: 0.2rem;
}

/* ── Waiting / sleep screen ──────────────────────────────────────────────── */
.sleep-screen {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  flex: 1;
  gap: 0.625rem;
  padding: 0 1.5rem;
  text-align: center;
  transform: translateY(-4.5rem);
}

.ss-emoji {
  font-size: 4rem;
  line-height: 1;
  margin-bottom: 0.375rem;
}

.narration-strip {
  margin: 0.375rem 0.875rem 0;
  padding: 0.5rem 0.875rem;
  border-radius: 0.625rem;
  background: rgba(160, 120, 48, 0.18);
  border: 1px solid rgba(160, 120, 48, 0.45);
  color: var(--paper);
  font-family: 'Noto Serif SC', serif;
  font-size: 1.25rem;
  font-weight: 700;
  text-align: center;
}

.ss-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.5rem;
  font-weight: 700;
  color: var(--paper);
}

.ss-en {
  font-size: 0.9375rem;
  color: rgba(245, 240, 232, 0.65);
}

.ss-sub {
  font-size: 0.75rem;
  color: rgba(245, 240, 232, 0.38);
  margin-top: 0.375rem;
}

/* ── Button overrides for night mode ─────────────────────────────────────── */
/* Size/shape use global .btn; only color overrides needed here */
.btn:disabled {
  opacity: 0.4;
  cursor: default;
}

.btn-danger {
  background: var(--red);
  color: #fff;
}

.btn-secondary {
  background: rgba(245, 240, 232, 0.1);
  color: rgba(245, 240, 232, 0.72);
  border: 1px solid rgba(245, 240, 232, 0.14);
}
</style>
