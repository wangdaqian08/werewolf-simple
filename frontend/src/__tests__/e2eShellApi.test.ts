// @vitest-environment node
/**
 * e2e helper apiViaShell (e2e/real/helpers/api-via-shell.ts).
 *
 * The trap: the backend closes an idle keep-alive connection (Tomcat: 60 s). Node fetch keeps
 * the socket in its pool and notices the close only when its event loop runs; an execSync shell
 * call (act.sh, join-room.sh) blocks the loop, so a fetch right after one can reuse the closed
 * socket → ECONNRESET. The server below closes each connection 1.3 s after an answer, in its own
 * process, so the client's 1.5 s block does not stop it.
 */
import { execSync, spawn, type ChildProcess } from 'node:child_process'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const SERVER = `
const http = require('node:http')
const s = http.createServer((req, res) => {
  let body = ''
  req.on('data', (c) => (body += c))
  req.on('end', () => {
    res.statusCode = req.url.endsWith('/missing') ? 404 : 200
    res.setHeader('Content-Type', 'application/json')
    res.end(JSON.stringify({ method: req.method, url: req.url, auth: req.headers.authorization, type: req.headers['content-type'] ?? null, body }))
    res.on('finish', () => setTimeout(() => req.socket.destroy(), 1300))
  })
})
s.keepAliveTimeout = 3000
s.listen(0, '127.0.0.1', () => console.log(s.address().port))
`

let server: ChildProcess
let port = 0

beforeEach(async () => {
  server = spawn(process.execPath, ['-e', SERVER])
  port = await new Promise<number>((resolve) =>
    server.stdout!.once('data', (d) => resolve(Number(String(d).trim()))),
  )
  process.env.E2E_BACKEND_PORT = String(port)
})
afterEach(() => {
  server.kill()
})

/** The helper, its API_BASE read from this test's server port. */
async function helper() {
  vi.resetModules()
  return (await import('../../e2e/real/helpers/api-via-shell')).apiViaShell
}

/** Two rounds of "request, block 1.5 s": the server closes the pooled socket during the second
 *  block. (Measured: the first round never trips the trap, the second always does.) */
async function pooledSocketClosedWhileBlocked() {
  const url = `http://127.0.0.1:${port}/api/warm`
  await (await fetch(url)).text()
  execSync('sleep 1.5')
  await (await fetch(url)).text()
  await new Promise((r) => setTimeout(r, 300))
  await (await fetch(url)).text()
  execSync('sleep 1.5')
}

describe('apiViaShell', () => {
  it('control: Node fetch reuses the socket the server closed while the loop was blocked', async () => {
    await pooledSocketClosedWhileBlocked()
    await expect(fetch(`http://127.0.0.1:${port}/api/next`).then((r) => r.text())).rejects.toThrow()
  })

  it('a GET right after a blocked event loop gets its answer', async () => {
    const apiViaShell = await helper()
    await pooledSocketClosedWhileBlocked()
    const r = apiViaShell('t1', '/game/7/state')
    expect(r.ok).toBe(true)
    expect(r.json()).toEqual({
      method: 'GET',
      url: '/api/game/7/state',
      auth: 'Bearer t1',
      type: null,
      body: '',
    })
  })

  it('a POST sends its body as JSON; an error status comes back, not a throw', async () => {
    const apiViaShell = await helper()
    const r = apiViaShell('t2', '/room/ready', { ready: true, roomId: 5 })
    expect(r.status).toBe(200)
    expect(r.json()).toEqual({
      method: 'POST',
      url: '/api/room/ready',
      auth: 'Bearer t2',
      type: 'application/json',
      body: '{"ready":true,"roomId":5}',
    })
    const miss = apiViaShell('t2', '/missing')
    expect([miss.ok, miss.status]).toEqual([false, 404])
  })
})
