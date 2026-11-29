<template>
  <div class="mt-wrap" data-testid="mixed-blood-turn">
    <!-- After the pick the server's state carries the 榜樣; the card stays until night 1 ends. -->
    <div v-if="mentor" class="mt-card" data-testid="mixed-blood-picked">
      <div class="mt-verdict">
        {{ $t('night.mixedBlood.picked')
        }}{{ $t('common.seatDot', { n: mentor.seatIndex, name: mentor.nickname }) }}
      </div>
      <div class="mt-note">{{ $t('night.mixedBlood.pickedNote') }}</div>
    </div>
    <template v-else>
      <div class="mt-hint">{{ $t('night.mixedBlood.hint') }}</div>
      <section class="mt-grid">
        <button
          v-for="p in players"
          :key="p.userId"
          type="button"
          :class="['mt-slot', picked === p.userId && 'mt-slot-on']"
          :data-testid="`mixed-blood-target-${p.seatIndex}`"
          :disabled="!p.isAlive || p.userId === myUserId"
          @click="picked = p.userId"
        >
          {{ $t('common.seatDot', { n: p.seatIndex, name: p.nickname }) }}
          <span v-if="p.userId === myUserId" class="mt-reason">{{
            $t('night.mixedBlood.self')
          }}</span>
        </button>
      </section>
      <footer class="mt-foot">
        <button
          type="button"
          class="btn btn-danger mt-btn"
          data-testid="mixed-blood-confirm"
          :class="{ 'is-loading': actionPending }"
          :disabled="!picked || actionPending"
          @click="emit('action', 'MIXED_BLOOD_PICK', picked)"
        >
          {{ $t('night.mixedBlood.confirm') }}
        </button>
      </footer>
    </template>
  </div>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import type { GamePlayer } from '@/types'

defineProps<{
  players: GamePlayer[]
  myUserId: string
  mentor: { userId: string; seatIndex: number; nickname: string } | null
  actionPending?: boolean
}>()
const emit = defineEmits<{ action: [type: 'MIXED_BLOOD_PICK', targetUserId?: string] }>()

const picked = ref<string>()
</script>

<style scoped src="../assets/night-turn.css"></style>
<style scoped>
.mt-slot:disabled {
  opacity: 0.35;
  cursor: default;
}
.mt-card {
  background: rgba(181, 37, 26, 0.18);
  border: 1px solid rgba(181, 37, 26, 0.45);
}
.mt-reason {
  display: block;
  font-size: 0.75rem;
  color: rgba(245, 240, 232, 0.6);
}
.mt-note {
  margin-top: 0.5rem;
  font-size: 0.75rem;
  color: rgba(245, 240, 232, 0.6);
}
</style>
