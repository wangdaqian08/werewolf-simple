/**
 * docs/failure-table.md must stay true: every row has a proof, and every test a row
 * names exists. See CLAUDE.md, "Failure table".
 */
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

const ROOT = join(process.cwd(), '..')
const SHORT: Record<string, string> = {
  FE: 'frontend/src/__tests__',
  BE: 'backend/src/test/kotlin/com/werewolf',
}

const rows = readFileSync(join(ROOT, 'docs/failure-table.md'), 'utf8')
  .split('\n')
  .filter((line) => line.startsWith('|') && !line.startsWith('|---') && !line.startsWith('| Case'))
  .map((line) => {
    const cells = line.split('|').map((c) => c.trim())
    return { failureCase: cells[1] ?? '', proof: cells[3] ?? '' }
  })

describe('failure table', () => {
  it('has rows to check', () => {
    expect(rows.length).toBeGreaterThan(30)
  })

  it.each(rows)('"$failureCase" has a proof that exists', ({ proof }) => {
    if (proof.startsWith('ACCEPTED')) {
      expect(proof, 'an accepted row must say why').toMatch(/^ACCEPTED — \S.{15,}/)
      return
    }
    const match = /^`([^`]+?) › ([^`]+)`$/.exec(proof)
    expect(
      match,
      `proof must be \`file › test name\` or "ACCEPTED — reason": ${proof}`,
    ).not.toBeNull()
    const [, file, name] = match as RegExpExecArray
    const [head, ...rest] = (file as string).split('/')
    const path = join(ROOT, SHORT[head as string] ?? (head as string), ...rest)
    expect(existsSync(path), `no such test file: ${file}`).toBe(true)
    expect(readFileSync(path, 'utf8'), `no test named "${name}" in ${file}`).toContain(name)
  })
})
