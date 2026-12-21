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

    <template v-if="extraCards.length">
      <p v-if="nightCards.length" class="pcs-sub">{{ $t('perkSheet.extra') }}</p>
      <button
        v-for="card in extraCards"
        :key="card.perkCode"
        type="button"
        role="checkbox"
        class="pcs-opt"
        :class="{ on: ticked.includes(card.perkCode) }"
        :data-testid="`perk-opt-${card.perkCode}`"
        :aria-checked="ticked.includes(card.perkCode)"
        @click="toggle(card.perkCode)"
      >
        <span class="pcs-box" aria-hidden="true">{{
          ticked.includes(card.perkCode) ? '✓' : ''
        }}</span>
        <span class="pcs-info">
          <b>{{ perkName(card.perkCode, card.name) }}</b>
          <span class="pcs-count"
            >×{{ counts[card.perkCode]
            }}<template v-if="card.perkCode === VIP">
              · {{ $t('perkSheet.vipGives') }}</template
            ></span
          >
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

// Cards ticked on their own, next to the one first-night card: 免查 and 本局VIP.
const VIP = 'VOTE_INSIGHT'
const EXTRA = ['NIGHT1_CHECK_IMMUNITY', VIP]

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
const nightCards = computed(() => mine.value.filter((p) => !EXTRA.includes(p.perkCode)))
const extraCards = computed(() => mine.value.filter((p) => EXTRA.includes(p.perkCode)))
const strongest = computed(() => nightCards.value[0]?.perkCode ?? null)

// Default: the earlier choice; with none, the strongest first-night card and every extra card I own.
const night = ref<string | null>(
  props.chosen.length
    ? (props.chosen.find((c) => !EXTRA.includes(c) && props.counts[c]) ?? null)
    : strongest.value,
)
const ticked = ref<string[]>(
  extraCards.value
    .map((p) => p.perkCode)
    .filter((c) => !props.chosen.length || props.chosen.includes(c)),
)

function toggle(code: string) {
  ticked.value = ticked.value.includes(code)
    ? ticked.value.filter((c) => c !== code)
    : [...ticked.value, code]
}

function confirm() {
  const extras = extraCards.value.map((p) => p.perkCode).filter((c) => ticked.value.includes(c))
  emit(
    'confirm',
    [night.value, ...extras].filter((c): c is string => c !== null),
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
