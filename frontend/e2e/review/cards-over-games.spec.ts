/**
 * First-night cards: a card that was not needed comes back and works in the next game (S4),
 * no protection on night 2 (S7), several holders in one game (S8).
 */
import { expect, test, type Page } from '@playwright/test'
import {
  api,
  botBuysAndReadies,
  cardGame,
  cardLeaks,
  driveMinimalNight1ViaDom,
  endByDeclareOut,
  inventory,
  type CardGame,
  myPerks,
  narrationViolations,
  openAsBot,
  resultCards,
  revealAndRead,
  audioFramesPerPage,
} from './helpers/cards'
import { completeDay, completeNight } from '../real/helpers/flow-drivers'
import { cleanupRoomData } from '../real/helpers/test-support'
import { captureSnapshot } from '../real/helpers/composite-screenshot'
import { readStateFile } from '../real/helpers/shell-runner'
import { readBackendLogSince } from '../real/helpers/backend-log'
import { waitForPhase } from '../real/helpers/state-polling'

async function ctxDone(g: CardGame, testInfo: import('@playwright/test').TestInfo) {
  await g.ctx.assertNoBackendErrors(testInfo)
}

async function done(g?: CardGame, extra: Page[] = []) {
  if (!g) return
  await cleanupRoomData(g.ctx.hostPage, g.ctx.roomCode).catch(() => {})
  await g.ctx.cleanup()
  for (const p of [...g.pages.values(), ...extra]) await p.context().close().catch(() => {})
}

test.describe('first-night cards over games', () => {
  test.setTimeout(420_000)

  test('S4+S7 免死 not attacked on N1, knifed on N2 → dies, comes back; next room: chosen and used', async ({ browser }, testInfo) => {
    let g: CardGame | undefined
    let ownedAfterBuy = 0
    try {
      g = await cardGame(browser, {
        cards: ['NIGHT1_IMMUNITY'],
        choice: { night: 'NIGHT1_IMMUNITY', check: false },
        hostRole: 'VILLAGER',
        beforeStartExtra: async (hp) => {
          ownedAfterBuy = (await inventory(hp)).owned.NIGHT1_IMMUNITY ?? 0
        },
      })
      const villagers = g.role('VILLAGER').filter((b) => b.nick !== 'Host')
      const guard = g.role('GUARD')[0]!
      const seer = g.role('SEER')[0]!
      const n1Victim = villagers[villagers.length - 1]!
      await driveMinimalNight1ViaDom(g.ctx, {
        wolfTargetSeat: n1Victim.seat,
        guardTargetSeat: guard.seat,
        seerCheckSeat: villagers[0]!.seat,
        witch: { mode: 'pass' },
      })
      const n1 = await revealAndRead(g)
      console.warn(`[cards] S4 N1 reveal ${JSON.stringify(n1)}`)
      expect.soft(n1.HOST).toEqual([n1Victim.seat])

      // Day 1: everyone abstains → night 2.
      const phase = await completeDay(g.ctx, testInfo, { targetSeat: null, label: 's7-day1' })
      console.warn(`[cards] S7 after day 1: ${phase}`)
      expect(await waitForPhase(g.ctx.hostPage, g.ctx.gameId, 'NIGHT', 30_000)).toBe(true)
      await completeNight(g.ctx, {
        wolfKillSeat: g.hostSeat,
        witch: { mode: 'pass' },
        guard: { mode: 'protect', targetSeat: seer.seat },
        seerCheckSeat: villagers[0]!.seat,
      })
      const n2 = await revealAndRead(g)
      console.warn(`[cards] S7 N2 reveal ${JSON.stringify(n2)}`)
      expect.soft(n2.HOST, 'holder knifed on night 2 dies').toEqual([g.hostSeat])
      expect.soft(narrationViolations(g, 2), 'narration for 2 nights').toEqual([])
      const frames = audioFramesPerPage(g)
      const obs = frames.OBSERVER ?? []
      expect.soft((frames.HOST ?? []).slice(-obs.length), 'same frames').toEqual(obs)
      expect.soft(cardLeaks(g)).toEqual([])

      await endByDeclareOut(g)
      const rows = await resultCards(g.ctx.hostPage, g.ctx.gameId)
      console.warn(`[cards] S4 result rows ${JSON.stringify(rows)}`)
      expect.soft(rows).toEqual(['首夜免死：沒有用上，下一局還能用'])
      const st = await myPerks(g.ctx.hostPage, g.ctx.gameId)
      expect.soft(st.map((r) => r.status)).toEqual(['RETURNED'])
      const owned = (await inventory(g.ctx.hostPage)).owned.NIGHT1_IMMUNITY ?? 0
      expect.soft(owned, 'card is back in the backpack').toBe(ownedAfterBuy)
      // Account page shows it.
      await g.ctx.hostPage.goto('/account')
      await expect(g.ctx.hostPage.getByTestId('my-card-NIGHT1_IMMUNITY')).toContainText(`×${owned}`)
      await captureSnapshot(new Map([['HOST', g.ctx.hostPage]]), testInfo, 's4-account')
    } finally {
      await done(g)
    }

    // Game B in a new room: the kept card is on the panel and chosen without buying.
    let g2: CardGame | undefined
    try {
      let panelCount = ''
      g2 = await cardGame(browser, {
        cards: [],
                choice: { night: 'NIGHT1_IMMUNITY', check: false },
        hostRole: 'VILLAGER',
        beforeStartExtra: async (hp) => {
          panelCount = (await hp.getByTestId('perk-count-NIGHT1_IMMUNITY').textContent()) ?? ''
        },
      })
      console.warn(`[cards] S4 game B panel count ${panelCount}`)
      expect.soft(panelCount).toBe(`×${ownedAfterBuy}`)
      const rowsAtStart = await myPerks(g2.ctx.hostPage, g2.ctx.gameId)
      expect.soft(rowsAtStart.map((r) => `${r.perkCode}:${r.status}:${r.pricePaid}`)).toEqual(['NIGHT1_IMMUNITY:ACTIVE:0'])
      const guard = g2.role('GUARD')[0]!
      const villagers = g2.role('VILLAGER').filter((b) => b.nick !== 'Host')
      await driveMinimalNight1ViaDom(g2.ctx, {
        wolfTargetSeat: g2.hostSeat,
        guardTargetSeat: guard.seat,
        seerCheckSeat: villagers[0]!.seat,
        witch: { mode: 'pass' },
      })
      const n1 = await revealAndRead(g2)
      expect.soft(n1.HOST, 'saved by the kept card').toBe('peaceful')
      await endByDeclareOut(g2)
      const rows = await resultCards(g2.ctx.hostPage, g2.ctx.gameId)
      expect.soft(rows).toEqual(['首夜免死：救了你，已用掉'])
      expect.soft((await inventory(g2.ctx.hostPage)).owned.NIGHT1_IMMUNITY ?? 0).toBe(ownedAfterBuy - 1)
    } finally {
      await done(g2)
    }
  })

  test('S8 several holders: host 免死, a bot 免死 (draw), a bot 免毒+免查', async ({ browser }, testInfo) => {
    let g: CardGame | undefined
    const botPages: Page[] = []
    const holders: Record<string, { userId: string; page: Page }> = {}
    try {
      g = await cardGame(browser, {
        cards: ['NIGHT1_IMMUNITY'],
        choice: { night: 'NIGHT1_IMMUNITY', check: false },
        hostRole: 'VILLAGER',
        beforeStartExtra: async (hp, code) => {
          const roomId = hp.url().match(/\/room\/(\d+)/)![1]
          const bots = readStateFile(code).bots
          const [a, b] = [bots[0]!, bots[1]!]
          const pa = await openAsBot(browser, a, code, `/room/${roomId}`)
          const pb = await openAsBot(browser, b, code, `/room/${roomId}`)
          botPages.push(pa, pb)
          await botBuysAndReadies(pa, ['NIGHT1_IMMUNITY'], { night: 'NIGHT1_IMMUNITY', check: false })
          await botBuysAndReadies(pb, ['NIGHT1_POISON_IMMUNITY', 'NIGHT1_CHECK_IMMUNITY'], { night: 'NIGHT1_POISON_IMMUNITY', check: true })
          holders.A = { userId: a.userId, page: pa }
          holders.B = { userId: b.userId, page: pb }
          // What another player sees of the room while cards are chosen.
          const roomAsOther = await api(hp, `/room/${roomId}`)
          const hit = JSON.stringify(roomAsOther.body).replace(/perksAllowed/g, '').match(/perk|NIGHT1_|免/i)
          console.warn(`[cards] S8 room as host before start: perk mention=${hit?.[0] ?? 'none'}`)
          expect.soft(hit, 'room payload names no card').toBeNull()
        },
      })
      const lines = readBackendLogSince(g.logStart).filter((l) => l.includes(`game=${g!.ctx.gameId} `) && l.includes('[perk] draw lost'))
      console.warn(`[cards] S8 draw: ${lines.map((l) => l.slice(l.indexOf('[perk]'))).join(' | ')}`)
      const roleOf = (uid: string) => Object.entries(g!.ctx.roleMap).find(([, bs]) => bs!.some((x) => x.userId === uid))?.[0]
      const seatOf = (uid: string) => Object.values(g!.ctx.roleMap).flat().find((x) => x!.userId === uid)!.seat
      console.warn(`[cards] S8 roles host=${g.ctx.hostRole} A=${roleOf(holders.A!.userId)}@${seatOf(holders.A!.userId)} B=${roleOf(holders.B!.userId)}@${seatOf(holders.B!.userId)}`)
      const hostLost = lines.some((l) => l.includes(`user=${g!.hostId} `))
      const aLost = lines.some((l) => l.includes(`user=${holders.A!.userId} `))
      expect.soft(hostLost !== aLost, 'exactly one of the two 免死 holders lost the draw').toBe(true)
      const loserSeat = hostLost ? g.hostSeat : seatOf(holders.A!.userId)
      const bSeat = seatOf(holders.B!.userId)
      const bRole = roleOf(holders.B!.userId)
      const guard = g.role('GUARD')[0]!
      const seerBot = g.role('SEER')[0]!
      let seerAlignment: string | null = null
      // B as witch cannot be poisoned by herself; B as seer cannot be checked by himself.
      const canPoisonB = bRole !== 'WITCH'
      const canCheckB = bRole !== 'SEER'
      await driveMinimalNight1ViaDom(g.ctx, {
        wolfTargetSeat: loserSeat,
        guardTargetSeat: guard.seat === loserSeat ? g.hostSeat : guard.seat,
        seerCheckSeat: canCheckB ? bSeat : g.hostSeat,
        witch: canPoisonB ? { mode: 'poison', targetSeat: bSeat } : { mode: 'pass' },
        onSeerResult: async (sp) => {
          seerAlignment = await sp.getByTestId('seer-result-card').getAttribute('data-alignment')
        },
      })
      void seerBot
      const shown = await revealAndRead(g)
      console.warn(`[cards] S8 reveal ${JSON.stringify(shown)} seer=${seerAlignment} loserSeat=${loserSeat} bSeat=${bSeat}`)
      const expectedDead = [loserSeat].sort((x, y) => x - y)
      expect.soft(shown.HOST, 'the draw loser dies; B survives the poison').toEqual(expectedDead)
      if (canCheckB) expect.soft(seerAlignment).toBe('blocked')
      expect.soft(narrationViolations(g, 1)).toEqual([])
      expect.soft(cardLeaks(g)).toEqual([])
      await endByDeclareOut(g)
      await captureSnapshot(new Map([['HOST', g.ctx.hostPage]]), testInfo, 's8-end')
      const host = await myPerks(g.ctx.hostPage, g.ctx.gameId)
      const a = await myPerks(holders.A!.page, g.ctx.gameId)
      const b = await myPerks(holders.B!.page, g.ctx.gameId)
      console.warn(`[cards] S8 settled host=${JSON.stringify(host.map((r) => [r.perkCode, r.status]))} A=${JSON.stringify(a.map((r) => [r.perkCode, r.status]))} B=${JSON.stringify(b.map((r) => [r.perkCode, r.status]))}`)
      expect.soft(host.map((r) => r.status)).toEqual(['RETURNED'])
      expect.soft(a.map((r) => r.status)).toEqual(['RETURNED'])
      const bStatus = Object.fromEntries(b.map((r) => [r.perkCode, r.status]))
      expect.soft(bStatus).toEqual({
        NIGHT1_POISON_IMMUNITY: canPoisonB ? 'CONSUMED' : 'RETURNED',
        NIGHT1_CHECK_IMMUNITY: canCheckB ? 'CONSUMED' : 'RETURNED',
      })
      // B's result page (its room page routed to the game, then to the result).
      const bRows = await resultCards(holders.B!.page, g.ctx.gameId)
      console.warn(`[cards] S8 B result rows ${JSON.stringify(bRows)}`)
    } finally {
      await done(g, botPages)
    }
  })

  test('S1full 免死 knifed N1, then the game is played to its end by votes', async ({ browser }, testInfo) => {
    let g: CardGame | undefined
    try {
      g = await cardGame(browser, {
        cards: ['NIGHT1_IMMUNITY'],
        choice: { night: 'NIGHT1_IMMUNITY', check: false },
        hostRole: 'VILLAGER',
      })
      const guard = g.role('GUARD')[0]!
      const seer = g.role('SEER')[0]!
      const villagers = g.role('VILLAGER').filter((b) => b.nick !== 'Host')
      const wolves = g.role('WEREWOLF')
      await driveMinimalNight1ViaDom(g.ctx, {
        wolfTargetSeat: g.hostSeat,
        guardTargetSeat: guard.seat,
        seerCheckSeat: villagers[0]!.seat,
        witch: { mode: 'pass' },
      })
      const n1 = await revealAndRead(g)
      expect.soft(n1.HOST).toBe('peaceful')
      let nights = 1
      let phase: string | null = null
      for (let day = 1; day <= 5; day++) {
        const wolf = wolves[day - 1]
        phase = await completeDay(g.ctx, testInfo, { targetSeat: wolf ? wolf.seat : null, label: `s1full-d${day}` })
        console.warn(`[cards] S1full after day ${day}: ${phase}`)
        if (phase === 'GAME_OVER' || g.ctx.hostPage.url().includes('/result/')) break
        expect(await waitForPhase(g.ctx.hostPage, g.ctx.gameId, 'NIGHT', 30_000)).toBe(true)
        nights++
        const victim = villagers[day % villagers.length]!
        await completeNight(g.ctx, {
          wolfKillSeat: victim.seat,
          witch: { mode: 'pass' },
          guard: { mode: 'protect', targetSeat: day % 2 ? seer.seat : guard.seat },
          seerCheckSeat: villagers[0]!.seat,
        })
      }
      expect(await waitForPhase(g.ctx.hostPage, g.ctx.gameId, 'GAME_OVER', 30_000)).toBe(true)
      expect.soft(narrationViolations(g, nights), `narration for ${nights} nights`).toEqual([])
      expect.soft(cardLeaks(g)).toEqual([])
      const rows = await resultCards(g.ctx.hostPage, g.ctx.gameId)
      console.warn(`[cards] S1full nights=${nights} rows=${JSON.stringify(rows)}`)
      expect.soft(rows).toEqual(['首夜免死：救了你，已用掉'])
      await ctxDone(g, testInfo)
    } finally {
      await done(g)
    }
  })
})
