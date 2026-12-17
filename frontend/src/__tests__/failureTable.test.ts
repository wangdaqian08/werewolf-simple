/**
 * docs/failure-table.md must stay true to the code. This test fails when a row has no valid
 * proof, when a named test is not declared in the named file, or when a unit does not answer
 * all six kinds of failure. See CLAUDE.md, "Failure table".
 *
 * It cannot check that a row is true. For that, break the code on purpose and watch the named
 * test go red.
 */
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

const ROOT = join(process.cwd(), '..')
const SHORT: Record<string, string> = {
  FE: 'frontend/src/__tests__',
  BE: 'backend/src/test/kotlin/com/werewolf',
}
const SIX = ['fails', 'slow', 'order', 'teardown', 'two-at-once', 'wrong-caller']
const KINDS = [...SIX, 'rule']

interface Row {
  unit: string
  kind: string
  failureCase: string
  proof: string
}

const rows: Row[] = []
let unit = ''
for (const line of readFileSync(join(ROOT, 'docs/failure-table.md'), 'utf8').split('\n')) {
  if (line.startsWith('## ')) unit = line.slice(3).split(' — ')[0] as string
  if (!line.startsWith('|') || line.startsWith('|---') || line.startsWith('| Kind')) continue
  const cells = line.split('|').map((c) => c.trim())
  rows.push({ unit, kind: cells[1] ?? '', failureCase: cells[2] ?? '', proof: cells[4] ?? '' })
}
const units = [...new Set(rows.map((r) => r.unit))]

/** `it('name'`, `test("name"` or Kotlin "fun `name`": a declared test, not a comment or a skipped one. */
function declares(source: string, name: string) {
  const n = name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return new RegExp(`(?:\\b(?:it|test)\\(\\s*['"\`]${n}['"\`]|fun \`${n}\`)`).test(source)
}

describe('failure table', () => {
  it('lists the units of this feature', () => {
    expect(units.length).toBeGreaterThanOrEqual(6)
  })

  it.each(units)('%s answers all six kinds of failure', (name) => {
    const kinds = new Set(rows.filter((r) => r.unit === name).map((r) => r.kind))
    expect(SIX.filter((k) => !kinds.has(k))).toEqual([])
  })

  it.each(rows)('$unit: "$failureCase" has a valid proof', ({ kind, proof }) => {
    expect(KINDS, `unknown kind "${kind}"`).toContain(kind)
    if (/^(ACCEPTED|OPEN|N\/A)/.test(proof)) {
      expect(
        proof,
        'write "ACCEPTED (owner YYYY-MM-DD) — reason", "OPEN — needs the owner: reason" or "N/A — reason"',
      ).toMatch(
        /^(ACCEPTED \(owner \d{4}-\d{2}-\d{2}\) — \S.{10,}|OPEN — needs the owner: \S.{10,}|N\/A — \S.{10,})$/,
      )
      return
    }
    const match = /^`([^`]+?) › ([^`]+)`$/.exec(proof)
    expect(match, `not a proof: ${proof}`).not.toBeNull()
    const [, file, name] = match as RegExpExecArray
    const [head, ...rest] = (file as string).split('/')
    const path = join(ROOT, SHORT[head as string] ?? (head as string), ...rest)
    expect(existsSync(path), `no such test file: ${file}`).toBe(true)
    expect(
      declares(readFileSync(path, 'utf8'), name as string),
      `no declared test "${name}" in ${file}`,
    ).toBe(true)
  })
})
