import { readdirSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import router from '@/router'

// nginx serves `try_files $uri $uri/ /index.html`: a public/<name> directory named like a
// route makes a full page load of /<name> return 301 -> 403 instead of the SPA.
describe('public/ vs router', () => {
  it('no top-level public entry shares a name with a top-level route', () => {
    const routes = new Set(
      router
        .getRoutes()
        .map((r) => r.path.split('/')[1])
        .filter(Boolean),
    )
    const entries = readdirSync(resolve(__dirname, '../../public')).map((f) =>
      f.replace(/\.[^.]+$/, ''),
    )
    expect(entries.filter((e) => routes.has(e))).toEqual([])
  })
})
