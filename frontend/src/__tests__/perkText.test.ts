/** Perk names and descriptions come from the locale files by perk code; the server text is the fallback. */
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import zh from '@/i18n/locales/zh'
import en from '@/i18n/locales/en'
import { perkDesc, perkName } from '@/utils/perkText'
import { HELP_SECTIONS } from '@/views/help/helpContent'

// Every perk the e2e seeder sells (it mirrors the V*.sql seeds).
const SEEDER = readFileSync(
  join(__dirname, '../../../backend/src/main/kotlin/com/werewolf/config/E2ePerkSeeder.kt'),
  'utf8',
)
const CODES = [...SEEDER.matchAll(/Perk\("([A-Z0-9_]+)"/g)].map((m) => m[1]!)
// PerkService.isRoomHiddenPerk: the room catalog hides these, so no page shows their description.
const roomHidden = (code: string) => code.startsWith('ROLE_PICK_') || code === 'VOTE_INSIGHT'

describe('perk text', () => {
  it('every perk the seeder sells has a name in both locales, and every room card a description', () => {
    expect(CODES.length).toBeGreaterThanOrEqual(9)
    for (const locale of [zh, en] as const) {
      const texts = locale.perkText as Record<string, { name: string; desc?: string }>
      for (const code of CODES) {
        expect(texts[code]?.name, `${code} name`).toBeTruthy()
        if (!roomHidden(code)) expect(texts[code]?.desc, `${code} desc`).toBeTruthy()
      }
    }
  })

  it('a code the locale files do not know shows the server text', () => {
    expect(perkName('NEW_CARD', '新卡')).toBe('新卡')
    expect(perkDesc('NEW_CARD', '新卡說明')).toBe('新卡說明')
    // A role pick has a name but no description key: its server description is kept.
    expect(perkDesc('ROLE_PICK_WOLF', 'server')).toBe('server')
  })

  it('the name follows a language switch', () => {
    expect(perkName('NIGHT1_IMMUNITY', '首夜免死')).toBe('首夜免死')
    expect(perkName('VOTE_INSIGHT', '投票倾向')).toBe('投票傾向')
    setLocale('en')
    expect(perkName('NIGHT1_IMMUNITY', '首夜免死')).toBe('First-night immunity')
    expect(perkName('VOTE_INSIGHT', '投票倾向')).toBe('Voting tendency')
  })

  it('the help sub-titles are the zh card names', () => {
    const subs = HELP_SECTIONS.flatMap((s) => s.blocks).filter(
      (b): b is { kind: 'sub'; title: string; price: string } => b.kind === 'sub' && !!b.price,
    )
    expect(subs.length).toBeGreaterThan(0)
    for (const b of subs) expect(b.title).toBe(perkName(b.price, ''))
  })
})
