/**
 * Narration on each board, nights 1 and 2 (release review suite).
 *
 * For each board: host + bots, no sheriff. Every night role acts through act.sh as soon
 * as the backend reaches its sub-phase (a dead role is never driven). N1 the wolves kill
 * `n1Victim`; D1 the table votes out `d1Out`, so N2 has dead roles. We record:
 *   - backend: [broadcastNightInit] + [broadcastAudio] per night (order, once each)
 *   - host page: every `Starting playback` / `Finished playback` in order, with time
 *   - a non-host page: must play nothing
 * and compare both with the expected order from the role handlers' @Order.
 *
 * Run one board: scripts/e2e-lane.sh 5 --config=playwright.review.config.ts narration-boards -g "board=gargoyle"
 * With production night timings: add --prod-timings (the order must hold at both speeds).
 * A JSON report per game (backend order, host playback timeline) goes to E2E_STATE_DIR.
 */
import { expect, type Page, test } from '@playwright/test'
import * as fs from 'fs'
import { type GameContext, setupGame } from '../real/helpers/multi-browser'
import { type BotInfo, readStateFile, type RoleName } from '../real/helpers/shell-runner'
import { apiViaShell } from '../real/helpers/api-via-shell'
import { completeDay } from '../real/helpers/flow-drivers'
import { fetchGameState, waitForCondition, waitForPhaseIn } from '../real/helpers/state-polling'
import { hostStartsNight } from '../real/helpers/night-driver'
import { readBackendLogLineCount, readBackendLogSince } from '../real/helpers/backend-log'
import { extractPerNightRoleAudio, type NightBoard, nightRoleOrder } from '../real/helpers/audio-manifest'
import { cleanupRoomData } from '../real/helpers/test-support'
import { STATE_DIR } from '../real/helpers/e2e-env'

interface Board {
  name: string
  roles: RoleName[]
  players: number
  board: NightBoard
  n1Victim: RoleName
  d1Out: RoleName
  /** Guard targets by role (night 1, night 2); default: plain villagers. */
  guard?: [RoleName, RoleName]
}

const BOARDS: Board[] = [
  // std: the only board here with a dead witch on N2.
  { name: 'std', roles: ['WEREWOLF', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'], players: 9, board: {}, n1Victim: 'WITCH', d1Out: 'WEREWOLF' },
  { name: 'gargoyle', roles: ['WEREWOLF', 'GARGOYLE', 'GRAVEKEEPER', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'], players: 12, board: { gargoyle: true, gravekeeper: true }, n1Victim: 'GRAVEKEEPER', d1Out: 'GARGOYLE' },
  { name: 'beauty', roles: ['WEREWOLF', 'WOLF_BEAUTY', 'MIXED_BLOOD', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'], players: 12, board: { wolfBeauty: true, mixedBlood: true }, n1Victim: 'SEER', d1Out: 'WOLF_BEAUTY' },
  { name: 'mech', roles: ['WEREWOLF', 'MECHANICAL_WOLF', 'MEDIUM', 'WITCH', 'GUARD', 'VILLAGER'], players: 12, board: { mechanicalWolf: true, medium: true }, n1Victim: 'MEDIUM', d1Out: 'MECHANICAL_WOLF' },
  { name: 'kings', roles: ['WEREWOLF', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'KNIGHT', 'SEER', 'WITCH', 'GUARD', 'VILLAGER'], players: 12, board: {}, n1Victim: 'GUARD', d1Out: 'WHITE_WOLF_KING' },
]

const WOLF_SIDE: RoleName[] = ['WEREWOLF', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'WOLF_BEAUTY', 'MECHANICAL_WOLF', 'GARGOYLE']
// Who may give the WEREWOLF_PICK kill (pack wolves; lone wolves kill in their own turn).
const PACK: RoleName[] = ['WEREWOLF', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'WOLF_BEAUTY']

interface PlayEvt { t: number; kind: 'S' | 'F' | 'X'; file: string }

function capturePlayback(page: Page, out: PlayEvt[], all: string[]) {
  page.on('console', (msg) => {
    const text = msg.text()
    if (text.includes('[AudioService]') || text.includes('[useAudioService]') || text.includes('[stomp] received AudioSequence')) {
      all.push(`${Date.now()} ${text}`)
    }
    const s = text.match(/Starting playback: ([^\s]+\.mp3)/)
    if (s) out.push({ t: Date.now(), kind: 'S', file: s[1] })
    const f = text.match(/Finished playback: ([^\s]+\.mp3)/)
    if (f) out.push({ t: Date.now(), kind: 'F', file: f[1] })
    const x = text.match(/Failed to play ([^\s]+\.mp3)/)
    if (x) out.push({ t: Date.now(), kind: 'X', file: x[1] })
  })
}

/**
 * Records on the page, per night sub-phase ("day:sub"), the most visible `prefix*` elements.
 * A MutationObserver sees every render, so a dead role's short sub-phase is never missed.
 */
async function watchPanels(page: Page, prefix: string): Promise<void> {
  await page.evaluate((prefix) => {
    const seen: Record<string, number> = {}
    ;(window as unknown as { __panelSeen: Record<string, number> }).__panelSeen = seen
    const check = () => {
      const wrap = document.querySelector('[data-testid="game-wrap"]')
      if (wrap?.getAttribute('data-phase') !== 'NIGHT') return
      const key = `${wrap.getAttribute('data-day-number')}:${wrap.getAttribute('data-phase-sub')}`
      const n = Array.from(document.querySelectorAll<HTMLElement>(`[data-testid^="${prefix}"]`)).filter(
        (e) => !e.dataset.testid!.includes('history') && e.checkVisibility({ checkVisibilityCSS: true }),
      ).length
      seen[key] = Math.max(seen[key] ?? 0, n)
    }
    new MutationObserver(check).observe(document.body, { subtree: true, childList: true, attributes: true })
    check()
  }, prefix)
}

// A role's night sub-phases (where its own panel would show) and its testid prefix.
// Both steps of a two-step role: the page re-fetches 100 ms after each change, so a
// PICK that the bot ends at once may never render; the RESULT stays until the next role.
const PANEL: [RoleName, string, string[]][] = [
  ['WITCH', 'witch-', ['WITCH_ACT']],
  ['SEER', 'seer-', ['SEER_PICK', 'SEER_RESULT']],
  ['GUARD', 'guard-', ['GUARD_PICK']],
  ['GRAVEKEEPER', 'gravekeeper-', ['GRAVEKEEPER_RESULT']],
  ['MEDIUM', 'medium-', ['MEDIUM_PICK', 'MEDIUM_RESULT']],
  ['GARGOYLE', 'gargoyle-', ['GARGOYLE_PICK', 'GARGOYLE_RESULT']],
  ['MECHANICAL_WOLF', 'mech-', ['MECH_WOLF_PICK', 'MECH_WOLF_RESULT']],
  ['WOLF_BEAUTY', 'wolf-beauty-', ['WOLF_BEAUTY_PICK']],
]

for (const b of BOARDS) {
  test(`narration board=${b.name}`, async ({ browser }, testInfo) => {
    test.setTimeout(600_000)
    const hostPlays: PlayEvt[] = []
    const hostLog: string[] = []
    const otherPlays: PlayEvt[] = []
    const otherLog: string[] = []
    let ctx: GameContext | undefined
    try {
      ctx = await setupGame(browser, {
        totalPlayers: b.players,
        hasSheriff: false,
        roles: b.roles,
        browserRoles: ['VILLAGER', b.n1Victim, b.d1Out],
        onPage: (label, p) => {
          if (label === 'HOST') capturePlayback(p, hostPlays, hostLog)
          else capturePlayback(p, otherPlays, otherLog)
        },
      })
      const g = ctx
      const logStart = readBackendLogLineCount()
      const holders = (r: RoleName): BotInfo[] => g.roleMap[r] ?? []
      const roleOf = new Map<number, RoleName>()
      for (const [r, list] of Object.entries(g.roleMap)) for (const bt of list ?? []) roleOf.set(bt.seat, r as RoleName)
      console.warn(`[narration] board=${b.name} game=${g.gameId} host=${g.hostRole} roles=${JSON.stringify([...roleOf.entries()].sort((a, c) => a[0] - c[0]))}`)

      const aliveSeats = async (): Promise<Set<number>> => {
        const s = await fetchGameState(g.hostPage, g.gameId)
        return new Set((s?.players ?? []).filter((p) => p.isAlive !== false).map((p) => p.seatIndex as number))
      }
      const seatUid = new Map<number, string>()
      for (const list of Object.values(g.roleMap)) for (const bt of list ?? []) seatUid.set(bt.seat, bt.userId)
      const hostToken = readStateFile(g.roomCode).hostToken
      // Direct POST /api/game/action with the actor's own token: one call, its answer logged here.
      const actBy = async (action: string, who: BotInfo, opts: { target?: number; payload?: string } = {}): Promise<boolean> => {
        const targetUserId = opts.target === undefined ? undefined : seatUid.get(opts.target)
        const res = apiViaShell(who.nick === 'Host' ? hostToken : who.token, '/game/action', {
          gameId: Number(g.gameId),
          actionType: action,
          targetUserId,
          payload: opts.payload ? JSON.parse(opts.payload) : undefined,
        })
        let body: any = {}
        try {
          body = res.json()
        } catch {
          // not JSON: logged as rejected below
        }
        if (!body.success) console.warn(`[narration] ${action} by seat ${who.seat} rejected: ${JSON.stringify(body)}`)
        return !!body.success
      }

      const firstSeat = (rs: RoleName[], alive: Set<number>, not: number[] = []) =>
        [...roleOf.entries()].find(([s, r]) => rs.includes(r) && alive.has(s) && !not.includes(s))?.[0]
      const goodSeat = (alive: Set<number>) =>
        firstSeat(['VILLAGER'], alive) ?? [...alive].find((s) => !WOLF_SIDE.includes(roleOf.get(s) as RoleName))

      // Pages of panel roles, the host's too when it holds one (its NightPhase is a player's):
      // watched from before night 1.
      const watched = PANEL.flatMap(([role, prefix, subs]) => {
        const page = g.pages.get(role)
        return page ? [{ role, prefix, subs, page }] : []
      })
      for (const w of watched) await watchPanels(w.page, w.prefix)
      const killed: number[] = []
      async function driveNight(night: number, killRole: RoleName | null, guardSeat: number | undefined): Promise<void> {
        const done = new Set<string>()
        const deadline = Date.now() + 120_000
        while (Date.now() < deadline) {
          const s = await fetchGameState(g.hostPage, g.gameId)
          if (!s || s.phase !== 'NIGHT') return
          const sub = s.nightPhase?.subPhase ?? ''
          if (!sub || sub === 'WAITING' || done.has(sub)) {
            await waitForCondition(async () => {
              const n = await fetchGameState(g.hostPage, g.gameId)
              return !n || n.phase !== 'NIGHT' || (n.nightPhase?.subPhase ?? '') !== sub
            }, `leave ${sub}`, 90_000)
            continue
          }
          done.add(sub)
          const alive = await aliveSeats()
          const live = (r: RoleName) => holders(r).find((h) => alive.has(h.seat))
          const anyOther = (self: number) => [...alive].find((x) => x !== self && !WOLF_SIDE.includes(roleOf.get(x) as RoleName))
          let ok = true
          switch (sub) {
            case 'MIXED_BLOOD_PICK': { const a = live('MIXED_BLOOD'); if (a) ok = await actBy('MIXED_BLOOD_PICK', a, { target: anyOther(a.seat) }); break }
            case 'GARGOYLE_PICK': { const a = live('GARGOYLE'); if (a) ok = (await actBy('GARGOYLE_SKIP', a)) || await actBy('GARGOYLE_CHECK', a, { target: anyOther(a.seat) }); break }
            case 'GARGOYLE_RESULT': { const a = live('GARGOYLE'); if (a) ok = await actBy('GARGOYLE_CONFIRM', a); break }
            case 'WEREWOLF_PICK': {
              const killer = PACK.flatMap((r) => holders(r)).find((h) => alive.has(h.seat))
              const target = (killRole ? firstSeat([killRole], alive) : undefined) ?? goodSeat(alive)
              if (killer) ok = await actBy('WOLF_KILL', killer, { target })
              if (target !== undefined) killed.push(target)
              break
            }
            case 'WOLF_BEAUTY_PICK': { const a = live('WOLF_BEAUTY'); if (a) ok = await actBy('WOLF_BEAUTY_SKIP', a); break }
            case 'MECH_WOLF_PICK': { const a = live('MECHANICAL_WOLF'); if (a) ok = (await actBy('MECH_SKIP', a)) || await actBy('MECH_LEARN', a, { target: anyOther(a.seat) }); break }
            case 'MECH_WOLF_RESULT': { const a = live('MECHANICAL_WOLF'); if (a) ok = await actBy('MECH_CONFIRM', a); break }
            case 'SEER_PICK': { const a = live('SEER'); if (a) ok = await actBy('SEER_CHECK', a, { target: [...alive].find((x) => x !== a.seat) }); break }
            case 'SEER_RESULT': { const a = live('SEER'); if (a) ok = await actBy('SEER_CONFIRM', a); break }
            case 'MEDIUM_PICK': { const a = live('MEDIUM'); if (a) ok = await actBy('MEDIUM_CHECK', a, { target: [...alive].find((x) => x !== a.seat) }); break }
            case 'MEDIUM_RESULT': { const a = live('MEDIUM'); if (a) ok = await actBy('MEDIUM_CONFIRM', a); break }
            case 'GRAVEKEEPER_RESULT': { const a = live('GRAVEKEEPER'); if (a) ok = await actBy('GRAVEKEEPER_CONFIRM', a); break }
            case 'WITCH_ACT': { const a = live('WITCH'); if (a) ok = await actBy('WITCH_ACT', a, { payload: '{"useAntidote":false}' }); break }
            case 'GUARD_PICK': { const a = live('GUARD'); if (a) ok = await actBy('GUARD_PROTECT', a, { target: guardSeat }); break }
            default: console.warn(`[narration] unhandled sub-phase ${sub}`)
          }
          console.warn(`[narration] N${night} ${sub} acted ok=${ok}`)
        }
        throw new Error(`[narration] night ${night} did not end in 120s`)
      }

      // Guard protects a plain villager on N1 and another on N2 (never the victim).
      const villagers = holders('VILLAGER').map((v) => v.seat)
      await hostStartsNight(g)
      const g1 = b.guard ? holders(b.guard[0])[0]?.seat : villagers[0]
      const g2 = b.guard ? holders(b.guard[1])[0]?.seat : villagers[1]
      await driveNight(1, b.n1Victim, g1)
      await waitForPhaseIn(g.hostPage, g.gameId, ['DAY_DISCUSSION', 'GAME_OVER'], 60_000)
      const aliveNow = await aliveSeats()
      const outSeat = holders(b.d1Out).find((h) => aliveNow.has(h.seat) && !killed.includes(h.seat))?.seat
      const afterDay = await completeDay(g, testInfo, { targetSeat: outSeat ?? -1, label: 'd1' })
      console.warn(`[narration] D1 voted seat ${outSeat} (${b.d1Out}); completeDay=${afterDay}`)
      let n2 = false
      const st = await fetchGameState(g.hostPage, g.gameId)
      if (st?.phase === 'NIGHT') {
        n2 = true
        await driveNight(2, null, g2)
        await waitForPhaseIn(g.hostPage, g.gameId, ['DAY_DISCUSSION', 'GAME_OVER'], 60_000)
      }
      // Let the host's queue drain.
      await waitForCondition(async () => g.hostPage.evaluate(() => {
        const svc = (window as unknown as { __audioService?: { audioQueue: unknown[]; isPlayingQueue: boolean } }).__audioService
        return !!svc && svc.audioQueue.length === 0 && !svc.isPlayingQueue
      }), 'host audio queue drained', 90_000)

      const lines = readBackendLogSince(logStart)
      const gid = g.gameId
      const nights = extractPerNightRoleAudio(lines, gid)
      const inits = lines.filter((l) => l.includes('[broadcastNightInit]') && l.includes(`game=${gid} `))
      const deadLines = lines.filter((l) => new RegExp(`\\[nightRoleLoop\\] game=${gid}: role=\\w+ alive=`).test(l)).map((l) => l.replace(/^.*\[nightRoleLoop\] /, ''))
      const broadcastTs = lines.filter((l) => l.includes('[broadcastAudio]') && l.includes(`game=${gid} `)).map((l) => `${l.slice(11, 23)} ${l.match(/file=(\S+)/)?.[1]}`)
      const played = hostPlays.filter((e) => e.kind === 'S').map((e) => e.file)
      // Per night (day number from [broadcastNightInit]): role → alive, from [nightRoleLoop].
      // Starts at 1: night 1's init line can be the one line readBackendLogSince(logStart) drops
      // (readBackendLogLineCount counts the empty string after the last newline).
      const roleAlive = new Map<number, Map<string, boolean>>()
      let day = 1
      for (const l of lines) {
        const init = l.match(new RegExp(`\\[broadcastNightInit\\] game=${gid} day=(\\d+)`))
        if (init) day = Number(init[1])
        const m = l.match(new RegExp(`\\[nightRoleLoop\\] game=${gid}: role=(\\w+) alive=(\\w+)`))
        if (m) (roleAlive.get(day) ?? roleAlive.set(day, new Map()).get(day)!).set(m[1]!, m[2] === 'true')
      }
      // Every turn a watched role had: its page showed one of its sub-phases; panel shown if alive, hidden if dead.
      const deadPanels: string[] = []
      const panelFails: string[] = []
      for (const w of watched) {
        const seen = await w.page.evaluate(() => (window as unknown as { __panelSeen?: Record<string, number> }).__panelSeen)
        if (!seen) { panelFails.push(`${w.role} page lost its recorder (reloaded?)`); continue }
        for (const [n, roles] of roleAlive) {
          const alive = roles.get(w.role)
          if (alive === undefined) continue // no turn for this role this night
          const shown = w.subs.filter((sub) => `${n}:${sub}` in seen)
          const counts = shown.map((sub) => `${sub}=${seen[`${n}:${sub}`]}`)
          deadPanels.push(`N${n} ${w.role} ${alive ? 'ALIVE' : 'dead'} ${w.prefix}* visible: ${counts.join(' ') || 'page never showed ' + w.subs.join('/')}`)
          // Alive: every sub-phase the page rendered shows the panel. Dead: none does.
          if (!shown.length) panelFails.push(`N${n} ${w.role}: page never showed ${w.subs.join(' or ')}`)
          for (const sub of shown) {
            const vis = seen[`${n}:${sub}`]!
            if (alive && vis === 0) panelFails.push(`N${n} ${w.role} alive: no ${w.prefix}* panel in ${sub}`)
            if (!alive && vis > 0) panelFails.push(`N${n} ${w.role} dead: ${vis} ${w.prefix}* elements in ${sub}`)
          }
        }
      }
      const exp: string[] = []
      for (let n = 1; n <= (n2 ? 2 : 1); n++) {
        exp.push('goes_dark_close_eyes.mp3', 'wolf_howl.mp3', ...nightRoleOrder(b.board, n))
        const endPhase = n === 1 ? 'DAY' : (await fetchGameState(g.hostPage, gid))?.phase
        if (endPhase !== 'GAME_OVER') exp.push('rooster_crowing.mp3', 'day_time.mp3')
      }
      // Overlap: every Start after the first must follow the previous file's Finish.
      const overlaps: string[] = []
      let playing: string | null = null
      for (const e of hostPlays) {
        if (e.kind === 'S') { if (playing) overlaps.push(`${e.file} started while ${playing} playing`); playing = e.file }
        else if (e.kind === 'F' || e.kind === 'X') playing = null
      }
      const report = {
        board: b.name, gameId: gid, hostRole: g.hostRole, n2,
        backendNights: nights.map((n) => n.join(' → ')),
        expectedNights: [1, 2].map((n) => nightRoleOrder(b.board, n).join(' → ')),
        nightInits: inits.map((l) => l.replace(/^.*\[broadcastNightInit\] /, '')),
        aliveLines: deadLines,
        broadcastTs,
        hostPlayed: played,
        expectedPlayed: exp,
        hostPlayTimeline: hostPlays.map((e) => `${e.t} ${e.kind} ${e.file}`),
        overlaps,
        failedPlays: hostPlays.filter((e) => e.kind === 'X').map((e) => e.file),
        deadPanels,
        nonHostPlays: otherPlays.filter((e) => e.kind === 'S').map((e) => e.file),
      }
      fs.writeFileSync(`${STATE_DIR}/narr-${b.name}-${gid}.json`, JSON.stringify(report, null, 2))
      fs.writeFileSync(`${STATE_DIR}/narr-${b.name}-${gid}-hostconsole.log`, hostLog.join('\n'))
      console.warn(`[narration] report ${STATE_DIR}/narr-${b.name}-${gid}.json`)
      expect.soft(report.backendNights[0], 'N1 backend order').toBe(report.expectedNights[0])
      if (n2) expect.soft(report.backendNights[1], 'N2 backend order').toBe(report.expectedNights[1])
      expect.soft(played, 'host played sequence').toEqual(exp)
      expect.soft(overlaps, 'no overlap').toEqual([])
      expect.soft(n2, 'night 2 ran: its dead-role checks are the point of this board').toBe(true)
      expect.soft(deadPanels.some((d) => d.includes(' dead ')), 'at least one dead role was checked').toBe(true)
      expect.soft(panelFails, 'role panels: shown when alive, hidden when dead').toEqual([])
      expect.soft(report.nonHostPlays, 'non-host silent').toEqual([])
    } finally {
      if (ctx) {
        await cleanupRoomData(ctx.hostPage, ctx.roomCode).catch(() => {})
        await ctx.cleanup()
      }
    }
  })
}
