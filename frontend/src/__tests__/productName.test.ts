/** Pack names come from the locale files by product key; the server name is the fallback. */
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import zh from '@/i18n/locales/zh'
import en from '@/i18n/locales/en'

const read = (p: string) => readFileSync(join(__dirname, '../../../backend/src/main/', p), 'utf8')
// Every pack ever sold: the V19 seed (old orders still name a retired pack) and the e2e seeder.
const KEYS = new Set([
  ...[
    ...read('resources/db/migration/V19__credits_perks_payments.sql').matchAll(
      /\('([a-z]+)', '[^']+', \d+/g,
    ),
  ].map((m) => m[1]!),
  ...[
    ...read('kotlin/com/werewolf/config/E2eProductSeeder.kt').matchAll(/productKey = "([a-z]+)"/g),
  ].map((m) => m[1]!),
])

describe('product names', () => {
  it('every pack the seeds sell has a name in both locales', () => {
    expect([...KEYS].sort()).toEqual(['big', 'starter', 'value'])
    for (const locale of [zh, en] as const)
      for (const key of KEYS)
        expect((locale.productName as Record<string, string>)[key], `${key}`).toBeTruthy()
  })
})
