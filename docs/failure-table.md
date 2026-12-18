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
| teardown | The save sent at teardown lands after the night began | It carries the day it was written on, so the backend stores it under that day | `FE/playerNotesSheet.test.ts › a save carries the day the text was written on, also when it is sent at teardown` |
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
- The shortfall error sits below the lock overlay (inside it, a long line was cut off), with 去充值 → `BuyCreditsSheet` (in game mode). Same text and button as the room perk refusal (`buy.short`, `buy.topUp`).

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The view request fails | A buyer keeps the unlocked view | `FE/playerNotesSheet.test.ts › a failed vote-view load keeps the view I already have` |
| fails | Unlock is refused: too few coins | 「金幣不足，還差 ◈N」 from the balance the server has now, and the block stays locked | `FE/playerNotesSheet.test.ts › too few coins: says how many are missing from the server balance and stays locked` |
| fails | Too few coins | A 去充值 button opens the buy sheet for the price, in game mode | `FE/playerNotesSheet.test.ts › too few coins: 去充值 opens the buy sheet for the price, in game mode` |
| fails | Refused for another reason | No 去充值 | `FE/playerNotesSheet.test.ts › other unlock failures show no 去充值` |
| order | Refused for too few coins, but the balance read after it already covers the price (a top-up landed) | 「解鎖失敗，請再試一次」, no 去充值 | `FE/playerNotesSheet.test.ts › too few coins, but the server balance now covers the price: asks to try again, no 去充值` |
| rule | Back from a top-up | The usual two taps unlock and show the view; no gate on a balance kept in the browser | `FE/playerNotesSheet.test.ts › back from a top-up: the usual two taps unlock and show the view at once` |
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

Rule: the payment is the purchase. `WalletService.debit` takes the credits and writes the ledger row in one database transaction, so the two are never apart. The purchase row (`perk_activations`) is written after the payment and can always be written again from the ledger. Nothing is paid back in this path, because nothing can be half done.

Links:

- Two indexes of `V50` guard it: `ux_one_vote_insight_spend` (one payment per player and game, on `credit_transactions`) and `ux_one_vote_insight_per_player` (one purchase row). Both are checked on Postgres by `FlywayMigrationsIntegrationTest`, which runs the real migrations.
- The ledger row of the payment points at the purchase row (`perk_activation_id`), as for every other perk; `unreturnedSpendTimesSince` (self refund) pairs a refund with its payment through it.
- `PerkSettlementService.settleForGame` calls `recordPaidPurchases` first, so a payment whose row was lost is settled like the others.
- Money events are logged. The prod profile writes a log file (`logging.file.name`, `LOG_FILE`) and `docker-compose.yml` keeps its folder on the volume `backend-logs`. Production on the owner's machine uses its own compose file: the same volume line belongs there.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Too few credits | No charge, no row, still locked | `BE/integration/VoteInsightServiceIntegrationTest.kt › too few credits - no charge and still locked` |
| fails | The payment is refused | No purchase row is written | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a refused payment writes no purchase row` |
| fails | The purchase row cannot be written after the payment | The error is reported; the payment stands and nothing is paid back; the next view writes the row | `BE/unit/service/VoteInsightUnlockRefundTest.kt › the purchase row cannot be written after the payment - the error is reported and the payment stands` |
| slow | A slow database | Only the answer is late | N/A — each call is one short sequence and keeps no state between calls |
| order | Payment and row | The payment comes first | `BE/unit/service/VoteInsightUnlockRefundTest.kt › the payment comes before the purchase row` |
| order | A failed unlock | No purchase row is left | `BE/integration/VoteInsightServiceIntegrationTest.kt › nothing is readable before the payment - a failed unlock leaves no row at any moment` |
| two-at-once | A second tap, one after the other | No second charge | `BE/integration/VoteInsightServiceIntegrationTest.kt › unlock charges once and shows who voted for me on earlier days only` |
| two-at-once | Two unlocks at the same moment | One charge, one row | `BE/integration/VoteInsightServiceIntegrationTest.kt › Postgres - two unlocks at the same moment charge once` |
| two-at-once | A twin payment | Refused by the ledger; no charge, no error, nothing to pay back | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a parallel twin payment is refused by the ledger - no charge, no error, nothing paid back` |
| two-at-once | A twin purchase row | The row of the other request stands; no error | `BE/unit/service/VoteInsightUnlockRefundTest.kt › a twin purchase row is not an error` |
| two-at-once | The database meets a twin row | It is refused as the exception the code handles | `BE/integration/VoteInsightServiceIntegrationTest.kt › Postgres - a second live purchase row for the same player and game is refused as a data integrity violation` |
| two-at-once | The guards in the real schema; two buyers in one room | One payment and one row per player and game; two players of a room both hold it; other perks stay one per room | `BE/integration/FlywayMigrationsIntegrationTest.kt › V50 sells vote insight to many players of a room, once each, and keeps other perks one per room` |
| teardown | The process dies between the payment and the purchase row | The next view writes the row from the ledger and unlocks; no second charge | `BE/integration/VoteInsightServiceIntegrationTest.kt › the process died after the payment - the next view writes the purchase row and unlocks, with no second charge` |
| teardown | The same, and the game is cancelled before any view | The payment is paid back by settlement | `BE/integration/VoteInsightServiceIntegrationTest.kt › a cancelled game pays back a payment whose purchase row was never written` |
| wrong-caller | Bought through the old room endpoint | Refused; it would be refunded at game end and so be free | `BE/integration/VoteInsightServiceIntegrationTest.kt › the room perk endpoint does not sell vote insight` |
| wrong-caller | Seen or withdrawn through the room | Not listed in the room view; withdraw is refused | `BE/integration/VoteInsightServiceIntegrationTest.kt › the room view never lists a vote insight purchase, and the room endpoint cannot withdraw it` |
| wrong-caller | The room perk catalog | The perk is not in it | `BE/integration/VoteInsightServiceIntegrationTest.kt › vote insight is not in the room catalog` |
| wrong-caller | The caller is not in the game | 403 on every endpoint | `BE/integration/controller/GameNotesControllerTest.kt › a user outside the game gets 403 on every endpoint` |
| wrong-caller | The game is over | Refused; nothing is charged | `BE/integration/VoteInsightServiceIntegrationTest.kt › unlock on a finished game is refused and charges nothing` |
| wrong-caller | The room has perks off | Refused; nothing is charged | `BE/integration/VoteInsightServiceIntegrationTest.kt › a room with perks off has no vote insight` |
| wrong-caller | Unlock at the instant the game ends | Charged for a finished game | ACCEPTED (owner 2026-12-18) — the owner said to change it only if simple; it is not: the game-over check and the payment would have to be one atomic step, or a new refund path added. The window is milliseconds |
| rule | The game is cancelled after the purchase | Refunded; a finished game keeps the credits | `BE/integration/VoteInsightServiceIntegrationTest.kt › settlement keeps the credits on a finished game and refunds a cancelled one` |
| rule | A refunded purchase | It no longer unlocks | `BE/integration/VoteInsightServiceIntegrationTest.kt › a purchase refunded with a cancelled game no longer unlocks` |
| rule | The perk is switched off after the purchase | The buyer keeps the view | `BE/integration/VoteInsightServiceIntegrationTest.kt › a buyer keeps the view when the perk is switched off after the purchase` |
| rule | The ledger | The payment's row points at the purchase row | `BE/integration/VoteInsightServiceIntegrationTest.kt › the payment's ledger row points at the purchase row` |
| rule | The log of money events | It is written to a file on a volume that outlives the container | `BE/unit/config/ProdLogFileTest.kt › docker compose keeps the folder of that log file on a named volume` |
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
| rule | A tied (PK) day | Only the re-vote shows | ACCEPTED (owner 2026-12-18) — keep as it is: existing code deletes the first round when the re-vote starts |

## Notes store — `backend/.../service/GameNotesService.kt`

Rule: one note per author, target and day, kept in memory. Only the author reads it. A note is stored under the day the client says it was written on, and only today or the day that just ended can be written.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| wrong-caller | Another player asks for my notes | They get only their own | `BE/integration/VoteInsightServiceIntegrationTest.kt › notes are kept per target and day, and an earlier day stays as written` |
| wrong-caller | A note on myself, on a stranger, or too long | Rejected; a note of exactly the limit is taken | `BE/integration/VoteInsightServiceIntegrationTest.kt › a note on myself, on a stranger or too long is rejected, and blank text removes it` |
| wrong-caller | The caller is not in the game | 403 | `BE/integration/controller/GameNotesControllerTest.kt › a user outside the game gets 403 on every endpoint` |
| order | A save for the day that just ended arrives in the night after it | Stored under the day it was written on | `BE/integration/VoteInsightServiceIntegrationTest.kt › a save sent as the day ended and received in the night after is stored under the day it was written on` |
| wrong-caller | A save for any other day | Rejected: an earlier day cannot be rewritten later | `BE/integration/VoteInsightServiceIntegrationTest.kt › a save for any other day is rejected - an earlier day cannot be rewritten later` |
| wrong-caller | A save for the current day in the voting phase or after the game | The note is stored | ACCEPTED (owner 2026-12-18) — keep as it is: the API takes today's note in any phase; the UI offers it only in the day phase |
| two-at-once | Two notes saved at the same moment | Both are kept | `BE/integration/VoteInsightServiceIntegrationTest.kt › two notes saved at the same moment are both kept` |
| fails | A write fails | Not possible after the checks | N/A — memory only |
| slow | A slow write | Not possible | N/A — memory only |
| teardown | The backend restarts | All notes are lost | ACCEPTED (owner 2026-12-17) — memory only; the game is broken by a restart anyway |
| rule | Many games | Notes are never evicted | ACCEPTED (owner 2026-12-18) — keep as it is: a few KB per game; marked `shortcut:` in the code |
| rule | HTTP contract | A note is saved and read back; a rejected one is 400 with a code | `BE/integration/controller/GameNotesControllerTest.kt › a note is saved and read back, and a note on myself is 400 NOTE_REJECTED` |

## Buy sheet — `frontend/src/components/BuyCreditsSheet.vue`

Rule: one tap on a pack sends at most one checkout request, and the page leaves for Stripe only with a URL the backend returned while the sheet is still open. A guest sees the sheet but never sends a checkout request.

Lifecycle that matters: the sheet is opened from the lobby, the account page, the room (点将卡 and 道具) and the game (投票傾向 inside `PlayerNotesSheet`). `GameView` rebuilds `DayPhase` (and so the notes sheet) on every day sub-phase change, so the buy sheet can be destroyed while a checkout request is in flight.

Links:

- Entries: lobby `buy-credits-toggle`, account (new), `RolePickPanel` `role-pick-topup-*` (now opens the sheet, not `/account`), room perk error (new), `InsightLock` error (new). Prototype: `design/topup-entry-prototype.html`.
- Guest block: same text as today (`lobby.guestBuy`); backend refuses too (`PaymentService` `guest:` check).
- Names: 「充值」「去充值」「充值金幣」 in `zh.ts` and `en.ts`; `/help` section 7 (`helpContent.ts`, `buy-packs.webp`, `buy-terms.webp` via `scripts/help-screenshots.mjs`).
- The old inline lobby sheet is replaced by this component; the test ids `buy-credits-toggle`, `buy-sheet`, `buy-value`, `buy-terms-line` are kept (`e2e/payment/payment-flow.spec.ts`, `scripts/help-screenshots.mjs`).
- Callers: `LobbyView` and `AccountView` (＋ 充值, `buy.open`), `RoomView` (点将卡 `topUp` event and the perk refusal), `PlayerNotesSheet` (in game mode). The perk refusal has its own unit below.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Products fail to load | A message and a retry; no pack buttons | `FE/BuyCreditsSheet.test.ts › products that fail to load show a message and a retry` |
| fails | Checkout call fails | A message; the sheet stays open and the packs can be tapped again | `FE/BuyCreditsSheet.test.ts › a failed checkout shows a message and enables the packs again` |
| slow | Checkout is slow | Packs are disabled while it waits | `FE/BuyCreditsSheet.test.ts › packs are disabled while a checkout is in flight` |
| order | Products of an earlier open arrive after a new open | The newest answer is shown | N/A — each open mounts a new sheet with its own list; an earlier sheet's answer lands on that unmounted sheet |
| teardown | Sheet closed or destroyed while checkout is in flight | The page does not leave for Stripe | `FE/BuyCreditsSheet.test.ts › a checkout that answers after the sheet closed does not leave the page` |
| two-at-once | Double tap on a pack | One checkout request | `FE/BuyCreditsSheet.test.ts › a double tap sends one checkout request` |
| wrong-caller | Guest opens the sheet | The guest note, no packs, no checkout request | `FE/BuyCreditsSheet.test.ts › a guest sees the note and sends no checkout request` |
| wrong-caller | Guest in the lobby | Sees ＋ 充值; the sheet blocks them | `FE/LobbyViewCredits.test.ts › a guest sees the ＋ 充值 button; the sheet shows the guest note and no packs` |
| wrong-caller | Guest calls checkout directly | 403 | `BE/integration/PaymentCheckoutIntegrationTest.kt › guest checkout is 403` |
| rule | Opened for a shortfall | Shows the balance and 「還差 ◈N」 | `FE/BuyCreditsSheet.test.ts › opened for a price it shows how much is missing` |
| rule | In a game | Says the seat is kept and to tap 返回遊戲 after paying | `FE/BuyCreditsSheet.test.ts › in a game it says the seat is kept and how to come back` |
| rule | Account page | ＋ 充值 next to the balance opens the sheet, for a guest too | `FE/AccountView.test.ts › the ＋ 充值 button next to the balance opens the buy sheet, for a guest too` |
| rule | Room 点将卡 | 去充值 under a card opens the sheet for that card's price, not `/account` | `FE/RolePickPanel.test.ts › renders the top-up link outside the card button; a tap asks to top up with that card price` |
| rule | Balance shown in the sheet | Read from the server (`refreshWallet`) each time the sheet opens, not kept from an earlier screen | `FE/BuyCreditsSheet.test.ts › each open reads the balance from the server` |

## Leaving a room or game for Stripe — `frontend/src/composables/useNavigationGuard.ts` (one-shot bypass)

Rule: the leave-page warning is skipped only for the one navigation to the Stripe URL the backend returned; any other unload still warns. Nothing about the trip is saved in the browser: where to return and the balance come from the backend afterwards.

Lifecycle that matters: `RoomView` and `GameView` call `useNavigationGuard`, which adds a `beforeunload` warning while the view is mounted; a plain `window.location.href` to Stripe would show "Leave site?". The bypass is turned on right before that assignment, after the checkout URL arrived.

Links:

- Callers: `BuyCreditsSheet.vue` (room and game). The lobby and account pages have no guard.
- Game state while away: the seat is kept (no disconnect kick); the speech countdown is not touched (owner 2026-12-18); voting waits for the absent player unless the host declares them out (`VotingPhase` reveal needs all votes).
- Warning text in the buy sheet (game only).

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Checkout fails, so no navigation happens | The bypass is never turned on; the warning stays | `FE/BuyCreditsSheet.test.ts › a failed checkout leaves the leave-page warning on` |
| slow | Delay between the bypass and the navigation | Not possible | N/A — the bypass is set in the same tick as the navigation; nothing is awaited between them |
| order | A second unload after the Stripe one (Stripe did not load, then the player closes the tab) | The bypass is used once; the second unload warns | `FE/useNavigationGuard.test.ts › the Stripe bypass is used once and the warning comes back` |
| teardown | The view unmounts with the bypass on | The listener and the bypass go away with it | `FE/useNavigationGuard.test.ts › unmount removes the bypass with the listener` |
| two-at-once | Two tabs | Not possible | N/A — each page has its own guard; two tabs share no state |
| wrong-caller | A refresh or tab close while in the room or game | Still warns | `FE/useNavigationGuard.test.ts › a normal unload still warns` |
| wrong-caller | A bypass set on a page with no guard (lobby checkout that never navigated) | Does not carry over to the next room or game | `FE/useNavigationGuard.test.ts › a bypass left by a page with no guard does not carry over` |

## Pay result: the way back — `frontend/src/views/PayResultView.vue`

Rule: the main button goes to the room or game the backend says I am in now (`getActiveRoom`), else to the lobby; the balance shown is read from the backend; this page spends nothing and unlocks nothing (owner 2026-12-18: no auto-unlock).

Links:

- `roomService.getActiveRoom()` (same source as the lobby 「重新加入」 button); `RoomView` forwards to the game when the room has an active game.
- After the return, 投票傾向 is unlocked the existing way (two taps); the backend charges from the wallet in the database (`VoteInsightService.unlock`), so a fresh top-up is enough.
- Names: 「返回房間」「返回遊戲」 in both locales.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Active-room lookup fails | Only 「返回大廳」 | `FE/PayResultView.test.ts › a failed active-room lookup offers the lobby only` |
| slow | Active-room lookup is slow | 「返回大廳」 shows at once; the return button appears when the answer comes | `FE/PayResultView.test.ts › the lobby button does not wait for the active-room lookup` |
| order | The game ended while the player was paying | The lookup returns no room; only 「返回大廳」 | `FE/PayResultView.test.ts › no active room offers the lobby only` |
| teardown | The player leaves the page before the lookup answers | No navigation and no error from the late answer | N/A — the late answer only sets a ref of the unmounted page; nothing navigates on its own |
| two-at-once | Page reloaded | Same buttons; no money request | N/A — the page only reads (order, wallet, active room); a reload repeats the reads |
| rule | In a room | 「返回房間 {code}」 goes to the room; 返回大廳 stays as the second button | `FE/PayResultView.test.ts › in a room: the main button goes back to the room; the lobby button stays` |
| rule | In a game | 「返回遊戲」 goes to the game | `FE/PayResultView.test.ts › in a game: the main button goes back to the game` |
| wrong-caller | Cancelled payment | Same return button; balance unchanged | `FE/PayResultView.test.ts › a cancelled payment offers the same way back` |
| rule | Unlock after a top-up | The first unlock was refused for too few credits; after the top-up the next unlock charges once and shows the view | `BE/integration/VoteInsightServiceIntegrationTest.kt › after a top-up the next unlock charges and unlocks` |

## Too few coins for a perk — `frontend/src/views/RoomView.vue` (`handleActivatePerk`)

Rule: after a refusal with code `INSUFFICIENT_CREDITS`, read the balance from the server, and only if it is still short show 「金幣不足，還差 ◈N」 with 去充值 (buy sheet for the perk price); any other refusal shows the backend message as before.

Links:

- Backend: `PerkController` activate now sends `code: INSUFFICIENT_CREDITS` (it sent only the English text before).
- Same text and button as the 投票傾向 shortfall (`buy.short`, `buy.topUp`); same buy sheet (`BuyCreditsSheet`, not in game mode).
- The 点将卡 去充值 in the same room opens the same sheet (`RolePickPanel` `topUp` → `buyFor`).

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Refused: too few coins | 「金幣不足，還差 ◈N」 from the server balance; 去充值 opens the sheet for the price | `FE/RoomViewPerks.test.ts › too few coins: says how many are missing from the server balance, and 去充值 opens the sheet for the price` |
| fails | Refused for another reason | The backend message; no 去充值 | `FE/RoomViewPerks.test.ts › other refusals show no 去充值 button` |
| slow | The balance read after the refusal is slow | Cards stay off until the message shows | `FE/RoomViewPerks.test.ts › a slow balance read after a too-few-coins refusal keeps the cards off until the message shows` |
| order | The balance read after the refusal already covers the price | The backend message; no 去充值 | `FE/RoomViewPerks.test.ts › too few coins, but the server balance now covers the price: the backend message, no 去充值` |
| teardown | The room unmounts during the balance read | Nothing | N/A — the message only sets this view's refs; nothing navigates |
| two-at-once | A second tap while the first request is on its way | Not possible | N/A — `perkBusy` disables every card while one request is on its way |
| wrong-caller | Guest taps 去充值 | The sheet blocks them | `FE/BuyCreditsSheet.test.ts › a guest sees the note and sends no checkout request` |
| rule | Backend code for the refusal | `INSUFFICIENT_CREDITS` | `BE/integration/controller/PerkControllerTest.kt › POST activate returns 400 with code INSUFFICIENT_CREDITS when the player has too few credits` |
