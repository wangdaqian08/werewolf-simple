import { getLocale, i18n, t } from '@/i18n'

export interface RoleDefinition {
  id: string
  emoji: string
  required: boolean
  wolf?: boolean // wolf camp (mirrors backend PlayerRole.isWolf)
  villager?: boolean // villager side but not a god: takes a villager seat, no god seat
}

export const ROLE_DEFINITIONS: readonly RoleDefinition[] = [
  { id: 'WEREWOLF', emoji: '🐺', required: true, wolf: true },
  { id: 'VILLAGER', emoji: '🧑‍🌾', required: true },
  // Takes one villager seat (the board keeps at least one plain villager); follows its 榜樣's camp.
  { id: 'MIXED_BLOOD', emoji: '🧬', required: false, villager: true },
  // Kings take one of the wolf seats (not a god seat); both kings may be on (wolves ≥ kings + 1).
  {
    id: 'WHITE_WOLF_KING',
    emoji: '👑',
    required: false,
    wolf: true,
  },
  {
    id: 'BLACK_WOLF_KING',
    emoji: '🖤',
    required: false,
    wolf: true,
  },
  // Kept apart from the pack: it takes a wolf seat but wolves and it never see each other.
  { id: 'MECHANICAL_WOLF', emoji: '🤖', required: false, wolf: true },
  // Also kept apart from the pack; checks one player's exact role each night.
  { id: 'GARGOYLE', emoji: '🗿', required: false, wolf: true },
  // In the pack; charms a player each night from night 2.
  { id: 'WOLF_BEAUTY', emoji: '🌹', required: false, wolf: true },
  { id: 'SEER', emoji: '🔮', required: false },
  { id: 'MEDIUM', emoji: '👁️', required: false },
  { id: 'WITCH', emoji: '🧙‍♀️', required: false },
  { id: 'HUNTER', emoji: '🏹', required: false },
  { id: 'GUARD', emoji: '🛡️', required: false },
  { id: 'IDIOT', emoji: '🃏', required: false },
  // Appended last: fitRolesToBoard turns gods on from the front, so default boards stay unchanged.
  { id: 'KNIGHT', emoji: '⚔️', required: false },
  { id: 'GRAVEKEEPER', emoji: '⚰️', required: false },
] as const

// Roles that never share a room: while one is on, the other is blocked (the backend rejects the same pairs).
// The seer and the medium fill the same night slot.
// The mechanical wolf's learn table covers only its own board (机械狼通灵师), so no rule says what it gains from 騎士 or 守墓人.
// 騎士 (预女骑守) and 守墓人 (预女猎墓) each give the good camp confirmed information; no standard board has both.
// 機械狼 and 混血兒: no rule says what a mechanical wolf learns from a role with no camp of its own.
// 機械狼 and 石像鬼 are both lone wolves; no rule says what a mechanical wolf learns from a gargoyle.
export const BLOCKED_WITH: Record<string, string[]> = {
  SEER: ['MEDIUM'],
  MEDIUM: ['SEER'],
  MECHANICAL_WOLF: ['KNIGHT', 'GRAVEKEEPER', 'GARGOYLE', 'MIXED_BLOOD'],
  MIXED_BLOOD: ['MECHANICAL_WOLF'],
  GARGOYLE: ['MECHANICAL_WOLF'],
  KNIGHT: ['MECHANICAL_WOLF', 'GRAVEKEEPER'],
  GRAVEKEEPER: ['MECHANICAL_WOLF', 'KNIGHT'],
}
/** Every role that can never be on a board with [id]. */
export function excludedRoles(id: string): string[] {
  return BLOCKED_WITH[id] ?? []
}

export function roleDefinition(id: string): RoleDefinition | undefined {
  return ROLE_DEFINITIONS.find((r) => r.id === id)
}

export function isWolfRole(id: string | null | undefined): boolean {
  return !!id && roleDefinition(id)?.wolf === true
}

/** Villager camp: the plain villager and the non-god villager roles (混血兒). */
export function isVillagerSideRole(id: string | null | undefined): boolean {
  return id === 'VILLAGER' || (!!id && roleDefinition(id)?.villager === true)
}

/** Wolf camp excluding the mechanical wolf and the gargoyle, which are not part of the wolf pack (mirrors backend). */
export function isPackWolfRole(id: string | null | undefined): boolean {
  return isWolfRole(id) && id !== 'MECHANICAL_WOLF' && id !== 'GARGOYLE'
}

/** Localised role name for the active language (e.g. 狼人 / Werewolf). */
export function roleName(id: string | null | undefined): string {
  return id && roleDefinition(id) ? t(`role.${id}`) : (id ?? '')
}

/**
 * Small secondary tag shown under/next to the role name on role cards: the
 * English name in Chinese mode (the cards' original bilingual look), nothing in
 * English mode where it would just repeat the name.
 */
export function roleTag(id: string | null | undefined): string {
  return id && getLocale() === 'zh' ? t(`role.${id}`, {}, { locale: 'en' }).toUpperCase() : ''
}

/** One-paragraph ability blurb; `short` selects the compact wording where one exists. */
export function roleDescription(id: string | null | undefined, short = false): string {
  if (!id || !roleDefinition(id)) return ''
  const shortKey = `role.descShort.${id}`
  return short && i18n.global.te(shortKey) ? t(shortKey) : t(`role.desc.${id}`)
}
