<template>
  <!-- Not paid: fixed fake rows under a blur. The real data is never sent to this client. -->
  <div class="lock-body" data-testid="insight-locked">
    <div class="lock-stage">
      <div class="blurred" aria-hidden="true">
        <div class="fake-sum">{{ $t('notes.exiledYouTimes', { n: 8 }) }}</div>
        <div class="fake-row">
          <span>{{ $t('notes.sheriffVote') }}</span>
          <b>{{ $t('notes.votedYou') }}</b>
        </div>
        <div class="fake-row">
          <span>{{ $t('notes.exileVote', { n: 8 }) }}</span>
          <span>{{ $t('notes.abstained') }}</span>
        </div>
      </div>
      <div class="lure">
        <p class="lure-text">{{ question }}</p>
        <p v-if="rounds > 0" class="lure-rounds" data-testid="insight-rounds">
          {{ $t('notes.rounds', { n: rounds }) }}
        </p>
        <button
          class="btn-gold"
          data-testid="insight-unlock"
          :disabled="buying"
          @click="$emit('unlock')"
        >
          {{
            confirming ? $t('notes.unlockConfirm', { n: price }) : $t('notes.unlock', { n: price })
          }}
        </button>
        <!-- One purchase, two things: say both, so the buyer knows what 本局VIP is. -->
        <p class="lure-gives" data-testid="insight-vip-gives">{{ $t('notes.vipGives') }}</p>
      </div>
    </div>
    <!-- Below the overlay, not inside it: inside, a long line was cut off. -->
    <div v-if="error" class="lock-error" :class="{ short: topUp }">
      <span data-testid="insight-error">{{ error }}</span>
      <button v-if="topUp" class="btn-topup" data-testid="insight-topup" @click="$emit('topUp')">
        {{ $t('buy.topUp') }}
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
defineProps<{
  question: string
  price: number | null
  rounds: number
  confirming: boolean
  buying: boolean
  error: string
  /** The error is a shortfall: offer 去充值. */
  topUp?: boolean
}>()
defineEmits<{ unlock: []; topUp: [] }>()
</script>

<style scoped>
.lock-body {
  padding: 0 12px 12px;
}
.lock-stage {
  position: relative;
}
.blurred {
  filter: blur(6px);
  user-select: none;
  pointer-events: none;
}
.fake-sum {
  font-size: 14px;
  padding: 2px 0 8px;
}
.fake-row {
  display: flex;
  justify-content: space-between;
  padding: 8px 0;
  border-top: 1px solid var(--border-l, #ddd6c6);
  font-size: 14px;
}
.fake-row b {
  color: var(--red, #b5251a);
}
.lure {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  background: linear-gradient(rgba(255, 255, 255, 0), rgba(255, 255, 255, 0.87) 45%);
}
.lure-text {
  font-family: 'Noto Serif SC', serif;
  font-size: 17px;
  font-weight: 700;
  color: var(--text, #1a140c);
  text-align: center;
}
.lure-rounds,
.lure-gives {
  font-size: 13px;
  color: var(--muted, #8a7a65);
}
.lock-error {
  margin-top: 10px;
  font-size: 14px;
  color: var(--red, #b5251a);
  text-align: center;
}
.lock-error.short {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  text-align: left;
  background: #fbeeeb;
  border: 1px solid #efcfc9;
  border-radius: 10px;
  padding: 8px 10px;
}
.btn-topup {
  border: 0;
  background: var(--gold, #a07830);
  color: #fff;
  border-radius: 999px;
  padding: 8px 16px;
  font-size: 15px;
  font-weight: 700;
  white-space: nowrap;
  min-height: 40px;
  cursor: pointer;
}
.btn-gold {
  border: 0;
  background: var(--gold, #a07830);
  color: #fff;
  border-radius: 999px;
  padding: 9px 22px;
  font-size: 15px;
  font-weight: 700;
  cursor: pointer;
}
.btn-gold:disabled {
  opacity: 0.6;
}
</style>
