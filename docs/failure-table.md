# Failure table

Code that has **async calls and local state** (or money, or two callers at the same time) must have a row here for each way it can fail. The table is written **before** the code, the tests are written from the table, and the table is updated in the same change as the code. The rules are in `CLAUDE.md`: "Failure table", "Linked changes" and "Test-driven development".

How to read a row:

- **Kind** — which question the row answers. Every unit answers all six: `fails` (the call fails), `slow` (it is slow), `order` (answers or writes arrive out of order), `teardown` (the owner goes away in the middle), `two-at-once`, `wrong-caller` (wrong caller or wrong moment). `rule` is for other behaviour the unit must keep.
- **Case** — what happens.
- **Required behaviour** — what the user must see, in one sentence.
- **Proof** — one of:
  - `` `file › test name` `` — the test that fails when the behaviour breaks;
  - `ACCEPTED (owner YYYY-MM-DD) — reason` — the owner decided to leave it. Only the owner accepts;
  - `OPEN — needs the owner: reason` — a known gap that nobody has decided yet;
  - `N/A — reason` — this kind cannot happen in this unit.

`frontend/src/__tests__/failureTable.test.ts` reads this file. It fails when a row has no valid proof, when a named test is not declared in the named file, or when a unit does not answer all six kinds. It cannot check that a row is true: break the code on purpose and watch the named test go red.

Paths are from the repository root. `FE` = `frontend/src/__tests__`, `BE` = `backend/src/test/kotlin/com/werewolf`. The two `Postgres - …` tests skip on H2 and run in CI; to run them here, start a Postgres 16 and set `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` as `.github/workflows/ci.yml` does.

## Day notes — `frontend/src/components/PlayerNotesSheet.vue`

Rule: my notes = the list the backend last sent, with my own saves of this mount laid over it. My saves win. Saves go one at a time.

Lifecycle that matters: `GameView` keys `DayPhase` on `subPhase-dayNumber`, so this component is destroyed and created again every time the host changes the day sub-phase.

Links (change these together; see `CLAUDE.md`, "Linked changes"):

- The overview button in `DayPhase.vue`, the sheet title and the `/help` text carry the same name (`notes.overviewTitle`, or `notes.mine` in a room with perks off). The sheet tells the button which one through the `available` event.
- The count on the button and the mark on an avatar come from the sheet's `noted` event. They change when a note is saved or removed.
- A row in the overview opens that player's page, and that page then has a back button to the overview. A page opened from an avatar has none.
- Notes open only from `DayPhase.vue`. The voting phase and the sheriff election have no entry.
- Help page: `helpContent.ts` (game-flow section), screenshots `day-notes.webp` and `phase-day-reveal.webp` (`scripts/help-screenshots.mjs`).
- Prototype: `design/day-notes-prototype.html`.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Load fails | Nothing breaks; the next open asks again and shows the notes | `FE/playerNotesSheet.test.ts › a notes load that failed at mount is tried again when the sheet opens` |
| fails | Save fails on close | The sheet stays open once with a message and the text; the next tap gives up | `FE/playerNotesSheet.test.ts › a failed save keeps the sheet open with a message; the next close gives up` |
| fails | Save fails on back | The player page stays once with a message and the text; the next tap gives up | `FE/playerNotesSheet.test.ts › back with a failed save stays on the player page with a message; the next tap gives up` |
| slow | Load is slow, sheet opened first | Today's note appears in the box when the list arrives | `FE/playerNotesSheet.test.ts › slow network: a sheet opened before the notes arrive still gets today's note` |
| slow | Load is slow, I am typing | The list does not replace what I type | `FE/playerNotesSheet.test.ts › a notes list that arrives while I am typing does not replace what I type` |
| slow | Save is slow on close | The sheet closes only when the text is stored | `FE/playerNotesSheet.test.ts › a slow save keeps the sheet open until the text is stored` |
| slow | I type while a save is on its way | The later text is saved too before the sheet closes | `FE/playerNotesSheet.test.ts › text typed while a save is on its way is saved too before the sheet closes` |
| order | A list arrives after my save | Earlier notes show, and my save stays | `FE/playerNotesSheet.test.ts › a notes list that arrives after I saved is merged: earlier notes show, my save stays` |
| order | An empty list arrives after my save | The box and the avatar mark keep my save | `FE/playerNotesSheet.test.ts › slow network: a notes list that arrives after I saved does not wipe what I wrote` |
| order | Two lists arrive out of order | The one asked for last wins | `FE/playerNotesSheet.test.ts › two note lists out of order: the one asked for last wins` |
| two-at-once | Two saves | The second waits for the first, so the backend gets them in order | `FE/playerNotesSheet.test.ts › two saves never overlap: the second waits for the first, so they cannot arrive out of order` |
| teardown | Torn down with unsaved text (host changes sub-phase) | The text is sent before the component goes | `FE/playerNotesSheet.test.ts › the day view going away sends the text I have not saved yet` |
| teardown | Torn down while a save is on its way | The last save waits for it; never two at once | `FE/playerNotesSheet.test.ts › the save at teardown waits for a save already on its way` |
| teardown | The save sent at teardown lands after the night began | The note is stored under the new day | OPEN — needs the owner: the backend stamps the day at save time; the window is one request at the moment the host starts the night |
| wrong-caller | The player changes with unsaved text | The text is saved for the player it was written on | `FE/playerNotesSheet.test.ts › switching player saves the unsaved text for the player it was written on` |
| wrong-caller | A watcher who is not a player | No notes button and no sheet | `FE/dayPhase.test.ts › a watcher who is not a player gets no notes` |
| rule | I stop typing | The text saves by itself and the sheet says so | `FE/playerNotesSheet.test.ts › typing saves by itself after a short pause and says so` |
| rule | Typing right after the sheet opens | The text is kept (found by a browser test) | `frontend/e2e/player-notes.spec.ts › a note written on a player is saved, marked on the avatar and listed in the overview` |

## Vote view in the sheet — `frontend/src/components/PlayerNotesSheet.vue`, `InsightLock.vue`

Rule: only the answer to the newest request counts, and a failed request keeps the view already held. One tap never pays.

Links:

- One thing, one name: the perk is 投票傾向 (`V50` and `E2ePerkSeeder` name 投票倾向, mock data, the `/help` sub-title and perks-switch line, the account perk history). The block on a player page is 他的投票傾向 (`notes.insightTitle`; en "Their voting tendency"). 投票記錄 as a name is a different, older thing: the vote history on the role card (`voteHistory`). The line 已有 N 輪投票記錄 is the owner's wording and means "vote records", not that feature.
- The locked block is one component, `InsightLock.vue`, used on the player page and in the overview. Unlocking in either place unlocks both, and refreshes the coin balance.
- The 付費專享 tag is on every paid part, locked or not: the vote block header, the vote next to a note, the ranking heading.
- The price is never written in text: it comes from the view (`price`) and, on `/help`, from `/api/help/facts`.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The view request fails | A buyer keeps the unlocked view | `FE/playerNotesSheet.test.ts › a failed vote-view load keeps the view I already have` |
| fails | Unlock is refused: too few coins | A message, and the block stays locked | `FE/playerNotesSheet.test.ts › too few coins: says so and stays locked` |
| fails | Unlock is refused for another reason | A message, and the block stays locked | `FE/playerNotesSheet.test.ts › unlock refused for another reason: a message, and still locked` |
| fails | The answer to a paid unlock is lost | A message now; the next open shows what the backend has | `FE/playerNotesSheet.test.ts › an unlock whose answer was lost: opening again shows what the backend has` |
| slow | The view is slow | The notes work; the block appears when it arrives | `FE/playerNotesSheet.test.ts › the vote view is slow: the notes work, and the block appears when it arrives` |
| order | A view asked before the purchase answers after it | The block stays unlocked | `FE/playerNotesSheet.test.ts › a view asked for before the purchase cannot lock the block again` |
| two-at-once | A tap while the payment is on its way | The button is off; one payment only | `FE/playerNotesSheet.test.ts › the unlock button cannot be tapped again while the payment is on its way` |
| teardown | Torn down while the payment is on its way | Nothing throws; the next mount loads the view | `FE/playerNotesSheet.test.ts › the unlock button cannot be tapped again while the payment is on its way` |
| wrong-caller | One tap on unlock | Nothing is charged; the button asks first | `FE/playerNotesSheet.test.ts › pays only on the second tap, then shows the real votes` |
| wrong-caller | One tap after closing and opening again | Nothing is charged; it asks first once more | `FE/playerNotesSheet.test.ts › closing and opening again asks first once more: one tap never pays` |
| wrong-caller | Not paid | Fixed fake rows only; no real vote, ally or ranking on screen | `FE/playerNotesSheet.test.ts › unpaid: shows the lure and no real vote rows` |
| wrong-caller | Room with perks off | No vote block, and the overview is only notes | `FE/playerNotesSheet.test.ts › a room with perks off: the overview is only my notes, under its old name` |
| rule | Unlock succeeds | The coin balance is read again | `FE/playerNotesSheet.test.ts › unlock refreshes the coin balance` |
| rule | The block is locked | Its header shows the 付費專享 tag and the price | `FE/playerNotesSheet.test.ts › the locked block header carries the 付費專享 tag and the price` |
| rule | An exile vote on me | Shown as a threat; a sheriff vote for me as support | `FE/playerNotesSheet.test.ts › an exile vote on me shows as a threat, in the threat colour` |

## Day view state — `frontend/src/components/DayPhase.vue`

Rule: the avatar marks, the count and the overview button's name are what the notes sheet last reported, kept per game across rebuilds of this component.

Links:

- The language flag in `.day-header` sits next to the timer (`assets/game.css`). The same rule serves `DayPhase` and the three `VotingPhase` headers. The sheriff header is separate: measured at 417 px and 360 px, the flag there already sits next to the right group (19 px), and moving it made the wrapped row worse, so it is left as it is.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| teardown | Rebuilt when the host changes the sub-phase | The marks, the count and the name are there at once | `FE/dayPhase.test.ts › rebuilt on a sub-phase change: the marks, the count and the name are there at once` |
| fails | The loads fail after a rebuild | The marks, the count and the name keep their last known value | `FE/dayPhase.test.ts › rebuilt on a sub-phase change: the marks, the count and the name are there at once` |
| slow | The loads are slow after a rebuild | Same: the last known value shows until they answer | `FE/dayPhase.test.ts › rebuilt on a sub-phase change: the marks, the count and the name are there at once` |
| order | Events out of order | Not possible | N/A — it stores the last event of one child, and the child orders its own answers |
| two-at-once | Two sheets | Not possible | N/A — one sheet per day view |
| wrong-caller | A watcher who is not a player | No notes button and no sheet | `FE/dayPhase.test.ts › a watcher who is not a player gets no notes` |
| rule | The game has the paid part | The overview button is named 筆記與票型 | `FE/dayPhase.test.ts › the overview button is named 筆記與票型 when the game has the paid part` |
| rule | Tap on an avatar | Another player opens my notes on them; my own does nothing | `FE/dayPhase.test.ts › tapping another player opens my notes on them; tapping myself does nothing` |
| rule | I have notes | Those players are marked and counted on the button | `FE/dayPhase.test.ts › marks the players I have notes on and counts them on the overview button` |
| rule | The day and voting headers | The language flag is next to the timer, not in the middle | `frontend/e2e/day-header-flag.spec.ts › day header: the flag is next to the timer, not in the middle` |

## Buying 投票倾向 — `backend/.../service/VoteInsightService.kt` (`unlock`)

Rule: pay first, then write the purchase row. Nothing is readable before the row exists. A failed row write pays the credits back.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Too few credits | No charge, no row, still locked | `BE/integration/VoteInsightServiceIntegrationTest.kt › too few credits - no charge and still locked` |
| fails | The payment is refused | No purchase row is written | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a refused payment writes no purchase row` |
| fails | The row write fails after the payment | The credits come back and the error is reported | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a database failure while writing the purchase pays the credits back and reports the error` |
| fails | The row is refused by a constraint that is not a twin purchase | The credits come back and the error is reported | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a constraint failure that is not a twin purchase is paid back and reported` |
| fails | The refund itself fails | Paid, not unlocked, error reported; the ledger keeps the payment | OPEN — needs the owner: no retry of a failed refund exists |
| slow | A slow database | Only the answer is late | N/A — each call is one short sequence and keeps no state between calls |
| order | Payment and row | The payment comes first | `BE/unit/service/VoteInsightUnlockRefundTest.kt › the payment comes before the purchase row` |
| order | A failed unlock | No purchase row is left | `BE/integration/VoteInsightServiceIntegrationTest.kt › nothing is readable before the payment - a failed unlock leaves no row at any moment` |
| two-at-once | A second tap, one after the other | No second charge | `BE/integration/VoteInsightServiceIntegrationTest.kt › unlock charges once and shows who voted for me on earlier days only` |
| two-at-once | Two unlocks at the same moment | One charge, one row | `BE/integration/VoteInsightServiceIntegrationTest.kt › Postgres - two unlocks at the same moment charge once` |
| two-at-once | The database meets a twin row | It is refused as the exception the code handles | `BE/integration/VoteInsightServiceIntegrationTest.kt › Postgres - a second live purchase row for the same player and game is refused as a data integrity violation` |
| two-at-once | The twin is refused | Its payment comes back, with no error to the player | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a parallel twin purchase is paid back without an error` |
| two-at-once | Two buyers in one room | Both succeed (the one-per-room index leaves this perk out) | OPEN — needs the owner: checked by hand on a Postgres built from V1–V50; an automated test would create the room index on the shared CI database, where rows of other tests can break it |
| teardown | The process dies between the payment and the row | Paid, not unlocked; only the ledger row remains | OPEN — needs the owner: there is no transaction by the project's concurrency rule; the other order would give a free unlock |
| wrong-caller | Bought through the old room endpoint | Refused; it would be refunded at game end and so be free | `BE/integration/VoteInsightServiceIntegrationTest.kt › the room perk endpoint does not sell vote insight` |
| wrong-caller | Seen or withdrawn through the room | Not listed in the room view; withdraw is refused | `BE/integration/VoteInsightServiceIntegrationTest.kt › the room view never lists a vote insight purchase, and the room endpoint cannot withdraw it` |
| wrong-caller | The room perk catalog | The perk is not in it | `BE/integration/VoteInsightServiceIntegrationTest.kt › vote insight is not in the room catalog` |
| wrong-caller | The caller is not in the game | 403 on every endpoint | `BE/integration/controller/GameNotesControllerTest.kt › a user outside the game gets 403 on every endpoint` |
| wrong-caller | The game is over | Refused; nothing is charged | `BE/integration/VoteInsightServiceIntegrationTest.kt › unlock on a finished game is refused and charges nothing` |
| wrong-caller | The room has perks off | Refused; nothing is charged | `BE/integration/VoteInsightServiceIntegrationTest.kt › a room with perks off has no vote insight` |
| wrong-caller | Unlock at the instant the game ends | Charged for a finished game | OPEN — needs the owner: a window of milliseconds between the check and the payment |
| rule | The game is cancelled after the purchase | Refunded; a finished game keeps the credits | `BE/integration/VoteInsightServiceIntegrationTest.kt › settlement keeps the credits on a finished game and refunds a cancelled one` |
| rule | A refunded purchase | It no longer unlocks | `BE/integration/VoteInsightServiceIntegrationTest.kt › a purchase refunded with a cancelled game no longer unlocks` |
| rule | The perk is switched off after the purchase | The buyer keeps the view | `BE/integration/VoteInsightServiceIntegrationTest.kt › a buyer keeps the view when the perk is switched off after the purchase` |
| rule | HTTP answer for too few credits | 400 with the code the client translates | `BE/integration/controller/GameNotesControllerTest.kt › unlock with too few credits is 400 INSUFFICIENT_CREDITS and stays locked` |

## What the vote view may show — `backend/.../service/VoteInsightService.kt` (`view`)

Rule: only votes every player has already seen, and nothing but the round count before payment.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| wrong-caller | Not paid | Round count only; no votes, allies or threats in the answer | `BE/integration/VoteInsightServiceIntegrationTest.kt › the locked view carries no votes, allies or threats` |
| wrong-caller | The caller is not in the game | Refused | `BE/integration/VoteInsightServiceIntegrationTest.kt › a user outside the game is refused` |
| order | Today's exile vote | Hidden until the next day | `BE/integration/VoteInsightServiceIntegrationTest.kt › unlock charges once and shows who voted for me on earlier days only` |
| order | The game ended in the middle of a vote | That day's votes stay hidden | `BE/integration/VoteInsightServiceIntegrationTest.kt › a game that ended in the middle of a vote still hides that day's votes` |
| order | The sheriff election is still running | Its votes are hidden | `BE/integration/VoteInsightServiceIntegrationTest.kt › sheriff votes stay hidden while the election runs` |
| order | The sheriff election was cut short in its vote | Its votes never show | `BE/integration/VoteInsightServiceIntegrationTest.kt › an election cut short in its vote never shows its votes, even in the day phase` |
| fails | A read fails | An error answer; nothing is stored | N/A — the view only reads |
| slow | A slow read | Only the answer is late | N/A — the view only reads |
| two-at-once | Two reads | Independent | N/A — the view only reads |
| teardown | The process stops | Nothing to lose | N/A — the view keeps no state |
| rule | A tied sheriff election | Its votes show, as on every player's screen | `BE/integration/VoteInsightServiceIntegrationTest.kt › a tied sheriff election shows its votes like a finished one` |
| rule | A finished sheriff election | Each player's vote shows, or that they abstained | `BE/integration/VoteInsightServiceIntegrationTest.kt › sheriff votes show once the election result was shown, with who each player voted for` |
| rule | A sheriff vote for the viewer | Not counted as a threat | `BE/integration/VoteInsightServiceIntegrationTest.kt › threats - who voted to exile me, most first, and a sheriff vote for me is not a threat` |
| rule | Many threats and allies | Three threats and two allies at most, ties in seat order | `BE/integration/VoteInsightServiceIntegrationTest.kt › threats stop at three and allies at two, ties in seat order` |
| rule | An abstention | It matches no ally | `BE/integration/VoteInsightServiceIntegrationTest.kt › allies - who voted the same way most often, and an abstention matches no one` |
| rule | Order of a player's votes | Oldest first | `BE/integration/VoteInsightServiceIntegrationTest.kt › a player's votes come oldest first - sheriff election, then each day` |
| rule | A tied (PK) day | Only the re-vote shows | OPEN — needs the owner: existing code deletes the first round when the re-vote starts |

## Notes store — `backend/.../service/GameNotesService.kt`

Rule: one note per author, target and day, kept in memory. Only the author reads it.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| wrong-caller | Another player asks for my notes | They get only their own | `BE/integration/VoteInsightServiceIntegrationTest.kt › notes are kept per target and day, and an earlier day stays as written` |
| wrong-caller | A note on myself, on a stranger, or too long | Rejected; a note of exactly the limit is taken | `BE/integration/VoteInsightServiceIntegrationTest.kt › a note on myself, on a stranger or too long is rejected, and blank text removes it` |
| wrong-caller | The caller is not in the game | 403 | `BE/integration/controller/GameNotesControllerTest.kt › a user outside the game gets 403 on every endpoint` |
| wrong-caller | A save at night, in the vote or after the game | The note is stored | OPEN — needs the owner: the API takes a note in any phase; the UI offers it only in the day phase |
| two-at-once | Two notes saved at the same moment | Both are kept | `BE/integration/VoteInsightServiceIntegrationTest.kt › two notes saved at the same moment are both kept` |
| order | Two saves of one note | The last write wins | N/A — the client sends its saves one at a time (see the day notes unit) |
| fails | A write fails | Not possible after the checks | N/A — memory only |
| slow | A slow write | Not possible | N/A — memory only |
| teardown | The backend restarts | All notes are lost | ACCEPTED (owner 2026-12-17) — memory only; the game is broken by a restart anyway |
| rule | Many games | Notes are never evicted | OPEN — needs the owner: a few KB per game; marked `shortcut:` in the code |
| rule | HTTP contract | A note is saved and read back; a rejected one is 400 with a code | `BE/integration/controller/GameNotesControllerTest.kt › a note is saved and read back, and a note on myself is 400 NOTE_REJECTED` |
