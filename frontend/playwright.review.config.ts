import {defineConfig} from '@playwright/test'
import real from './playwright.real.config'

/**
 * The release review suite: long real-backend games (cards, 点将卡, 投票倾向,
 * full tables, narration per board). Same stack as playwright.real.config.ts;
 * CI runs it on every PR (ci.yml, E2E · Integration shards 13+). Locally, run it on a lane:
 *   scripts/e2e-lane.sh 5 --config=playwright.review.config.ts --reporter=line
 * See .claude/skills/release-review/SKILL.md.
 */
// The *-cancel specs wait for the abandoned-game sweep: they need the short abandon limit,
// and every other spec must not run with it (an idle minute would cancel its game).
const shortAbandon = !!process.env.WEREWOLF_GAMES_ABANDON_AFTER_MINUTES

export default defineConfig({
  ...real,
  testDir: './e2e/review',
  ...(shortAbandon ? { testMatch: /-cancel\.spec\.ts$/ } : { testIgnore: /-cancel\.spec\.ts$/ }),
})
