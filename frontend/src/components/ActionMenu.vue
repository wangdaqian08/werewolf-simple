<template>
  <!-- Chip is only shown during sheriff election, day discussion, and day voting -->
  <template v-if="chipVisible">
    <button class="toolbar-btn action-menu-chip" data-testid="action-menu-btn" @click="openMenu">
      <span class="toolbar-icon" aria-hidden="true">⚡</span>
      <span>{{ $t('actionMenu.chip') }}</span>
    </button>

    <!-- Drop-sheet (teleported to body to escape stacking contexts) -->
    <Teleport to="body">
      <!-- Backdrop -->
      <Transition name="fade">
        <div
          v-if="menuOpen"
          class="action-menu-backdrop"
          data-testid="action-menu-backdrop"
          @click="closeMenu"
        />
      </Transition>

      <!-- Sheet -->
      <Transition name="slide-up">
        <div v-if="menuOpen" class="action-menu-sheet">
          <div class="action-menu-handle" />
          <div class="action-menu-title">{{ $t('actionMenu.title') }}</div>

          <div class="action-menu-body">
            <!-- Wolf + alive + allowed phase → self-destruct option -->
            <template v-if="canSelfDestruct">
              <button
                class="action-menu-item action-menu-item-danger"
                data-testid="action-menu-self-destruct"
                @click="onSelfDestructClick"
              >
                <span class="ami-icon">💥</span>
                <span class="ami-label">{{ $t('actionMenu.selfDestruct') }}</span>
              </button>
            </template>

            <!-- Knight + alive + revealed day, before voting → duel (once per game) -->
            <button
              v-if="canKnightDuel"
              class="action-menu-item action-menu-item-danger"
              data-testid="action-menu-knight-duel"
              @click="onKnightDuelClick"
            >
              <span class="ami-icon">⚔️</span>
              <span class="ami-label">{{ $t('actionMenu.knightDuel') }}</span>
            </button>

            <!-- Host: declare a player out (they had to leave the game) -->
            <button
              v-if="canDeclareOut"
              class="action-menu-item action-menu-item-danger"
              data-testid="action-menu-declare-out"
              @click="onDeclareOutClick"
            >
              <span class="ami-icon">🚪</span>
              <span class="ami-label">{{ $t('actionMenu.declareOut') }}</span>
            </button>

            <!-- Host: set the day speech order when the sheriff does not -->
            <button
              v-if="canSetSpeechOrder"
              class="action-menu-item"
              data-testid="action-menu-speech-order"
              @click="onSpeechOrderClick"
            >
              <span class="ami-icon"><SpeechIcon name="sort" /></span>
              <span class="ami-label">{{ $t('speech.proxy') }}</span>
            </button>

            <!-- No action available → empty state -->
            <template
              v-if="!canSelfDestruct && !canKnightDuel && !canDeclareOut && !canSetSpeechOrder"
            >
              <div class="action-menu-empty" data-testid="action-menu-empty">
                <span class="ami-icon">🌙</span>
                <span class="ami-label">{{ $t('actionMenu.none') }}</span>
              </div>
            </template>
          </div>
        </div>
      </Transition>

      <!-- Confirm modal -->
      <Transition name="fade">
        <div v-if="confirmOpen" class="action-confirm-overlay" @click.self="cancelConfirm">
          <div class="action-confirm-sheet">
            <div class="action-confirm-title">{{ $t('actionMenu.confirmTitle') }}</div>
            <div class="action-confirm-body">{{ $t('actionMenu.confirmBody') }}</div>
            <!-- 白狼王: must choose explicitly — take a player, or take nobody -->
            <div v-if="canTake" class="action-take">
              <div class="action-take-hint">
                {{ $t('actionMenu.take') }}
              </div>
              <div class="action-take-list">
                <button
                  v-for="p in takeCandidates"
                  :key="p.userId"
                  class="action-take-item"
                  :class="{ 'action-take-item-selected': takeTargetId === p.userId }"
                  :data-testid="`action-menu-take-${p.userId}`"
                  @click="toggleTake(p.userId)"
                >
                  {{ $t('common.seatDot', { n: p.seatIndex, name: p.nickname }) }}
                </button>
              </div>
            </div>
            <template v-if="canTake">
              <div class="action-confirm-btns">
                <button
                  class="btn btn-secondary"
                  data-testid="action-menu-no-take"
                  @click="confirmSelfDestruct(undefined)"
                >
                  {{ $t('actionMenu.noTake') }}
                </button>
                <button
                  class="btn btn-danger"
                  data-testid="action-menu-take-confirm"
                  :disabled="!takeTarget"
                  @click="confirmSelfDestruct(takeTarget?.userId)"
                >
                  {{
                    takeTarget
                      ? $t('actionMenu.takeConfirm', { n: takeTarget.seatIndex })
                      : $t('actionMenu.takePickFirst')
                  }}
                </button>
              </div>
              <button
                class="action-take-cancel"
                data-testid="action-menu-cancel"
                @click="cancelConfirm"
              >
                {{ $t('common.cancel') }}
              </button>
            </template>
            <div v-else class="action-confirm-btns">
              <button
                class="btn btn-secondary"
                data-testid="action-menu-cancel"
                @click="cancelConfirm"
              >
                {{ $t('common.cancel') }}
              </button>
              <button
                class="btn btn-danger"
                data-testid="action-menu-confirm"
                @click="confirmSelfDestruct(undefined)"
              >
                {{ $t('common.confirm') }}
              </button>
            </div>
          </div>
        </div>
      </Transition>

      <!-- Knight: pick the duel target, then confirm (irreversible) -->
      <Transition name="fade">
        <div v-if="duelOpen" class="action-confirm-overlay" @click.self="cancelDuel">
          <div class="action-confirm-sheet">
            <div class="action-confirm-title">{{ $t('actionMenu.knightDuelTitle') }}</div>
            <div class="action-confirm-body">
              {{
                duelTarget
                  ? $t('actionMenu.knightDuelConfirm', {
                      seat: $t('common.seatDot', {
                        n: duelTarget.seatIndex,
                        name: duelTarget.nickname,
                      }),
                    })
                  : $t('actionMenu.knightDuelPick')
              }}
            </div>
            <div class="action-take-list action-take">
              <button
                v-for="p in duelCandidates"
                :key="p.userId"
                class="action-take-item"
                :class="{ 'action-take-item-selected': duelTargetId === p.userId }"
                :data-testid="`action-menu-duel-${p.userId}`"
                @click="duelTargetId = p.userId"
              >
                {{ $t('common.seatDot', { n: p.seatIndex, name: p.nickname }) }}
              </button>
            </div>
            <div class="action-confirm-btns">
              <button
                class="btn btn-secondary"
                data-testid="action-menu-duel-cancel"
                @click="cancelDuel"
              >
                {{ $t('common.cancel') }}
              </button>
              <button
                class="btn btn-danger"
                data-testid="action-menu-duel-confirm"
                :disabled="!duelTarget"
                @click="confirmDuel"
              >
                {{ $t('common.confirm') }}
              </button>
            </div>
          </div>
        </div>
      </Transition>

      <!-- Host: pick the player who left, then confirm -->
      <Transition name="fade">
        <div v-if="declareOpen" class="action-confirm-overlay" @click.self="cancelDeclare">
          <div class="action-confirm-sheet">
            <div class="action-confirm-title">{{ $t('actionMenu.declareOutTitle') }}</div>
            <div class="action-confirm-body">
              {{
                declareTarget
                  ? $t('actionMenu.declareOutConfirm', {
                      seat: $t('common.seatDot', {
                        n: declareTarget.seatIndex,
                        name: declareTarget.nickname,
                      }),
                    })
                  : $t('actionMenu.declareOutPick')
              }}
            </div>
            <div class="action-take-list action-take">
              <button
                v-for="p in declareCandidates"
                :key="p.userId"
                class="action-take-item"
                :class="{ 'action-take-item-selected': declareTargetId === p.userId }"
                :data-testid="`action-menu-declare-${p.userId}`"
                @click="declareTargetId = p.userId"
              >
                {{ $t('common.seatDot', { n: p.seatIndex, name: p.nickname }) }}
              </button>
            </div>
            <div class="action-confirm-btns">
              <button
                class="btn btn-secondary"
                data-testid="action-menu-declare-cancel"
                @click="cancelDeclare"
              >
                {{ $t('common.cancel') }}
              </button>
              <button
                class="btn btn-danger"
                data-testid="action-menu-declare-confirm"
                :disabled="!declareTarget"
                @click="confirmDeclare"
              >
                {{ $t('common.confirm') }}
              </button>
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </template>
</template>

<script lang="ts" setup>
import SpeechIcon from '@/components/SpeechIcon.vue'
import { computed, ref } from 'vue'
import { useScrollLock } from '@/composables/useScrollLock'
import type { GamePhase, GamePlayer, PlayerRole } from '@/types'
import { isPackWolfRole } from '@/utils/roleDefinitions'

const props = defineProps<{
  phase: GamePhase
  subPhase?: string
  myRole?: PlayerRole
  isAlive: boolean
  players?: GamePlayer[]
  myUserId?: string
  daySkipVoting?: boolean
  isHost?: boolean
  knightDuelUsed?: boolean
  /** Host only: the day order is awaited from the sheriff; the host may set it instead. */
  canSetSpeechOrder?: boolean
}>()

const emit = defineEmits<{
  'self-destruct': [targetUserId?: string]
  'declare-out': [targetUserId: string]
  'knight-duel': [targetUserId: string]
  'set-speech-order': []
}>()

const menuOpen = ref(false)

function onSpeechOrderClick() {
  menuOpen.value = false
  emit('set-speech-order')
}
const confirmOpen = ref(false)

const ALLOWED_PHASES: GamePhase[] = ['SHERIFF_ELECTION', 'DAY_DISCUSSION', 'DAY_VOTING']

// ROLE_REVEAL: only the host has an action (declare out a player who left).
const chipVisible = computed(
  () => ALLOWED_PHASES.includes(props.phase) || (props.phase === 'ROLE_REVEAL' && !!props.isHost),
)

// Mirrors the server's self-destruct window: the sheriff campaign, or after the
// night result is revealed and before voting starts — and only once per day.
const inSelfDestructWindow = computed(
  () =>
    props.phase === 'SHERIFF_ELECTION' ||
    (props.phase === 'DAY_DISCUSSION' && props.subPhase === 'RESULT_REVEALED'),
)

const canSelfDestruct = computed(
  () =>
    isPackWolfRole(props.myRole) &&
    props.myRole !== 'WOLF_BEAUTY' &&
    props.isAlive &&
    inSelfDestructWindow.value &&
    !props.daySkipVoting,
)

// Mirrors the server's duel window; the server decides. knightDuelUsed is server
// state, so the item stays hidden after a refresh.
const canKnightDuel = computed(
  () =>
    props.myRole === 'KNIGHT' &&
    props.isAlive &&
    props.phase === 'DAY_DISCUSSION' &&
    props.subPhase === 'RESULT_REVEALED' &&
    !props.daySkipVoting &&
    !props.knightDuelUsed,
)
const duelCandidates = computed(() =>
  (props.players ?? []).filter((p) => p.isAlive && p.userId !== props.myUserId),
)
const duelOpen = ref(false)
const duelTargetId = ref<string | undefined>()
const duelTarget = computed(() => duelCandidates.value.find((p) => p.userId === duelTargetId.value))

function onKnightDuelClick() {
  menuOpen.value = false
  duelTargetId.value = undefined
  duelOpen.value = true
}

function cancelDuel() {
  duelOpen.value = false
}

function confirmDuel() {
  if (!duelTarget.value) return
  duelOpen.value = false
  emit('knight-duel', duelTarget.value.userId)
}

// Mirrors the server's declare-out window (it validates); before the night reveal the host reveals first.
const canDeclareOut = computed(
  () => !!props.isHost && !(props.phase === 'DAY_DISCUSSION' && props.subPhase === 'RESULT_HIDDEN'),
)
// Alive players other than the host, plus a dead sheriff who left mid-handover (badge destroyed for them).
const declareCandidates = computed(() =>
  (props.players ?? []).filter(
    (p) =>
      p.userId !== props.myUserId &&
      (p.isAlive || (props.subPhase === 'BADGE_HANDOVER' && p.isSheriff)),
  ),
)
const declareOpen = ref(false)
useScrollLock(() => menuOpen.value || confirmOpen.value || declareOpen.value || duelOpen.value)
const declareTargetId = ref<string | undefined>()
const declareTarget = computed(() =>
  declareCandidates.value.find((p) => p.userId === declareTargetId.value),
)

function onDeclareOutClick() {
  menuOpen.value = false
  declareTargetId.value = undefined
  declareOpen.value = true
}

function cancelDeclare() {
  declareOpen.value = false
}

function confirmDeclare() {
  if (!declareTarget.value) return
  declareOpen.value = false
  emit('declare-out', declareTarget.value.userId)
}

// The server validates the take; this only decides whether to offer it.
const canTake = computed(() => props.myRole === 'WHITE_WOLF_KING')
const takeCandidates = computed(() =>
  (props.players ?? []).filter((p) => p.isAlive && p.userId !== props.myUserId),
)
const takeTargetId = ref<string | undefined>()
const takeTarget = computed(() => takeCandidates.value.find((p) => p.userId === takeTargetId.value))

function toggleTake(userId: string) {
  takeTargetId.value = takeTargetId.value === userId ? undefined : userId
}

function openMenu() {
  menuOpen.value = true
}

function closeMenu() {
  menuOpen.value = false
}

function onSelfDestructClick() {
  menuOpen.value = false
  takeTargetId.value = undefined
  confirmOpen.value = true
}

function cancelConfirm() {
  confirmOpen.value = false
}

function confirmSelfDestruct(targetUserId: string | undefined) {
  confirmOpen.value = false
  emit('self-destruct', targetUserId)
}
</script>

<style scoped>
.action-take {
  margin: 0 0 14px;
}
.action-take-hint {
  font-size: 12px;
  color: var(--muted, #8a7a65);
  margin-bottom: 8px;
}
.action-take-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 40vh;
  overflow-y: auto;
}
.action-take-item {
  padding: 6px 10px;
  border: 1px solid var(--border, #ccc2b0);
  border-radius: 999px;
  background: var(--paper, #f5f0e8);
  font-size: 13px;
  color: var(--text, #1a140c);
  cursor: pointer;
}
.action-take-item-selected {
  border-color: var(--red, #b5251a);
  background: var(--red, #b5251a);
  color: #fff;
}
.action-take-cancel {
  margin-top: 12px;
  background: none;
  border: none;
  font-size: 13px;
  color: var(--muted, #8a7a65);
  cursor: pointer;
}
.btn-danger:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

/* Backdrop */
.action-menu-backdrop {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.35);
  z-index: 300;
}

/* Sheet */
.action-menu-sheet {
  position: fixed;
  bottom: 0;
  left: 0;
  right: 0;
  max-height: 50vh;
  background: var(--paper, #f5f0e8);
  border-radius: 16px 16px 0 0;
  z-index: 301;
  padding-bottom: env(safe-area-inset-bottom, 0);
}
.action-menu-handle {
  width: 36px;
  height: 4px;
  background: var(--border, #ccc2b0);
  border-radius: 2px;
  margin: 10px auto 8px;
}
.action-menu-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--muted, #8a7a65);
  text-align: center;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-l, #ddd6c6);
}
.action-menu-body {
  padding: 12px 16px;
}
.action-menu-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 12px 14px;
  background: transparent;
  border: 1px solid var(--border, #ccc2b0);
  border-radius: 10px;
  cursor: pointer;
  font-size: 15px;
  color: var(--text, #1a140c);
  text-align: left;
}
.action-menu-item-danger {
  border-color: var(--red, #b5251a);
  color: var(--red, #b5251a);
}
.action-menu-item-danger:hover {
  background: rgba(181, 37, 26, 0.06);
}
.action-menu-empty {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  color: var(--muted, #8a7a65);
  font-size: 14px;
}
.ami-icon {
  font-size: 18px;
}

/* Confirm overlay */
.action-confirm-overlay {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.5);
  z-index: 400;
  display: flex;
  align-items: center;
  justify-content: center;
}
.action-confirm-sheet {
  background: var(--paper, #f5f0e8);
  border-radius: 14px;
  padding: 24px 20px;
  max-width: 320px;
  width: 90%;
  text-align: center;
}
.action-confirm-title {
  font-size: 18px;
  font-weight: 700;
  color: var(--red, #b5251a);
  margin-bottom: 10px;
}
.action-confirm-body {
  font-size: 13px;
  color: var(--muted, #8a7a65);
  margin-bottom: 20px;
  line-height: 1.5;
}
.action-confirm-btns {
  display: flex;
  gap: 10px;
  justify-content: center;
}
.btn-danger {
  background: var(--red, #b5251a);
  color: #fff;
  border: none;
  border-radius: 8px;
  padding: 10px 20px;
  font-size: 14px;
  cursor: pointer;
}

/* Transitions */
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s;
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
