/**
 * Real-backend E2E: wolves see their pack (audit #4).
 *
 * Two wolf browsers, A and B. On B's WEREWOLF_PICK grid:
 *  - the pack teammates' seats carry slot-teammate (matched by userId —
 *    the `teammates` display strings are "seat·nick", so a nickname match never hit);
 *  - after A taps a target, B's grid shows it selected;
 *  - B (who did not select) can confirm, and the night moves on.
 */
import { type Browser, expect, type Page, test } from '@playwright/test'
import { type GameContext, setupGame } from './helpers/multi-browser'
import { type BotInfo, getConsoleLogin, type RoleName } from './helpers/shell-runner'
import { hostStartsNight } from './helpers/night-driver'
import { attachCompositeOnFailure } from './helpers/composite-screenshot'
import {
  waitForNightSubPhase,
  waitForNightSubPhaseChange,
  waitForUiSubPhase,
} from './helpers/state-polling'

let ctx: GameContext
const extraPages: Page[] = []

async function wolfPage(browser: Browser, bot: BotInfo): Promise<Page> {
  if (bot.nick === 'Host') return ctx.hostPage
  const creds = getConsoleLogin(bot.nick, ctx.roomCode)
  const page = await (await browser.newContext()).newPage()
  extraPages.push(page)
  await page.goto('/')
  await page.evaluate((c) => {
    localStorage.setItem('jwt', c.jwt)
    localStorage.setItem('nickname', c.nickname)
    localStorage.setItem('userId', c.userId)
  }, creds)
  await page.goto(`/game/${ctx.gameId}`)
  await page.locator('.game-wrap').waitFor({ state: 'visible', timeout: 15_000 })
  return page
}

test.describe('Wolf teammate marking', () => {
  test.setTimeout(process.env.CI ? 240_000 : 120_000)

  test.afterAll(async () => {
    for (const p of extraPages)
      await p
        .context()
        .close()
        .catch(() => {})
    await ctx?.cleanup()
  })

  // eslint-disable-next-line no-empty-pattern -- Playwright needs a destructured first arg
  test.afterEach(async ({}, testInfo) => {
    if (testInfo.status === 'failed' && ctx?.pages)
      await attachCompositeOnFailure(ctx.pages, testInfo)
  })

  test('wolf B sees the pack seats and A’s pick, and can confirm the kill', async ({ browser }) => {
    ctx = await setupGame(browser, {
      totalPlayers: 9,
      hasSheriff: false,
      roles: ['SEER', 'WITCH', 'GUARD'] as RoleName[],
      browserRoles: [],
    })
    const wolves = ctx.roleMap.WEREWOLF ?? []
    expect(wolves.length, 'a 9-player board has ≥2 pack wolves').toBeGreaterThanOrEqual(2)
    const [wolfA, wolfB] = wolves
    const target = (ctx.roleMap.VILLAGER ?? [])[0]
    expect(target, 'a villager to target').toBeTruthy()

    const pageA = await wolfPage(browser, wolfA)
    const pageB = await wolfPage(browser, wolfB)

    await hostStartsNight(ctx)
    expect(await waitForNightSubPhase(ctx.hostPage, ctx.gameId, 'WEREWOLF_PICK', 30_000)).toBe(true)
    await waitForUiSubPhase(pageA, 'WEREWOLF_PICK')
    await waitForUiSubPhase(pageB, 'WEREWOLF_PICK')

    const slot = (p: Page, seat: number) => p.locator(`.player-grid [data-seat="${seat}"]`)

    // Every other pack wolf is marked on B's grid; B itself and the villager are not.
    for (const mate of wolves.filter((w) => w.userId !== wolfB.userId)) {
      await expect(slot(pageB, mate.seat), `B marks teammate seat ${mate.seat}`).toHaveClass(
        /slot-teammate/,
      )
    }
    await expect(slot(pageB, wolfB.seat)).not.toHaveClass(/slot-teammate/)
    await expect(slot(pageB, target.seat)).not.toHaveClass(/slot-teammate/)

    // A picks; B sees it.
    await slot(pageA, target.seat).click()
    await expect(slot(pageB, target.seat), 'B sees A’s pick').toHaveClass(/slot-selected/)

    // B (not the selector) confirms; the night leaves WEREWOLF_PICK.
    await pageB.getByTestId('wolf-confirm-kill').click()
    expect(await waitForNightSubPhaseChange(ctx.hostPage, ctx.gameId, 'WEREWOLF_PICK')).not.toBe(
      'WEREWOLF_PICK',
    )
  })
})
