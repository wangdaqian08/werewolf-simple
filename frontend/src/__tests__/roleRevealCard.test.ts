import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import RoleRevealCard from '@/components/RoleRevealCard.vue'

describe('RoleRevealCard — 白狼王', () => {
  it('shows the 白狼王 name, wolf styling and its take rule', () => {
    const wrapper = mount(RoleRevealCard, {
      props: { role: 'WHITE_WOLF_KING', teammates: ['Alice'], revealed: true },
    })
    expect(wrapper.text()).toContain('白狼王')
    expect(wrapper.find('.role-label-wolf').exists()).toBe(true)
    expect(wrapper.text()).toContain('帶走一名玩家')
    expect(wrapper.text()).toContain('Alice')
  })
})

describe('RoleRevealCard — 黑狼王', () => {
  it('shows the 黑狼王 name, wolf styling and its shot rule', () => {
    const wrapper = mount(RoleRevealCard, {
      props: { role: 'BLACK_WOLF_KING', teammates: ['Alice'], revealed: true },
    })
    expect(wrapper.text()).toContain('黑狼王')
    expect(wrapper.find('.role-label-wolf').exists()).toBe(true)
    expect(wrapper.text()).toContain(
      '夜晚與狼隊一起襲擊。出局時（被投出、夜晚死亡或被獵人帶走）可開槍帶走一名玩家；被女巫毒死或自爆時無法開槍。',
    )
    expect(wrapper.text()).toContain('Alice')
  })
})

describe('RoleRevealCard — 机械狼 and 通灵师', () => {
  it('mechanical wolf card shows no teammates and its rule text', () => {
    const wrapper = mount(RoleRevealCard, {
      props: { role: 'MECHANICAL_WOLF', revealed: true },
    })
    expect(wrapper.text()).toContain('機械狼')
    expect(wrapper.find('.role-label-wolf').exists()).toBe(true)
    expect(wrapper.find('.role-teammates').exists()).toBe(false)
    expect(wrapper.find('[data-testid="role-reveal-desc"]').text()).toContain('不知道其他狼人')
  })

  it('medium card shows the medium name, special styling and its check rule', () => {
    const wrapper = mount(RoleRevealCard, { props: { role: 'MEDIUM', revealed: true } })
    expect(wrapper.text()).toContain('通靈師')
    expect(wrapper.find('.role-label-special').exists()).toBe(true)
    expect(wrapper.find('[data-testid="role-reveal-desc"]').text()).toContain('確切身份')
  })

  it('gravekeeper card shows the gravekeeper name, special styling and its rule', () => {
    const wrapper = mount(RoleRevealCard, { props: { role: 'GRAVEKEEPER', revealed: true } })
    expect(wrapper.text()).toContain('守墓人')
    expect(wrapper.find('.role-label-special').exists()).toBe(true)
    expect(wrapper.find('[data-testid="role-reveal-desc"]').text()).toContain('被投票放逐')
  })

  it('gargoyle card shows the gargoyle name, wolf styling, no teammates, and its rule', () => {
    const wrapper = mount(RoleRevealCard, { props: { role: 'GARGOYLE', revealed: true } })
    expect(wrapper.text()).toContain('石像鬼')
    expect(wrapper.find('.role-label-wolf').exists()).toBe(true)
    expect(wrapper.find('.role-teammates').exists()).toBe(false)
    expect(wrapper.find('[data-testid="role-reveal-desc"]').text()).toContain('具體身份')
  })
})

describe('RoleRevealCard — 混血兒', () => {
  it('shows the name with the green village label', () => {
    const wrapper = mount(RoleRevealCard, { props: { role: 'MIXED_BLOOD', revealed: true } })
    expect(wrapper.text()).toContain('混血兒')
    expect(wrapper.text()).toContain('🧬')
    expect(wrapper.find('.role-label-village').exists()).toBe(true)
    expect(wrapper.find('.role-teammates').exists()).toBe(false)
  })
})
