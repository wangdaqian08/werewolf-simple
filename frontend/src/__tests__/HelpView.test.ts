/**
 * HelpView (/help): nine closed sections, hash / TOC opens one, numbers come
 * from /api/help/facts (hidden when it fails), role chips open the role card,
 * back goes to the lobby when there is no history.
 */
import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import HelpView from '@/views/HelpView.vue'
import type { HelpFacts } from '@/types'

const h = vi.hoisted(() => ({ getFactsMock: vi.fn() }))
vi.mock('@/services/helpService', () => ({ helpService: { getFacts: h.getFactsMock } }))

enableAutoUnmount(afterEach)

const SECTION_IDS = [
  'start',
  'settings',
  'roles',
  'flow',
  'coins',
  'perks',
  'topup',
  'refund',
  'faq',
]

const FACTS: HelpFacts = {
  perks: [
    { perkCode: 'NIGHT1_IMMUNITY', name: '首夜免死', priceCredits: 50 },
    { perkCode: 'NIGHT1_KNIFE_IMMUNITY', name: '首夜免刀', priceCredits: 30 },
    { perkCode: 'NIGHT1_POISON_IMMUNITY', name: '首夜免毒', priceCredits: 20 },
    { perkCode: 'ROLE_PICK_VILLAGER', name: '点将卡·村民', priceCredits: 10 },
    { perkCode: 'ROLE_PICK_GOD', name: '点将卡·神', priceCredits: 25 },
    { perkCode: 'ROLE_PICK_WOLF', name: '点将卡·狼人', priceCredits: 30 },
    { perkCode: 'ROLE_PICK_MIXED_BLOOD', name: '点将卡·混血儿', priceCredits: 30 },
  ],
  rewards: [
    { reason: 'WIN', group: 'BASE', label: '胜利方奖励', detail: '', amount: 20, unit: null },
    {
      reason: 'PARTICIPATION',
      group: 'BASE',
      label: '参与奖励',
      detail: '',
      amount: 5,
      unit: null,
    },
    {
      reason: 'WOLF_SURVIVAL',
      group: 'BASE',
      label: '狼人存活',
      detail: '',
      amount: 4,
      unit: '天',
    },
    {
      reason: 'SHERIFF',
      group: 'BONUS',
      label: '当选／持有警徽',
      detail: '',
      amount: 5,
      unit: null,
    },
    { reason: 'WOLF_VOTE', group: 'BONUS', label: '投出狼人', detail: '', amount: 3, unit: '次' },
  ],
  refund: { days: 14, windowDays: 30, maxPerWindow: 1 },
}

async function mountHelp(path = '/help', facts: HelpFacts | Error = FACTS) {
  if (facts instanceof Error) h.getFactsMock.mockRejectedValue(facts)
  else h.getFactsMock.mockResolvedValue(facts)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'lobby', component: { template: '<div />' } },
      { path: '/help', name: 'help', component: HelpView },
    ],
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(HelpView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return { wrapper, router }
}

const isOpen = (wrapper: Awaited<ReturnType<typeof mountHelp>>['wrapper'], id: string) =>
  (wrapper.get(`[data-testid="help-section-${id}"]`).element as HTMLDetailsElement).open

describe('HelpView', () => {
  afterEach(() => {
    document.body.innerHTML = ''
  })

  it('renders nine closed sections', async () => {
    const { wrapper } = await mountHelp()
    const sections = wrapper.findAll('[data-testid^="help-section-"]')
    expect(sections).toHaveLength(9)
    expect(sections.map((s) => s.attributes('data-testid'))).toEqual(
      SECTION_IDS.map((id) => `help-section-${id}`),
    )
    for (const id of SECTION_IDS) expect(isOpen(wrapper, id)).toBe(false)
  })

  it('shows no note about how the text was written', async () => {
    const { wrapper } = await mountHelp()
    for (const id of SECTION_IDS)
      await wrapper.get(`[data-testid="help-section-${id}"] summary`).trigger('click')
    expect(wrapper.text()).not.toContain('一句話看懂')
    expect(wrapper.text()).not.toContain('同一份')
  })

  it('hash opens only that section', async () => {
    const { wrapper } = await mountHelp('/help#perks')
    for (const id of SECTION_IDS) expect(isOpen(wrapper, id)).toBe(id === 'perks')
  })

  it('unknown hash opens nothing', async () => {
    const { wrapper } = await mountHelp('/help#foo')
    for (const id of SECTION_IDS) expect(isOpen(wrapper, id)).toBe(false)
  })

  it('toc tap opens its section', async () => {
    const { wrapper, router } = await mountHelp('/help#perks')
    await wrapper.get('[data-testid="help-toc-settings"]').trigger('click')
    await flushPromises()
    expect(isOpen(wrapper, 'settings')).toBe(true)
    expect(isOpen(wrapper, 'perks')).toBe(false)
    expect(router.currentRoute.value.hash).toBe('#settings')
  })

  it('numbers come from facts', async () => {
    const { wrapper } = await mountHelp()
    expect(wrapper.get('[data-testid="help-price-ROLE_PICK_WOLF"]').text()).toContain('30')
    expect(wrapper.get('[data-testid="help-reward-WIN"]').text()).toContain('20')
    expect(wrapper.get('[data-testid="help-refund-days"]').text()).toContain('14')
  })

  it('the price list has the three first-night perks', async () => {
    const { wrapper } = await mountHelp()
    expect(wrapper.get('[data-testid="help-price-NIGHT1_IMMUNITY"]').text()).toContain('50')
    expect(wrapper.get('[data-testid="help-price-NIGHT1_KNIFE_IMMUNITY"]').text()).toContain('30')
    expect(wrapper.get('[data-testid="help-price-NIGHT1_POISON_IMMUNITY"]').text()).toContain('20')
    expect(wrapper.text()).toContain('首夜免刀')
    expect(wrapper.text()).toContain('首夜免毒')
  })

  it('the perks section explains 首夜免查 and the one-per-player rule', async () => {
    const facts = {
      ...FACTS,
      perks: [
        ...FACTS.perks,
        { perkCode: 'NIGHT1_CHECK_IMMUNITY', name: '首夜免查', priceCredits: 20 },
      ],
    }
    const { wrapper } = await mountHelp('/help#perks', facts)
    expect(wrapper.get('[data-testid="help-price-NIGHT1_CHECK_IMMUNITY"]').text()).toContain('20')
    const text = wrapper.text()
    expect(text).toContain('只會得到「無法查驗」')
    expect(text).toContain('第一夜預言家沒有查驗你')
    expect(text).not.toContain('本局沒有其他玩家拿到預言家')
    expect(text).toContain('免死、免刀、免毒一局只能用一張；免查和本局VIP可以另外加。')
  })

  it('the perks section explains kept cards: bought once, chosen on 準備, drawn, kept when unused', async () => {
    const { wrapper } = await mountHelp('/help#perks')
    const text = wrapper.text()
    expect(text).toContain('在房間裡點「購買」，扣金幣，卡留在你的帳戶。')
    expect(text).toContain('點「準備」時，選這一局用哪張。')
    expect(text).toContain('幾個人選了同一種卡，開局隨機抽一人用。')
    expect(text).toContain(
      '對你的身份沒用的卡（女巫的免毒、預言家的免查、狼美人的免刀）不參加抽籤，卡會保留。',
    )
    expect(text).toContain('別的玩家看不到你有什麼卡、選了什麼。')
    expect(text).toContain('拿到狼人，卡也有效：免刀擋自刀，免毒擋毒。')
    expect(text).not.toContain('你拿到狼人')
    expect(text).not.toContain('背包')
    const seals = wrapper.findAll('[data-testid="help-seal"]').map((x) => x.text())
    expect(seals.filter((t) => t.includes('沒用上，卡留到下一局'))).toHaveLength(4)
  })

  it('explains the free day notes and the paid 本局VIP, both of its parts, with its price from facts', async () => {
    const facts = {
      ...FACTS,
      perks: [...FACTS.perks, { perkCode: 'VOTE_INSIGHT', name: '本局VIP', priceCredits: 150 }],
    }
    const { wrapper } = await mountHelp('/help#perks', facts)
    expect(wrapper.get('[data-testid="help-price-VOTE_INSIGHT"]').text()).toContain('150')
    const text = wrapper.text()
    expect(text).toContain('白天點其他玩家的頭像，記下他的發言重點。免費。')
    expect(text).toContain('這一局買一次，成為本局VIP，得到兩樣：對局傾向和超長發言時長。')
    expect(text).toContain('對局傾向：看每位玩家每一輪投了誰，還有誰最常和他同票。')
    expect(text).toContain(
      '超長發言時長：輪到你發言時，可以選更長的發言計時；房主替你開始時也一樣（你在發言時才買的，房主要先刷新頁面）。',
    )
    expect(text).toContain('對局中買：白天點玩家頭像，在筆記上面點「他的對局傾向」；')
    expect(text).toContain('或輪到你發言時，在發言卡片上點「🔒 VIP」。買一次，三處都有。')
    expect(text).toContain('你的筆記旁邊顯示他當天的投票，對照他說的和做的。')
    expect(text).toContain('「筆記與票型」裡列出最針對你的玩家。')
    expect(text).toContain('只算已公布的投票。')
    expect(text).toContain('解鎖就扣金幣，本局有效。')
    expect(text).toContain('也可以在房間裡買本局VIP卡：點「準備」時勾選，這一局就是VIP。')
    expect(text).toContain(
      '本局VIP卡不抽籤，每個人都能用自己的。遊戲正常結束就用掉；遊戲取消，卡會留著。',
    )
    expect(text).toContain('或在「筆記與票型」的「最針對你」裡解鎖；')
    expect(text).toContain('玩家可以花金幣用點將卡、首夜道具、本局VIP。')
    expect(text).not.toContain('投票傾向')
    expect(wrapper.find('img[src$="day-notes.webp"]').exists()).toBe(true)
  })

  it('missing perk hides only its price', async () => {
    const facts = {
      ...FACTS,
      perks: FACTS.perks.filter((p) => p.perkCode !== 'ROLE_PICK_MIXED_BLOOD'),
    }
    const { wrapper } = await mountHelp('/help', facts)
    expect(wrapper.find('[data-testid="help-price-ROLE_PICK_MIXED_BLOOD"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="help-price-ROLE_PICK_WOLF"]').exists()).toBe(true)
  })

  it('facts failure hides numbers only', async () => {
    const { wrapper } = await mountHelp('/help', new Error('network'))
    expect(wrapper.findAll('[data-testid^="help-price-"]')).toHaveLength(0)
    expect(wrapper.findAll('[data-testid^="help-reward-"]')).toHaveLength(0)
    expect(wrapper.find('[data-testid="help-refund-days"]').exists()).toBe(false)
    const seals = wrapper.findAll('[data-testid="help-seal"]')
    expect(seals.length).toBeGreaterThanOrEqual(2)
    for (const seal of seals)
      expect(seal.text()).toMatch(/沒生效，金幣全額退回|沒用上，卡留到下一局/)
  })

  it('role chip opens the role card', async () => {
    const { wrapper } = await mountHelp()
    const sheet = () => document.body.querySelector('[data-testid="role-card-sheet"]')
    expect(sheet()).toBeNull()
    await wrapper.get('[data-testid="help-role-SEER"]').trigger('click')
    expect(sheet()).not.toBeNull()
    ;(document.body.querySelector('[data-testid="role-card-close"]') as HTMLElement).click()
    await flushPromises()
    expect(sheet()).toBeNull()
  })

  it('back without history goes to lobby', async () => {
    const { wrapper, router } = await mountHelp('/help')
    await wrapper.get('[data-testid="help-back"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('lobby')
  })
})
