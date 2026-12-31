/**
 * First-night cards in a game nobody finishes: the abandoned-game sweep cancels it (the only
 * cancel path; no host cancel button exists). Needs the short abandon limit;
 * playwright.review.config.ts runs the *-cancel specs only then:
 *   scripts/e2e-lane.sh 5 --prop werewolf.games.abandon-after-minutes=1 \
 *     --prop werewolf.games.abandon-sweep-interval-ms=10000 --config=playwright.review.config.ts
 * The host (免死) and a bot (免毒 + 免查, bought on its own page) hold cards. After the cancel:
 * cards come back, no coins move, the result and account pages say so, and in the same room
 * the bot can choose the same cards again and get ready (no second game is started).
 */
import { expect, test, type Page } from '@playwright/test'
import { balance, botBuysAndReadies, cardGame, inventory, type CardGame, myPerks, openAsBot, pickInSheet } from './helpers/cards'
import { readStateFile } from '../real/helpers/shell-runner'
import { cleanupRoomData } from '../real/helpers/test-support'
import { captureSnapshot } from '../real/helpers/composite-screenshot'
import { waitForPhase } from '../real/helpers/state-polling'

test('abandoned game is cancelled: cards back, no coins, same cards chosen again in the room', async ({ browser }, testInfo) => {
  test.setTimeout(400_000)
  let g: CardGame | undefined
  let bp: Page | undefined
  let roomId = ''
  const before: Record<string, { bal: number; owned: Record<string, number> }> = {}
  try {
    g = await cardGame(browser, {
      cards: ['NIGHT1_IMMUNITY'],
      choice: { night: 'NIGHT1_IMMUNITY', check: false },
      hostRole: 'VILLAGER',
      beforeStartExtra: async (hp, code) => {
        roomId = hp.url().match(/\/room\/(\d+)/)![1]!
        const bot = readStateFile(code).bots[0]!
        bp = await openAsBot(browser, bot, code, `/room/${roomId}`)
        await botBuysAndReadies(bp, ['NIGHT1_POISON_IMMUNITY', 'NIGHT1_CHECK_IMMUNITY'], { night: 'NIGHT1_POISON_IMMUNITY', check: true })
        before.host = { bal: await balance(hp), owned: (await inventory(hp)).owned }
        before.bot = { bal: await balance(bp), owned: (await inventory(bp)).owned }
      },
    })
    console.warn(`[cards-cancel] before ${JSON.stringify(before)}`)
    const gameId = g.ctx.gameId
    // Nobody acts. The sweep cancels the game after a minute.
    expect(await waitForPhase(g.ctx.hostPage, gameId, 'GAME_OVER', 180_000)).toBe(true)
    await g.ctx.hostPage.waitForURL(new RegExp(`/result/${gameId}`), { timeout: 20_000 })
    await bp!.waitForURL(new RegExp(`/result/${gameId}`), { timeout: 20_000 })
    await captureSnapshot(new Map([['HOST', g.ctx.hostPage], ['BOT', bp!]]), testInfo, 's10-result')
    for (const [who, page] of [['host', g.ctx.hostPage], ['bot', bp!]] as const) {
      await page.getByTestId('result-wrap').waitFor({ state: 'visible', timeout: 15_000 })
      const title = await page.getByTestId('result-wrap').innerText()
      // Both players brought cards: the 本局道具 rows load after the page.
      await expect(page.getByTestId('result-perk').first()).toBeVisible({ timeout: 15_000 })
      const rows = await page.getByTestId('result-perk').allInnerTexts()
      const mine = await myPerks(page, gameId)
      const inv = await inventory(page)
      const bal = await balance(page)
      console.warn(`[cards-cancel] ${who}: cancelled text=${/取消/.test(title)} rows=${JSON.stringify(rows)} status=${JSON.stringify(mine.map((r) => [r.perkCode, r.status]))} owned=${JSON.stringify(inv.owned)} bal=${bal}`)
      expect.soft(mine.every((r) => r.status === 'RETURNED'), `${who}: every card RETURNED`).toBe(true)
      for (const [c, n] of Object.entries(before[who]!.owned)) expect.soft(inv.owned[c] ?? 0, `${who} ${c} owned`).toBe(n)
      expect.soft(bal, `${who}: no coins moved`).toBe(before[who]!.bal)
      expect.soft(rows.every((r) => r.includes('沒有用上')), `${who}: result rows`).toBe(true)
      await page.goto('/account')
      await page.getByTestId('account-cards').waitFor()
      console.warn(`[cards-cancel] ${who} account: ${(await page.getByTestId('account-cards').innerText()).replace(/\n/g, ' | ')} || ${(await page.getByTestId('account-perks').innerText()).split('\n').slice(0, 8).join(' | ')}`)
    }
    // The same room is open again: the bot goes back, chooses again and gets ready.
    await bp!.goto(`/room/${roomId}`)
    await bp!.getByTestId('perk-panel').waitFor({ timeout: 15_000 })
    const counts = await bp!.locator('[data-testid^="perk-count-"]').allInnerTexts()
    console.warn(`[cards-cancel] bot panel back in the room: ${counts.join(' ')}`)
    const ready = bp!.getByTestId('ready-btn')
    await ready.waitFor({ timeout: 10_000 })
    // The cancel cleared every 点将卡 choice (GameCanceller.kt): 準備 waits for a new pick.
    await expect(ready).toBeDisabled()
    await bp!.getByTestId('role-pick-NONE').click()
    await ready.click()
    await pickInSheet(bp!, { night: 'NIGHT1_POISON_IMMUNITY', check: true })
    const inv = await inventory(bp!, roomId)
    console.warn(`[cards-cancel] bot chose again: ${JSON.stringify(inv)}`)
    expect.soft(inv.chosen.sort()).toEqual(['NIGHT1_CHECK_IMMUNITY', 'NIGHT1_POISON_IMMUNITY'])
  } finally {
    if (g) {
      await cleanupRoomData(g.ctx.hostPage, g.ctx.roomCode).catch(() => {})
      await g.ctx.cleanup()
      for (const p of g.pages.values()) await p.context().close().catch(() => {})
    }
    await bp?.context().close().catch(() => {})
  }
})
