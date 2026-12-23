<script setup lang="ts">
// The few vector icons of the speech card and the order picker. Hand-written paths on a
// 24×24 grid; no icon library. `solid` icons are filled, the rest are 1.9px strokes.
defineProps<{
  name:
    | 'tap'
    | 'sort'
    | 'check'
    | 'left'
    | 'right'
    | 'x'
    | 'clock'
    | 'arrow'
    | 'play'
    | 'pause'
    | 'end'
}>()
</script>

<template>
  <svg
    :class="['sp-ic', { 'sp-ic-solid': name === 'play' || name === 'pause' || name === 'end' }]"
    viewBox="0 0 24 24"
    aria-hidden="true"
  >
    <template v-if="name === 'tap'">
      <circle cx="12" cy="12" r="3.2" fill="currentColor" stroke="none" />
      <circle cx="12" cy="12" r="8" stroke-dasharray="3 3.3" />
    </template>
    <path
      v-else-if="name === 'sort'"
      d="M8 19V5M4.5 8.5 8 5l3.5 3.5M16 5v14M12.5 15.5 16 19l3.5-3.5"
    />
    <path v-else-if="name === 'check'" d="M5 12.5l4.5 4.5L19 7.5" />
    <path v-else-if="name === 'left'" d="M19 12H5M11 6l-6 6 6 6" />
    <path v-else-if="name === 'right'" d="M5 12h14M13 6l6 6-6 6" />
    <path v-else-if="name === 'x'" d="M6 6l12 12M18 6 6 18" />
    <path v-else-if="name === 'arrow'" d="M4 12h15M13.5 6.5 19 12l-5.5 5.5" />
    <template v-else-if="name === 'clock'">
      <circle cx="12" cy="12" r="8.5" />
      <path d="M12 7.5V12l3 2" />
    </template>
    <path
      v-else-if="name === 'play'"
      d="M8 5.2v13.6a1 1 0 0 0 1.5.86l11-6.8a1 1 0 0 0 0-1.72l-11-6.8A1 1 0 0 0 8 5.2z"
    />
    <template v-else-if="name === 'pause'">
      <rect x="6" y="5" width="4.4" height="14" rx="1.2" />
      <rect x="13.6" y="5" width="4.4" height="14" rx="1.2" />
    </template>
    <path
      v-else-if="name === 'end'"
      d="M5 5.6v12.8a1 1 0 0 0 1.55.83L15 13.6v4.9a1 1 0 0 0 2 0v-13a1 1 0 0 0-2 0v4.9L6.55 4.77A1 1 0 0 0 5 5.6z"
    />
  </svg>
</template>

<style scoped>
.sp-ic {
  width: 1.15em;
  height: 1.15em;
  flex: none;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.9;
  stroke-linecap: round;
  stroke-linejoin: round;
  vertical-align: -0.2em;
}
.sp-ic-solid {
  fill: currentColor;
  stroke: none;
}
</style>
