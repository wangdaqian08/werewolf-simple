# Lane briefs

Hand a worker § Common rules plus its lane. Replace `{{N}}` with its lane number and
`{{COMMIT}}` with the commit under review. Add what changed since the last review to the
lane's "explore" list; drop items the suites now cover.

## Common rules (every lane)

This is a REVIEW of `main` at {{COMMIT}}, not a fix task. You are lane {{N}}. Other lanes run on
this machine at the same time; you do not need to talk to them.

**Your stack.** In your own worktree: `cd frontend && npm ci`. Run everything through
`scripts/e2e-lane.sh {{N}} …` (backend `localhost:1808{{N}}`, Vite `localhost:1518{{N}}`, files
in `/tmp/wwlane{{N}}/`). Smoke gate first, it must pass:
`scripts/e2e-lane.sh {{N}} e2e/real/login.spec.ts --reporter=line`.
New specs use `frontend/e2e/real/helpers/e2e-env.ts` for every URL and path.

**Hard limits.** Never use ports 8080, 5173, 5174, 5432, or another lane's ports. Never run
`scripts/run-e2e-full-flow.sh`, never `pkill`/`killall` by name or pattern; stop only your own
process, by its port. Keep `workers: 1`. No deploy, VM, prod, Stripe, push, PR or commit.
No edit to `frontend/src/**` or `backend/src/main/**`. Edit no file under `frontend/` (specs
included) while any lane of this worktree runs: Vite reloads every open page of that lane.

**How to work.** Read `CLAUDE.md`, the skills `write-real-e2e-test` and
`debug-failed-integration-test`, the units of `docs/failure-table.md` your lane touches, and
`docs/game-phase-flow.md`. List the risks worth running, UI-reachable ones first. Run your
baseline specs as they are, then your review specs, then explore what no spec covers: drive
the real UI with a new spec (existing helpers, `data-testid`, no fixed sleeps). For every
night, check stuck-ness: the game leaves every phase, and no page waits while the backend has
moved on. Every failure: read the frontend error, the backend log and the code path, then
rerun that one test alone at least 3 more times (5 if mixed).

Classify and report exactly as `SKILL.md` § 3–4 say. Known intended behaviour is in § 5: do
not report it. A rule the code does not settle: `ask`, do not guess.

## Lane 1 — a game with no perks runs from the room to the result

You own the flow: room → 準備 → start → role reveal → sheriff election → night → day reveal →
speeches → vote (tie, PK, re-vote) → next night → game over → result. Lane 2 owns narration
and special-role boards; lanes 3 and 4 own perk cards.

- Baseline (in groups; `.github/workflows/ci.yml` "E2E · Integration" has runtimes and
  `--grep` values): `flow-12p-sheriff`, `flow-5night-hardmode`, `game-flow`,
  `game-flow-d1-outcomes`, `sheriff-flow`, `sheriff-hunter-rules-flow`, `revote-flow`,
  `pk-revote-flow`, `werewolf-win`, `win-rules-flow`, `night-rules-flow`,
  `host-declare-out-flow`, `idiot-flow`, `hunter-night-death-flow`, `host-countdown`,
  `room-ready-sync`, `room-board`, `ghost-member`, `reconnect-rejoin`,
  `session-expiry-resume`, `api-guards-flow`.
- Review specs: `table-6p`, `table-15p`, `table-reload`, `table-hunter-speech`.
- Explore: the newest code first; every host button tapped twice or during a phase change;
  reload / phone off in each phase; normal edge outcomes (everybody abstains, two ties, the
  sheriff dies at night and at the vote, the last night action ends the game, a dead
  player's view, the player who dies on their speech turn); the smallest and largest table
  the UI offers. For a full game, assert the result page: winner and every role.

## Lane 2 — the narration is right, on standard and special-role boards (no perks)

Right files, right order, once each, never overlapping, only for roles on the board, without
telling the table who is dead. The written source: `backend/.../audio/RoleAudioConfig.kt`,
`RoleAudioConfiguration.kt`, `RoleRegistry.kt`, `audio/impl/**`, `service/AudioService.kt`,
`AudioReplayCache.kt`, the night order in `game/night/NightOrchestrator.kt` and
`NightTurnLedger.kt`, `docs/narration-scripts.md`, the mp3 files under
`backend/src/main/resources/static/`, the player `frontend/src/composables/useAudioService.ts`
and `frontend/e2e/real/helpers/audio-manifest.ts`. For each night compare two sequences with
the expected one: what the backend broadcast (log) and what the host's page played.

- Baseline: `full-game-audio`, `dead-role-audio`, `witch-audio`, `guard-audio-sequence`,
  `audio-reconnect-recovery`, `audio-autoplay-unlock`; special roles `gargoyle-flow`,
  `gravekeeper-flow`, `knight-flow`, `mixed-blood-flow`, `wolf-beauty-flow`,
  `wolf-beauty-scenarios`, `wolf-beauty-sheriff-flow`, `mech-wolf-medium-flow`,
  `mech-wolf-rules-flow`, `black-wolf-king-scenarios`, `white-wolf-king-flow`,
  `self-destruct-flow`, `self-destruct-rules-flow`, `guard-witch-same-target-flow`,
  `witch-selfsave-blocked-flow`, `wolf-teammate-marking`, `game-tasks-flow`,
  `game-tasks-roles-flow`.
- Review specs: `narration-boards` (once with e2e timings, once with `--prod-timings`),
  `narration-sheriff-cue`.
- Explore: boards with the newest roles; a dead role on N2+ (narration still plays with the
  delay, no page shows its panel, the night moves on); a role with nothing to do; the host
  dead, reloading or re-entering mid-night; day-side cues; a game that ends at the end of a
  night. With `--prod-timings`, check with `afinfo` / `ffprobe` that no gap is shorter than
  the file it must hold. A difference only inside Playwright (pre-activated pages, headless
  audio) is not a product bug.

## Lane 3 — first-night cards (首夜免死 / 免刀 / 免毒 / 免查) and the 道具背包

The pinned rules: 免死 50◈ (knife and poison on N1), 免刀 30◈ (knife only), 免毒 20◈ (poison
only), 免查 20◈ (the seer's N1 check on the holder shows 無法查驗; works for a wolf holder; not
for 通靈師, 石像鬼 or the 機械狼; used up only when it blocked a check). Bought once and kept;
chosen on 準備; charged only if it saved; a card brought but not needed comes back; a
cancelled game gives it back. E2E prices: `backend/.../config/E2ePerkSeeder.kt`; coins:
`grantCredits` (`frontend/e2e/real/helpers/test-support.ts`).

- Read: `service/PerkService.kt`, `PerkSettlementService.kt`, `PerkRefundSweep.kt`,
  `GameCanceller.kt`, the immunity code in `NightOrchestrator.kt`, `SeerHandler.kt`,
  `DayRevealAdvancer.kt`; `RoomView.vue`, `PerkChooseSheet.vue`, `AccountView.vue`,
  `ResultView.vue`; `design/perk-backpack-prototype.html`; the failure-table units on cards.
- Baseline: `e2e/real/role-pick-card.spec.ts` (smoke), backend `Night1Immunity*Test`,
  `NightImmunityIntegrationTest`, `PerkServiceIntegrationTest`,
  `PerkSettlementTookEffectTest`, `CardUselessTest`, `PerkRefundSweepTest`.
- Review specs: `cards-night1`, `cards-over-games`, `cards-check`, `cards-room-taps`, and
  `cards-cancel` (short abandon run).
- In every game also check: the night is not stuck, the narration is the same as without a
  card, and no other player's page or payload shows a card.
- Explore: a sheriff board with holders; a full game in the en UI; 機械狼 learning on a 免查
  holder; the names in zh and en on every page.

## Lane 4 — 点将卡, 投票倾向 and the buy-coins sheet

The pinned rules: 点将卡 WOLF 30◈, GOD 25◈, MIXED_BLOOD 30◈, VILLAGER 10◈ (e2e prices). The
holder gets a role of the chosen kind first; more pickers than places → a draw. A card that
missed is refunded at the deal; the role card says whether it took effect. A cancelled game
refunds it. A pick is private. 投票倾向 150◈ is bought in the notes sheet during the game and
shows only votes already public; a cancel refunds it. The buy-coins sheet opens wherever coins
are short, never auto-unlocks or auto-pauses; real payment is out of scope.

- Read: `service/RolePickService.kt`, `game/RoleDealer.kt`, `PerkService.kt`,
  `PerkSettlementService.kt`, `GameCanceller.kt`, `VoteInsightService.kt`,
  `WalletService.kt`; `RolePickPanel.vue`, `RoomView.vue`, `CreateRoomView.vue`,
  `PlayerNotesSheet.vue`, `InsightLock.vue`, `BuyCreditsSheet.vue`, `ResultView.vue`,
  `AccountView.vue`; `design/topup-entry-prototype.html`.
- Baseline: `role-pick-card`, `mixed-blood-flow`; backend
  `RolePickServiceIntegrationTest`, `PerkServiceIntegrationTest`,
  `WalletServiceIntegrationTest`, `PerkRefundSweepTest`.
- Review specs: `rolepick-game`, `rolepick-draw`, `rolepick-room-taps`, `rolepick-board`,
  `rolepick-plus-card`, `vote-insight`, and `rolepick-cancel` (short abandon run).
- Explore: the host changes the board after a card was bought; reload of a holder's page
  mid-game; three MIXED_BLOOD holders; GOD on boards with hunter / idiot / knight; names in
  zh and en on the panel, the role card, the result page, the account history and `/help`.
