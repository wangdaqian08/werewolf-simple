<template>
  <div class="pcs-backdrop" data-testid="perk-sheet-backdrop" @click="emit('close')" />
  <div class="pcs-sheet" data-testid="perk-sheet" role="dialog" :aria-label="$t('perkSheet.title')">
    <h2 class="pcs-title">{{ $t('perkSheet.title') }}</h2>
    <p class="pcs-sub">{{ $t('perkSheet.sub') }}</p>

    <template v-if="nightCards.length">
      <button
        v-for="opt in [null, ...nightCards]"
        :key="opt?.perkCode ?? 'none'"
        type="button"
        role="radio"
        class="pcs-opt"
        :class="{ on: night === (opt?.perkCode ?? null) }"
        :data-testid="`perk-opt-${opt?.perkCode ?? 'none'}`"
        :aria-checked="night === (opt?.perkCode ?? null)"
        @click="night = opt?.perkCode ?? null"
      >
        <span class="pcs-dot" aria-hidden="true" />
        <span class="pcs-info">
          <b>{{ opt ? perkName(opt.perkCode, opt.name) : $t('perkSheet.none') }}</b>
          <span v-if="opt && opt.perkCode === strongest" class="pcs-tag">{{
            $t('perkSheet.default')
          }}</span>
          <span v-if="opt" class="pcs-count">×{{ counts[opt.perkCode] }}</span>
        </span>
      </button>
    </template>

    <template v-if="checkCard">
      <p v-if="nightCards.length" class="pcs-sub">{{ $t('perkSheet.extra') }}</p>
      <button
        type="button"
        role="checkbox"
        class="pcs-opt"
        :class="{ on: check }"
        :data-testid="`perk-opt-${checkCard.perkCode}`"
        :aria-checked="check"
        @click="check = !check"
      >
        <span class="pcs-box" aria-hidden="true">{{ check ? '✓' : '' }}</span>
        <span class="pcs-info">
          <b>{{ perkName(checkCard.perkCode, checkCard.name) }}</b>
          <span class="pcs-count">×{{ counts[checkCard.perkCode] }}</span>
        </span>
      </button>
    </template>

    <p v-if="error" class="pcs-error" data-testid="perk-sheet-error">{{ error }}</p>
    <button
      type="button"
      class="btn btn-gold"
      data-testid="perk-sheet-confirm"
      :disabled="busy"
      @click="confirm"
    >
      {{ confirmLabel }}
    </button>
  </div>
</template>

<script lang="ts" setup>
import { computed, ref } from 'vue'
import type { Perk } from '@/types'
import { perkName } from '@/utils/perkText'

const CHECK = 'NIGHT1_CHECK_IMMUNITY'

const props = defineProps<{
  /** Catalog, strongest first-night card first (the server's order). */
  perks: Perk[]
  /** How many of each card I have, the cards chosen for this room included. */
  counts: Record<string, number>
  /** The cards chosen for this room before; empty = use the default. */
  chosen: string[]
  busy: boolean
  error: string
  confirmLabel: string
}>()
const emit = defineEmits<{ confirm: [codes: string[]]; close: [] }>()

const mine = computed(() => props.perks.filter((p) => (props.counts[p.perkCode] ?? 0) > 0))
const nightCards = computed(() => mine.value.filter((p) => p.perkCode !== CHECK))
const checkCard = computed(() => mine.value.find((p) => p.perkCode === CHECK))
const strongest = computed(() => nightCards.value[0]?.perkCode ?? null)

// Default: the earlier choice; with none, the strongest first-night card and 免查.
const night = ref<string | null>(
  props.chosen.length
    ? (props.chosen.find((c) => c !== CHECK && props.counts[c]) ?? null)
    : strongest.value,
)
const check = ref(props.chosen.length ? props.chosen.includes(CHECK) : !!checkCard.value)

function confirm() {
  emit(
    'confirm',
    [night.value, check.value && checkCard.value ? CHECK : null].filter(
      (c): c is string => c !== null,
    ),
  )
}
</script>

<style scoped>
.pcs-backdrop {
  position: fixed;
  inset: 0;
  background: rgba(26, 20, 12, 0.4);
  z-index: 300;
}
.pcs-sheet {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  max-width: 480px;
  margin: 0 auto;
  background: var(--paper);
  border-radius: 18px 18px 0 0;
  padding: 16px 16px calc(22px + env(safe-area-inset-bottom));
  display: flex;
  flex-direction: column;
  gap: 10px;
  z-index: 301;
}
.pcs-title {
  font-family: 'Noto Serif SC', serif;
  font-size: 20px;
  font-weight: 700;
  margin: 0;
  color: var(--text);
}
.pcs-sub {
  margin: 0;
  font-size: 12px;
  color: var(--muted);
}
.pcs-opt {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  text-align: left;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 12px;
  font: inherit;
  color: var(--text);
  cursor: pointer;
}
.pcs-opt.on {
  border-color: var(--gold);
  background: #fbf5e6;
}
.pcs-dot {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  border: 2px solid var(--border);
  flex: none;
  display: grid;
  place-items: center;
}
.pcs-opt.on .pcs-dot {
  border-color: var(--gold);
}
.pcs-opt.on .pcs-dot::after {
  content: '';
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: var(--gold);
}
.pcs-box {
  width: 20px;
  height: 20px;
  border-radius: 5px;
  border: 2px solid var(--border);
  flex: none;
  display: grid;
  place-items: center;
  font-size: 13px;
  color: #fff;
}
.pcs-opt.on .pcs-box {
  background: var(--gold);
  border-color: var(--gold);
}
.pcs-info {
  flex: 1;
}
.pcs-tag {
  font-size: 11px;
  color: var(--gold);
  background: #fdf3dc;
  border-radius: 4px;
  padding: 1px 6px;
  margin-left: 6px;
}
.pcs-count {
  display: block;
  font-size: 12px;
  color: var(--muted);
}
.pcs-error {
  margin: 0;
  font-size: 14px;
  color: var(--red);
}
</style>
