<template>
  <div class="help" data-testid="help-page">
    <div class="wrap">
      <button class="back" data-testid="help-back" @click="goBack">← 返回</button>
      <h1>功能介紹</h1>
      <p class="lead">一句話看懂一個功能。</p>

      <nav class="toc" aria-label="目錄">
        <a
          v-for="s in HELP_SECTIONS"
          :key="s.id"
          :class="{ hot: HOT.includes(s.id) }"
          :data-testid="`help-toc-${s.id}`"
          :href="`#${s.id}`"
          @click.prevent="go(s.id)"
        >
          <b>{{ s.icon }}</b
          >{{ s.title.replace(/^\d+ /, '') }}
        </a>
      </nav>

      <details
        v-for="s in HELP_SECTIONS"
        :id="s.id"
        :key="s.id"
        ref="sectionEls"
        :data-testid="`help-section-${s.id}`"
      >
        <summary>
          <span class="ic">{{ s.icon }}</span>
          <h2>{{ s.title }}</h2>
          <small>{{ s.sub }}</small>
        </summary>
        <div class="body">
          <template v-for="(b, i) in s.blocks" :key="i">
            <img v-if="b.kind === 'img'" :alt="b.alt" :src="b.src" class="shot" loading="lazy" />
            <p
              v-else-if="b.kind === 'line' && (typeof b.segs !== 'function' || facts)"
              :data-testid="b.testid"
              class="line"
            >
              <Segs :segs="typeof b.segs === 'function' ? b.segs(facts!) : b.segs" />
            </p>
            <h3 v-else-if="b.kind === 'sub'" class="sub">
              {{ b.title }}
              <span
                v-if="b.price && priceOf(b.price) !== undefined"
                :data-testid="`help-price-${b.price}`"
                class="gold"
                >◈{{ priceOf(b.price) }}</span
              >
            </h3>
            <div v-else-if="b.kind === 'seal'" class="seal" data-testid="help-seal">
              <p class="big">{{ SEAL_TITLE }}</p>
              <ul>
                <li v-for="c in b.cases" :key="c">{{ c }}</li>
              </ul>
              <p v-if="b.note" class="note">{{ b.note }}</p>
            </div>
            <ol v-else-if="b.kind === 'steps'" class="steps">
              <li v-for="(step, j) in b.steps" :key="j"><Segs :segs="step" /></li>
            </ol>
            <div v-else-if="b.kind === 'prices' && facts" class="price">
              <template v-for="code in b.codes" :key="code">
                <div v-if="priceOf(code) !== undefined" :data-testid="`help-price-${code}`">
                  {{ PERK_LABELS[code] }}<span class="gold">◈{{ priceOf(code) }}</span>
                </div>
              </template>
            </div>
            <div v-else-if="b.kind === 'rewards' && facts" class="rewards">
              <template v-for="g in rewardGroups" :key="g.group">
                <p class="group">{{ REWARD_GROUPS[g.group] }}</p>
                <div
                  v-for="r in g.rows"
                  :key="r.reason"
                  :data-testid="`help-reward-${r.reason}`"
                  class="reward"
                >
                  <div>
                    <span class="k">{{ REWARD_LABELS[r.reason].label }}</span>
                    <small>{{ REWARD_LABELS[r.reason].detail }}</small>
                  </div>
                  <span class="gold">◈{{ r.amount }}{{ r.unit ? ` / ${r.unit}` : '' }}</span>
                </div>
              </template>
            </div>
            <div v-else-if="b.kind === 'roles'" class="roles">
              <button
                v-for="r in ROLE_DEFINITIONS"
                :key="r.id"
                :class="{ w: r.wolf }"
                :data-testid="`help-role-${r.id}`"
                type="button"
                @click="role = r.id"
              >
                {{ roleName(r.id) }}
              </button>
            </div>
          </template>
        </div>
      </details>
    </div>

    <RoleCardSheet v-if="role" :role="role" :title="$t('roleCard.info')" @close="role = null" />
  </div>
</template>

<script lang="ts" setup>
import { computed, h, onMounted, ref, watch, type FunctionalComponent } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import RoleCardSheet from '@/components/RoleCardSheet.vue'
import { helpService } from '@/services/helpService'
import type { HelpFacts, RewardGroup, RewardRule } from '@/types'
import { ROLE_DEFINITIONS, roleName } from '@/utils/roleDefinitions'
import {
  HELP_SECTIONS,
  PERK_LABELS,
  REWARD_GROUPS,
  REWARD_LABELS,
  SEAL_TITLE,
  type Seg,
} from './help/helpContent'

// Money sections get the red TOC border, as in the prototype.
const HOT = ['perks', 'refund']

// Facts render only as text segments, never as HTML.
const Segs: FunctionalComponent<{ segs: Seg[] }> = (props) =>
  props.segs.map((s) => (typeof s === 'string' ? s : h('span', { class: s.s }, s.t)))
Segs.props = ['segs']

const route = useRoute()
const router = useRouter()
const sectionEls = ref<HTMLDetailsElement[]>([])
const facts = ref<HelpFacts | null>(null)
const role = ref<string | null>(null)

const priceOf = (code: string) => facts.value?.perks.find((p) => p.perkCode === code)?.priceCredits

const rewardGroups = computed(() => {
  const groups: { group: RewardGroup; rows: RewardRule[] }[] = []
  for (const r of facts.value?.rewards ?? []) {
    const g = groups.find((x) => x.group === r.group)
    if (g) g.rows.push(r)
    else groups.push({ group: r.group, rows: [r] })
  }
  return groups
})

// Opens only the section with this id (none for an unknown id) and scrolls to it.
function openOnly(id: string) {
  for (const el of sectionEls.value) el.open = el.id === id
  sectionEls.value.find((el) => el.id === id)?.scrollIntoView({ block: 'start' })
}

function go(id: string) {
  openOnly(id) // also when the hash is already #id and the section was closed by hand
  router.replace({ hash: `#${id}` })
}

function goBack() {
  if (window.history.state?.back) router.back()
  else router.push({ name: 'lobby' })
}

watch(
  () => route.hash,
  (hash) => openOnly(hash.slice(1)),
)

onMounted(() => {
  openOnly(route.hash.slice(1))
  // On failure the number blocks stay hidden; the rest of the page still reads.
  helpService
    .getFacts()
    .then((f) => (facts.value = f))
    .catch(() => {})
})
</script>

<style scoped>
.help {
  min-height: 100dvh;
  background: var(--bg);
  color: var(--text);
  font-size: 16px;
  line-height: 1.6;
  overflow-x: clip;
}

.wrap {
  max-width: 440px;
  margin: 0 auto;
  padding: 16px 16px 48px;
}

.back {
  background: none;
  border: none;
  padding: 0;
  color: var(--muted);
  font: inherit;
  cursor: pointer;
  min-height: 44px;
  min-width: 44px;
}

h1 {
  font:
    700 34px/1.1 'Noto Serif SC',
    serif;
  margin: 12px 0 4px;
}

.lead {
  color: var(--muted);
  margin: 0 0 20px;
}

.toc {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 24px;
}

.toc a {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 10px 6px;
  text-align: center;
  color: var(--text);
  text-decoration: none;
  font-size: 14px;
  line-height: 1.3;
  min-height: 72px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
}

.toc a b {
  font-size: 22px;
  font-weight: 400;
}

.toc a.hot {
  border-color: var(--red);
  color: var(--red);
  font-weight: 700;
}

details {
  background: var(--paper);
  border: 1px solid var(--border);
  border-radius: 14px;
  margin-bottom: 12px;
  scroll-margin-top: 12px;
}

summary {
  list-style: none;
  cursor: pointer;
  display: grid;
  grid-template-columns: 32px 1fr auto;
  align-items: center;
  column-gap: 12px;
  padding: 14px 16px;
  min-height: 64px;
}

summary::-webkit-details-marker {
  display: none;
}

summary .ic {
  grid-row: 1 / 3;
  font-size: 24px;
  width: 32px;
  text-align: center;
}

summary h2 {
  grid-column: 2;
  grid-row: 1;
  font:
    600 20px/1.2 'Noto Serif SC',
    serif;
  margin: 0;
}

summary small {
  grid-column: 2;
  grid-row: 2;
  display: block;
  color: var(--muted);
  font-size: 14px;
  margin-top: 2px;
}

summary::after {
  grid-column: 3;
  grid-row: 1 / 3;
  content: '';
  margin-left: auto;
  width: 10px;
  height: 10px;
  border-right: 2px solid var(--muted);
  border-bottom: 2px solid var(--muted);
  transform: rotate(45deg);
  transition: transform 0.2s;
  flex: none;
}

details[open] summary::after {
  transform: rotate(-135deg);
}

summary:focus-visible {
  outline: 3px solid var(--gold);
  outline-offset: -3px;
  border-radius: 14px;
}

.body {
  padding: 0 16px 16px;
}

.shot {
  display: block;
  width: 100%;
  height: auto;
  margin-top: 18px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--paper);
}

.line {
  margin: 8px 0 0;
}

.body :deep(.k) {
  font-family: 'Noto Serif SC', serif;
  font-weight: 700;
}

.body :deep(.red) {
  color: var(--red);
  font-weight: 700;
}

.body :deep(.gold) {
  color: var(--gold);
  font-family: 'Noto Serif SC', serif;
  font-weight: 700;
  white-space: nowrap;
}

.body :deep(.ok) {
  color: var(--green);
  font-weight: 700;
}

.body :deep(.mut) {
  color: var(--muted);
}

.body :deep(.on),
.body :deep(.off) {
  display: inline-block;
  font-size: 13px;
  font-weight: 700;
  border-radius: 6px;
  padding: 0 6px;
  margin-right: 4px;
  vertical-align: 1px;
}

.body :deep(.on) {
  background: var(--green);
  color: #fff;
}

.body :deep(.off) {
  background: var(--border);
  color: var(--text);
}

.price {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 6px;
  margin: 10px 0;
}

.price div {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 10px;
  text-align: center;
  padding: 8px 2px;
  font-size: 14px;
}

.price .gold {
  display: block;
  font-size: 20px;
}

.rewards {
  margin: 8px 0 0;
}

.rewards .group {
  margin: 10px 0 4px;
  color: var(--muted);
  font-size: 14px;
}

.reward {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 8px 12px;
  margin-bottom: 6px;
}

.reward small {
  display: block;
  color: var(--muted);
  font-size: 13px;
  line-height: 1.4;
}

.reward .gold {
  font-size: 18px;
}

.steps {
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
  counter-reset: s;
}

.steps li {
  counter-increment: s;
  padding-left: 30px;
  position: relative;
  margin: 6px 0;
}

.steps li::before {
  content: counter(s);
  position: absolute;
  left: 0;
  top: 2px;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--text);
  color: var(--bg);
  font-size: 13px;
  text-align: center;
  line-height: 22px;
  font-weight: 700;
}

.seal {
  position: relative;
  border: 2px solid var(--red);
  border-radius: 12px;
  padding: 16px 16px 16px 84px;
  margin: 16px 0;
  background: var(--card);
}

.seal::before {
  content: '退';
  position: absolute;
  left: 14px;
  top: 50%;
  transform: translateY(-50%) rotate(-8deg);
  width: 56px;
  height: 56px;
  border: 3px solid var(--red);
  border-radius: 8px;
  color: var(--red);
  font:
    700 34px/50px 'Noto Serif SC',
    serif;
  text-align: center;
}

.seal p {
  margin: 0;
}

.seal .big {
  font:
    700 22px/1.3 'Noto Serif SC',
    serif;
  color: var(--red);
}

.seal ul {
  margin: 6px 0 0;
  padding-left: 18px;
  font-size: 15px;
}

.seal .note {
  margin-top: 8px;
  color: var(--muted);
  font-size: 14px;
}

.roles {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 10px 0;
}

.roles button {
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 999px;
  padding: 4px 12px;
  min-height: 36px;
  font: inherit;
  font-size: 14px;
  color: var(--text);
  cursor: pointer;
}

.roles button.w {
  border-color: var(--red);
  color: var(--red);
}

.sub {
  font:
    600 17px/1.3 'Noto Serif SC',
    serif;
  margin: 20px 0 8px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
}

@media (prefers-reduced-motion: reduce) {
  summary::after {
    transition: none;
  }
}
</style>
