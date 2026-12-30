import { execFileSync } from 'node:child_process'
import { API_BASE } from './e2e-env'

/**
 * One backend call through curl: GET, or POST with `body` as JSON. Same shape as a fetch Response.
 *
 * Use it instead of Node fetch in e2e code. The backend closes an idle keep-alive connection
 * after 60 s; Node fetch notices only when its event loop runs, and execSync shell calls (act(),
 * joinBots()) block it, so a fetch right after one can reuse a closed socket (ECONNRESET). curl opens
 * a new connection each time. Proof: src/__tests__/e2eShellApi.test.ts.
 */
export function apiViaShell(
  token: string,
  path: string,
  body?: unknown,
): { ok: boolean; status: number; text: string; json: () => any } {
  const args = ['-sS', '-m', '15', '-H', `Authorization: Bearer ${token}`, '-w', '\n%{http_code}']
  if (body !== undefined)
    args.push(
      '-X',
      'POST',
      '-H',
      'Content-Type: application/json',
      '--data-binary',
      JSON.stringify(body),
    )
  const out = execFileSync('curl', [...args, `${API_BASE}${path}`], {
    encoding: 'utf-8',
    timeout: 20_000,
  })
  const cut = out.lastIndexOf('\n')
  const status = Number(out.slice(cut + 1))
  const text = out.slice(0, cut)
  return { ok: status >= 200 && status < 300, status, text, json: () => JSON.parse(text) }
}
