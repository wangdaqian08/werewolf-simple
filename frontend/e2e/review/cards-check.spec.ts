/**
 * First-night cards: 免查 on a gargoyle board (the gargoyle's check is not blocked) and
 * 免查 only on night 1 (the night-2 check gives the real answer).
 */
import { expect, test, type Page } from '@playwright/test'
import {
  cardGame,
  cardLeaks,
  driveMinimalNight1ViaDom,
  endByDeclareOut,
  type CardGame,
  myPerks,
  narrationViolations,
  revealAndRead,
} from './helpers/cards'
import { completeDay } from '../real/helpers/flow-drivers'
import { act, actName, type RoleName } from '../real/helpers/shell-runner'
import { cleanupRoomData } from '../real/helpers/test-support'
import { waitForNightSubPhase, waitForPhase } from '../real/helpers/state-polling'

async function done(g?: CardGame) {
  if (!g) return
  await cleanupRoomData(g.ctx.hostPage, g.ctx.roomCode).catch(() => {})
  await g.ctx.cleanup()
  for (const p of g.pages.values()) await p.context().close().catch(() => {})
}

async function seerChecksViaPage(seerPage: Page, seat: number): Promise<string | null> {
  const slot = seerPage.locator(`.player-grid [data-seat="${seat}"]`)
  await expect(slot).toBeVisible({ timeout: 15_000 })
  await slot.click()
  await seerPage.getByTestId('seer-check').click()
  const card = seerPage.getByTestId('seer-result-card')
  await expect(card).toBeVisible({ timeout: 10_000 })
  const a = await card.getAttribute('data-alignment')
  await seerPage.getByTestId('seer-done').click()
  return a
}

test.describe('首夜免查 extra', () => {
  test.setTimeout(420_000)

  test('S6d 免查 villager: N1 check blocked, N2 check gives the real answer', async ({ browser }, testInfo) => {
    let g: CardGame | undefined
    try {
      g = await cardGame(browser, {
        cards: ['NIGHT1_CHECK_IMMUNITY'],
        choice: { night: null, check: true },
        hostRole: 'VILLAGER',
      })
      const villagers = g.role('VILLAGER').filter((b) => b.nick !== 'Host')
      const guard = g.role('GUARD')[0]!
      const seer = g.role('SEER')[0]!
      let n1: string | null = null
      await driveMinimalNight1ViaDom(g.ctx, {
        wolfTargetSeat: villagers[villagers.length - 1]!.seat,
        guardTargetSeat: guard.seat,
        seerCheckSeat: g.hostSeat,
        witch: { mode: 'pass' },
        onSeerResult: async (sp) => {
          n1 = await sp.getByTestId('seer-result-card').getAttribute('data-alignment')
        },
      })
      expect.soft(n1, 'N1 check blocked').toBe('blocked')
      await revealAndRead(g)
      await completeDay(g.ctx, testInfo, { targetSeat: null, label: 's6d-day1' })
      expect(await waitForPhase(g.ctx.hostPage, g.ctx.gameId, 'NIGHT', 30_000)).toBe(true)
      // N2: bots act through the scripts, the seer through its page.
      const wolf = g.role('WEREWOLF').find((w) => w.nick !== 'Host')!
      const witch = g.role('WITCH')[0]!
      expect(await waitForNightSubPhase(g.ctx.hostPage, g.ctx.gameId, 'WEREWOLF_PICK', 25_000)).toBe(true)
      act('WOLF_KILL', actName(wolf), { target: String(villagers[0]!.seat), room: g.ctx.roomCode })
      expect(await waitForNightSubPhase(g.ctx.hostPage, g.ctx.gameId, 'WITCH_ACT', 25_000)).toBe(true)
      act('WITCH_ACT', actName(witch), { payload: '{"useAntidote":false}', room: g.ctx.roomCode })
      expect(await waitForNightSubPhase(g.ctx.hostPage, g.ctx.gameId, 'SEER_PICK', 25_000)).toBe(true)
      const n2 = await seerChecksViaPage(g.pages.get('SEER')!, g.hostSeat)
      expect.soft(n2, 'N2 check gives the real answer').toBe('village')
      expect(await waitForNightSubPhase(g.ctx.hostPage, g.ctx.gameId, 'GUARD_PICK', 25_000)).toBe(true)
      act('GUARD_PROTECT', actName(guard), { target: String(seer.seat), room: g.ctx.roomCode })
      await revealAndRead(g)
      expect.soft(narrationViolations(g, 2)).toEqual([])
      expect.soft(cardLeaks(g)).toEqual([])
      await endByDeclareOut(g)
      expect.soft((await myPerks(g.ctx.hostPage, g.ctx.gameId)).map((r) => r.status)).toEqual(['CONSUMED'])
    } finally {
      await done(g)
    }
  })

  test('S6e 免查 on a gargoyle board: gargoyle sees the exact role, seer sees 無法查驗', async ({ browser }) => {
    let g: CardGame | undefined
    try {
      g = await cardGame(browser, {
        cards: ['NIGHT1_CHECK_IMMUNITY'],
        choice: { night: null, check: true },
        hostRole: 'VILLAGER',
        roles: ['WEREWOLF', 'GARGOYLE', 'VILLAGER', 'SEER', 'WITCH', 'GUARD'] as RoleName[],
        extraBrowserRoles: ['GARGOYLE'] as RoleName[],
        noKillAllowed: true,
      })
      const gp = g.pages.get('GARGOYLE')!
      const villagers = g.role('VILLAGER').filter((b) => b.nick !== 'Host')
      const guard = g.role('GUARD')[0]!
      // The gargoyle's turn opens the night, before the wolves.
      const gargoyleTurn = (async () => {
        await expect(gp.getByTestId('gargoyle-turn')).toBeVisible({ timeout: 40_000 })
        await gp.getByTestId(`gargoyle-target-${g!.hostSeat}`).click()
        await gp.getByTestId('gargoyle-confirm').click()
        const r = gp.getByTestId('gargoyle-result')
        await expect(r).toHaveAttribute('data-kind', 'CHECK', { timeout: 10_000 })
        const role = await r.getAttribute('data-role')
        await gp.getByTestId('gargoyle-result-confirm').click()
        return role
      })()
      let seerA: string | null = null
      await driveMinimalNight1ViaDom(g.ctx, {
        wolfTargetSeat: villagers[villagers.length - 1]!.seat,
        guardTargetSeat: guard.seat,
        seerCheckSeat: g.hostSeat,
        witch: { mode: 'pass' },
        onSeerResult: async (sp) => {
          seerA = await sp.getByTestId('seer-result-card').getAttribute('data-alignment')
        },
      })
      const gRole = await gargoyleTurn
      console.warn(`[cards] S6e gargoyle saw ${gRole}, seer saw ${seerA}`)
      expect.soft(gRole).toBe('VILLAGER')
      expect.soft(seerA).toBe('blocked')
      await revealAndRead(g)
      expect.soft(narrationViolations(g, 1, { gargoyle: true })).toEqual([])
      expect.soft(cardLeaks(g)).toEqual([])
      await endByDeclareOut(g)
      expect.soft((await myPerks(g.ctx.hostPage, g.ctx.gameId)).map((r) => r.status)).toEqual(['CONSUMED'])
    } finally {
      await done(g)
    }
  })
})
