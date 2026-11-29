import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import RoleComposition from '@/components/RoleComposition.vue'

function chipMap(wrapper: ReturnType<typeof mount>) {
  return Object.fromEntries(
    wrapper
      .findAll('[data-role]')
      .map((el) => [el.attributes('data-role'), Number(el.attributes('data-count'))]),
  )
}

describe('RoleComposition', () => {
  it('shows 白狼王 as one of the wolf seats, not a god', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 9,
        wolfCount: 3,
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER', 'WHITE_WOLF_KING'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 2,
      WHITE_WOLF_KING: 1,
      SEER: 1,
      WITCH: 1,
      HUNTER: 1,
      VILLAGER: 3,
    })
    expect(wrapper.find('[data-role="WHITE_WOLF_KING"]').classes()).toContain('chip-wolf')
  })

  it('shows 黑狼王 as one of the wolf seats, not a god', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 12,
        wolfCount: 4,
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER', 'GUARD', 'BLACK_WOLF_KING'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 3,
      BLACK_WOLF_KING: 1,
      SEER: 1,
      WITCH: 1,
      HUNTER: 1,
      GUARD: 1,
      VILLAGER: 4,
    })
    expect(wrapper.find('[data-role="BLACK_WOLF_KING"]').classes()).toContain('chip-wolf')
  })

  it('RoleComposition counts KNIGHT as a god', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 9,
        wolfCount: 3,
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'KNIGHT'],
      },
    })
    expect(chipMap(wrapper)).toEqual({ WEREWOLF: 3, SEER: 1, WITCH: 1, KNIGHT: 1, VILLAGER: 3 })
  })

  it('RoleComposition counts GARGOYLE as one of the wolf seats', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 12,
        wolfCount: 4,
        roles: ['WEREWOLF', 'VILLAGER', 'GARGOYLE', 'SEER', 'WITCH', 'HUNTER', 'GRAVEKEEPER'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 3,
      GARGOYLE: 1,
      SEER: 1,
      WITCH: 1,
      HUNTER: 1,
      GRAVEKEEPER: 1,
      VILLAGER: 4,
    })
  })

  it('RoleComposition counts GRAVEKEEPER as a god', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 9,
        wolfCount: 3,
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'GRAVEKEEPER'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 3,
      SEER: 1,
      WITCH: 1,
      GRAVEKEEPER: 1,
      VILLAGER: 3,
    })
  })

  it('renders 6p Classic-ish: 2 wolves + Seer + Witch + 2 villagers', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 6,
        wolfCount: 2,
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 2,
      SEER: 1,
      WITCH: 1,
      VILLAGER: 2,
    })
    expect(wrapper.attributes('data-testid')).toBe('role-composition')
  })

  it('renders 9p with 3 wolves + 3 gods + 3 villagers', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 9,
        wolfCount: 3,
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 3,
      SEER: 1,
      WITCH: 1,
      HUNTER: 1,
      VILLAGER: 3,
    })
  })

  it('omits the villager chip when villagers = 0', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 6,
        wolfCount: 2,
        // 2 wolves + 4 gods = 6 seats, 0 villagers
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER', 'GUARD'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 2,
      SEER: 1,
      WITCH: 1,
      HUNTER: 1,
      GUARD: 1,
    })
  })

  it('renders chips in a stable order: wolves → gods (defined order) → villagers', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 9,
        wolfCount: 3,
        // Pass gods in reversed order; component should re-order them by ROLE_DEFINITIONS
        roles: ['WEREWOLF', 'VILLAGER', 'WITCH', 'SEER'],
      },
    })
    const ordered = wrapper.findAll('[data-role]').map((el) => el.attributes('data-role'))
    expect(ordered).toEqual(['WEREWOLF', 'SEER', 'WITCH', 'VILLAGER'])
  })

  // #1: the configured player count INCLUDES the host (the host plays + takes a
  // seat). Make that explicit on the shared composition card so players aren't
  // confused that "set to 8" means 8 total incl. host (not 8 guests + host).
  it('clarifies the seat total includes the host', () => {
    const wrapper = mount(RoleComposition, {
      props: { totalPlayers: 8, wolfCount: 2, roles: ['WEREWOLF', 'VILLAGER', 'SEER'] },
    })
    const total = wrapper.get('[data-testid="composition-total"]').text()
    expect(total).toContain('8')
    expect(total).toMatch(/含房主|incl\.?\s*host/i)
  })

  it('shows 混血兒 as its own chip and one villager fewer', () => {
    const wrapper = mount(RoleComposition, {
      props: {
        totalPlayers: 9,
        wolfCount: 3,
        roles: ['WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER', 'MIXED_BLOOD'],
      },
    })
    expect(chipMap(wrapper)).toEqual({
      WEREWOLF: 3,
      SEER: 1,
      WITCH: 1,
      HUNTER: 1,
      MIXED_BLOOD: 1,
      VILLAGER: 2,
    })
    expect(wrapper.find('[data-role="MIXED_BLOOD"]').text()).toContain('🧬')
  })
})
