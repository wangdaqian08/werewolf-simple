<template>
  <!-- One seat grid for every vote (sheriff and day): who has voted, who has not, who does not vote. -->
  <section class="player-grid" data-testid="vote-status-grid">
    <PlayerSlot
      v-for="player in players"
      :key="player.userId"
      :self="player.userId === myUserId"
      :seat="player.seatIndex"
      :nickname="player.nickname"
      :avatar="player.avatar"
      :variant="variant(player)"
      :class="{
        'seat-speaker': player.userId === speakerId,
        'seat-pulse': player.userId === speakerId && speaking,
      }"
      mode="room"
      @click="emit('tap', player)"
    >
      <template v-if="player.isSheriff" #badge>
        <div class="sheriff-badge" data-testid="sheriff-badge">⭐</div>
      </template>
      <template v-if="player.idiotRevealed" #overlay>
        <div class="slot-overlay idiot-overlay">🃏</div>
      </template>
      <template v-else-if="!player.isAlive" #overlay>
        <div class="slot-overlay dead-overlay">✕</div>
      </template>
    </PlayerSlot>
  </section>
</template>

<script lang="ts" setup>
import PlayerSlot from '@/components/PlayerSlot.vue'
import type { GamePlayer } from '@/types'

const props = defineProps<{
  players: GamePlayer[]
  myUserId: string
  /** Who has voted or abstained (the backend sends ids only, never a target). */
  votedPlayerIds?: string[] | null
  /** Who may vote this round (backend-decided); null while no vote is open. */
  voterIds?: string[] | null
  /** My own pick before I confirm (local, gold). */
  selectedId?: string
  /** PK speeches: whose turn it is (a gold frame); [speaking] while the countdown runs (the seat breathes). */
  speakerId?: string | null
  speaking?: boolean
}>()

const emit = defineEmits<{ tap: [player: GamePlayer] }>()

function variant(player: GamePlayer) {
  if (!player.isAlive) return 'dead' as const
  if (player.userId === props.selectedId) return 'selected' as const
  if (props.votedPlayerIds?.includes(player.userId)) return 'ready' as const
  if (props.voterIds && !props.voterIds.includes(player.userId)) return 'waiting' as const
  return 'alive' as const
}
</script>

<style scoped>
/* Same as the other VotingPhase grids. */
.dead-overlay {
  background: rgba(26, 20, 12, 0.55);
  color: #fff;
  font-size: 1.25rem;
  font-weight: 700;
}

.idiot-overlay {
  background: rgba(160, 120, 48, 0.75);
  font-size: 1.375rem;
}
</style>
