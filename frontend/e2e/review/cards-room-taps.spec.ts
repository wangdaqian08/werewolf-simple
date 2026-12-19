/**
 * First-night cards: the room before the start, tap by tap, as a guest player.
 * After every step the panel (×N, balance, 本局使用) must agree with the server.
 */
import { expect, test, type Page } from '@playwright/test'
import { api, balance, buyInRoom, inventory, myPerks, openAsBot, pickInSheet } from './helpers/cards'
import { joinBots, readStateFile } from '../real/helpers/shell-runner'
import { cleanupRoomData, grantCredits } from '../real/helpers/test-support'
import { recordPayloads } from '../real/helpers/role-leak'
import { rmSync } from 'fs'
import { BASE_URL, stateFilePath } from '../real/helpers/e2e-env'

const SEATS = 6

async function openRoomAsHost(page: Page, nickname: string): Promise<{ code: string; roomId: string }> {
  await page.goto(`${BASE_URL}/`)
  await page.evaluate(() => localStorage.clear())
  await page.goto(`${BASE_URL}/`)
  const guestToggle = page.getByTestId('guest-toggle')
  if (await guestToggle.count()) await guestToggle.click()
  await page.getByTestId('nickname-input').fill(nickname)
  await page.getByTestId('create-room-btn').click()
  await page.waitForURL(/\/create-room/)
  await page.getByTestId('create-room-submit').click()
  await page.waitForURL(/\/room\//)
  await page.getByTestId('room-setup-panel').waitFor()
  for (let i = 0; i < 12; i++) {
    if ((await page.getByTestId('player-count-value').textContent())?.trim() === `${SEATS}`) break
    await page.getByTestId('player-count-decrement').click()
  }
  await page.getByTestId('room-setup-done').click()
  await page.getByTestId('room-code').waitFor()
  const code = (await page.getByTestId('room-code').textContent())!.trim()
  await page.getByTestId('room-seat-1').click()
  await expect(page.getByTestId('room-seat-1')).toContainText(nickname)
  await page.getByTestId('role-pick-NONE').click()
  return { code, roomId: page.url().match(/\/room\/(\d+)/)![1]! }
}

/** Panel vs server: ×N per card = owned + chosen here; balance chip = wallet. */
async function agree(page: Page, roomId: string, step: string) {
  const inv = await inventory(page, roomId)
  const bal = await balance(page)
  const cards = ['NIGHT1_IMMUNITY', 'NIGHT1_KNIFE_IMMUNITY', 'NIGHT1_POISON_IMMUNITY', 'NIGHT1_CHECK_IMMUNITY']
  const ui: Record<string, string> = {}
  for (const c of cards) ui[c] = ((await page.getByTestId(`perk-count-${c}`).textContent()) ?? '').trim()
  const chip = ((await page.locator('.perk-balance').textContent()) ?? '').replace(/[^\d]/g, '')
  const using = (await page.getByTestId('perk-using').count()) ? ((await page.getByTestId('perk-using').textContent()) ?? '').trim() : '-'
  const want: Record<string, string> = {}
  for (const c of cards) want[c] = `×${(inv.owned[c] ?? 0) + (inv.chosen.includes(c) ? 1 : 0)}`
  console.warn(`[cards-room-taps] ${step}: ui=${JSON.stringify(ui)} chip=${chip} using=${using} server owned=${JSON.stringify(inv.owned)} chosen=${JSON.stringify(inv.chosen)} wallet=${bal}`)
  expect.soft(ui, `${step}: counts agree`).toEqual(want)
  expect.soft(chip, `${step}: balance chip agrees`).toBe(String(bal))
  return { inv, bal, using }
}

test('room taps: short of coins, buy, choose, un-choose, ready/unready, leave and back, reload, start', async ({ browser }) => {
  test.setTimeout(240_000)
  const hctx = await browser.newContext()
  const host = await hctx.newPage()
  const { code, roomId } = await openRoomAsHost(host, 'TapHost')
  rmSync(stateFilePath(code), { force: true })
  joinBots(code, SEATS - 1, true)
  const [p1bot, p2bot] = readStateFile(code).bots
  const p = await openAsBot(browser, p1bot!, code, `/room/${roomId}`)
  const otherPage = await openAsBot(browser, p2bot!, code, `/room/${roomId}`)
  const otherLog = recordPayloads(otherPage)
  await otherPage.reload()
  await p.getByTestId('perk-panel').waitFor()
  try {
    // 0. Ready from the script: 購買 is off while ready.
    expect.soft(await p.getByTestId('perk-buy-NIGHT1_IMMUNITY').isDisabled(), 'buy off while ready').toBe(true)
    await p.locator('.room-footer .btn-outline').click()
    await p.getByTestId('ready-btn').waitFor()
    await agree(p, roomId, '0 unready, no coins')

    // 1. Too few coins → reason + 去充值 → sheet → close → room still works.
    await p.getByTestId('perk-buy-NIGHT1_IMMUNITY').click()
    await expect(p.getByTestId('perk-error')).toBeVisible()
    console.warn(`[cards-room-taps] short text: ${await p.getByTestId('perk-error').textContent()}`)
    await expect(p.getByTestId('perk-topup')).toBeVisible()
    await p.getByTestId('perk-topup').click()
    await expect(p.getByTestId('buy-sheet')).toBeVisible()
    await p.getByTestId('buy-close').click()
    await expect(p.getByTestId('buy-sheet')).toHaveCount(0)
    await agree(p, roomId, '1 after short + sheet closed')
    expect.soft((await myPerks(p)).length, 'no card row for a refused buy').toBe(0)

    // 2. Coins arrive (another device / admin grant), buy two cards.
    await grantCredits(p, p1bot!.userId, 80)
    await p.reload()
    await p.getByTestId('perk-panel').waitFor()
    await agree(p, roomId, '2a reload after grant')
    await buyInRoom(p, 'NIGHT1_KNIFE_IMMUNITY')
    await buyInRoom(p, 'NIGHT1_CHECK_IMMUNITY')
    const s2 = await agree(p, roomId, '2b bought 免刀 + 免查')
    expect.soft(s2.bal).toBe(30)
    // Buy again with too few coins now (30 left, 免死 50).
    await p.getByTestId('perk-buy-NIGHT1_IMMUNITY').click()
    await expect(p.getByTestId('perk-error')).toBeVisible()
    console.warn(`[cards-room-taps] short text 2: ${await p.getByTestId('perk-error').textContent()}`)

    // 3. 準備 → sheet default (strongest + 免查) → confirm.
    await p.getByTestId('ready-btn').click()
    await p.getByTestId('perk-sheet').waitFor()
    const def = {
      knife: await p.getByTestId('perk-opt-NIGHT1_KNIFE_IMMUNITY').getAttribute('aria-checked'),
      check: await p.getByTestId('perk-opt-NIGHT1_CHECK_IMMUNITY').getAttribute('aria-checked'),
    }
    console.warn(`[cards-room-taps] sheet default ${JSON.stringify(def)} text:\n${await p.getByTestId('perk-sheet').innerText()}`)
    expect.soft(def).toEqual({ knife: 'true', check: 'true' })
    await p.getByTestId('perk-sheet-confirm').click()
    await p.getByTestId('perk-using').waitFor()
    const s3 = await agree(p, roomId, '3 ready with 免刀+免查')
    expect.soft(s3.inv.chosen.sort()).toEqual(['NIGHT1_CHECK_IMMUNITY', 'NIGHT1_KNIFE_IMMUNITY'])

    // 4. 取消準備 → choice kept on the server; 準備 again → sheet starts from it; change to none + 免查 only.
    await p.locator('.room-footer .btn-outline').click()
    await p.getByTestId('ready-btn').waitFor()
    const s4 = await agree(p, roomId, '4a unready')
    console.warn(`[cards-room-taps] after unready chosen=${JSON.stringify(s4.inv.chosen)}`)
    await p.getByTestId('ready-btn').click()
    await pickInSheet(p, { night: null, check: true })
    const s4b = await agree(p, roomId, '4b ready with 免查 only')
    expect.soft(s4b.inv.chosen).toEqual(['NIGHT1_CHECK_IMMUNITY'])

    // 5. Reload while ready.
    await p.reload()
    await p.getByTestId('perk-panel').waitFor()
    await agree(p, roomId, '5 reload while ready')

    // 6. Leave the room while ready with a card, then join again by code.
    await p.locator('.back-btn').click()
    await p.waitForURL(/\/$|\/lobby/, { timeout: 10_000 }).catch(() => {})
    const afterLeave = await inventory(p, roomId)
    console.warn(`[cards-room-taps] after leave: ${JSON.stringify(afterLeave)} url=${p.url()}`)
    expect.soft(afterLeave.chosen, 'leaving gives the chosen card back').toEqual([])
    await p.getByTestId('room-code-input').first().fill(code)
    await p.getByTestId('join-room-btn').first().click()
    await p.waitForURL(/\/room\//, { timeout: 10_000 })
    await p.getByTestId('perk-panel').waitFor()
    await agree(p, roomId, '6 back in the room')

    // 7. Host cannot start while this player is not ready.
    // Leaving gave up the seat and the 点将卡 choice: take a seat and pick again.
    const seatFree = p.locator('.slot-selectable').first()
    await seatFree.waitFor({ state: 'visible', timeout: 10_000 })
    await seatFree.click()
    await p.getByTestId('role-pick-NONE').click()
    await expect.soft(host.getByTestId('start-game-btn')).toBeDisabled()
    // Leak: what the other player received about the room so far.
    const roomAsOther = await api(otherPage, `/room/${roomId}`)
    const leakText = [JSON.stringify(roomAsOther.body), ...otherLog.bodies.map((b) => b.body)].join('\n').replace(/perksAllowed/g, '')
    const m = leakText.match(/perk|NIGHT1_|免死|免刀|免毒|免查/i)
    console.warn(`[cards-room-taps] room leak probe: ${m ? leakText.slice(Math.max(0, m.index! - 100), m.index! + 100) : 'none'}`)
    expect.soft(m, 'nothing about cards in the room payloads of another player').toBeNull()

    // 8. Change the choice and get ready, host starts right after.
    await p.getByTestId('ready-btn').click()
    await pickInSheet(p, { night: 'NIGHT1_KNIFE_IMMUNITY', check: false })
    await expect(host.getByTestId('start-game-btn')).toBeEnabled({ timeout: 15_000 })
    await host.getByTestId('start-game-btn').click()
    await host.waitForURL(/\/game\/\d+/, { timeout: 20_000 })
    const gameId = host.url().match(/\/game\/(\d+)/)![1]!
    const bound = await myPerks(p, gameId)
    console.warn(`[cards-room-taps] bound at start: ${JSON.stringify(bound.map((r) => [r.perkCode, r.status]))}`)
    expect.soft(bound.map((r) => r.perkCode)).toEqual(['NIGHT1_KNIFE_IMMUNITY'])
    const owned = (await inventory(p)).owned
    expect.soft(owned, 'the 免查 not chosen stays owned').toEqual({ NIGHT1_CHECK_IMMUNITY: 1 })
  } finally {
    await cleanupRoomData(host, code).catch(() => {})
    for (const x of [host, p, otherPage]) await x.context().close().catch(() => {})
  }
})
