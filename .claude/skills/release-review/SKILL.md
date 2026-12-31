---
name: release-review
description: Use when werewolf-simple needs a review of main by real games in real browsers — before a release, or after a change to the night engine, narration audio, voting, sheriff, speeches or perk cards (首夜 cards, 点将卡, 投票倾向). Also use when several real-backend Playwright stacks must run on one machine at once (lanes, ports 1808N / 1518N, scripts/e2e-lane.sh).
---

# Release review — real games, four lanes

The normal suites check rules one by one. This review plays whole games, the way a table of
phones does, and asks four questions: does the game get stuck, is the narration right, does a
rule give a wrong result, does a page show what it must not. A coordinator runs it with four
workers (one lane each); one person can also run the suite alone.

## 1. The tool

| Need | Command (from the repo root) |
|---|---|
| One lane, one spec | `scripts/e2e-lane.sh 5 --config=playwright.review.config.ts cards-night1 --reporter=line` |
| The whole review suite | `scripts/e2e-lane.sh 5 --config=playwright.review.config.ts --reporter=line` |
| Cancelled-game cases (`*-cancel`) | `scripts/e2e-lane.sh 6 --prop werewolf.games.abandon-after-minutes=1 --prop werewolf.games.abandon-sweep-interval-ms=10000 --config=playwright.review.config.ts --reporter=line` |
| Production night timings | add `--prod-timings` (empties every `werewolf.timing.*` key of `application-e2e.yml`) |
| Any existing real spec on a lane | `scripts/e2e-lane.sh 7 e2e/real/game-flow.spec.ts --reporter=line` |
| All four lanes at once | four shells, lanes 1–4 (or 5–8), each with its own specs |

- Lane N = backend `localhost:1808N`, Vite `localhost:1518N`, files in `/tmp/wwlaneN/` (bot
  state files, `werewolf-e2e-backend.log`, `test-results/`, `report/`, Vite cache, `app.jar`).
- The runner never kills anything. A taken port stops it: `lsof -nP -iTCP:<port> -sTCP:LISTEN`,
  then stop only your own process by its port.
- With no lane, everything stays on 8080 / 5174 / `/tmp` (CI). The values come from
  `frontend/e2e/real/helpers/e2e-env.ts`; never write a port or `/tmp` path into a spec.
- `playwright.review.config.ts` runs `frontend/e2e/review/`. It runs the `*-cancel` specs only
  when the short abandon limit is set, and leaves them out otherwise: an idle minute would
  cancel every other game.
- CI runs the whole suite on every PR (`ci.yml`, `E2E · Integration` shards 13+), with the e2e
  timings. A new spec must be added to that shard matrix. The lanes are for `--prod-timings`,
  repeated runs and exploration.
- Never run `scripts/run-e2e-full-flow.sh` next to a lane: it kills by pattern.
- Never touch 5173 (the owner's dev server) or 5432 (the owner's database).

What `frontend/e2e/review/` covers:

| Specs | Owns |
|---|---|
| `table-6p`, `table-15p`, `table-reload`, `table-hunter-speech` | no-perk games from room to result: one page per player, every day action by DOM, host-drawn sheriff speech order (table-6p; the others use the default RANDOM), speech expiry, PK, ties, reload / offline in each phase, hunter shot mid-speech; `inSync` = every page shows the backend phase |
| `narration-boards`, `narration-sheriff-cue` | narration of N1 + N2 on five boards: backend order, host playback, no overlap, dead roles silent on screen, non-host silent; a JSON report per game in the lane dir |
| `cards-night1`, `cards-over-games`, `cards-check`, `cards-room-taps`, `cards-cancel` | 首夜免死 / 免刀 / 免毒 / 免查: who survives, charged or returned, backpack, room taps, cancel, no leak to other pages |
| `rolepick-game`, `rolepick-draw`, `rolepick-room-taps`, `rolepick-board`, `rolepick-plus-card`, `rolepick-cancel`, `vote-insight` | 点将卡 full games and draws, the room panel, 投票倾向 in a real game, cancel |

## 2. Run the review with workers

1. Pick the lanes. Hand each worker `lanes.md` § Common rules plus its own lane brief.
   Give each worker its own worktree and its own lane number.
2. Each worker: `cd frontend && npm ci`, then the smoke gate
   `scripts/e2e-lane.sh N e2e/real/login.spec.ts --reporter=line`, then its baseline specs,
   then its review specs, then exploration of risks no spec covers.
3. Collect the four reports (shape in § 4). Do not commit them: the repo keeps the tool, not
   one day's results. A real finding becomes a fix PR with its own regression test.

## 3. The owner's rules for a finding

1. Run it for real. Reading code chooses what to run; it is not a finding.
2. A BUG reproduces: at least 2 of 3 isolated reruns (or every time with given steps), with
   the cause as `file:line`, reachable by a player through the UI. Otherwise it is UNSTABLE.
3. Judge by the UI. What a player cannot reach by tapping (a hand-made API call, a two-tab
   race, a very unlikely timing) goes under "Let through", one line, no more time.
4. Order of concern: the game gets stuck; the narration is wrong; a rule is wrong; a page
   shows a wrong or private thing.
5. Chromium only. No Firefox (it keeps failing on this machine).
6. Before naming a failure: read the frontend error, the backend log (`/tmp/wwlaneN/…log`)
   and the code path. Never write "flake", "timeout" or "slow machine" without that evidence.
7. A rule the code does not settle: ask the owner, do not decide it.

Classes: **BUG** (as rule 2) · **UNSTABLE** (seen, not reproduced or no cause: give k of n,
the log lines, the guess marked as a guess) · **TEST DEFECT** (the spec or harness is wrong,
the product is right: say why) · **Let through** (real, not reachable or extreme: one line).

## 4. Report shape (each lane)

1. **Verdict** — two or three sentences.
2. **Runs** — table: scenario | spec or exploratory | times run | result (real counts).
3. **Findings** — one block each: ID, class, severity (stuck / wrong audio / wrong rule / UI),
   tap-by-tap steps, expected vs actual, k of n, evidence (paths under `/tmp/wwlaneN/`, the
   spec that replays it), cause `file:line`, how sure.
4. **Let through** — one line each.
5. **Not covered** — what was not run, and why.

## 5. Intended behaviour — never report these

- `phaseDeadline = 0`: phases are host-paced.
- The hunter's and 黑狼王's on-death shot is private: no shot sub-phase, the host can skip
  it, a pass broadcasts nothing.
- A night-killed sheriff hands over the badge at the reveal (`BADGE_HANDOVER`).
- A lone sheriff candidate is elected at once.
- The guard may protect themself. The seer may not check themself. Un-vote is supported.
- Narration still plays for a dead role (with a delay). A role not on the board gets none.
- Backend error messages in English.
- `GET /api/room/{id}` during a game lists only ACTIVE perks (owner decision 2026-12-16).
- Rows marked ACCEPTED in `docs/failure-table.md` are owner decisions.
- No host "cancel game" button exists: the abandoned-game sweep is the cancel path.
- The mocked sheriff specs (`frontend/e2e/sheriff-*.spec.ts`) fail locally; out of scope.

## 6. Traps (known limits of the harness)

- Under `--prod-timings` only `completeNight` widens its sub-phase gates (60 s, via
  `PROD_TIMINGS` in `e2e-env.ts`). Other drivers (`driveMinimalNight1ViaDom`, the day
  drivers) keep their e2e-timing waits: give them longer timeouts before you use them there.
- Edit no file under `frontend/` while a lane of the same worktree runs, not even a spec:
  the lane's dev server reloads every open page (seen: four edits, four reloads), and the
  game in progress fails in a way that looks like a product bug. Edit between runs.
- `locator.innerText()` / `getAttribute()` on a missing element waits until the test
  timeout. Gate with `waitFor` / `expect(...).toBeVisible()` first.
- `isVisible()` never waits; use it only as a probe after a real gate.
- A payload-leak regex must not match the public room setting `perksAllowed` or
  `"myRolePick":null`.
- Every `setupGame` host is the guest user `Host`, shared by all specs on one backend: cards
  it bought stay in its backpack. `setupGame` takes no card in the start sheet unless
  `hostPerkChoice` says so; a spec that starts a later game itself uses `startGameAsHost`
  (it handles the same sheet). Compare wallets and backpacks relative to a reading taken in
  the same test.
- A card that can never help the dealt role is voided at the deal (`PerkService`
  `cardUseless`). `cardGame` gives the host 点将卡 · 村民 so the roll cannot void it, then
  pins the wanted role with `swapRoles`. Do the same: never stop a case with "wrong roll,
  rerun".
- The 6-player board has one villager: killing it on N1 ends the game at dawn (屠邊).

## 7. What this review cannot see

Real phones, Safari / iOS, the mobile autoplay block (Chromium pages are pre-activated), a
tab in the background or a locked phone (`setOffline` + a synthetic `visibilitychange` is
only an approximation), Bluetooth audio routes, real Stripe payment. Say so under
"Not covered"; do not claim them either way.
