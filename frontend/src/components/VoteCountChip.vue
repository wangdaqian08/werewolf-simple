<template>
  <!-- "3 / 7 已投票": the same count in the sheriff vote and the day vote. -->
  <div class="vote-count-bar">
    <div class="tally-chip tally-chip-count" data-testid="vote-count">
      <span class="tally-votes">{{ voted }}</span>
      <span class="tally-sep">/</span>
      <span class="tally-total">{{ total ?? '?' }}</span>
      <span class="tally-label">{{ $t('vote.voted') }}</span>
    </div>
  </div>
</template>

<script lang="ts" setup>
defineProps<{ voted: number; total?: number }>()
</script>

<style scoped>
.vote-count-bar {
  display: flex;
  align-items: center;
  padding: 0.25rem 1rem 0.5rem;
  min-height: 2.5rem;
}

.tally-chip {
  display: flex;
  align-items: center;
  gap: 0.25rem;
  background: var(--paper);
  border: 1px solid var(--border-l);
  border-radius: 1rem;
  padding: 0.25rem 0.625rem;
  font-size: 0.75rem;
  color: var(--muted);
  white-space: nowrap;
}

.tally-chip-count {
  gap: 0.375rem;
}

.tally-sep {
  color: var(--border);
}

.tally-total {
  font-weight: 600;
  color: var(--text);
}

.tally-label {
  color: var(--muted);
}
</style>
