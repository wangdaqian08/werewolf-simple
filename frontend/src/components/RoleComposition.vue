<template>
  <div class="composition-card" data-testid="role-composition">
    <div class="composition-label">{{ $t('roleComp.title') }}</div>
    <div class="composition-row">
      <button
        v-for="chip in chips"
        :key="chip.id"
        type="button"
        :class="['composition-chip', isWolfRole(chip.id) ? 'chip-wolf' : 'chip-default']"
        :data-role="chip.id"
        :data-count="chip.count"
        @click="openRole = chip.id"
      >
        <span class="chip-emoji">{{ chip.emoji }}</span>
        <span class="chip-name">{{ chip.name }}</span>
        <span class="chip-count">×{{ chip.count }}</span>
      </button>
    </div>
    <div class="composition-total" data-testid="composition-total">
      {{ $t('roleComp.total', { roles: totalRoles, players: totalPlayers }) }}
    </div>
    <RoleCardSheet
      v-if="openRole"
      :role="openRole"
      :title="$t('roleCard.info')"
      @close="openRole = null"
    />
  </div>
</template>

<script lang="ts" setup>
import { computed, ref } from 'vue'
import { ROLE_DEFINITIONS, isWolfRole, roleDefinition, roleName } from '@/utils/roleDefinitions'
import RoleCardSheet from '@/components/RoleCardSheet.vue'

const props = defineProps<{
  totalPlayers: number
  wolfCount: number
  roles: string[]
}>()

const openRole = ref<string | null>(null)

const GOD_IDS = new Set([
  'SEER',
  'MEDIUM',
  'WITCH',
  'HUNTER',
  'GUARD',
  'IDIOT',
  'KNIGHT',
  'GRAVEKEEPER',
])

const chips = computed(() => {
  const enabledGods = props.roles.filter((r) => GOD_IDS.has(r))
  // 混血兒 takes a villager seat, not a god seat.
  const mixedBlood = props.roles.includes('MIXED_BLOOD')
  const villagerCount =
    props.totalPlayers - props.wolfCount - enabledGods.length - (mixedBlood ? 1 : 0)

  const out: Array<{ id: string; name: string; emoji: string; count: number }> = []

  // A wolf king (白狼王 / 黑狼王) takes one of the wolfCount seats.
  const kings = ROLE_DEFINITIONS.filter((d) => !d.required && d.wolf && props.roles.includes(d.id))
  const wolf = roleDefinition('WEREWOLF')
  const plainWolves = props.wolfCount - kings.length
  if (wolf && plainWolves > 0)
    out.push({ id: wolf.id, name: roleName(wolf.id), emoji: wolf.emoji, count: plainWolves })
  for (const king of kings)
    out.push({ id: king.id, name: roleName(king.id), emoji: king.emoji, count: 1 })

  for (const def of ROLE_DEFINITIONS) {
    if (GOD_IDS.has(def.id) && enabledGods.includes(def.id)) {
      out.push({ id: def.id, name: roleName(def.id), emoji: def.emoji, count: 1 })
    }
  }

  const mb = roleDefinition('MIXED_BLOOD')
  if (mb && mixedBlood) out.push({ id: mb.id, name: roleName(mb.id), emoji: mb.emoji, count: 1 })

  const villager = roleDefinition('VILLAGER')
  if (villager && villagerCount > 0) {
    out.push({
      id: villager.id,
      name: roleName(villager.id),
      emoji: villager.emoji,
      count: villagerCount,
    })
  }

  return out
})

const totalRoles = computed(() => chips.value.reduce((s, c) => s + c.count, 0))
</script>

<style scoped>
.composition-card {
  background: var(--card);
  border: 1px solid var(--border-l);
  border-radius: 0.5rem;
  padding: 0.75rem 0.875rem;
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
}

.composition-label {
  font-family: 'Noto Serif SC', serif;
  font-size: 0.8125rem;
  font-weight: 600;
  color: var(--muted);
  letter-spacing: 0.04em;
}

.composition-row {
  display: flex;
  flex-wrap: wrap;
  gap: 0.375rem;
}

.composition-chip {
  display: inline-flex;
  align-items: center;
  gap: 0.3125rem;
  padding: 0.25rem 0.5rem;
  border-radius: 999px;
  border: 1px solid var(--border-l);
  background: var(--paper);
  font: inherit;
  font-size: 0.8125rem;
  color: var(--text);
  cursor: pointer;
}

.composition-chip.chip-wolf {
  background: rgba(181, 37, 26, 0.08);
  border-color: rgba(181, 37, 26, 0.25);
  color: var(--red);
}

.chip-emoji {
  font-size: 1rem;
  line-height: 1;
}

.chip-name {
  font-family: 'Noto Sans SC', sans-serif;
}

.chip-count {
  font-family: 'Noto Serif SC', serif;
  font-weight: 700;
  font-size: 0.875rem;
}

.composition-total {
  font-size: 0.75rem;
  color: var(--muted);
  text-align: right;
}
</style>
