# Speech order and per-speaker countdown — design

Date: 2026-12-17. Status: design approved by the owner. One PR.

## Goal

Every speech stage shows who speaks, in which order, with a shared countdown:

1. Sheriff-campaign speeches (order already exists).
2. Day discussion (new: the sheriff or the host sets the order).
3. Tie-break (PK) speeches between a tied first vote and the re-vote (new stage).

The same card, the same order strip and the same timer rules are used in all three.

## Source of truth for the look and the behaviour

`design/speech-countdown-prototype.html` (prototype v6.2, approved). Open it in a browser. It has three interactive screens, a gallery of every card state and a button matrix. Where this document and the prototype disagree, ask; do not guess.

The prototype is a mock. Its JavaScript is not production code. Build the feature in the existing architecture: the backend owns every rule, the frontend only renders state and sends actions.

## Rules

### Order

| Stage | Who sets the order | Rule |
|---|---|---|
| Sheriff campaign | Unchanged: `sheriffSpeechOrder` RANDOM or HOST_DRAW | In HOST_DRAW rooms the existing draw UI stays; the card appears after the draw |
| Day discussion | The badge holder. With no sheriff (never elected, badge destroyed), the host | Pick one living seat to start, then ascending or descending seat number, wrapping round. The sheriff is taken out of the run and always speaks last; the sheriff cannot be picked as the start |
| PK speeches | Nobody | Tied seats in ascending seat order |

- Day choosing starts when the day is at `RESULT_REVEALED`, that is after the host reveal and after any night badge handover.
- If the sheriff does not choose, the host can choose instead through the existing 行動 (ActionMenu) entry "代選發言順序". The entry exists only while the order is not yet set and a sheriff exists.
- The order is final once confirmed.

### Timer

- Nothing starts by itself. The current speaker or the host starts the timer with one of the global presets (`werewolf.host-timer.presets-seconds`, 75 and 180). There is no "no limit" mode and no per-room duration.
- The current speaker may pause and resume. The speaker cannot end their own speech.
- The host may start, pause, resume and force-end. Force-end needs a second tap in the UI ("確定結束？", reverts after 3 s). The backend command is a single action.
- At zero or on force-end the pointer moves to the next speaker and waits for a start. Seats that are out or have quit are skipped.
- Pause has no limit. There is no skip button: for an absent speaker the host starts, then force-ends.
- Two people acting at once: the first command wins; the second is rejected because the state changed. Pause and resume are two separate commands, not a toggle.
- Keep the existing T-10 s warning sound (`countdown_warning.mp3`). Add no new sound. A pause inside the last 10 s must not replay it on resume.

### What ends or interrupts speeches

| Event | Effect |
|---|---|
| A player goes out mid-speech (failed knight duel, host declare-out, private shot) | Red ✕ in the strip, skipped. If it is the current speaker: timer stops, pointer moves on |
| Wolf self-destruct, or a knight duel that hits a wolf (`daySkipVoting`) | Speeches stop at once, the card disappears, the host only has 進入黑夜 |
| Mid-day `BADGE_HANDOVER` (sheriff lost a duel, sheriff shot) | Timer is reset. After the handover the same speaker is current again and must start again. The order does not change; the dead sheriff's last slot is dropped; the new holder is not moved |
| Sheriff campaign: the current speaker quits | Pointer moves to the next speaker (today it stays until the host advances) |
| Sheriff campaign: last speaker done | VOTING starts by itself (existing behaviour). One runner left → existing `electSole` |
| Day discussion: last speaker done | Card shows 發言結束; the host's 開始投票 becomes enabled |
| PK speeches: last speaker done | RE_VOTING starts by itself |

- The hunter / 黑狼王 private shot is unchanged.
- During PK speeches the existing voting-phase guards stay: no self-destruct, no knight duel, host declare-out allowed. A declared-out PK candidate gets the red ✕ and leaves the PK list (existing behaviour).
- A sheriff-election tie is unchanged (host appoints). No last-words stage.

### Vote gate

The host cannot start the day vote until the day speeches are done. Enforce it in the backend (`dayAdvance`), and disable the button in the UI. There is no room toggle and no shortcut to skip the remaining speeches.

## UI

- **Card** (compact): label and "N號 · name" on the left, 56 px serif number on the right, buttons below, order strip at the bottom. A 4 px bar on the left edge is gold while running and red in the last 10 s.
- **Number animation:** only changed digits roll. The old digit rolls out downward in 0.2 s; the new one rolls in from above 0.12 s later, so both are visible together for about 0.08 s. When several digits change at once they roll right to left, 90 ms apart. The colon blinks while running. Paused = grey and still. Start and speaker change fade in. Last 10 s = red pulse. No progress bar. Honour `prefers-reduced-motion`.
- **Order strip:** seat numbers joined by arrows, wrapping to more lines. Current = gold pill; finished = grey strike; quit or out = red with a small ✕; the viewer's own seat = red dot. Up to 15 seats.
- **Choosing the order** is guided by shape and motion, not by sentences: three step icons, a pulsing empty first slot in the strip, pulsing pickable seats in the existing seat grid, two direction buttons that show the resulting sequence ("6 → 7 → 8 ⋯"), a confirm button that lights up once a seat is picked.
- **Icons:** hand-written inline SVG in one small shared file. No icon library. Existing emoji toolbar buttons stay as they are.
- **Day screen:** the footer is pinned to the bottom.
- **Sheriff campaign SPEECH screen:** the card replaces the big speaker hero, the "your turn" box and the vertical speaking list. The host's 下一位 button is removed.
- **Voting screen:** PK speeches show the existing round-2 / PK banner plus the card. Vote, abstain and reveal buttons are not rendered during PK speeches. The footer is pinned.
- **Removed:** `CountdownArc` ring, `SunArc` (sun and arc) on every screen, the top-right timer on the voting screen.
- Button visibility per state and per person: see the matrix in the prototype.

## Other

- Action log: one line when the day order is set ("發言順序：6 → 7 → …"). Nothing for start, pause or force-end.
- All new text in both `zh.ts` and `en.ts`.
- `/help`: retake the affected screenshots with `frontend/scripts/help-screenshots.mjs`, and add one entry "按順序發言" (one image, one line).
- Mock mode (`frontend/src/mocks/`) and `DemoView` must keep working.

## Out of scope

Spectator bench, seat swap, last-words stage, sheriff-election re-vote, replacing existing emoji buttons, a room setting for this feature.

Known pre-existing bug, not to be fixed here: in `RE_VOTING` a PK candidate's 棄票 button is enabled and the backend rejects it.

## Where the current code is

Line numbers are from `480ca29d` and will drift. Backend paths are under `backend/src/main/kotlin/com/werewolf/`.

- Timer: `game/timer/HostTimerService.kt` (host-only start/stop, phase guard `isPhaseAllowed`, expiry only broadcasts, T-10 audio). REST in `controller/GameController.kt` (`/game/{id}/timer/start|stop`). Event `DomainEvent.TimerUpdated` (relative `remainingMs`). State on `model/Game.kt` (`timerStartedAt`, `timerDurationMs`, `timerRunning`). Snapshot in `service/GameService.kt` state.
- Sheriff speeches: `model/SheriffElection.kt` (`speakingOrder`, `currentSpeakerIdx`), `service/SheriffService.kt` (`advanceSpeech`, `quitCampaign`, `electSole`, HOST_DRAW), action `SHERIFF_ADVANCE_SPEECH`.
- Day: `model/Enums.kt` (`DaySubPhase`, `VotingSubPhase`), `game/phase/GamePhasePipeline.kt` (`dayAdvance`, reveal), `game/phase/DayRevealAdvancer.kt`, `service/SelfDestructService.kt`, `KnightDuelService.kt`, `HostDeclareOutService.kt`.
- Voting and ties: `game/voting/VotingPipeline.kt` (`revealTally`, `processRevoteWithEventCollection`, `pkCandidateUserIds`).
- Frontend: `components/CountdownArc.vue`, `SunArc.vue`, `DayPhase.vue`, `SheriffElection.vue`, `VotingPhase.vue`, `ActionMenu.vue`, `views/GameView.vue` (timer events, `gameStore.timerSeq`), `stores/gameStore.ts`, `types/index.ts`, `assets/game.css`.
- Tests that will change: `frontend/e2e/real/host-countdown.spec.ts`, `frontend/src/__tests__/countdownArc.test.ts`, the mocked sheriff specs, and every real E2E flow that goes from day to vote.

## Project rules that apply

From `CLAUDE.md` and earlier owner decisions:

- Server-authoritative: no rule in TypeScript.
- Tunables go in `application.yml` under `werewolf.*`, read with no fallback default.
- No `!!` in `src/main` Kotlin; use `?: error("...")`.
- A new Flyway migration gets the next free version number on `origin/main`. Never edit a merged migration. Backend tests run on H2 locally and PostgreSQL in CI: no vendor SQL.
- Concurrency (two people acting at once): a single conditional UPDATE through `JdbcClient` plus a DB constraint. No `FOR UPDATE`, no new `@Transactional` for this.
- Every new `DomainEvent` subclass needs `@JsonTypeName("ClassName")`.
- Update nested Pinia state through a store action with object spread.
- E2E: no fixed sleeps; locate by `data-testid`, never by text; add test ids where missing. CI is about twice as slow as local.
- Type-check with `vue-tsc -b`. `i18nParity.test.ts` must pass.
- After a local mocked E2E run, `git restore frontend/e2e/screenshots`.

## Tests

Write the test first for each rule, then the code.

- Backend: one test per rule in the three tables above (who may start, pause, resume, force-end; expiry advances; skip of out or quit seats; order building incl. sheriff-last and wrap; chooser and host proxy; vote gate; self-destruct stop; badge-handover reset; PK order and auto re-vote; first-command-wins).
- Frontend unit: card states, digit roll (which digits change, stagger order), strip classes, button matrix per viewer.
- E2E: add one shared helper that sets the day order and ends every speech, and use it in the existing day-to-vote flows. Extend `host-countdown.spec.ts` to the new rules. Add one real E2E for PK speeches.

## Acceptance

1. Every rule above has a passing test.
2. Backend tests, `vitest`, `vue-tsc -b`, lint, and the E2E wait lint pass. CI is green, including the E2E shards that are not required checks.
3. Prototype check: production build at phone width (417×614 and 375×667) compared with the prototype for the three screens, as a short table of measured points (card height, number size and colour per state, strip line count for 12 and 15 seats, footer pinned, buttons per viewer per state). Report differences; do not hide them.
4. `/help` screenshots retaken and committed.

## Delivery

One PR from a new branch off `origin/main`. Commit in three steps so problems can be located: (A) timer rules, card and sheriff screen; (B) day order, PK speeches and vote gate; (C) removals, `/help`, clean-up. Include this document, the prototype and `docs/investigations/2026-12-17-wolf-master-speech-order-and-spectators.md` in the PR.
