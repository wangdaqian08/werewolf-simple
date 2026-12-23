/**
 * Regenerates the real-game screenshots shown on the /help page (frontend/public/help-img/*.webp).
 *
 * Run (mock mode, no backend):
 *   shell 1:  npm run dev -- --port 5190 --strictPort
 *   shell 2:  node scripts/help-screenshots.mjs        (env HELP_BASE_URL, default http://localhost:5190)
 *
 * Exits non-zero if any expected file is not written. No fixed sleeps: every step waits on an element.
 */
import { chromium, expect } from '@playwright/test'
import sharp from 'sharp'
import { existsSync, mkdirSync, rmSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE = process.env.HELP_BASE_URL ?? 'http://localhost:5190'
const OUT = join(dirname(fileURLToPath(import.meta.url)), '..', 'public', 'help-img')
const EXPECTED = [
  'lobby', 'room-invite', 'room-seats', 'room-start',
  'set-sheriff', 'set-speech-order', 'set-witch-self-save', 'set-no-kill', 'set-guard-skip',
  'set-perks', 'set-win-condition', 'role-select-exclusive',
  'phase-night', 'phase-sheriff', 'phase-day-reveal', 'phase-speech-order', 'day-notes', 'phase-vote', 'phase-badge-handover',
  'phase-declare-out', 'phase-result',
  'account-wallet', 'role-pick', 'account-perks', 'buy-packs', 'buy-terms', 'account-orders', 'refund-confirm',
]

rmSync(OUT, { recursive: true, force: true })
mkdirSync(OUT, { recursive: true })

const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 417, height: 760 }, deviceScaleFactor: 2, locale: 'zh-TW' })
const hideChrome = () =>
  page.addStyleTag({ content: '[data-testid=version-badge], .debug-panel { display: none !important }' })

// target is a Locator, or null for the whole viewport
const shoot = async (name, target = null) => {
  const buf = target ? await target.screenshot() : await page.screenshot()
  await sharp(buf).webp({ quality: 80 }).toFile(join(OUT, `${name}.webp`))
}
const row = (testid) => page.locator('.role-row', { has: page.getByTestId(testid) })
const inPhase = (phase, sub = '') =>
  page.locator(`.game-wrap[data-phase=${phase}]${sub ? `[data-phase-sub=${sub}]` : ''}`).waitFor()
const debug = (call) => page.evaluate(`window.__debug.${call}`)

try {
  // 1. Lobby (logged out), then guest login + create room
  await page.goto(BASE)
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE)
  await page.getByTestId('nickname-input').waitFor()
  await hideChrome()
  await shoot('lobby')
  await page.getByTestId('nickname-input').fill('小明')
  await page.getByTestId('create-room-btn').click()

  // 2. Setting rows on the create-room page
  await page.waitForURL(/create-room/)
  await hideChrome()
  const settings = {
    'set-sheriff': 'sheriff', 'set-speech-order': 'speechOrder', 'set-witch-self-save': 'witchSelfSave',
    'set-no-kill': 'noKill', 'set-guard-skip': 'guardSkip', 'set-perks': 'perksAllowed',
    'set-win-condition': 'winCondition',
  }
  for (const [file, id] of Object.entries(settings)) {
    const r = row(`${id}-toggle`)
    await r.scrollIntoViewIfNeeded()
    await shoot(file, r)
  }
  await page.getByTestId('create-room-submit').click()
  await page.getByTestId('room-setup-done').waitFor()

  // Role select: tap 通靈師 while 預言家 is on -> toast with the reason
  await page.getByTestId('open-role-select').click()
  await page.getByTestId('role-select-page').waitFor()
  await page.getByTestId('role-toggle-MEDIUM').click({ force: true })
  const toast = page.locator('.el-message').first()
  await expect(toast).toHaveCSS('opacity', '1')
  await expect(toast).toBeInViewport({ ratio: 1 })
  await shoot('role-select-exclusive')

  // Room (host)
  await page.getByTestId('role-select-page').locator('.back-btn').click()
  await page.getByTestId('room-setup-done').click()
  await page.waitForURL(/\/room\//)
  await page.getByTestId('room-code').waitFor()
  await hideChrome()
  await shoot('room-invite', page.locator('.code-card'))
  await shoot('room-seats', page.getByTestId('room-seat-1').locator('xpath=..'))
  await shoot('room-start', page.locator('.room-footer'))

  // 6. 點將卡 panel with 狼人 selected
  const panel = page.getByTestId('role-pick-panel')
  await panel.waitFor()
  await page.getByTestId('role-pick-WOLF').click()
  await page.locator('[data-testid=role-pick-WOLF].rp-sel').waitFor()
  await shoot('role-pick', panel)

  // 4. Game phases, host view. The role-select toast must be gone first, or it shows on the game screens.
  await expect(page.locator('.el-message')).toHaveCount(0)
  await debug('gameStart()')
  await inPhase('ROLE_REVEAL')
  await debug('roleSkip()')
  await inPhase('SHERIFF_ELECTION')
  // SIGNUP has no host button (auto-advances); during speeches everyone sees the speech card
  await debug('sheriffPhase("SPEECH_AUDIENCE")')
  await page.getByTestId('speech-start-75').click()
  await page.locator('[data-testid=speech-card][data-status=RUNNING]').waitFor()
  await shoot('phase-sheriff')
  await debug('sheriffExit()')
  await debug('dayScenario("HOST_REVEALED")')
  await inPhase('DAY_DISCUSSION', 'RESULT_REVEALED')
  await page.locator('[data-testid=speech-card][data-status=CHOOSING]').waitFor()
  await shoot('phase-day-reveal')
  // choosing the speech order: a side is picked, the card previews the order
  await page.getByTestId('day-order-right').click()
  await page.getByTestId('speech-order-preview').waitFor()
  await shoot('phase-speech-order')
  // while the order is being chosen a seat tap picks the first speaker, so confirm it first
  await page.getByTestId('day-order-confirm').click()
  await page.locator('[data-testid=speech-card][data-status=WAITING]').waitFor()
  // private notes: tap another player, open the vote block (locked: lure + unlock button)
  await page.getByTestId('day-slot-3').click()
  await expect(page.getByTestId('notes-sheet')).toHaveCSS('transform', 'none')
  await page.getByTestId('note-input').fill('自稱預言家，查了 8 號是好人')
  await page.getByTestId('insight-toggle').click()
  await page.getByTestId('insight-unlock').waitFor()
  await shoot('day-notes', page.getByTestId('notes-sheet'))
  await page.getByTestId('notes-close').click()
  await page.getByTestId('notes-sheet').waitFor({ state: 'detached' })
  await debug('nightScenario("WAITING")')
  await inPhase('NIGHT') // NightPhase.vue has no host-only control (no isHost); the host sees the sleep screen
  await shoot('phase-night')
  await debug('dayScenario("HOST_REVEALED")')
  await debug('votingScenario("DAY_VOTING")')
  await inPhase('DAY_VOTING', 'VOTING')
  await shoot('phase-vote')
  // after the badge is passed or destroyed the host gets the "continue to night" button
  await debug('votingScenario("BADGE_BURNED")')
  await page.getByTestId('badge-continue-night').waitFor()
  await shoot('phase-badge-handover')
  await debug('votingScenario("DAY_VOTING")')
  await page.getByTestId('action-menu-btn').click()
  await page.getByTestId('action-menu-declare-out').click()
  await page.getByTestId('action-menu-declare-u3').click()
  await expect(page.locator('.action-confirm-overlay')).toHaveCSS('opacity', '1')
  await shoot('phase-declare-out')
  await page.getByTestId('action-menu-declare-cancel').click()
  await page.locator('.action-confirm-overlay').waitFor({ state: 'detached' })
  await debug('gameOver("WEREWOLF")')
  await page.getByTestId('result-wrap').waitFor()
  await shoot('phase-result')

  // 5/6. Account page
  await page.goto(`${BASE}/account`)
  await page.getByTestId('ledger-row').first().waitFor()
  await hideChrome()
  await shoot('account-wallet', page.getByTestId('account-wallet'))
  await page.getByTestId('perk-row').first().waitFor()
  await shoot('account-perks', page.getByTestId('account-perks'))
  await page.getByTestId('order-row').first().waitFor()
  await shoot('account-orders', page.getByTestId('account-payments'))
  await page.getByTestId('order-refund-btn').click()
  await page.getByTestId('refund-confirm').waitFor()
  await shoot('refund-confirm', page.getByTestId('account-payments'))

  // 7. Buy packs in the lobby (logged in by the mock)
  await page.goto(BASE)
  await page.getByTestId('buy-credits-toggle').click()
  await page.getByTestId('buy-value').waitFor()
  await shoot('buy-packs', page.getByTestId('buy-sheet'))
  await shoot('buy-terms', page.getByTestId('buy-terms-line'))
} finally {
  await browser.close()
}

const missing = EXPECTED.filter((n) => !existsSync(join(OUT, `${n}.webp`)))
if (missing.length) {
  console.error(`Missing screenshots: ${missing.join(', ')}`)
  process.exit(1)
}
console.log(`Wrote ${EXPECTED.length} screenshots to ${OUT}`)
