# Failure table

Code that has **async calls and local state** (or money, or two callers at the same time) must have a row here for each way it can fail. The table is written **before** the code, the tests are written from the table, and the table is updated in the same change as the code. The rule is in `CLAUDE.md` ("Failure table" and "Test-driven development").

How to read a row:

- **Case** — what goes wrong. Each unit answers the same six questions: the call **fails**, is **slow**, answers arrive **out of order**, the owner is **torn down** in the middle, **two at once**, and **wrong caller or wrong moment**.
- **Required behaviour** — what the user must see, in one sentence.
- **Proof** — the test that fails when the behaviour breaks, as `` `file › test name` ``. `ACCEPTED — reason` means the owner agreed to leave it.

`frontend/src/__tests__/failureTable.test.ts` reads this file and fails when a row has no proof, or names a test that does not exist. A unit that is not listed here has no failure table: add it before you change it.

Paths are from the repository root. `FE` = `frontend/src/__tests__`, `BE` = `backend/src/test/kotlin/com/werewolf`.

## Day notes — `frontend/src/components/PlayerNotesSheet.vue`

Rule: my notes = the list the backend last sent, with my own saves of this mount laid over it. My saves win.

Lifecycle that matters: `GameView` keys `DayPhase` on `subPhase-dayNumber`, so this component is destroyed and created again every time the host changes the day sub-phase.

Links (change these together; see `CLAUDE.md`, "Linked changes"):

- The overview button in `DayPhase.vue`, the sheet title and the `/help` text carry the same name (`notes.overviewTitle`, or `notes.mine` in a room with perks off). The sheet tells the button which one through the `available` event.
- The count on the button and the mark on an avatar come from the sheet's `noted` event. They change when a note is saved or removed.
- A row in the overview opens that player's page, and that page then has a back button to the overview. A page opened from an avatar has none.
- Notes open only from `DayPhase.vue`. The voting phase and the sheriff election have no entry.
- Help page: `helpContent.ts` (game-flow section), screenshots `day-notes.webp` and `phase-day-reveal.webp` (`scripts/help-screenshots.mjs`).
- Prototype: `design/day-notes-prototype.html`.

| Case | Required behaviour | Proof |
|---|---|---|
| Load fails | Nothing breaks; the next open asks again and shows the notes | `FE/playerNotesSheet.test.ts › a notes load that failed at mount is tried again when the sheet opens` |
| Load is slow, sheet opened first | Today's note appears in the box when the list arrives | `FE/playerNotesSheet.test.ts › slow network: a sheet opened before the notes arrive still gets today's note` |
| Load is slow, I am typing | The list does not replace what I type | `FE/playerNotesSheet.test.ts › a notes list that arrives while I am typing does not replace what I type` |
| Load arrives after my save | Earlier notes show, and my save stays | `FE/playerNotesSheet.test.ts › a notes list that arrives after I saved is merged: earlier notes show, my save stays` |
| Load arrives after my save, list is empty | The box and the avatar mark keep my save | `FE/playerNotesSheet.test.ts › slow network: a notes list that arrives after I saved does not wipe what I wrote` |
| Save fails on close | The sheet stays open once with a message and the text; the next tap gives up | `FE/playerNotesSheet.test.ts › a failed save keeps the sheet open with a message; the next close gives up` |
| Save fails on back | The player page stays once with a message and the text; the next tap gives up | `FE/playerNotesSheet.test.ts › back with a failed save stays on the player page with a message; the next tap gives up` |
| Two saves at once | The second waits for the first, so the backend gets them in order | `FE/playerNotesSheet.test.ts › two saves never overlap: the second waits for the first, so they cannot arrive out of order` |
| Torn down with unsaved text (host changes sub-phase) | The text is sent before the component goes | `FE/playerNotesSheet.test.ts › the day view going away sends the text I have not saved yet` |
| Player changes with unsaved text | The text is saved for the player it was written on | `FE/playerNotesSheet.test.ts › switching player saves the unsaved text for the player it was written on` |
| A save sent at teardown lands after the night began | The note is stored under the new day | ACCEPTED — the backend stamps the day at save time; the window is one request at the moment the host starts the night |
| Typing right after the sheet opens | The text is kept (found by a browser test, not a unit test) | `frontend/e2e/player-notes.spec.ts › a note written on a player is saved, marked on the avatar and listed in the overview` |

## Vote view in the sheet — `frontend/src/components/PlayerNotesSheet.vue`

Rule: only the answer to the newest request counts, and a failed request keeps the view already held.

Links:

- One thing, one name: the perk is 投票傾向 (`V50` and `E2ePerkSeeder` name 投票倾向, mock data, the `/help` sub-title, the account perk history). The block on a player page is 他的投票傾向 (`notes.insightTitle`). 投票記錄 is a different, older thing: the vote history on the role card (`voteHistory`).
- The locked block is one component, `InsightLock.vue`, used on the player page and in the overview. Unlocking in either place unlocks both, and refreshes the coin balance.
- The 付費專享 tag is on every paid part: the vote block, the vote next to a note, the ranking.
- The price is never written in text: it comes from the view (`price`) and, on `/help`, from `/api/help/facts`.

| Case | Required behaviour | Proof |
|---|---|---|
| View request fails | A buyer keeps the unlocked view | `FE/playerNotesSheet.test.ts › a failed vote-view load keeps the view I already have` |
| A view asked before the purchase answers after it | The block stays unlocked | `FE/playerNotesSheet.test.ts › a view asked for before the purchase cannot lock the block again` |
| One tap on unlock | Nothing is charged; the button asks first | `FE/playerNotesSheet.test.ts › pays only on the second tap, then shows the real votes` |
| Unlock is refused: too few coins | A message, and the block stays locked | `FE/playerNotesSheet.test.ts › too few coins: says so and stays locked` |
| Not paid | Fixed fake rows only; no real vote, ally or ranking on screen | `FE/playerNotesSheet.test.ts › unpaid: shows the lure and no real vote rows` |
| Room with perks off | No vote block, and the overview is only notes | `FE/playerNotesSheet.test.ts › a room with perks off: the overview is only my notes, under its old name` |

## Buying 投票倾向 — `backend/.../service/VoteInsightService.kt` (`unlock`)

Rule: pay first, then write the purchase row. Nothing is readable before the row exists. Every failure after the payment pays it back.

| Case | Required behaviour | Proof |
|---|---|---|
| Too few credits | No charge, no row, still locked | `BE/integration/VoteInsightServiceIntegrationTest.kt › too few credits - no charge and still locked` |
| Failed unlock | No purchase row exists at any moment | `BE/integration/VoteInsightServiceIntegrationTest.kt › nothing is readable before the payment - a failed unlock leaves no row at any moment` |
| Row write fails after the payment | The credits come back and the error is reported | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a database failure while writing the purchase pays the credits back and reports the error` |
| Second tap, one after the other | No second charge | `BE/integration/VoteInsightServiceIntegrationTest.kt › unlock charges once and shows who voted for me on earlier days only` |
| Two unlocks at the same moment | One charge, one row | `BE/integration/VoteInsightServiceIntegrationTest.kt › Postgres - two unlocks at the same moment charge once` |
| The database refuses the twin row | It is refused as the exception the code refunds on | `BE/integration/VoteInsightServiceIntegrationTest.kt › Postgres - a second live purchase row for the same player and game is refused as a data integrity violation` |
| The twin is refused | Its payment comes back, with no error to the player | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a parallel twin purchase is paid back without an error` |
| Bought through the old room endpoint | Refused; it would be refunded at game end and so be free | `BE/integration/VoteInsightServiceIntegrationTest.kt › the room perk endpoint does not sell vote insight` |
| Caller is not in the game | 403 on every endpoint | `BE/integration/controller/GameNotesControllerTest.kt › a user outside the game gets 403 on every endpoint` |
| Game cancelled after the purchase | Refunded; a finished game keeps the credits | `BE/integration/VoteInsightServiceIntegrationTest.kt › settlement keeps the credits on a finished game and refunds a cancelled one` |
| Perk switched off after the purchase | The buyer keeps the view | `BE/integration/VoteInsightServiceIntegrationTest.kt › a buyer keeps the view when the perk is switched off after the purchase` |
| Process dies between the payment and the row | Paid, not unlocked; only the ledger row remains | ACCEPTED — owner decision: no transaction; the other order would give a free unlock |
| Unlock at the instant the game ends | Charged for a finished game | ACCEPTED — a window of milliseconds, same family as the row above |
| Two buyers in one room | Both succeed (the one-per-room index leaves this perk out) | ACCEPTED — checked by hand on a Postgres built from V1–V50; an automated test would create the room index on the shared CI database, where rows of other tests can break it |

## What the vote view may show — `backend/.../service/VoteInsightService.kt` (`view`)

Rule: only votes every player has already seen, and nothing but the round count before payment.

| Case | Required behaviour | Proof |
|---|---|---|
| Not paid | Round count only; no votes, allies or threats in the answer | `BE/integration/VoteInsightServiceIntegrationTest.kt › the locked view carries no votes, allies or threats` |
| Today's exile vote | Hidden until the next day | `BE/integration/VoteInsightServiceIntegrationTest.kt › unlock charges once and shows who voted for me on earlier days only` |
| Game ended in the middle of a vote | That day's votes stay hidden | `BE/integration/VoteInsightServiceIntegrationTest.kt › a game that ended in the middle of a vote still hides that day's votes` |
| Sheriff election still running | Its votes are hidden | `BE/integration/VoteInsightServiceIntegrationTest.kt › sheriff votes stay hidden while the election runs` |
| Sheriff election cut short in its vote | Its votes never show | `BE/integration/VoteInsightServiceIntegrationTest.kt › an election cut short in its vote never shows its votes, even in the day phase` |
| A sheriff vote for the viewer | Not counted as a threat | `BE/integration/VoteInsightServiceIntegrationTest.kt › threats - who voted to exile me, most first, and a sheriff vote for me is not a threat` |
| A tied day | Only the re-vote shows | ACCEPTED — existing code deletes the first round when the re-vote starts |

## Notes store — `backend/.../service/GameNotesService.kt`

Rule: one note per author, target and day, kept in memory.

| Case | Required behaviour | Proof |
|---|---|---|
| Another player asks for my notes | They get only their own | `BE/integration/VoteInsightServiceIntegrationTest.kt › notes are kept per target and day, and an earlier day stays as written` |
| Note on myself, on a stranger, or too long | Rejected | `BE/integration/VoteInsightServiceIntegrationTest.kt › a note on myself, on a stranger or too long is rejected, and blank text removes it` |
| Backend restarts | All notes are lost | ACCEPTED — owner decision: memory only |
| Many games | Notes are never evicted | ACCEPTED — a few KB per game; marked `shortcut:` in the code |
