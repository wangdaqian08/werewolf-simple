<template>
  <div
    class="result-wrap"
    :class="{ 'result-wolves': winner === 'WEREWOLF' }"
    data-testid="result-wrap"
    :data-winner="winner"
  >
    <div class="result-card">
      <p class="game-over-label">{{ $t('result.gameOver') }}</p>
      <h1 class="outcome-title serif">{{ outcomeTitle }}</h1>
      <p class="outcome-sub">{{ outcomeSub }}</p>

      <div v-if="mixedBlood" class="mb-result" data-testid="my-mixed-blood-result">
        <p v-if="!mixedBlood.mentor" class="mb-line" data-testid="mb-no-mentor">
          {{ $t('result.mixedBloodNoMentor') }}
        </p>
        <p v-else class="mb-line">
          {{
            $t('result.mixedBloodSide', {
              n: mixedBlood.mentor.seatIndex,
              role: roleZh(mixedBlood.mentorRole ?? undefined),
              camp: $t(mixedBlood.wolfSide ? 'result.campWolf' : 'result.campGood'),
            })
          }}
        </p>
        <p
          v-if="mixedBlood.won != null"
          class="mb-line mb-outcome"
          :class="mixedBlood.won ? 'mb-win' : 'mb-lose'"
        >
          {{
            $t('result.mixedBloodOutcome', { r: $t(mixedBlood.won ? 'result.win' : 'result.lose') })
          }}
        </p>
      </div>

      <div v-if="sortedPlayers.length" class="divider-label">
        <span>{{ $t('result.rolesRevealed') }}</span>
      </div>

      <section v-if="sortedPlayers.length" class="reveal-grid">
        <div
          v-for="player in sortedPlayers"
          :key="player.userId"
          class="reveal-card"
          :class="{
            'reveal-wolf': isWolfRole(player.role),
            'reveal-dead': !player.isAlive,
          }"
          :data-testid="`role-reveal-${player.seatIndex}`"
        >
          <div class="reveal-meta">
            {{ String(player.seatIndex).padStart(2, '0') }} · {{ displayName(player) }}
          </div>
          <div class="reveal-role serif" data-testid="role-reveal-name">
            {{ roleZh(player.role) }}
          </div>
          <div
            v-if="player.mentorSeatIndex != null"
            class="reveal-mentor"
            :data-testid="`reveal-mentor-${player.seatIndex}`"
          >
            {{ $t('result.mentorArrow', { n: player.mentorSeatIndex }) }}
          </div>
        </div>
      </section>

      <div v-if="sortedPlayers.length" class="review-btns">
        <button class="btn btn-outline review-btn" data-testid="open-review" @click="openReview">
          📜 {{ $t('review.heading') }}
        </button>
        <button
          class="btn btn-outline review-btn"
          data-testid="open-player-review"
          @click="openPlayerReview"
        >
          👤 {{ $t('playerReview.heading') }}
        </button>
      </div>

      <template v-if="settlement">
        <div class="divider-label">
          <span>{{ $t('result.rewards') }}</span>
        </div>
        <section class="settlement" data-testid="settlement">
          <template v-if="settlement.myEarned != null">
            <div class="my-earned" data-testid="my-earned">
              +{{ settlement.myScore ?? settlement.myEarned }}
              <span class="earned-label">{{ $t('result.earned') }}</span>
            </div>
            <div v-if="settlement.myEarned > 0" class="my-balance my-coins" data-testid="my-coins">
              {{ $t('result.coins', { n: settlement.myEarned }) }}
            </div>
          </template>
          <div v-if="settlement.myBalance != null" class="my-balance">
            {{ $t('pay.balance', { n: settlement.myBalance }) }}
          </div>
          <TaskLine v-if="gameStore.state?.myTask" class="my-task" :task="gameStore.state.myTask" />
          <div class="reward-list">
            <div v-for="r in sortedRewards" :key="r.userId" class="reward-row">
              <span class="reward-name">
                {{ String(r.seatIndex).padStart(2, '0') }} · {{ displayName(r) }}
              </span>
              <span class="reward-amount">+{{ r.amount }}</span>
            </div>
          </div>
        </section>
      </template>

      <section v-if="myCards.length" class="result-perks" data-testid="result-perks">
        <b class="result-perks-title">{{ $t('result.perks') }}</b>
        <div v-for="(c, i) in myCards" :key="i" data-testid="result-perk">
          {{ $t('result.perkLine', { name: perkName(c.perkCode, c.perkName) })
          }}<span :class="c.status === 'CONSUMED' ? 'perk-used' : 'perk-back'">{{
            $t(
              c.status !== 'CONSUMED'
                ? 'result.perkBack'
                : c.perkCode === VIP
                  ? 'result.vipUsed'
                  : 'result.perkUsed',
            )
          }}</span>
        </div>
      </section>

      <button class="btn btn-danger play-again-btn" data-testid="play-again" @click="goLobby">
        {{ $t('result.playAgain') }}
      </button>
    </div>
  </div>
</template>

<script lang="ts" setup>
import { getLocale, t } from '@/i18n'
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useGameStore } from '@/stores/gameStore'
import { useUserStore } from '@/stores/userStore'
import { gameService } from '@/services/gameService'
import { walletService } from '@/services/walletService'
import type { GamePlayer, MyPerkActivation } from '@/types'
import TaskLine from '@/components/TaskLine.vue'
import { isWolfRole, roleName } from '@/utils/roleDefinitions.ts'
import { perkName } from '@/utils/perkText'

const route = useRoute()
const router = useRouter()
const gameStore = useGameStore()
const userStore = useUserStore()

// 本局道具: my cards bound to this game (not 点将卡), read from the server by game id.
const VIP = 'VOTE_INSIGHT'
const CARD_CODES = [
  'NIGHT1_IMMUNITY',
  'NIGHT1_KNIFE_IMMUNITY',
  'NIGHT1_POISON_IMMUNITY',
  'NIGHT1_CHECK_IMMUNITY',
  VIP,
]
const myCards = ref<MyPerkActivation[]>([])

onMounted(async () => {
  const gameId = Number(route.params.gameId)
  if (gameId) {
    walletService
      .getGamePerks(gameId)
      .then((rows) => {
        // A 本局VIP bought during a cancelled game was paid back in coins: no card line for it.
        myCards.value = rows.filter(
          (r) =>
            CARD_CODES.includes(r.perkCode) && !(r.perkCode === VIP && r.status === 'REFUNDED'),
        )
      })
      .catch(() => {
        /* no block; the rest of the page works */
      })
    const state = await gameService.getState(gameId.toString())
    gameStore.setState(state)
  }
  // Game rewards were credited at game end — refresh the lobby balance chip.
  await userStore.refreshWallet()
})

const winner = computed(() => gameStore.state?.winner)
// Server-computed; only present for the 混血兒 once a side has won.
const mixedBlood = computed(() =>
  gameStore.state?.mixedBlood?.wolfSide != null ? gameStore.state.mixedBlood : null,
)
const settlement = computed(() => gameStore.state?.settlement ?? null)
const sortedRewards = computed(() =>
  [...(settlement.value?.rewards ?? [])].sort((a, b) => a.seatIndex - b.seatIndex),
)

function displayName(player: { userId: string; nickname: string }): string {
  return player.userId === userStore.userId ? t('common.me') : player.nickname
}

function roleZh(role?: string): string {
  return role ? roleName(role) : '?'
}

const sortedPlayers = computed<GamePlayer[]>(() => {
  const players = gameStore.state?.players ?? []
  return [...players].sort((a, b) => a.seatIndex - b.seatIndex)
})

const outcomeTitle = computed(() => {
  if (!winner.value) return t('result.cancelled')
  return winner.value === 'WEREWOLF' ? t('result.wolvesWin') : t('result.goodWin')
})

const outcomeSub = computed(() => {
  // English caption only in Chinese mode (in English it would repeat the title)
  if (getLocale() !== 'zh') return ''
  if (!winner.value) return t('result.cancelledSub')
  return winner.value === 'WEREWOLF' ? t('result.wolvesWinSub') : t('result.goodWinSub')
})

function openReview() {
  router.push({ name: 'review', params: { gameId: String(route.params.gameId) } })
}
function openPlayerReview() {
  router.push({ name: 'player-review', params: { gameId: String(route.params.gameId) } })
}
function goLobby() {
  gameStore.clearGame()
  router.push({ name: 'lobby' })
}
</script>

<style scoped>
.reveal-mentor {
  font-size: 0.7rem;
  color: var(--muted);
}
.mb-result {
  margin-bottom: 1rem;
}
.mb-line {
  margin: 0 0 0.25rem;
  font-size: 0.875rem;
}
.mb-outcome {
  font-weight: 700;
}
.mb-win {
  color: var(--green);
}
.mb-lose {
  color: var(--red);
}

.result-wrap {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100dvh;
  background: var(--bg);
  padding: 1.5rem;
}

.result-wolves {
  background: var(--ink);
  color: #f5f0e8;
}

.result-card {
  background: var(--paper);
  border: 1px solid var(--border);
  border-radius: 1rem;
  padding: 2rem 1.5rem;
  width: 100%;
  max-width: 380px;
  text-align: center;
}

.result-wolves .result-card {
  background: rgba(255, 255, 255, 0.06);
  border-color: rgba(255, 255, 255, 0.12);
}

.game-over-label {
  font-size: 0.7rem;
  letter-spacing: 0.15em;
  color: var(--muted);
  margin: 0 0 0.25rem;
}

.result-wolves .game-over-label {
  color: rgba(245, 240, 232, 0.55);
}

.outcome-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 2.5rem;
  color: var(--green);
  margin: 0 0 0.25rem;
  letter-spacing: 0.1em;
}

.result-wolves .outcome-title {
  color: var(--red);
}

.outcome-sub {
  font-size: 0.875rem;
  font-weight: 600;
  letter-spacing: 0.15em;
  color: var(--muted);
  margin: 0 0 1.5rem;
}

.result-wolves .outcome-sub {
  color: rgba(245, 240, 232, 0.55);
}

.divider-label {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  margin-bottom: 0.875rem;
  font-size: 0.7rem;
  letter-spacing: 0.15em;
  color: var(--muted);
}

.result-wolves .divider-label {
  color: rgba(245, 240, 232, 0.5);
}

.divider-label::before,
.divider-label::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--border);
}

.result-wolves .divider-label::before,
.result-wolves .divider-label::after {
  background: rgba(255, 255, 255, 0.15);
}

.reveal-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(85px, 47%), 1fr));
  gap: 0.5rem;
  margin-bottom: 1.5rem;
}

.reveal-card {
  border: 1px solid rgba(45, 106, 63, 0.4);
  background: rgba(45, 106, 63, 0.08);
  border-radius: 0.5rem;
  padding: 0.5rem 0.25rem;
  text-align: center;
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
  min-width: 0;
}

.reveal-meta {
  font-size: 0.625rem;
  color: var(--muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.reveal-role {
  font-size: 1rem;
  font-weight: 600;
  color: var(--text);
  font-family: 'Noto Serif SC', serif;
}

.reveal-wolf {
  border-color: var(--red);
  background: rgba(181, 37, 26, 0.1);
}

.reveal-wolf .reveal-role {
  color: var(--red);
}

/* Killed-during-game indicator: desaturate the card and overlay grey.
   Sits on top of the role-team colour so the team is still readable. */
.reveal-dead {
  filter: grayscale(1);
  opacity: 0.55;
}
.reveal-dead .reveal-role {
  text-decoration: line-through;
  text-decoration-thickness: 1px;
}

.result-wolves .reveal-card {
  background: rgba(45, 106, 63, 0.16);
  border-color: rgba(45, 106, 63, 0.55);
}

.result-wolves .reveal-card .reveal-meta {
  color: rgba(245, 240, 232, 0.55);
}

.result-wolves .reveal-card .reveal-role {
  color: rgba(245, 240, 232, 0.92);
}

.result-wolves .reveal-wolf {
  background: rgba(181, 37, 26, 0.22);
  border-color: var(--red);
}

.result-wolves .reveal-wolf .reveal-role {
  color: #ff8a80;
}

/* ── 本局道具 ─────────────────────────────────────────────────────────── */
.result-perks {
  background: var(--card);
  color: var(--text);
  border: 1px solid var(--border-l);
  border-radius: 12px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 14px;
  margin-bottom: 1rem;
}

.result-perks-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 16px;
}

.perk-used {
  color: var(--green);
  font-weight: 700;
}

.perk-back {
  color: var(--gold);
  font-weight: 700;
}

/* ── Settlement ─────────────────────────────────────────────────────── */
.settlement {
  margin-bottom: 1.5rem;
}

.my-earned {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.5rem;
  color: var(--gold);
  font-weight: 600;
}

.earned-label {
  font-size: 0.75rem;
  font-family: inherit;
  color: var(--muted);
  font-weight: 400;
}

.my-balance {
  font-size: 0.8rem;
  color: var(--muted);
  margin: 0.25rem 0 0.75rem;
}

.my-task {
  margin: 0 0 0.75rem;
  justify-content: center;
}

.my-coins {
  margin-bottom: 0;
}

.result-wolves .my-balance,
.result-wolves .earned-label {
  color: rgba(245, 240, 232, 0.55);
}

.reward-list {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}

.reward-row {
  display: flex;
  justify-content: space-between;
  font-size: 0.8rem;
  color: var(--muted);
  padding: 0.125rem 0.5rem;
}

.result-wolves .reward-row {
  color: rgba(245, 240, 232, 0.65);
}

.reward-amount {
  color: var(--gold);
  font-weight: 600;
}

.review-btns {
  display: flex;
  gap: 0.5rem;
  margin: 0 0 1.25rem;
}

.review-btn {
  flex: 1;
  min-width: 0;
}

.result-wolves .review-btn {
  color: #f5f0e8;
  border-color: rgba(255, 255, 255, 0.3);
}

.play-again-btn {
  margin-top: 0;
  width: 100%;
}
</style>
