/**
 * Role-leak scan: what a player's browser actually receives from the server.
 *
 * Records every STOMP frame and every /api/game/* JSON response on one page,
 * then finds any object that pairs another player's id with a role. The UI
 * may hide a role, but if the payload carries it, devtools shows it.
 */
import type { Page } from '@playwright/test'
import { fetchGameState } from './state-polling'

const PLAYER_ROLES = new Set([
  'WEREWOLF',
  'VILLAGER',
  'SEER',
  'WITCH',
  'HUNTER',
  'GUARD',
  'IDIOT',
  'WHITE_WOLF_KING',
  'BLACK_WOLF_KING',
  'MECHANICAL_WOLF',
  'MEDIUM',
  'KNIGHT',
  'GRAVEKEEPER',
  'GARGOYLE',
  'WOLF_BEAUTY',
  'MIXED_BLOOD',
])
// The owner's own night results legitimately pair another player's id with a role;
// on any other viewer's page they are a leak. Ownership is by role: one MEDIUM and one
// MECHANICAL_WOLF and one GARGOYLE per board.
const OWN_RESULT_OWNER = new Map([
  ['mediumResult', 'MEDIUM'],
  ['mechWolf', 'MECHANICAL_WOLF'],
  ['gargoyle', 'GARGOYLE'],
])
const ID_KEY = /(user|player)Id$/i
const ROLE_KEY = /role$/i

export interface PayloadLog {
  bodies: { src: string; body: string }[]
}

/** Attach before the page opens its STOMP socket (i.e. before goto). */
export function recordPayloads(page: Page): PayloadLog {
  const log: PayloadLog = { bodies: [] }
  page.on('websocket', (ws) =>
    ws.on('framereceived', (f) => {
      // SockJS wraps STOMP frames in a JSON array: a["MESSAGE\n…\n\n{body}\u0000"]
      if (typeof f.payload !== 'string' || !f.payload.startsWith('a[')) return
      for (const frame of JSON.parse(f.payload.slice(1)) as string[]) {
        const at = frame.indexOf('\n\n') // STOMP: headers, blank line, body
        if (frame.startsWith('MESSAGE') && at >= 0) {
          log.bodies.push({ src: 'stomp', body: frame.slice(at + 2).replace(/\0$/, '') })
        }
      }
    }),
  )
  page.on('response', async (r) => {
    if (!/\/api\/game\//.test(r.url())) return
    try {
      log.bodies.push({ src: new URL(r.url()).pathname, body: await r.text() })
    } catch {
      // body gone (navigation) — nothing to scan
    }
  })
  return log
}

export interface RoleLeak {
  src: string
  id: string
  role: string
  key: string
}

/**
 * Objects (also JSON nested in string fields) pairing a non-[me] id with a role, in bodies [from, to).
 * [myRole] is the viewer's role: only its own night result is exempt.
 */
export function findRoleLeaks(
  log: PayloadLog,
  me: string,
  myRole: string,
  from = 0,
  to?: number,
): RoleLeak[] {
  const leaks: RoleLeak[] = []
  const walk = (src: string, v: unknown): void => {
    if (typeof v === 'string') {
      if (v.startsWith('{') || v.startsWith('[')) {
        try {
          walk(src, JSON.parse(v))
        } catch {
          // not JSON
        }
      }
      return
    }
    if (Array.isArray(v)) return v.forEach((x) => walk(src, x))
    if (!v || typeof v !== 'object') return
    const o = v as Record<string, unknown>
    // The medium's private MediumResult push carries the same own result as `mediumResult`.
    if (o.type === 'MediumResult' && myRole === 'MEDIUM') return
    if (o.type === 'GargoyleResult' && myRole === 'GARGOYLE') return
    const ids = Object.entries(o).filter(
      ([k, x]) => ID_KEY.test(k) && typeof x === 'string' && x !== me,
    )
    for (const [key, role] of Object.entries(o)) {
      if (
        key === 'myRole' ||
        !ROLE_KEY.test(key) ||
        typeof role !== 'string' ||
        !PLAYER_ROLES.has(role)
      )
        continue
      for (const [, id] of ids) leaks.push({ src, id: id as string, role, key })
    }
    Object.entries(o).forEach(
      ([k, x]) => (OWN_RESULT_OWNER.has(k) && OWN_RESULT_OWNER.get(k) === myRole) || walk(src, x),
    )
  }
  for (const { src, body } of log.bodies.slice(from, to)) {
    try {
      walk(src, JSON.parse(body))
    } catch {
      // non-JSON body
    }
  }
  return leaks
}

/**
 * Spec anti-goal "A leak of the pick": before GAME_OVER only the 混血兒's own page may see whom it
 * picked. Throws when another [page]'s own game state has a `mixedBlood` value or a player entry
 * with a `mentorSeatIndex` key. (Throws instead of `expect`: this file is also unit-tested by vitest.)
 */
export async function assertNoMentorLeak(
  page: Page,
  gameId: string,
  mixedBloodUserId: string,
): Promise<void> {
  const me = await page.evaluate(() => localStorage.getItem('userId'))
  if (me === mixedBloodUserId) return
  const state = await fetchGameState(page, gameId)
  const problems = [
    !state && 'game state unreadable',
    state?.phase === 'GAME_OVER' && 'checked at GAME_OVER (the pick is public then)',
    state?.mixedBlood != null && `mixedBlood=${JSON.stringify(state.mixedBlood)}`,
    ...(state?.players ?? [])
      .filter((p) => 'mentorSeatIndex' in p)
      .map((p) => `seat ${p.seatIndex} has mentorSeatIndex`),
  ].filter(Boolean)
  if (problems.length) throw new Error(`mentor leak on ${me}'s page: ${problems.join('; ')}`)
}
