/**
 * Ports and temp paths of the real-backend E2E stack — the one place specs,
 * helpers and playwright.real.config.ts read them from.
 *
 * The defaults are the single stack CI runs (backend 8080, Vite 5174, /tmp).
 * scripts/e2e-lane.sh sets E2E_BACKEND_PORT / E2E_VITE_PORT / E2E_STATE_DIR so
 * several stacks can run side by side on one machine.
 */
import path from 'node:path'

export const BACKEND_PORT = Number(process.env.E2E_BACKEND_PORT ?? 8080)
export const VITE_PORT = Number(process.env.E2E_VITE_PORT ?? 5174)
/** Bot state files (werewolf-<ROOM>.json), the backend log, diagnostic dumps. */
export const STATE_DIR = process.env.E2E_STATE_DIR ?? '/tmp'

export const BASE_URL = `http://localhost:${VITE_PORT}`
export const API_BASE = `http://localhost:${BACKEND_PORT}/api`
export const BACKEND_LOG = path.join(STATE_DIR, 'werewolf-e2e-backend.log')

/** The backend runs the production night timings (scripts/e2e-lane.sh --prod-timings
 *  sets every WEREWOLF_TIMING_* variable empty). */
export const PROD_TIMINGS = process.env.WEREWOLF_TIMING_AUDIO_COOLDOWN_MS === ''

/** join-room.sh / act.sh state file of a room. */
export const stateFilePath = (roomCode: string): string =>
  path.join(STATE_DIR, `werewolf-${roomCode.toUpperCase()}.json`)

// The scripts in scripts/*.sh (run through execSync, which inherits this env)
// read the same two values, so they always agree with the specs.
process.env.BACKEND_BASE = API_BASE
process.env.E2E_STATE_DIR = STATE_DIR
