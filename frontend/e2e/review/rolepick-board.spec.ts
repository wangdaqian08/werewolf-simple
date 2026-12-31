/**
 * 点将卡: a card the board cannot serve is offered off or not at all (room UI).
 * (The host changing the board after a buy is left to its fix PR's own test.)
 */
import { expect, test, type Browser, type Page } from '@playwright/test'
import { cleanupRoomData, grantCredits } from '../real/helpers/test-support'
import { BASE_URL } from '../real/helpers/e2e-env'

const UI = 15_000
const GODS = ['SEER', 'WITCH', 'HUNTER', 'GUARD', 'IDIOT', 'MEDIUM', 'KNIGHT', 'GRAVEKEEPER']

async function login(browser: Browser, nick: string): Promise<Page> {
  const ctx = await browser.newContext()
  const page = await ctx.newPage()
  await page.goto(`${BASE_URL}/`)
  await page.evaluate(() => localStorage.clear())
  await page.goto(`${BASE_URL}/`)
  const t = page.getByTestId('guest-toggle')
  if (await t.count()) await t.click()
  await page.getByTestId('nickname-input').fill(nick)
  return page
}
async function get(page: Page, path: string): Promise<any> {
  return page.evaluate(async (p) => {
    const r = await fetch(`/api${p}`, { headers: { Authorization: `Bearer ${localStorage.getItem('jwt')}` } })
    return r.ok ? r.json() : { __status: r.status }
  }, path)
}
async function setRoles(host: Page, want: (id: string, on: boolean) => boolean | null) {
  await host.getByTestId('open-role-select').click()
  await host.getByTestId('role-select-page').waitFor({ state: 'visible' })
  for (let pass = 0; pass < 6; pass++) {
    let changed = false
    for (const card of await host.locator('[data-testid^="role-toggle-"]').all()) {
      const on = (await card.getAttribute('aria-pressed')) === 'true'
      const id = (await card.getAttribute('data-testid'))!.replace('role-toggle-', '')
      const target = want(id, on)
      if (target === null || target === on) continue
      if ((await card.getAttribute('aria-disabled')) === 'true') continue
      await card.click()
      changed = true
    }
    if (!changed) break
  }
  await host.getByTestId('role-select-done').click()
}
async function oneWolf(host: Page) {
  for (let i = 0; i < 4; i++) {
    if ((await host.getByTestId('wolf-count-value').textContent())?.trim() === '1') break
    await host.getByTestId('wolf-count-decrement').click({ timeout: 5_000 })
  }
  await expect(host.getByTestId('wolf-count-value')).toHaveText('1')
}
async function hostRoom(browser: Browser, nick: string, players: number) {
  const host = await login(browser, nick)
  await host.getByTestId('create-room-btn').click()
  await host.waitForURL(/\/create-room/, { timeout: 30_000 })
  await host.getByTestId('create-room-submit').click()
  await host.waitForURL(/\/room\//, { timeout: UI })
  await host.getByTestId('room-setup-panel').waitFor({ state: 'visible', timeout: UI })
  for (let i = 0; i < 12; i++) {
    const n = Number((await host.getByTestId('player-count-value').textContent())?.trim())
    if (n === players) break
    await host.getByTestId(n > players ? 'player-count-decrement' : 'player-count-increment').click()
  }
  return host
}
async function joinAs(browser: Browser, code: string, seat: number) {
  const nick = `L4B${Date.now() % 100000}`
  const p = await login(browser, nick)
  await p.getByTestId('room-code-input').fill(code)
  await p.getByTestId('join-room-btn').click()
  await p.waitForURL(/\/room\//, { timeout: UI })
  await p.getByTestId(`room-seat-${seat}`).click()
  await expect(p.getByTestId(`room-seat-${seat}`)).toContainText(nick, { timeout: UI })
  const userId = (await p.evaluate(() => localStorage.getItem('userId')))!
  await grantCredits(p, userId, 100)
  await p.reload()
  await p.getByTestId('role-pick-panel').waitFor({ state: 'visible', timeout: UI })
  return p
}
async function panel(p: Page, label: string) {
  const cards = await p.locator('[data-testid^="role-pick-"].rp-card').evaluateAll((els) =>
    els.map((e) => `${e.getAttribute('data-testid')}${e.getAttribute('aria-pressed') === 'true' ? '*' : ''}${(e as HTMLButtonElement).disabled ? '(off)' : ''}:${(e.querySelector('.rp-seats') as HTMLElement | null)?.innerText ?? ''}`),
  )
  const txt = async (id: string) => ((await p.getByTestId(id).count()) ? await p.getByTestId(id).innerText() : '')
  const frozen = await txt('role-pick-frozen')
  const note = await txt('role-pick-draw-note')
  console.log(`[rolepick-board] ${label}: cards=${JSON.stringify(cards)} frozen="${frozen}" drawNote="${note}"`)
  return cards
}

test.describe('点将卡 vs the board', () => {
  test.setTimeout(300_000)

  test('S3: a 6-player 1-wolf board with no god: GOD card off; no 混血兒: card hidden', async ({ browser }) => {
    const host = await hostRoom(browser, 'L4NoGod', 6)
    await setRoles(host, (id) => (GODS.includes(id) || id === 'MIXED_BLOOD' ? false : null))
    await oneWolf(host)
    await setRoles(host, (id) => (GODS.includes(id) || id === 'MIXED_BLOOD' ? false : null))
    await host.getByTestId('room-setup-done').click()
    const code = (await host.getByTestId('room-code').innerText()).trim()
    try {
      const cfg = (await get(host, `/room/${host.url().match(/\/room\/(\d+)/)![1]}`)).config
      console.log(`[rolepick-board] no-god board config=${JSON.stringify(cfg)}`)
      await host.getByTestId('room-seat-1').click()
      const p2 = await joinAs(browser, code, 2)
      const cards = await panel(p2, 'no-god board')
      expect(cards.find((c) => c.startsWith('role-pick-GOD'))).toMatch(/\(off\)/)
      expect(cards.some((c) => c.startsWith('role-pick-MIXED_BLOOD'))).toBe(false)
      await p2.context().close()
    } finally {
      await cleanupRoomData(host, code).catch(() => {})
      await host.context().close()
    }
  })
})
