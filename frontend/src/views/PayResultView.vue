<template>
  <div class="pay-wrap">
    <div class="pay-card">
      <template v-if="phase === 'cancel'">
        <h1 class="pay-title serif">{{ $t('pay.cancelled') }}</h1>
        <p class="pay-sub">{{ $t('pay.notCharged') }}</p>
      </template>

      <template v-else-if="phase === 'pending'">
        <h1 class="pay-title serif">{{ $t('pay.confirming') }}</h1>
        <p class="pay-sub">{{ $t('pay.waiting') }}</p>
      </template>

      <template v-else-if="phase === 'success'">
        <h1 class="pay-title pay-success serif">{{ $t('pay.success') }}</h1>
        <p class="pay-earned" data-testid="pay-credits">{{ $t('pay.earned', { n: credits }) }}</p>
        <p v-if="userStore.credits !== null" class="pay-sub">
          {{ $t('pay.balance', { n: userStore.credits }) }}
        </p>
      </template>

      <template v-else-if="phase === 'final'">
        <h1 class="pay-title serif" data-testid="pay-status">
          {{ $t(`account.order.${finalStatus}`) }}
        </h1>
      </template>

      <template v-else>
        <h1 class="pay-title serif">{{ $t('pay.confirming') }}</h1>
        <p class="pay-sub">{{ $t('pay.timeout') }}</p>
      </template>

      <div class="pay-buttons">
        <!-- Where the player is now, from the backend: nothing about the trip is kept in the browser. -->
        <button
          v-if="activeRoom"
          class="btn btn-primary"
          data-testid="pay-return"
          @click="goBack(activeRoom)"
        >
          {{
            activeRoom.activeGameId
              ? $t('pay.backGame')
              : $t('pay.backRoom', { code: activeRoom.roomCode })
          }}
        </button>
        <button
          class="btn"
          :class="activeRoom ? 'btn-secondary' : 'btn-primary'"
          data-testid="pay-back"
          @click="goLobby"
        >
          {{ $t('pay.backLobby') }}
        </button>
      </div>
    </div>
  </div>
</template>

<script lang="ts" setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { paymentService } from '@/services/paymentService'
import { roomService } from '@/services/roomService'
import { useUserStore } from '@/stores/userStore'
import type { Room } from '@/types'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

type Phase = 'pending' | 'success' | 'cancel' | 'final' | 'timeout'
const phase = ref<Phase>('pending')
const credits = ref(0)
const finalStatus = ref('')
const activeRoom = ref<Room | null>(null)

let stopped = false

// The redirect is not trusted: poll the order, which also asks Stripe while it
// is still CREATED, until it is settled or 30 s have passed.
async function pollOrder(orderNo: string) {
  const deadline = Date.now() + 30_000
  while (!stopped && Date.now() < deadline) {
    try {
      const order = await paymentService.getOrder(orderNo)
      if (order.status === 'COMPLETED') {
        credits.value = order.credits
        phase.value = 'success'
        await userStore.refreshWallet()
        return
      }
      if (order.status !== 'CREATED') {
        finalStatus.value = order.status
        phase.value = 'final'
        return
      }
    } catch {
      /* transient — keep polling until the deadline */
    }
    await new Promise((r) => setTimeout(r, 1500))
  }
  if (!stopped && phase.value === 'pending') phase.value = 'timeout'
}

onMounted(() => {
  roomService
    .getActiveRoom()
    .then((r) => (activeRoom.value = r))
    .catch(() => {}) // no way back offered; the lobby button still works
  const status = route.query.status as string | undefined
  const orderNo = route.query.orderNo as string | undefined
  if (status === 'cancel' || !orderNo) {
    phase.value = status === 'cancel' ? 'cancel' : 'timeout'
    return
  }
  void pollOrder(orderNo)
})

onUnmounted(() => {
  stopped = true
})

function goLobby() {
  router.push({ name: 'lobby' })
}

function goBack(room: Room) {
  if (room.activeGameId) router.push({ name: 'game', params: { gameId: room.activeGameId } })
  else router.push({ name: 'room', params: { roomId: room.roomId } })
}
</script>

<style scoped>
.pay-wrap {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100dvh;
  background: var(--bg);
  padding: 1.5rem;
}

.pay-card {
  background: var(--paper);
  border: 1px solid var(--border);
  border-radius: 1rem;
  padding: 2rem 1.5rem;
  width: 100%;
  max-width: 360px;
  text-align: center;
}

.pay-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.75rem;
  color: var(--text);
  margin: 0 0 0.5rem;
}

.pay-success {
  color: var(--green);
}

.pay-earned {
  font-family: 'Noto Serif SC', serif;
  font-size: 1.5rem;
  color: var(--gold);
  font-weight: 600;
  margin: 0 0 0.25rem;
}

.pay-sub {
  font-size: 0.875rem;
  color: var(--muted);
  margin: 0 0 1.5rem;
}

.pay-buttons {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.pay-buttons .btn {
  width: 100%;
}
</style>
