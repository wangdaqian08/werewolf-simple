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

- One thing, one name: the perk is 本局VIP (en "VIP this game"; stored name 本局VIP in `V55` and `E2ePerkSeeder`, mock data, the `/help` sub-title and perks-switch line, the account perk history; `V50`'s old name 投票倾向 is replaced by `V55`). One purchase gives two things: 對局傾向 (this vote view) and 超長發言時長 (the VIP length on the speech card, see "Speech countdown lengths"). The block on a player page is 他的對局傾向 (`notes.insightTitle`; en "Their voting tendencies"); the tag is VIP專享 (`notes.paidOnly`); the unlock button says 成為本局VIP (`notes.unlock`) above the line 本局VIP：對局傾向 ＋ 超長發言時長 (`notes.vipGives`). 投票記錄 as a name is a different, older thing: the vote history on the role card (`voteHistory`). The line 已有 N 輪投票記錄 is the owner's wording and means "vote records", not that feature.
- The locked block is one component, `InsightLock.vue`, used on the player page and in the overview. Unlocking in either place unlocks both, and refreshes the coin balance.
- The VIP專享 tag is on every paid part, locked or not: the vote block header, the vote next to a note, the ranking heading.
- The price is never written in text: it comes from the view (`price`) and, on `/help`, from `/api/help/facts`.
- The shortfall error sits below the lock overlay (inside it, a long line was cut off), with 去充值 → `BuyCreditsSheet` (in game mode). Same text and button as the room perk refusal (`buy.short`, `buy.topUp`).
- The two-tap buy, the shortfall text and 去充值 live in `composables/useVipUnlock.ts`, shared with the lock on the speech card. A purchase in either place reads the game state again, so the speech card's 3:00 unlocks without a reload.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The view request fails | A buyer keeps the unlocked view | `FE/playerNotesSheet.test.ts › a failed vote-view load keeps the view I already have` |
| fails | Unlock is refused: too few coins | 「金幣不足，還差 ◈N」 from the balance the server has now, and the block stays locked | `FE/playerNotesSheet.test.ts › too few coins: says how many are missing from the server balance and stays locked` |
| fails | Refused for too few coins, and the balance read after it fails | 「金幣不足（暫時無法讀取餘額）」: no number from a balance kept in the browser, no 去充值 | `FE/playerNotesSheet.test.ts › too few coins, and the balance read fails: says so, with no number and no 去充值` |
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
| rule | Unlock succeeds in the notes | The game state is read again, so my own speech card offers 3:00 at once | `FE/playerNotesSheet.test.ts › unlock reads the game state again, so my speech card offers the VIP length at once` |
| rule | The block is locked | Its header shows the VIP專享 tag and the price; the lock says what 本局VIP gives | `FE/playerNotesSheet.test.ts › the locked block header carries the VIP專享 tag and the price` |
| rule | An exile vote on me | Shown as a threat; a sheriff vote for me as support | `FE/playerNotesSheet.test.ts › an exile vote on me shows as a threat, in the threat colour` |

## Day view state — `frontend/src/components/DayPhase.vue`

Rule: the avatar marks, the count and the overview button's name are what the notes sheet last reported, kept per game across rebuilds of this component.

Links:

- The language flag in `.day-header` sits next to the timer (`assets/game.css`). The same rule serves `DayPhase` and the three `VotingPhase` headers. The sheriff header is separate: measured at 417 px and 360 px, the flag there already sits next to the right group (19 px), and moving it made the wrapped row worse, so it is left as it is.
- The hint `notes.hint` shows only when a tap on an avatar opens the notes. It is hidden while the speech order is chosen, in the badge handover and during my own shot: the same cases, in the same order, as `onTap`.
- `.skip-btn` (`assets/game.css`) is one rule for six buttons: `voting-skip` (twice), `voting-hunter-pass` and `badge-destroy` in `VotingPhase.vue`; `day-hunter-night-pass` and `day-badge-destroy` in `DayPhase.vue`. The button is as wide as its label and at least 76 px, the width in the prototype `design/speech-countdown-prototype.html`. The mock can show only `voting-skip`. `/help` shows it in `phase-vote.webp` and `phase-declare-out.webp`.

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
| rule | The badge handover (`BADGE_HANDOVER`) | The line above the seats does not say 點其他玩家的頭像，記下他的發言重點 (`notes.hint`): there a tap picks the heir (the dying sheriff) or does nothing (everybody else) | `FE/dayPhase.test.ts › the handover does not show the hint that a tap on an avatar writes a note` |
| rule | My own private shot | The shooter does not get that hint (a tap picks the target); every other player keeps it | `FE/dayPhase.test.ts › the shooter does not get the hint that a tap writes a note; other players keep it` |
| rule | The narrow second button of a two-button footer (`.skip-btn`) at 390 px | 棄權, 放棄 and 銷燬 read on one line, and the row does not overflow | `frontend/e2e/footer-second-button.spec.ts › footer second button: 棄權 reads on one line at 390 px` |
| rule | I have notes | Those players are marked and counted on the button | `FE/dayPhase.test.ts › marks the players I have notes on and counts them on the overview button` |
| rule | The day and voting headers | The language flag is next to the timer, not in the middle | `frontend/e2e/day-header-flag.spec.ts › day header: the flag is next to the timer, not in the middle` |

## Vote status for all — `frontend/src/components/VoteStatusGrid.vue`, `VoteCountChip.vue` (in `VotingPhase.vue` and `SheriffElection.vue`); `backend/.../service/GameService.kt` (`votingPhase`), `SheriffService.kt` (`buildState`)

Rule: while a vote is open (sheriff `VOTING`, day `VOTING` and `RE_VOTING`), every page shows, from the last state the backend sent, who has voted, who has not and who does not vote this round; nobody sees a target or an abstention before the reveal.

Links:

- The backend sends `votedPlayerIds` (ids of who voted or abstained) and `voterIds` (who may vote this round; the players the sheriff `allVoted` and the day `totalVoters` count). `voterIds` is null when no vote is open (PK speeches, after the reveal, other sheriff sub-phases).
- `GameView` rebuilds both screens on every sub-phase change and refetches on `VoteSubmitted` (day) and `PhaseChanged` (sheriff vote): the grid keeps nothing of its own.
- Every refetch goes through `gameService.getState`, whose order guard never hands back a state older than one already returned (`FE/gameServiceOrder.test.ts`).
- The same count chip ("x / y 已投票", `vote.voted`) replaces the host-only sheriff count (`sheriff.voteProgress`, removed). `voteProgress` stays in the state for `e2e/real/helpers/flow-drivers.ts`.
- Mocks (`mocks/data.ts`, `mocks/index.ts`, `mocks/speech.ts`), the demo page, `/help` (one line under 投票), the prototype `design/speech-countdown-prototype.html` section 七.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The refetch after a vote fails | N/A for the grid: it makes no call | N/A — the grid only draws the state GameView last stored; a failed refetch keeps the last status until the next vote event refetches |
| slow | The refetch is slow | N/A for the grid: it makes no call | N/A — the last status stays on screen until the answer arrives; nothing is guessed on the page |
| order | Two vote events, and their refetches answer in the wrong order (the last vote is in the newer answer) | The newer status wins: the last vote stays green and the host can reveal | `FE/gameViewStaleRead.test.ts › the older answer landing last does not undo the last vote: the host can still reveal` |
| teardown | Rebuilt on a sub-phase change (GameView key) | The status is there at once from the state | `FE/voteStatus.test.ts › a voter, a candidate, the host and a dead player all see the same seats and count` |
| two-at-once | Two players vote at the same moment | Every page shows both after the refetch: the list is read from the votes table | `BE/integration/SheriffElectionIntegrationTest.kt › sheriff vote status - every player sees who has voted and who may vote, never a target` |
| wrong-caller | A page that does not vote (candidate, dead, host) asks for the state | It gets the same ids and no target | `BE/integration/SheriffElectionIntegrationTest.kt › sheriff vote status - every player sees who has voted and who may vote, never a target` |
| wrong-caller | No vote is open (sheriff sign-up or speech, day PK speeches, after the reveal) | No status | `FE/voteStatus.test.ts › outside the vote there is no status` |
| wrong-caller | No vote is open (backend) | `voterIds` is null | `BE/unit/service/GameServiceVotingPhaseTest.kt › vote status - no voterIds while no vote is open (PK speeches, after the reveal)` |
| rule | A voter picked A, picked B or abstained (day) | Another player's state is the same | `BE/unit/service/GameServiceVotingPhaseTest.kt › vote status - before the reveal, another player's state is the same whether a voter picked A, picked B or abstained` |
| rule | A voter picked A, picked B or abstained (sheriff) | Another player's state is the same | `BE/unit/service/SheriffServiceTest.kt › buildState VOTING - another player's state is the same whether a voter picked A, picked B or abstained` |
| rule | Who may vote in the sheriff vote | Not the candidates, not the speech-quitters, not the dead | `BE/unit/service/SheriffServiceTest.kt › buildState VOTING - votedPlayerIds lists who voted or abstained, voterIds who may vote` |
| rule | Who may vote in the day vote | Not the dead, not a revealed idiot | `BE/unit/service/GameServiceVotingPhaseTest.kt › vote status - voterIds lists who may vote this round - not the dead, not a revealed idiot` |
| rule | Day re-vote | The PK candidates do not vote and show grey | `FE/voteStatus.test.ts › re-vote: the PK candidates are grey` |
| rule | A player is declared out mid-vote | Their vote is dropped and they leave the voters, on every page | `BE/integration/HostDeclareOutIntegrationTest.kt › vote status - a player declared out mid-vote leaves both who voted and who may vote, on every page` |
| rule | The marks | Voted green, not yet plain, no vote grey, dead ✕ — the same piece in both votes | `FE/voteStatus.test.ts › voted is green, may vote is plain, no vote this round is grey, dead is crossed out` |
| rule | My own pick before I confirm (day) | Gold, even on a seat that has voted; a tap is passed up | `FE/voteStatus.test.ts › my own pick shows gold, and a tap is passed up` |
| rule | The sheriff host | One count only, the same as everyone's | `FE/voteStatus.test.ts › the host has no second, different count next to the reveal button` |

## Buying 本局VIP — `backend/.../service/VoteInsightService.kt` (`unlock`, `isVip`)

Rule: the payment is the purchase, and the purchase is the VIP status for this game (`isVip` is the same fact as `view().unlocked`, read only). `WalletService.debit` takes the credits and writes the ledger row in one database transaction, so the two are never apart. The purchase row (`perk_activations`) is written after the payment and can always be written again from the ledger. Nothing is paid back in this path, because nothing can be half done.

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
| rule | Bought through the room perk buy | A kept card (`OWNED`), not this game's VIP; one charge | `BE/integration/VoteInsightServiceIntegrationTest.kt › the room perk buy sells 本局VIP as a card, not as this game's VIP` |
| wrong-caller | Seen or chosen through the room | No holder in the room view; choose with no card is refused | `BE/integration/VoteInsightServiceIntegrationTest.kt › the room view never lists a 本局VIP holder, and choose with no card is refused` |
| rule | The room perk catalog | 本局VIP is in it | `BE/integration/VoteInsightServiceIntegrationTest.kt › 本局VIP is in the room catalog` |
| rule | A 本局VIP card was chosen for this game | VIP from the start: the view is unlocked and an unlock charges nothing | `BE/integration/VoteInsightServiceIntegrationTest.kt › a 本局VIP card makes its holder this game's VIP with no payment in the game` |
| rule | The game is cancelled: one player used a card, another bought during the game | The card comes back as a card; the purchase is paid back in coins | `BE/integration/VoteInsightServiceIntegrationTest.kt › a cancelled game gives a 本局VIP card back as a card, and an in-game purchase its coins` |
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
| rule | VIP for this game | The same fact as unlocked: paid → VIP; not paid, refunded → not; a payment whose row was lost → VIP, and nothing is written | `BE/integration/VoteInsightServiceIntegrationTest.kt › VIP is the same fact as unlocked - paid, unpaid, refunded, row lost` |
| rule | The game is cancelled after a VIP had a 3-minute speech | Refunded in full, as today; the long speech changes nothing in the refund | `BE/integration/SpeechFlowIntegrationTest.kt › vip - a cancelled game refunds the VIP who had a 3-minute speech` |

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
| rule | A tied (PK) exile day | Both rounds show, each marked round 1 / round 2 (owner 2026-12-20: every vote is kept); the first round comes from its log entry, because its rows are deleted when the re-vote starts | `BE/integration/VoteInsightServiceIntegrationTest.kt › a tied exile day shows both rounds, each marked with its round` |
| order | Today's first round of a tied exile day | Hidden until the next day, like the re-vote | `BE/integration/VoteInsightServiceIntegrationTest.kt › a tied exile day shows both rounds, each marked with its round` |
| rule | A tied sheriff election | Both rounds show once the result was shown; neither shows while round 2 runs | `BE/integration/VoteInsightServiceIntegrationTest.kt › a tied sheriff election shows both rounds once its result was shown` |
| rule | The first round's log entry | It carries every ballot of that round (also a vote for a player declared out since), marked as followed by a re-vote | `BE/unit/service/ActionLogServiceTest.kt › a round followed by a re-vote keeps its ballots in the log entry` |
| rule | A day with two rounds on the screen | Each vote is labelled 第N輪; the note line of that day lists both votes | `FE/playerNotesSheet.test.ts › a day with two rounds labels each vote with its round and the note line lists both` |

## Sheriff election, second round — `backend/.../service/SheriffService.kt` (`revealResult`, `appoint`, `quitCampaign`, `onPlayerDeclaredOut`), `game/speech/SpeechService.kt` (stage `SHERIFF`)

Rule: a first tie (or a first round with no votes) never elects and never goes to the host: the round-1 votes are deleted, the tied candidates speak again in seat order and then the same voters vote again, only for them; only the re-vote can end in `TIED` (host appoints, from the re-vote's candidates). Every other event in round 2 does what it does in round 1.

Links:

- State: `sheriff_elections.pk_candidate_user_ids` (V54), null in round 1; in round 2 it is also the speech order, so `speaking_order` keeps the round-1 order that marks a speech-quitter. Sent to the client as `sheriffElection.pkCandidates`, the same name as the exile PK (`votingPhase.pkCandidates`).
- Screen: `SheriffElection.vue` (round-2 banner `vote.round2` + `vote.pk`, the tied-only vote list, footer `speech.pkInProgress`); `GameView.vue` remounts it per round. Prototype: `design/speech-countdown-prototype.html` section 六.
- Review: `GameReview.vue` / `PlayerReview.vue` show round 1 as `sheriff.tieRound2`; `ActionLogDrawer.vue` shows every round of the day (see its unit). `VoteInsightService` reads round 1 from its log entry. `GameStateLogger` waits on the round-2 speaker. `/help` flow text. Mocks + debug panel (`Round 2` buttons). `e2e/real/helpers/flow-drivers.ts`, `invariants.ts`.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | A write in the reveal fails | Nothing changes: round 1 stays open with its votes | N/A — the reveal is one transaction inside the dispatcher; a failure rolls back every write |
| slow | A round-1 vote arrives after the tie speeches started | Refused; it does not count in the re-vote | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a vote sent during the tie speeches is refused` |
| order | The last tie speech runs out after the host force-ended it | The re-vote opens once; the late expiry changes nothing | `BE/integration/SheriffTieRevoteIntegrationTest.kt › the last tie speech ending opens the re-vote by itself` |
| teardown | A page reloads in round 2 | The state carries the tied candidates, the speaker and who can vote | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a reload in round 2 gets the tied candidates, the speaker and who can vote from the state` |
| two-at-once | The tie speaker quits while the countdown runs | The turn passes once, to the next tied candidate | `BE/integration/SheriffTieRevoteIntegrationTest.kt › the current tie speaker quitting passes the turn on, as in round 1` |
| wrong-caller | A candidate votes in the re-vote, or a voter picks a candidate outside the tie | Refused | `BE/integration/SheriffTieRevoteIntegrationTest.kt › in the re-vote the same voters vote, only for a tied candidate` |
| wrong-caller | A candidate outside the tie withdraws in round 2 | Refused: there is nothing left to withdraw from | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a candidate outside the tie cannot withdraw in round 2` |
| wrong-caller | The host appoints a candidate who was out of the re-vote | Refused | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a re-vote with no votes goes to the host, who may appoint only a candidate of that re-vote` |
| rule | First tie | Votes deleted; the tied candidates speak in seat order | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a first tie clears the votes and the tied candidates speak again in seat order` |
| rule | One leader in the re-vote | Elected | `BE/integration/SheriffTieRevoteIntegrationTest.kt › one leader in the re-vote is elected` |
| rule | A second tie | `TIED`; the host may appoint only a candidate tied in the re-vote | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a second tie goes to the host, who may appoint only a candidate tied in the re-vote` |
| rule | A first round with no votes | No speeches; the re-vote opens at once for every running candidate | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a first round with no votes opens the re-vote at once for every running candidate` |
| rule | A tied candidate withdraws and one is left | That one is elected at once | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a tied candidate who withdraws during the tie speeches leaves the other elected at once` |
| rule | A tied candidate withdraws and two are left | The speeches go on | `BE/integration/SheriffTieRevoteIntegrationTest.kt › with three tied, one withdrawing leaves the speeches going` |
| rule | A wolf self-destructs in round 2 | The election ends, as in round 1 | `BE/integration/SheriffTieRevoteIntegrationTest.kt › a wolf self-destructing in round 2 ends the election as in round 1` |
| rule | The host declares the speaking tied candidate out | The turn passes on, as in round 1 | `BE/integration/SheriffTieRevoteIntegrationTest.kt › the host declaring out the speaking tied candidate passes the turn, as in round 1` |
| rule | The host declares a voter out in the re-vote | Their vote is dropped, as in round 1 | `BE/integration/SheriffTieRevoteIntegrationTest.kt › the host declaring out a voter in the re-vote drops their vote, as in round 1` |
| rule | The host declares a tied candidate out in the re-vote, one is left | The vote goes on, as in round 1 (owner 2026-12-20): votes elect the one left; no votes → `TIED`, the host appoints the one left | `BE/integration/SheriffTieRevoteIntegrationTest.kt › the host declaring out a tied candidate in the re-vote leaves the vote going, as in round 1` |
| rule | The action log and 復盤 | Round 1 with no winner, then round 2 | `BE/integration/SheriffTieRevoteIntegrationTest.kt › the action log has round 1 with no winner, then round 2` |
| rule | 對局傾向 (本局VIP) and 遊戲記錄 after a tied election | Both rounds are kept (owner 2026-12-20): round 1's log entry is marked as followed by a re-vote and carries its ballots | `BE/integration/SheriffTieRevoteIntegrationTest.kt › the action log has round 1 with no winner, then round 2` |
| rule | The screen in round 2 | Banner with the tied seats; only they can be picked; candidates cannot vote | `FE/sheriffElection.test.ts › round 2: the banner lists the tied seats and only they can be voted for` |
| rule | The tie speeches | Only a tied candidate has 退出競選; everyone else sees 平票發言中 | `FE/sheriffElection.test.ts › round 2 tie speeches: only a tied candidate may quit, everyone else sees the tie-break hint` |

## Game log drawer — `frontend/src/components/ActionLogDrawer.vue`

Rule: it shows every logged vote round of a day, in order; a day with two rounds of one vote labels them 第N輪, and a first round with no result reads 平票，進入第二輪.

Links:

- Data: `ActionLogService` (`SHERIFF_RESULT`, `VOTE_RESULT`, one entry per round), read through `GET /api/game/{id}/action-log`. The same rounds in 復盤: `GameReview.vue` / `PlayerReview.vue` (`GameReviewBuilder` counts rounds per kind). Opened from the 遊戲記錄 button in `DayPhase.vue` and `VotingPhase.vue`. Text: `log.round`, `sheriff.tieRound2`. Prototype: `design/speech-countdown-prototype.html` section 六.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The log cannot be loaded | — | ACCEPTED (owner 2026-12-20) — the drawer then shows 暫無記錄, as for an empty game, and not an error; not changed by this PR |
| slow | A slow load | The loading text shows until the answer | `FE/actionLogDrawer.test.ts › shows the loading text until the log arrives` |
| order | The drawer is closed and opened again while the first load is slow | — | ACCEPTED (owner 2026-12-20) — fix later, in its own task: the older answer can land last and show a log without the newest entry; not changed by this PR |
| teardown | The game view goes away during a load | Nothing to keep | N/A — the drawer only reads; a late answer fills a list nobody sees |
| two-at-once | Two loads | Not possible at once | N/A — one button opens it, and a second open needs a close first: that is the order row |
| wrong-caller | A player reads the log | Only public entries | N/A — the backend decides what is in the log; the drawer shows it as it is |
| rule | A day with a tied sheriff election | Both rounds, labelled 第1輪 / 第2輪; round 1 reads 平票，進入第二輪 with its votes | `FE/actionLogDrawer.test.ts › a tied sheriff election shows both rounds, each labelled, round 1 as a tie` |
| rule | A tied exile day | Both rounds, labelled; round 1 reads 平票，進入第二輪 | `FE/actionLogDrawer.test.ts › a tied exile day shows both vote rounds, each labelled` |
| rule | A day with one round | No round label, as before | `FE/actionLogDrawer.test.ts › a day with one vote round has no round label` |

## Speech countdown lengths — `backend/.../game/speech/SpeechService.kt` (`SPEECH_START`, `startSeconds`, `vipLock`)

Rule: a VIP-only length (`werewolf.host-timer.vip-presets-seconds`) is started only for a current speaker who is a VIP of this game, whoever presses; the backend tells each caller which lengths it may start now.

Lifecycle that matters: `SPEECH_START` runs inside `GameActionDispatcher`'s transaction and game lock, so two starts never overlap. The purchase (`VoteInsightService.unlock`) does not take the game lock.

Links:

- Config: `application.yml` `werewolf.host-timer.presets-seconds` (every length) and `vip-presets-seconds` (the VIP ones, a part of the first; `HostTimerProperties` stops startup otherwise). No length is written in Kotlin or in the frontend.
- The state (`GameService.getGameState`): `timerPresetsSeconds` = what this caller may start now (the VIP lengths only for a VIP speaker, and only to that speaker and the host: nobody else learns who paid); `timerVipLock` = `{seconds, price}` for the current speaker who is not a VIP, in a game where 本局VIP is on sale.
- The three speech stages use the same card and the same check: sheriff campaign, day, PK (and the round-2 sheriff speeches of PR #269).
- Tests and scripts that start a speech: `e2e/real/helpers/speeches.ts` starts `timerPresetsSeconds[0]` (never a VIP length), `e2e/real/host-countdown.spec.ts` D.1 buys 本局VIP before it starts 3:00, `scripts/act.sh` documents 75.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| wrong-caller | A speaker who is not a VIP starts the VIP length, or the host (VIP or not) starts it for them | Refused; nothing starts | `BE/unit/service/SpeechServiceTest.kt › start - a VIP length only for a VIP speaker, whoever presses` |
| wrong-caller | A player who is neither the speaker nor the host reads the state | The lengths every speaker has, and no lock: nothing tells who paid | `BE/unit/service/SpeechServiceTest.kt › lengths - the speaker and the host learn what the speaker may start, nobody else learns who paid` |
| wrong-caller | Through the real endpoint | 3:00 refused before the purchase, accepted after it; the state says so to the speaker and the host | `BE/integration/SpeechFlowIntegrationTest.kt › vip - a 3-minute speech only for a speaker who bought 本局VIP, and the state says so` |
| teardown | The turn passes to a speaker who is not a VIP between a state read and a tap on 3:00 | Refused: the check is on the speaker at the moment of the tap | `BE/unit/service/SpeechServiceTest.kt › start - the VIP length is checked against the speaker at the moment of the tap` |
| two-at-once | The host and the VIP speaker start different lengths at the same moment | One start wins and its length runs; the other is refused | `BE/integration/SpeechFlowIntegrationTest.kt › vip - the host and the speaker start different lengths at once - one wins` |
| order | The speaker buys between two state reads | The next read offers the VIP length, with no lock | `BE/integration/SpeechFlowIntegrationTest.kt › vip - a 3-minute speech only for a speaker who bought 本局VIP, and the state says so` |
| fails | The VIP check cannot read the database | The start fails and nothing starts | `BE/unit/service/SpeechServiceTest.kt › start - a VIP check that fails starts nothing` |
| slow | A slow VIP check | Only the answer is late: it runs inside the game lock with the start | N/A — one read inside the action's own transaction; nothing is kept between calls |
| rule | A room with perks off | Only the lengths every speaker has, and no lock (nobody can be a VIP) | `BE/unit/service/SpeechServiceTest.kt › lengths - a speaker who is not a VIP gets the VIP lengths locked with the price, none when perks are off` |
| rule | The config | 75 and 180 are the lengths, 180 is VIP-only; a VIP length that is not a length stops startup | `BE/config/HostTimerPropertiesTest.kt › base application yml configures the 75s and 3 minute host timer presets, 3 minutes for a VIP only` |
| rule | Every length is VIP-only in the config | Startup stops: a speaker who is not a VIP would have no length to start, and the day would stall | `BE/config/HostTimerPropertiesTest.kt › startup stops when every length is VIP-only - a speaker who is not a VIP would have none to start` |

## Day speech order — `backend/.../game/speech/DayOrder.kt` (`dayOrderChoice`), `SpeechService.kt` (`DAY_SET_SPEECH_ORDER`, `orderChoice`), `service/ActionLogService.kt` (`nightAndShotDeaths`); `frontend/src/components/DayPhase.vue` (the chooser), `SpeechCard.vue`, `VoteStatusGrid.vue`

Rule: the backend works out from last night's dead and the living sheriff which orders may be chosen today, sends them with the state, and sets only one of them; the page shows those options and nothing else, and builds no order itself.

The owner's table (2026-12-23). Left = seat numbers going down, right = going up, as the seat grid shows them. The sheriff always speaks last.

- One death: 死左 / 死右, with or without a sheriff.
- Several deaths, side by side: with a sheriff 警左 / 警右; with no sheriff 死左 / 死右 from the two ends of the block.
- Several deaths, apart: with a sheriff 警左 / 警右; with no sheriff the host taps one of last night's dead, then 死左 / 死右.
- No death: with a sheriff 警左 / 警右; with no sheriff the host taps who speaks first, then the side.
- With a sheriff, the sheriff picks and the host may pick instead; with no sheriff the host picks.

Lifecycle that matters: `DAY_SET_SPEECH_ORDER` runs inside `GameActionDispatcher`'s transaction and game lock. The hunter's or 黑狼王's private shot stays open after the reveal, so it can land while the chooser looks at the options; so can a declare-out. `GameView` rebuilds `DayPhase` on every sub-phase change (a shot at the sheriff opens `BADGE_HANDOVER`), which throws away what was tapped.

Links:

- Last night's dead = the day's `NIGHT_DEATH`, `HUNTER_SHOT` and `CHARM_DEATH` rows of the action log (`game_events`), read only while the order is awaited (before the first speech; later the same day those types also hold the shots after a vote). So a chained shot and the 殉情 of a 狼美人 shot at dawn count too (my reading of "taken along at dawn"). A player declared out (`DECLARED_OUT`) or lost to a duel (`KNIGHT_DUEL`) is only skipped.
- The state: `speech.orderChoice` = `{kind, lastNightDead, options[{side, anchorUserId, firstUserId, seats}]}`, to every player (it follows from public facts). The action: `targetUserId` = who speaks first, `payload.side` = `LEFT` / `RIGHT`.
- Callers of the action: `GameView.handleSetDaySpeechOrder`, `frontend/src/mocks/speech.ts` (the same rule, for dev preview, mocked E2E and the /help screenshots), `e2e/real/helpers/speeches.ts` (`driveSpeeches` takes the first option; `setDayOrderViaDom` goes through the page), `scripts/act.sh`, `.claude/skills/prod-smoke-test/SKILL.md`.
- Names: 死左 / 死右 / 警左 / 警右 / 昨晚 / 最後 and the card's hints are `speech.*` in `zh.ts` and `en.ts`; the prototype is `design/speech-countdown-prototype.html` (v7). The side names show on the seat ribbon and in the card's hint; the footer buttons show only the sequence (the name is their `aria-label`).
- The seat: the top corners belong to 我 (`.self-tag`) and the sheriff badge (`.sheriff-badge`); a text mark is the bottom ribbon `.seat-mark` (`assets/game.css`). The same `.seat-pulse` breath marks the seats to tap and the speaker's seat while the countdown runs (`DayPhase`, and `VoteStatusGrid` for the PK speeches). The sheriff campaign's speech screen has no seat grid.
- /help: `public/help-img/phase-speech-order.webp`, made by `scripts/help-screenshots.mjs`.
- The action log entry (`SPEECH_ORDER`) still lists only the seats, not the name of the option.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| rule | One death | 死左 and 死右 beside the dead seat, with or without a sheriff | `BE/unit/game/DayOrderTest.kt › one death - 死左 and 死右 from the two seats beside the dead, with or without a sheriff` |
| rule | A sheriff and two deaths side by side | 警左 and 警右, not 死左 and 死右 | `BE/unit/game/DayOrderTest.kt › sheriff - two deaths side by side give 警左 and 警右, not 死左 and 死右` |
| rule | A sheriff, deaths apart or no death | 警左 and 警右 | `BE/unit/game/DayOrderTest.kt › sheriff - deaths apart and a night with no death give 警左 and 警右` |
| rule | No sheriff, deaths side by side (also across the last seat and seat 1, and across an earlier-dead seat) | 死左 and 死右 from the two ends of the block | `BE/unit/game/DayOrderTest.kt › no sheriff - side by side also across the last seat and seat 1, and across a seat that went out earlier` |
| rule | No sheriff, deaths apart | One of last night's dead is tapped first, then 死左 or 死右 beside that one | `BE/unit/game/DayOrderTest.kt › no sheriff - deaths apart - tap one of last night's dead, then 死左 or 死右 beside that one` |
| rule | No sheriff, no death | Any living player is tapped and speaks first, then the side | `BE/unit/game/DayOrderTest.kt › no sheriff - no death - tap any living player, who speaks first, then the side` |
| rule | A seat that went out on an earlier day | Skipped; never one of last night's dead | `BE/unit/game/DayOrderTest.kt › a seat that went out earlier is skipped and is never one of last night's dead` |
| rule | Who is one of last night's dead | The dawn list, a shot and a 殉情 of that day; not a declare-out or a duel | `BE/unit/service/ActionLogServiceTest.kt › last night's dead - the dawn list, a shot and a 殉情 of that day, nothing from another day or another cause` |
| rule | A real night death, then the hunter's shot at dawn, no sheriff | 死左 / 死右 beside the dead; after the shot the host taps one of the two dead | `BE/integration/HunterNightDeathShootIntegrationTest.kt › day order - the night's dead give 死左 and 死右 - a shot at dawn makes two dead apart, the host taps one of them` |
| rule | The host declared a player out before the order was set | That player is not one of last night's dead | `BE/integration/HunterNightDeathShootIntegrationTest.kt › day order - a player the host declared out is not one of last night's dead` |
| wrong-caller | A player who is neither the sheriff nor the host | Refused | `BE/unit/service/SpeechServiceTest.kt › day order - the host may set it instead of the sheriff, others may not` |
| wrong-caller | An order that is not on offer: beside the sheriff when it must be beside the dead, the wrong side, a dead player or the sheriff first, the old ASC / DESC words | Refused; nothing is set | `BE/unit/service/SpeechServiceTest.kt › day order - an order that is not on offer is refused` |
| wrong-caller | Set twice, before the reveal, during the badge handover, on a day with no vote | Refused | `BE/unit/service/SpeechServiceTest.kt › day order - final once set, and only after the reveal on a day with a vote` |
| order | A shot at dawn lands between the state read and the tap | The choice made on the old screen is refused; the new offer is accepted | `BE/integration/HunterNightDeathShootIntegrationTest.kt › day order - with a sheriff a shot at dawn turns 死左 and 死右 into 警左 and 警右 - the choice made before it is refused` |
| order | The offer changes while the chooser has an option picked | The pick is dropped; the same offer arriving again keeps it | `FE/dayPhase.test.ts › the offer changes before the confirm (a shot at dawn): the pick is dropped` |
| two-at-once | The sheriff and the host confirm at the same moment | The first sets the order; the second is refused, because the order is final once set | `BE/integration/SpeechFlowIntegrationTest.kt › day - the sheriff sets the order, speeches run one by one, then the host may start the vote` |
| teardown | The day view is rebuilt while the chooser has something picked | Nothing is picked; the host has to open the picker again | `FE/dayPhase.test.ts › rebuilt while choosing (a sub-phase change): nothing is picked, and the host opens the picker again` |
| fails | Last night's dead cannot be read | The action fails and no order is set | `BE/unit/service/SpeechServiceTest.kt › day order - last night's dead cannot be read - nothing is set` |
| fails | The backend refuses the confirm | The page only reports the tap; the refusal message and the button state are `GameView.action`'s | N/A — covered by the unit "Host pacing buttons" (`GameView.action`, `actionPending`); the day view keeps no state of the request |
| slow | The answer to the confirm is slow | The confirm is shut until it comes; a second tap sends nothing | `FE/dayPhase.test.ts › the confirm is shut while the choice is being sent` |
| rule | The state while the order is awaited | Every player gets the kind, last night's dead and the options as seats; nothing once the order is set | `BE/unit/service/SpeechServiceTest.kt › state - while the order is awaited everyone gets what may be chosen, as seats` |
| rule | The seat that speaks first under an option | It carries the option's name and is a second button for it: seat and footer button stay in step | `FE/dayPhase.test.ts › one death: 死左 or 死右 — the seat that speaks first and the footer button are one choice; the choice goes up, the order is not built here` |
| rule | A seat must be tapped first (no sheriff; deaths apart or no death) | The card says so; the side buttons open after the tap; another tap drops the side | `FE/dayPhase.test.ts › no sheriff, deaths apart: the host taps one of last night's dead, then 死左 or 死右 beside that one` |
| rule | A player who is not the chooser | No seat to tap and no side buttons; 昨晚 and 最後 are marked | `FE/dayPhase.test.ts › everyone else waits: no seat to tap, no side buttons — but last night's dead and the sheriff are marked` |
| rule | A pending private shot on the chooser's own screen | The taps aim the shot first | `FE/dayPhase.test.ts › a pending private shot comes first: the chooser's taps aim the shot, not the order` |
| rule | The speaker's seat on the day screen | A gold frame; it breathes only while the countdown runs (not before the start, not while paused) | `FE/dayPhase.test.ts › the speaker's seat has a gold frame; it breathes only while the countdown runs` |
| rule | The speaker's seat during the PK speeches | The same frame and breath | `FE/votingPhase.test.ts › PK speeches: the speaker's seat has a gold frame; it breathes only while the countdown runs` |

## VIP lock on the speech card — `frontend/src/components/SpeechCard.vue`, `frontend/src/composables/useVipUnlock.ts`

Rule: the card draws only what the backend sent (`timerPresetsSeconds`, `timerVipLock`); one tap never pays; after a purchase the game state is read again, and a timer change that lands during that read wins.

Lifecycle that matters: `GameView` keys `DayPhase` / `VotingPhase` / `SheriffElection` on the sub-phase, so the card stays mounted while the turn passes from speaker to speaker inside one sub-phase, and is destroyed when the sub-phase changes.

Links:

- The same buy as the notes sheet (`useVipUnlock`, the same endpoint, price and texts: `notes.unlockConfirm`, `notes.vipGives`, `buy.short`, `buy.topUp`, `notes.unlockFailed`), the same `BuyCreditsSheet` in game mode.
- The three parents pass `timerVipLock` like `timerPresetsSeconds`: `SheriffElection.vue`, `DayPhase.vue`, `VotingPhase.vue`, from `GameView.vue`.
- Mocks: `mocks/speech.ts` (lengths and lock per caller), `mocks/index.ts` (unlock makes the mock speaker a VIP).
- Prototype: `design/speech-countdown-prototype.html`, section 四之二. Help: `helpContent.ts` (the 本局VIP card and the speech lines, including the host's reload). Locales: `speech.vipNow`, `speech.vipHostReload`.
- The read after a purchase goes through `gameStore.setStartLengths` (lengths and lock only, same turn only), not `setState`.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Too few coins | 「金幣不足，還差 ◈N」 and 去充值, which opens the buy sheet in game mode; 3:00 stays locked | `FE/speechCard.test.ts › VIP lock - too few coins: says how many are missing, 去充值 opens the buy sheet, still locked` |
| fails | Refused for another reason | 「解鎖失敗，請再試一次」, no 去充值 | `FE/speechCard.test.ts › VIP lock - another refusal: a message and no 去充值` |
| fails | Paid, but the state read after it fails | The lock stays and no 「✓ 你是本局VIP」 shows beside it; two taps again cost nothing more (one payment per game) and read the state again | `FE/speechCard.test.ts › VIP lock - paid but the state read fails: the lock stays, no VIP tag beside it, a tap again reads again` |
| slow | The purchase is slow | The lock is off while it is on its way; 1:15 can still be started | `FE/speechCard.test.ts › VIP lock - a slow purchase: the lock is off, 1:15 still starts` |
| order | Bought while the card waits | The game state is read again and the card shows 開始 3:00 and 「✓ 你是本局VIP」, with no reload and no countdown started | `FE/speechCard.test.ts › VIP lock - bought while waiting: the state is read again, 3:00 is offered, nothing starts` |
| order | A countdown starts while that read is on its way | The read does not overwrite the newer timer | `FE/useVipUnlock.test.ts › the state read after a purchase does not overwrite a timer that changed meanwhile` |
| order | The turn passes while that read is on its way, and the older answer lands last | The read is dropped: the newer speaker, lengths and lock stay (the read only ever sets the lengths and the lock, and only for the turn it was read for) | `FE/useVipUnlock.test.ts › a purchase read that lands after the turn passed changes nothing: the newer speaker, lengths and lock stay` |
| order | A newer state landed during that read, in the same turn | Only the lengths and the lock change; every other field keeps the newer value | `FE/useVipUnlock.test.ts › a purchase read for the same turn changes only the lengths and the lock, nothing else` |
| two-at-once | A second tap while the payment is on its way | One payment | `FE/speechCard.test.ts › VIP lock - a tap while paying sends nothing more` |
| teardown | The turn passes to the next speaker while I confirm or the top-up sheet is open | The confirm and the error go; the lock is gone (I am not the speaker); the top-up sheet stays usable | `FE/speechCard.test.ts › VIP lock - the turn passes while I confirm: the question and the error go` |
| teardown | The card goes away while the payment is on its way | Nothing throws; the purchase stands and the next state shows it | `FE/speechCard.test.ts › VIP lock - the card going away while paying throws nothing` |
| wrong-caller | One tap on the lock | Nothing is charged; it shows the price and the two benefits first | `FE/speechCard.test.ts › VIP lock - one tap asks with the price and the two benefits, the second pays` |
| wrong-caller | The host, or a speaker the backend sent no lock for | Only the lengths sent, no lock | `FE/speechCard.test.ts › VIP lock - drawn only from what the backend sent` |
| rule | The host's card after I buy during my turn | The backend sends the host nothing, so the host sees 3:00 only after reloading the page; my card says so in one line, which goes when the turn passes (owner 2026-12-20: a reload is enough) | `FE/speechCard.test.ts › VIP lock - bought while waiting: a line tells me the host must reload the page to start the long speech for me` |
| rule | Buying in the notes sheet | The card's 3:00 unlocks at once | `FE/playerNotesSheet.test.ts › unlock reads the game state again, so my speech card offers the VIP length at once` |
| rule | The buy sheet lives in the card | The card keeps one root, so the sheriff screen's class (`sheriff-speech`) still reaches it (found by the help screenshots) | `FE/speechCard.test.ts › a class from the parent reaches the card: it keeps one root with the buy sheet inside` |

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

## Who may vote this round — `frontend/src/components/VotingPhase.vue`, `SheriffElection.vue` (the vote footers)

Rule: a footer offers vote and abstain only when the backend's `canVote` for this round is true (`votingPhase.canVote`, `sheriffElection.canVote`); a player who may not vote sees one disabled "cannot vote" state that names the reason, so no tap the UI offers is rejected by the backend.

Links:

- Backend source of `canVote`: `GameService.kt` (day vote: alive, not a revealed idiot, not on the PK stage, not during PK speeches) and `SheriffService.buildState` (alive, not running, not a speech-quitter). The rejections it mirrors: `VotingPipeline.vote` and `SheriffService.vote` / `abstain`.
- The same footer in other places: the host footer and the living-player footer in `VotingPhase`, the dead footer (投票已禁用), the PK-speech footer (no buttons), and the sheriff footer (候選人不參與投票 / 已放棄投票 / 投票已禁用). A seat tap is gated by the same `canVote` (`onVotingTap`, `SheriffElection` row tap).
- The picked seat (`localSelected`) is one value for the vote, the shot and the badge heir. It is cleared by a new sub-phase, by my vote, and by the end of my shot (`canShoot` goes false). `DayPhase` keeps two values (`hunterSelectedId`, `badgeSelectedId`), so the night-death handover never had the shot target as heir. The backend rejects a dead heir (`VotingPipeline.handleBadge`: "Target not found or dead").
- The heir banner is `vote.chooseBadgeHeir` on the voting page and `day.chooseBadgeHeir` on the day page: one sentence, both locales. No prototype, mock scenario or `/help` picture shows it (`phase-badge-handover.webp` is the host's view after the badge is destroyed).
- Names: `vote.idiotNoVote`, `vote.youAreOnThe` (now the PK candidate's footer; the second copy under the PK banner is removed, as in `design/speech-countdown-prototype.html`), `vote.votingDisabled`, `sheriff.candidatesCanTVote`, `sheriff.voteForfeited`. Mock data mirrors the backend: `canVote` stays true after a vote (`mocks/index.ts`, `mocks/data.ts` `VOTING_VOTED`), and a mock PK candidate gets `canVote: false` in the re-vote (`mocks/speech.ts`).

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| wrong-caller | A PK candidate in the re-vote taps the footer | No vote or abstain button; a disabled 「你在PK臺上，本輪不能投票」, shown once | `FE/votingPhase.test.ts › a PK candidate in the re-vote gets no vote or abstain button, only the cannot-vote state` |
| wrong-caller | The host is a PK candidate | No vote or abstain button; the cannot-vote line and the reveal button | `FE/votingPhase.test.ts › a host on the PK stage gets no vote or abstain button and keeps the reveal button` |
| wrong-caller | A revealed idiot | The idiot cannot-vote state, not the PK one | `FE/votingPhase.test.ts › a revealed idiot gets the idiot cannot-vote state` |
| wrong-caller | A dead player in the day vote | Only the disabled 投票已禁用 | `FE/votingPhase.test.ts › a dead player gets only the disabled voting button` |
| wrong-caller | A voter declared out during the sheriff vote: the state | The backend says `canVote: false` | `BE/unit/service/SheriffServiceTest.kt › buildState - canVote false when the player is dead` |
| wrong-caller | A voter declared out during the sheriff vote: the footer | 投票已禁用, no vote or abstain | `FE/sheriffElection.test.ts › VOTING: a dead voter sees "投票已禁用", no vote or abstain` |
| wrong-caller | A running sheriff candidate, a speech-quitter | 候選人不參與投票 / 已放棄投票 | `FE/sheriffElection.test.ts › VOTING: RUNNING candidate sees "候選人不參與投票" banner (not speech-quitter copy)` |
| rule | A voter who is not on the PK stage, in the re-vote | Vote and abstain are there | `FE/votingPhase.test.ts › a voter who is not on the PK stage keeps vote and abstain` |
| rule | I voted, then the state comes back | 撤銷 is there (the backend keeps `canVote` true after a vote) | `FE/votingPhase.test.ts › after my vote the footer offers unvote` |
| wrong-caller | A voted-out sheriff shoots, then the badge screen opens: both are in the sub-phase `BADGE_HANDOVER`, so nothing rebuilds the page between them | 移交警徽 is off until an heir is picked; the seat picked for the shot (now dead) is not sent as the heir | `FE/votingPhase.test.ts › after the shot the pass-badge button is off until an heir is picked` |
| rule | The dying sheriff's banner on the voting page | It says the order: 先點選繼承人，再按「移交警徽」 | `FE/votingPhase.test.ts › eliminated sheriff DOES see "you are eliminated · choose heir" banner during BADGE_HANDOVER` |
| rule | The dying sheriff's banner on the day page (night death) | The same words as on the voting page | `FE/dayPhase.test.ts › dying sheriff sees the heir-prompt banner + pass/destroy buttons` |
| fails | The state for the re-vote fails to load | The PK-speech screen stays: no vote button for anyone | `FE/votingPhase.test.ts › PK speeches: nobody has a vote, abstain or reveal button — only the card can be pressed` |
| slow | A vote or abstain is on its way | Both buttons are off until it answers | `FE/votingPhase.test.ts › vote and abstain are off while an action is on its way` |
| two-at-once | Double tap on 棄權 | One request: the buttons are off after the first tap | `FE/votingPhase.test.ts › vote and abstain are off while an action is on its way` |
| order | State answers out of order | Not this unit's | N/A — the footer reads one state object that `GameView` replaces whole (`setState`); `canVote` and the sub-phase always come from the same answer |
| teardown | Rebuilt on every sub-phase change (`GameView` keys it by sub-phase) | Not this unit's | N/A — the footer keeps no async work; the only local state is the picked seat, which a new sub-phase clears (and the end of my shot, see the voted-out sheriff row) |

## Buy sheet — `frontend/src/components/BuyCreditsSheet.vue`

Rule: one tap on a pack sends at most one checkout request, and the page leaves for Stripe only with a URL the backend returned while the sheet is still open. A guest sees the sheet but never sends a checkout request.

Lifecycle that matters: the sheet is opened from the lobby, the account page, the room (点将卡 and 道具) and the game (本局VIP inside `PlayerNotesSheet` and on the speech card). `GameView` rebuilds `DayPhase` (and so the notes sheet) on every day sub-phase change, so the buy sheet can be destroyed while a checkout request is in flight.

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

## Leaving the game page: the last cue — `frontend/src/composables/useAudioService.ts` (`onUnmounted`)

Rule: when the game page goes away to the result page (only the end of the game goes there), the narration that is playing, and any cue queued behind it, plays to its end; any other way out stops all narration; a cue still waiting for a tap is dropped, never played later; background music that waits for a tap is dropped and does not count as a waiting cue.

Lifecycle that matters: `GameView` calls `useAudioService` once and unmounts when it pushes `/result` (the `GameOver` STOMP event, the `GAME_OVER` phase watch, or a mount on a finished game) or when the player leaves. The `GameOver` event pushes before any state fetch, so at unmount the phase can still be `NIGHT`. A night that ends the game sends its last close-eyes cue (files 2.04–2.35 s) `audioCooldownMs` (2000 ms in production) before `GameOver`, and that cue can start up to ~0.8 s late, queued behind the open-eyes cue.

Links:

- `GameView.vue` GAME_OVER watch → `/result`; `ResultView.vue` plays no audio; BGM still stops on unmount (`stopBgm`), before the check: `audioService.isAudioBlocked()` is also true while only the BGM start waits for a tap (iOS refuses a start that comes from a server push; the element is new each night), and `stopBgm` clears that.
- `audioService.stopAll()` (its comment's "game ends mid-narration" case): a cue that plays to its end fires `onended`, so the queue does not stick; a cue that never ends is cleared by the 15 s stuck-queue self-heal at the next game's first cue.
- Backend `NightOrchestrator` (close-eyes → `audioCooldownMs` → `resolveNightKills` → `GameOver`): unchanged, so the pace of the night does not change.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The cue fails to play | The queue moves on; nothing sticks | `FE/audioService.test.ts › continues queue when play() rejects` |
| slow | The last cue started late and `GameOver` comes while it plays | It plays to its end on the result page | `frontend/e2e/real/werewolf-win.spec.ts › 2. Play rounds until werewolf wins, verify result screen` |
| order | The `GameOver` event moves the page to `/result` before the game state says `GAME_OVER` | The cue still plays to its end: the rule reads the route, not the phase | `FE/useAudioServiceGameEnd.test.ts › the GameOver event moves to the result page before the state says GAME_OVER: the cue still finishes` |
| teardown | The game ends; the page goes to `/result` while a cue plays | The cue plays to its end; BGM stops | `FE/useAudioServiceGameEnd.test.ts › a game that ended lets the playing cue finish after the page goes away` |
| two-at-once | The next game's first cue arrives while the last cue of the ended game still plays | The new cue is added behind it; the two never overlap | `FE/useAudioService.test.ts › high-priority sequence (>=10) APPENDS when queue still has role-owned audio in flight` |
| wrong-caller | The player leaves a running game | All narration stops | `FE/useAudioServiceGameEnd.test.ts › leaving a game that is still running stops all narration` |
| wrong-caller | The game ends while a cue plays and only the night background music waits for a tap (the phone refused its start) | The cue plays to its end; the waiting music is dropped | `FE/useAudioServiceGameEndBgm.test.ts › a game that ended while only the background music waits for a tap lets the playing cue finish` |
| wrong-caller | The game ends while the cue waits for a tap (autoplay blocked) | The cue is dropped; a tap on the result page plays nothing | `FE/useAudioServiceGameEnd.test.ts › a game that ended with its cue still waiting for a tap drops the cue` |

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
- After the return, 本局VIP is unlocked the existing way (two taps); the backend charges from the wallet in the database (`VoteInsightService.unlock`), so a fresh top-up is enough.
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

## Buying a perk card (success, refusal, no answer) — `frontend/src/views/RoomView.vue` (`handleBuyPerk`)

Rule: a buy that goes through says 「購買成功」, and ×N and the balance are the server's numbers (from the database). A refusal shows its reason: for `INSUFFICIENT_CREDITS`, read the balance from the server, and only if it is still short show 「金幣不足，還差 ◈N」 with 去充值 (buy sheet for the perk price); if that balance read fails, 「金幣不足（暫時無法讀取餘額）」 with no number. Any other refusal shows the translation of its code (`room.perkErrors.*`), and 操作失敗 (`room.actionFailed`) for an unknown or missing code. No answer or a 5xx answer: send once more at once with the same request id (the server charges once per id), and show that answer. No answer again: 「網路不穩，無法確認是否購買成功。請重試，不會重複扣款。」, read the cards and the balance again, and keep the id for the next tap (owner 2026-12-19; prototype `design/perk-backpack-prototype.html`, switch 網路：購買沒有回應). The backend's English text is never shown.

Links:

- Backend: `PerkController` buy sends `code: INSUFFICIENT_CREDITS`; every refusal of buy and choose has a code.
- The choose sheet's error (`perk-sheet-error`) uses the same translation; 点将卡 refusals use `rolePick.errors.*` the same way.
- Same text and button as the 本局VIP shortfall (`buy.short`, `buy.topUp`); same buy sheet (`BuyCreditsSheet`, not in game mode).
- The 点将卡 去充值 in the same room opens the same sheet (`RolePickPanel` `topUp` → `buyFor`).
- Buy ids: pending ones live in `sessionStorage` `perkBuyIds:<userId>` (per tab and per player; logout does not clear them); the backend index is per user too: `(user_id, request_id)`, `V53`.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Refused: too few coins | 「金幣不足，還差 ◈N」 from the server balance; 去充值 opens the sheet for the price | `FE/RoomViewPerks.test.ts › too few coins: says how many are missing from the server balance, and 去充值 opens the sheet for the price` |
| fails | Refused for another reason | The translation of the code; no 去充值 | `FE/RoomViewPerks.test.ts › other refusals show the translated code and no 去充值 button` |
| fails | Refused with an unknown or missing code | 操作失敗, never the backend text | `FE/RoomViewPerks.test.ts › an unknown or missing code shows 操作失敗, never the backend text` |
| fails | Refused: too few coins, and the balance read after it fails | 「金幣不足（暫時無法讀取餘額）」: no number from a balance kept in the browser, no 去充值 (owner 2026-12-19) | `FE/RoomViewPerks.test.ts › too few coins, and the balance read fails: says so, with no number and no 去充值` |
| rule | A buy goes through | 「購買成功」; ×N is the server's answer, the balance is read again | `FE/RoomViewPerks.test.ts › a buy that goes through says 購買成功, with the count from the server` |
| fails | No answer; the resend with the same id goes through | 「購買成功」 with the server's count; both sends carry one id | `FE/RoomViewPerks.test.ts › no answer, then the resend with the same id goes through: 購買成功` |
| fails | No answer; the resend is refused | The reason of the refusal | `FE/RoomViewPerks.test.ts › no answer, then the resend is refused: shows the reason` |
| fails | No answer twice | 「網路不穩，無法確認是否購買成功。請重試，不會重複扣款。」; the cards and the balance are read again; the next tap reuses the id | `FE/RoomViewPerks.test.ts › no answer twice: says the purchase is unconfirmed, reads the cards again, and the next tap reuses the id` |
| slow | A buy request hangs | Each send gives up after 15 s, so the unconfirmed message shows after at most 30 s | `FE/roomServicePerks.test.ts › buyPerk POSTs /room/perk/buy with numeric roomId and the request id, and returns my cards` |
| order | The host turns perks off after a buy message showed | 「購買成功」 and any error box go away, as in the prototype | `FE/RoomViewPerks.test.ts › perks switched off clears the buy message` |
| order | A buy is on its way when the host turns perks off | Its answer still shows (「購買成功」 or the reason): the card was bought | ACCEPTED (owner 2026-12-19) — buying and using are two things: the buy happened; perks off only stops using cards in this room |
| fails | A 5xx answer (a gateway cut a buy that may have gone through) | Same as no answer: resent with the same id | `FE/RoomViewPerks.test.ts › a 5xx answer is an unknown outcome too: resent with the same id` |
| rule | A refusal (4xx) | Ends the request id; the next buy sends a new one | `FE/RoomViewPerks.test.ts › a refusal ends the request id: the next buy sends a new one` |
| fails | The stored ids are damaged (`null`, a number, an id that is not text) | Ignored; the buy is sent with a fresh id | `FE/RoomViewPerks.test.ts › damaged stored buy ids are ignored: the buy is sent with a fresh id` |
| fails | The browser refuses to save the ids (private mode, quota) | The buy runs as usual; only the reload memory is lost | `FE/RoomViewPerks.test.ts › storage that refuses to save does not block or confuse a buy` |
| fails | The browser throws when the ids are read (Safari security settings) | The buy runs with a fresh id | `FE/RoomViewPerks.test.ts › storage that throws on read does not block a buy` |
| rule | Every pending id is answered | The stored key is removed, not left as an empty `{}` | `FE/RoomViewPerks.test.ts › no pending id leaves no stored key behind` |
| rule | An answered buy (success or refusal), then a reload | The id is gone: the next tap sends a new id | `FE/RoomViewPerks.test.ts › an answered buy is forgotten across a reload: the next tap sends a new id` |
| wrong-caller | A pending id, then a logout and another player logs in on the same tab | Each player has their own stored ids: the other player gets a new id, and the first player gets theirs back after logging in again | `FE/RoomViewPerks.test.ts › a pending id belongs to its player: after a real logout another player gets a new id, the first gets theirs back` |
| teardown | A buy with no answer went through; the player reloads or leaves, comes back and taps the same card | The pending id is kept in `sessionStorage`, so the tap reuses it and the server charges once (owner 2026-12-19) | `FE/RoomViewPerks.test.ts › a buy with no answer keeps its id across a reload: the next tap reuses it` |
| two-at-once | The automatic resend after no answer | It carries the same request id, so the server charges once | `FE/RoomViewPerks.test.ts › no answer, then the resend with the same id goes through: 購買成功` |
| slow | The balance read after the refusal is slow | Cards stay off until the message shows | `FE/RoomViewPerks.test.ts › a slow balance read after a too-few-coins refusal keeps the cards off until the message shows` |
| order | The balance read after the refusal already covers the price | 「金幣不足」 (the code's translation); no 去充值 | `FE/RoomViewPerks.test.ts › too few coins, but the server balance now covers the price: the translated text, no 去充值` |
| teardown | The room unmounts during the balance read | Nothing | N/A — the message only sets this view's refs; nothing navigates |
| two-at-once | A second tap while the first request is on its way | Not possible | N/A — `perkBusy` disables every 購買 button while one request is on its way |
| wrong-caller | Guest taps 去充值 | The sheet blocks them | `FE/BuyCreditsSheet.test.ts › a guest sees the note and sends no checkout request` |
| rule | Every code the backend sends | Has a zh and an en text | `FE/RoomViewPerks.test.ts › every perk error code has a zh and an en text` |
| rule | Backend code for the refusal | `INSUFFICIENT_CREDITS` | `BE/integration/controller/PerkControllerTest.kt › POST buy returns 400 with code INSUFFICIENT_CREDITS when the player has too few credits` |

## Perk cards (道具) — `backend/.../service/PerkService.kt` (`buy`, `choose`, `releaseForUser`, `onGameStart`), `PerkSettlementService.kt`

Rule: a card is paid once, when it is bought, and stays the player's until it saves them (a 本局VIP card: until a game it was chosen for ends normally). Every other end (not chosen, not drawn, no effect, cancelled game, leave, kick, stale room) gives the card back exactly once, as an `OWNED` row, and pays no coins. 点将卡 and a 本局VIP bought during the game keep their coin refunds.

Lifecycle: one row per card in `perk_activations`. `OWNED` (no room) → `choose` makes it `ACTIVE` in a room → the game start binds it; a card that can never help its holder's role (`cardUseless`: 狼美人's 免刀, the witch's 免毒, the seer's 免查) becomes `VOID` even when it is the only one; when several other players chose the same card, one is drawn and the others become `VOID` (shown as in use until the game ends) → game end: `CONSUMED` if it saved the holder, else `RETURNED` plus a new `OWNED` row (price 0). A `VOID` card stays `VOID` (only `settled_at` is set), so the game review never counts it as a save; the account shows it as in use until settled, then as returned. A choice made again, a leave, a kick or the stale-room sweep puts an unbound card back to `OWNED`.

Links:

- Owner decisions 2026-12-19, prototype `design/perk-backpack-prototype.html`. The word 背包 is never shown to players.
- Wolves keep their cards (no more `VOID` for a wolf): 免刀 blocks a self-knife, 免毒 the poison, 免死 both.
- The room view and the room broadcast no longer name who holds a card (`perkActivations`, `PERK_UPDATE` and the seat badge are removed).
- Text: perk descriptions in `V52` and `E2ePerkSeeder` (no more 「分配为狼人…退还」); `/help` section on perks; account status names `OWNED`/`RETURNED`.
- Endpoints: `POST /api/room/perk/buy`, `POST /api/room/perk/choose`, `GET /api/perks/inventory`; `activate` and `withdraw` are removed.
- Draw by role (owner 2026-12-19): the rule lives in `cardUseless` next to `KEPT_PERK_CODES`; `/help` line 「對你的身份沒用的卡…不參加抽籤，卡會保留。」; prototype `design/perk-backpack-prototype.html` result notes. No board-level rule (no witch or no seer in the game) and no exclusion for 免死.
- 本局VIP card (owner 2026-12-20, prototype `design/perk-backpack-prototype.html`): the fifth code in `KEPT_PERK_CODES`, sold in the room at the in-game price; never drawn (every holder keeps it); marked at the deal, so a finished game uses it up; its holder is this game's VIP (`VoteInsightService.isVip` reads the bound row). Settlement tells it from an in-game purchase by the in-game payment (`VoteInsightService.paidInGame`): coins back for that one, a card back for the card.
- 免查 "saved" its holder only when the night-1 seer check on them was blocked: `SeerHandler` marks the card at that moment (owner 2026-12-19); the deal never marks it. `/help` seal case 「第一夜預言家沒有查驗你」.
- 点将卡 whose camp is not on the dealt board (the host took it off after the buy): the pick and its frozen coins stay until the deal, which refunds them. `myRolePick.noSeats` (owner-only payload, `GameService` state) tells this from a lost draw; the gold result band on the role card has the title `rolePick.noSeats` 「本局無此陣營」 instead of `game.rolePickMissed` 「點將卡未抽中」 (the line under it stays `game.rolePickRefunded`; prototype `design/role-pick-result-prototype.html`, situation 本局無此陣營); `/help` seal case 「本局無此陣營」; real e2e `role-pick-card.spec.ts` 「Role-pick card that misses」. The post-game review (`rv.rolePickMiss` 未抽中) does not tell the two apart yet.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Buy with too few coins | No card, no charge | `BE/integration/PerkServiceIntegrationTest.kt › buy with too few credits adds no card and charges nothing` |
| fails | Choose a card the player does not own | Refused; nothing is chosen | `BE/integration/PerkServiceIntegrationTest.kt › choosing a card the player does not own is refused and chooses nothing` |
| slow | A slow database | Only the answer is late | N/A — each call is one short transaction and keeps no state between calls |
| order | Choose again before the game | The earlier card goes back; the new one is chosen | `BE/integration/PerkServiceIntegrationTest.kt › choosing again puts the earlier card back` |
| order | A leave or kick that read the card before the game start bound it | The card stays in the game; it is not given back twice | `BE/integration/PerkServiceIntegrationTest.kt › a card the game start bound is not put back by a late leave` |
| teardown | The player leaves or is kicked before the start | The chosen card goes back; no coins | `BE/integration/PerkServiceIntegrationTest.kt › leaving the room puts the chosen card back without coins` |
| teardown | The room never starts | The sweep puts the card back; a card bought long ago and chosen just now stays chosen | `BE/integration/PerkRefundSweepTest.kt › the sweep puts back a card chosen in a stale room and keeps one chosen just now` |
| teardown | The game is cancelled | The card comes back; no coins | `BE/integration/PerkServiceIntegrationTest.kt › a cancelled game gives the chosen card back and pays no coins` |
| two-at-once | Several players chose the same card | One is drawn at random and protected; the others are not, and get the card back at game end | `BE/integration/PerkServiceIntegrationTest.kt › several players chose the same card - one is drawn, the others get it back at game end` |
| two-at-once | Settlement runs twice | The card comes back once | `BE/integration/PerkServiceIntegrationTest.kt › settlement twice gives the card back once` |
| two-at-once | The witch and a villager chose 免毒 | The villager always holds it; the witch's card is `VOID` and comes back at game end | `BE/integration/PerkServiceIntegrationTest.kt › the witch and a villager chose 免毒 - the villager always holds it, the witch's card is VOID and comes back` |
| two-at-once | The same buy sent again (same request id, the first answer was lost) | One card, one charge; the second answer is the inventory | `BE/integration/controller/PerkControllerTest.kt › POST buy sent twice with one request id charges once and answers the inventory both times` |
| order | The resend of a buy that went through arrives after the room changed (perks off, game started, player kicked) | Answered as the first buy: the inventory, no charge, no refusal. One code path for all three: the id is checked before any room check, so the test uses one of them (game started) | `BE/integration/PerkServiceIntegrationTest.kt › the resend of a buy that went through is answered as that buy even after the game started` |
| two-at-once | The same request id at the same moment | One card, one charge (unique index on user and request id) | `BE/integration/PerkServiceIntegrationTest.kt › two buys with one request id at the same moment give one card and one charge` |
| wrong-caller | Another player sends the same request id | Their own buy goes through; the id is per player | `BE/integration/controller/PerkControllerTest.kt › POST buy sent twice with one request id charges once and answers the inventory both times` |
| wrong-caller | A buy with no request id, an empty one, or one over 64 characters (an old page, a broken client) | 400, nothing charged; an old page shows 操作失敗 until it is reloaded (owner accepted 2026-12-19) | `BE/integration/controller/PerkControllerTest.kt › POST buy without a valid request id is 400 and charges nothing` |
| wrong-caller | A used request id sent for another card | 400 `PERK_REQUEST_INVALID`, nothing charged | `BE/integration/controller/PerkControllerTest.kt › POST buy with a used request id for another card is 400 and charges nothing` |
| rule | The same card bought again after the first one was used, with a new request id | Charged again; one more card | `BE/integration/controller/PerkControllerTest.kt › the same card bought again after it was used, with a new request id, is charged again and gives a new card` |
| two-at-once | Two buys at the same moment (different request ids) | Two charges, two cards | `BE/integration/PerkServiceIntegrationTest.kt › two buys at the same moment give two cards and two charges` |
| two-at-once | Two choices at the same moment by one player | At most one first-night card is chosen | `BE/integration/PerkServiceIntegrationTest.kt › two choices at the same moment leave at most one first-night card chosen` |
| wrong-caller | Two first-night cards in one choice | Refused | `BE/integration/PerkServiceIntegrationTest.kt › choosing two first-night cards is refused` |
| wrong-caller | Buy or choose in a room with perks off | Refused; nothing is charged | `BE/integration/PerkServiceIntegrationTest.kt › a room with perks off refuses buy and choose` |
| wrong-caller | Buy or choose after the game started | Refused | `BE/integration/PerkServiceIntegrationTest.kt › buy and choose after the game start are refused` |
| wrong-caller | Another player looks at the room | No player's card is shown | `BE/integration/PerkServiceIntegrationTest.kt › the room view names no card holder` |
| wrong-caller | A player who lost the draw reads their history during the game | The card shows as in use | `BE/integration/PerkServiceIntegrationTest.kt › a player who lost the draw sees the card in use until the game ends` |
| wrong-caller | A 点将卡 code through buy or choose | Refused | `BE/integration/PerkServiceIntegrationTest.kt › buy and choose refuse role-pick codes` |
| rule | A 本局VIP card | Bought in the room like the other cards; chosen together with one first-night card and 免查 | `BE/integration/PerkServiceIntegrationTest.kt › 本局VIP card - bought in the room, chosen with a first-night card and 免查` |
| two-at-once | Several players of a room chose a 本局VIP card | No draw: each keeps it at the deal | `BE/integration/PerkServiceIntegrationTest.kt › 本局VIP cards - every holder keeps it at the deal, no draw` |
| rule | A finished game, the 本局VIP card never used (no 3:00, no vote view) | Used up; one card less; no coins | `BE/integration/PerkServiceIntegrationTest.kt › 本局VIP card - used up when the game ends, even if never used` |
| teardown | A cancelled game with a 本局VIP card | The card comes back; no coins | `BE/integration/PerkServiceIntegrationTest.kt › 本局VIP card - a cancelled game gives the card back and pays no coins` |
| rule | The card saved its holder | Used up; one card less | `BE/integration/PerkServiceIntegrationTest.kt › a card that saved its holder is used up` |
| rule | The card had no effect | It comes back after the game; no coins | `BE/integration/PerkServiceIntegrationTest.kt › a card that had no effect comes back after the game, with no coins` |
| rule | 免查: the seer checks someone else on night 1 | The card comes back after the game; no coins | `BE/integration/PerkSettlementServiceIntegrationTest.kt › check immunity comes back when the seer checks someone else on night 1` |
| rule | 免查: the seer checks its holder only on night 2 | The card comes back after the game | `BE/integration/PerkSettlementServiceIntegrationTest.kt › check immunity comes back when the seer checks its holder only on night 2` |
| rule | 免查: the seer checks its holder on night 1 | Used up; one card less | `BE/integration/PerkSettlementServiceIntegrationTest.kt › check immunity is used up when the seer checks its holder on night 1` |
| rule | 免查: who marks the card | Only the blocked night-1 check; a seer in the game is not enough | `BE/unit/role/RoleHandlerTest.kt › seer check on night 1 of a check-immunity holder gives no result` |
| rule | 免查: the deal with a seer in the game | The card is not marked | `BE/integration/PerkServiceIntegrationTest.kt › onGameStart does not stamp check immunity even with a seer - only a blocked check does` |
| rule | Only the seer chose 免查 | `VOID`, shown as in use, comes back; no check is blocked | `BE/integration/PerkServiceIntegrationTest.kt › only the seer chose 免查 - VOID, it comes back, and the seer's check is unaffected` |
| rule | 狼美人 alone with 免刀 | `VOID` | `BE/integration/PerkServiceIntegrationTest.kt › 狼美人 alone with 免刀 - VOID` |
| rule | 免死 on the witch | Stays in the draw (half of it still helps) | `BE/integration/PerkServiceIntegrationTest.kt › 免死 on the witch stays in the draw` |
| rule | The room catalog | Fixed order 免死, 免刀, 免毒, 免查, 本局VIP | `BE/integration/PerkServiceIntegrationTest.kt › catalog lists the cards in a fixed order, 本局VIP last` |
| rule | Every role × every card is classified | A new role fails the guard until it is classified | `BE/unit/service/CardUselessTest.kt › every role is classified for every kept card` |
| rule | The holder is a wolf | The card stays live at the deal | `BE/integration/PerkServiceIntegrationTest.kt › a wolf's card stays live at the deal` |
| rule | A wolf with 免刀 is knifed by the pack on night 1 | Survives; the card is used up | `BE/integration/NightImmunityIntegrationTest.kt › a wolf holding knife immunity survives a self-knife on night 1` |
| rule | The game review after settlement | A card that lost the draw never shows as protecting its holder | `BE/integration/GameReviewIntegrationTest.kt › a 免毒 holder who lost the draw, knifed and poisoned, shows a POISON death after settlement` |
| rule | 点将卡 whose camp is not on the dealt board | Refunded at the deal; the holder's payload says `noSeats`, a lost draw does not | `BE/integration/PerkServiceIntegrationTest.kt › myRolePick tells a lost draw from a board with no such role` |
| rule | The reveal of a 点将卡 refunded because the board had no such role | Gold band titled 「本局無此陣營」 over 「你點了「X」· N◈ 已退回」; 「點將卡未抽中」 only for a lost draw | `FE/gameViewRolePickLine.test.ts › says the board had no such role when the card was refunded for that reason, not 未抽中` |
| rule | The post-game review of a 点将卡 refunded because the board had no such role | Same reason as the reveal band (「本局無此陣營」) | OPEN — needs the owner: `GameReview.vue` still shows `rv.rolePickMiss` 「未抽中」 for it; fixing it adds `noSeats` to `ReviewRolePick` |
| rule | 点将卡 「凍結」 amount | Counts role picks only; a chosen card's coins never come back | `BE/integration/RolePickServiceIntegrationTest.kt › a chosen perk card is not counted as frozen - its coins never come back` |
| rule | Switching 点将卡 while holding one | 餘額不足 only when balance + 凍結 is below the price (the server gives the held card's coins back first) | `FE/RolePickPanel.test.ts › switching cards counts the held card: the server gives its frozen coins back first` |
| rule | Counts | `inventory` counts `OWNED` cards per kind and lists this room's choice | `BE/integration/PerkServiceIntegrationTest.kt › inventory counts owned cards and lists the choice in this room` |
| rule | Cards chosen in a room when this version ships | They go back to their owners | `BE/integration/FlywayMigrationsIntegrationTest.kt › V52 puts cards chosen in a waiting room back to their owners` |

## Perk panel and the choice before 準備 — `frontend/src/views/RoomView.vue`, `frontend/src/components/PerkChooseSheet.vue`

Rule: counts always come from the server; 準備 (or 開始遊戲 for the host) first reads the counts, opens the sheet when the player has a card, saves the choice, and only then sends ready or start. A failed step stops there with a message.

Lifecycle: `RoomView` lives while the room waits; when the game starts it routes to the game and unmounts, so the sheet goes with it.

Links:

- Panel title stays 道具 (`account.perks`); rows show `×N` and 購買 (`room.perkBuy`); the note for a room with perks off is `room.perksOffNote` 「本房間未開放道具…」 and every 購買 is disabled.
- The sheet's text is under `perkSheet.*`; the host's confirm button says 開始遊戲 (`room.startGame`).
- The 点将卡 panel lost its wolf hint (`rolePick.immunityHint`): a wolf's card now works.
- The 去充值 path is the unit "Too few coins for a perk" above.
- After ready the panel shows 「本局使用：…」 to the player only.
- The 点将卡 panel (`RolePickPanel`) reloads on a board change; a chosen card whose camp left the board stays shown, selected and off with 「本局無此陣營」 (`rolePick.noSeats`), as the GOD card already did; the reveal line for it is in the unit "Perk cards (道具)".

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | Reading the counts on 準備 fails | A message; not ready | `FE/RoomViewPerks.test.ts › the counts fail to load on 準備: a message, and no ready` |
| fails | Saving the choice fails | The code's translation in the sheet; not ready | `FE/RoomViewPerks.test.ts › a refused choice shows the message and does not get ready` |
| slow | Reading the counts on 準備 is slow | 準備 is off until it answers; one ready | `FE/RoomViewPerks.test.ts › a slow count read on 準備 keeps the button off and sends ready once` |
| order | A buy answers | The count is read again from the server | `FE/RoomViewPerks.test.ts › a buy that goes through says 購買成功, with the count from the server` |
| teardown | The game starts while the sheet is open | Nothing | N/A — the room view and its sheet unmount on the route change; a late answer only sets their refs |
| two-at-once | Confirm tapped twice | One choice and one ready | `FE/RoomViewPerks.test.ts › confirm tapped twice sends one choice and one ready` |
| wrong-caller | Room with perks off | 購買 disabled with the note; 準備 sends ready without the sheet | `FE/RoomViewPerks.test.ts › perks off: 購買 is disabled with the note, and 準備 gets ready without the sheet` |
| wrong-caller | The host | Chooses in the same sheet before the start | `FE/RoomViewPerks.test.ts › the host chooses in the sheet before the game starts` |
| wrong-caller | No cards | 準備 gets ready without the sheet | `FE/RoomViewPerks.test.ts › no cards: 準備 gets ready without the sheet` |
| rule | One card | The same sheet, with that card chosen | `FE/RoomViewPerks.test.ts › one card: the same sheet, with that card chosen` |
| rule | Several cards | The strongest first-night card and 免查 are chosen by default | `FE/RoomViewPerks.test.ts › several cards: the strongest first-night card and 免查 are chosen by default` |
| rule | A 本局VIP card | A tick of its own with its two benefits (`perkSheet.vipGives`), on by default, sent with a first-night card and 免查 | `FE/RoomViewPerks.test.ts › 本局VIP is a tick of its own, on by default, chosen with a first-night card and 免查` |
| rule | Only a 本局VIP card | Its tick alone, with no 「另外可加」 line | `FE/RoomViewPerks.test.ts › only a 本局VIP card: the sheet shows its tick alone` |
| rule | Ready again after 取消準備 | The sheet starts from the earlier choice | `FE/RoomViewPerks.test.ts › ready again after 取消準備: the sheet starts from the earlier choice` |
| rule | After ready | The panel shows this game's cards | `FE/RoomViewPerks.test.ts › after ready the panel shows this game's cards` |
| rule | Counts | Each row shows ×N from the server, no holder names | `FE/RoomViewPerks.test.ts › each card shows how many I own and no holder` |
| rule | The host takes a chosen 点将卡's camp off the board (混血兒 or the gods) | The card stays shown and selected, off, with 「本局無此陣營」; 凍結 still matches its price | `FE/RolePickPanel.test.ts › a chosen 混血兒 card stays shown, selected and off with 本局無此陣營 when the board loses it` |
| rule | The same card before the deal: does the panel say the coins come back? | The panel says it will be refunded at the deal | OPEN — needs the owner: the panel shows 本局無此陣營 and 凍結, but `rolePick.hint` names only 沒抽中 / 遊戲取消 and the draw note is hidden at 0 seats; a new line changes player text (and maybe the help screenshot) |

## My perks on the account page — `frontend/src/views/AccountView.vue`

Rule: 「我的道具」 shows each card kind with ×N from the server (`GET /api/perks/inventory`, no room); 「道具記錄」 names every status the server sends, and a card that came back at price 0 shows no price.

Links:

- Same counts as the room panel (`perk-count-*`); same words 我的道具 / 道具記錄 on `/help` (section 6) and in the help screenshot `account-perks`.
- Status names `account.perk.*`: OWNED 未使用, ACTIVE 使用中, CONSUMED 已使用, RETURNED 沒有用上，保留, REFUNDED 已退還; the backend never sends `VOID` (`PerkService.myActivations`).
- Mock data `MOCK_MY_PERKS`, `MOCK_PERK_CATALOG`; e2e `account.spec.ts`.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The count read fails | A message in the section; the rest of the page works | `FE/AccountView.test.ts › a failed perk count read shows a message; the rest of the page works` |
| slow | The count read is slow | The section fills in when it answers | N/A — one read on mount; it only sets this view's refs |
| order | Two answers out of order | Not possible | N/A — one read on mount |
| teardown | The page is left during the read | Nothing | N/A — the answer only sets this view's refs |
| two-at-once | Two reads at once | Not possible | N/A — one read on mount |
| wrong-caller | Not logged in | Nothing is read | `FE/AccountView.test.ts › not logged in: shows the sign-in prompt and fetches nothing` |
| rule | Counts | Each kind with ×N from the server | `FE/AccountView.test.ts › my perks: each card with ×N from the server` |
| rule | Status names | Every status the server sends has its Chinese name | `FE/AccountView.test.ts › renders the Chinese label for every perk status` |
| rule | A card that came back | Its row (price 0) shows no price | `FE/AccountView.test.ts › a card that came back costs nothing, so its row shows no price` |

## This game's cards on the result page — `frontend/src/views/ResultView.vue`

Rule: the block lists only my cards bound to this game, read from the server by game id (`GET /api/perks/my?gameId=N`, the caller's rows only): used → 「救了你，已用掉」 (本局VIP: 「本局已生效，已用掉」); anything else → 「沒有用上，下一局還能用」; a 本局VIP paid back in coins (bought during a cancelled game) shows no line.

Links:

- Same row shape and shown status as the account history (`PerkService.myActivations`); `walletService.getGamePerks`.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The history fails to load | No block; the rest of the page works | `FE/ResultViewPerks.test.ts › a failed history read shows no card block` |
| slow | The history is slow | The block appears when it answers | N/A — one read on mount; it only sets this view's refs |
| order | Two reads | Not possible | N/A — one read on mount |
| teardown | The page is left during the read | Nothing | N/A — the answer only sets this view's refs |
| two-at-once | Two reads at once | Not possible | N/A — one read on mount |
| wrong-caller | No card in this game | No block | `FE/ResultViewPerks.test.ts › no card in this game shows no block` |
| rule | Used and returned cards | 「救了你，已用掉」 and 「沒有用上，下一局還能用」 | `FE/ResultViewPerks.test.ts › a used card and a returned card show their lines` |
| rule | 本局VIP: used, a card back, coins paid back | 「本局已生效，已用掉」, 「沒有用上，下一局還能用」, no line | `FE/ResultViewPerks.test.ts › 本局VIP: used says 本局已生效, a card back says 下一局還能用, coins paid back show no line` |
| rule | The en UI | The name and the line are joined by the locale's `result.perkLine` (zh `：`, en `: `), never a full-width colon in English | `FE/ResultViewPerks.test.ts › the en line uses an ASCII colon, not the full-width one` |
| rule | More than 50 newer rows in my history | This game's cards still show: they are read by game id | `FE/ResultViewPerks.test.ts › reads this game's cards from the server by game id, not from the newest history` |
| rule | The server read by game id | That game's rows, even behind 50 newer ones; never another user's | `BE/integration/controller/PerkControllerTest.kt › GET perks-my with gameId returns that game's rows behind 50 newer ones, and never another user's` |

## Perk names and descriptions on screen — `frontend/src/utils/perkText.ts`

Rule: a perk's name and description come from the locale files by perk code (`perkText.<CODE>.name` / `.desc`), in the UI's language and script; the server's text (the database row, Simplified Chinese) shows only for a code the locale files do not know.

Links:

- Callers: the room panel and its 「本局使用」 line (`RoomView.vue`), the choose sheet (`PerkChooseSheet.vue`), 我的道具 and 道具記錄 (`AccountView.vue`), 本局道具 (`ResultView.vue`).
- Same names elsewhere: the 点将卡 panel (`rolePick.*`, 點將卡 · 狼人; en calls the 神 camp "God" in `rolePick.god`, `rolePick.campGod` and `perkText.ROLE_PICK_GOD`, like `rv.rolePickCamp.GOD`, because "Good" also covers villagers; the result band on the role card, `game.rolePickSpent` / `game.rolePickRefunded` in `GameView.vue`, takes its camp names from `rv.rolePickCamp.*`), the 本局VIP card and its lock (`notes.unlock`, `notes.vipGives`, `perkSheet.vipGives`), the `/help` sub-titles and price labels (`helpContent.ts`, zh only; the guard test holds the sub-titles to `perkText.*.name`), and the help screenshot `account-perks.webp` (rerun `scripts/help-screenshots.mjs` when a name changes).
- The server text stays as it is: `V19`, `V31`, `V45`, `V48`–`V50`, `V52`, `V55` and `E2ePerkSeeder` (Simplified), mock data `MOCK_PERK_CATALOG`, `MOCK_MY_PERKS`, `MOCK_HELP_FACTS`. Only the descriptions of the room cards show (the room catalog hides role picks), so the role-pick rows' old refund text is never shown.

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The server sends a code the locale files do not know (a new perk) | Its server name and description show | `FE/perkText.test.ts › a code the locale files do not know shows the server text` |
| slow | Text is slow | Nothing to wait for | N/A — the text is in the bundle; no call |
| order | The player switches the language with the page open | The names follow the new language | `FE/perkText.test.ts › the name follows a language switch` |
| teardown | The page goes away | Nothing | N/A — a pure lookup; it holds no state |
| two-at-once | Two pages read a name at once | Nothing | N/A — a pure lookup; it holds no state |
| wrong-caller | A perk the seeder sells has no name (or, for a room card, no description) in one locale | The test suite fails, before a player sees server text | `FE/perkText.test.ts › every perk the seeder sells has a name in both locales, and every room card a description` |
| rule | Room panel and choose sheet, server text in Simplified | zh: Traditional name and description; en: English | `FE/RoomViewPerks.test.ts › card names and descriptions come from the locale, not the server text` |
| rule | 我的道具 and 道具記錄 | zh: 點將卡 · 狼人, 本局VIP; en: English | `FE/AccountView.test.ts › perk names come from the locale, not the server text` |
| rule | 本局道具 on the result page | The locale's name | `FE/ResultViewPerks.test.ts › card names come from the locale, not the server text` |
| rule | `/help` (zh only) | Each card sub-title is the zh locale name | `FE/perkText.test.ts › the help sub-titles are the zh card names` |
| rule | The en 点将卡 panel | The 神 card and its draw note say "God" / "a god role", not "Good" | `FE/RolePickPanel.test.ts › en calls the god camp "God", not "Good" (villagers are good too)` |

## Pack names on screen — `frontend/src/utils/productName.ts`

Rule: a top-up pack's name comes from the locale files by product key (`productName.<key>`), in the UI's language and script; the server's name (the database row, Simplified Chinese) shows only for a key the locale files do not know.

Links:

- Callers: the buy sheet (`BuyCreditsSheet.vue`, `GET /api/payment/products` sends `productKey`) and 充值記錄 (`AccountView.vue`; `PaymentService.listOrders` now sends `productKey` next to `productName`; `PaymentOrderSummary.productKey`).
- The server name stays as it is: `V19` and `E2eProductSeeder` (Simplified), mock data `MOCK_PRODUCTS`, `MOCK_PAYMENT_ORDERS`. The Stripe checkout page still shows the server name (`StripeGatewayImpl` `setName`); it is Stripe's page, not this UI.
- Help screenshots `buy-packs.webp` and `account-orders.webp` (rerun `scripts/help-screenshots.mjs` when a name changes).

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| fails | The server sends a key the locale files do not know (a new pack) | Its server name shows | `FE/BuyCreditsSheet.test.ts › pack names come from the locale by product key, not the server text` |
| fails | The order's product row is missing | The server sends an empty name and key; the row shows no name | `BE/unit/service/AccountHistoryFallbackTest.kt › listOrders falls back to an empty productName and productKey when the product row is missing` |
| slow | Text is slow | Nothing to wait for | N/A — the text is in the bundle; no call |
| order | The player switches the language with the page open | The names follow the new language | `FE/AccountView.test.ts › pack names come from the locale by product key, not the server text` |
| teardown | The page goes away | Nothing | N/A — a pure lookup; it holds no state |
| two-at-once | Two pages read a name at once | Nothing | N/A — a pure lookup; it holds no state |
| wrong-caller | A pack the seeds sell (also a retired one an old order names) has no name in one locale | The test suite fails, before a player sees server text | `FE/productName.test.ts › every pack the seeds sell has a name in both locales` |
| rule | 充值記錄 rows | Each row carries its product key | `BE/integration/controller/PaymentControllerTest.kt › GET payment-orders returns only the caller's orders with all fields` |

## Host pacing buttons — `frontend/src/views/GameView.vue` (`action`, `actionPending`)

Rule: every button with which the host moves the game forward is off while a game action is on its way, so a second tap sends nothing and shows nothing; the flag lives in `GameView`, so a rebuilt child cannot keep it on.

Lifecycle that matters: `GameView` keys `VotingPhase`, `DayPhase`, `SheriffElection` and `NightPhase` on their sub-phase (and day), so the phase event can rebuild the screen before the HTTP answer comes back. `action()` sets the flag and clears it in `finally`.

Links:

- The buttons that follow the rule with `:disabled="actionPending"`: `start-night` (`GameView`); `night-resume` (`NightPhase`); `day-reveal-result`, `day-start-vote`, `day-enter-night`, `day-order-confirm`, `day-hunter-night-pass`, `day-badge-pass`/`day-badge-destroy` (`DayPhase`); `voting-reveal`, `voting-continue`, `badge-continue-night`, `voting-hunter-pass`, `badge-pass`/`badge-destroy` (`VotingPhase`); `sheriff-order-clockwise`/`sheriff-order-counter_clockwise`, `sheriff-reveal-result`, `sheriff-appoint`, `sheriff-end-result` (`SheriffElection`).
- The speech countdown buttons (`SpeechCard`) use their own `hold` guard, and a lost race there is silent (`SPEECH_CLOCK_ACTIONS` in `GameView`). Declare-out (`ActionMenu`) closes its sheet on the first confirm tap.
- `voting-continue` and `badge-continue-night` send the same `VOTING_CONTINUE` and carry the same label (`vote.night`: → 進入夜晚 / → Night); `day-enter-night` reads 進入夜晚 / Night (`day.night`).

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| two-at-once | The host double-taps → 進入夜晚 on the vote result | One request; no error message | `FE/gameViewHostPacing.test.ts › a double tap on 進入夜晚 sends one request and shows no error` |
| slow | The answer is slow | The button stays off until the answer is in | `FE/gameViewHostPacing.test.ts › a double tap on 進入夜晚 sends one request and shows no error` |
| order | The phase event arrives before the HTTP answer | The new screen's button is off, then on once the answer is in | `FE/gameViewHostPacing.test.ts › the screen is rebuilt before the answer: the button is on again once the answer is in` |
| teardown | `GameView` rebuilds the voting screen in the middle | No dead button: the flag is cleared when the answer is in | `FE/gameViewHostPacing.test.ts › the screen is rebuilt before the answer: the button is on again once the answer is in` |
| fails | The backend refuses | The button is on again | `FE/gameViewHostPacing.test.ts › the backend refuses: the button is on again, so the host can tap once more` |
| fails | The request fails on the network | The button is on again; the host is not stuck | `FE/gameViewHostPacing.test.ts › the request fails on the network: the button is on again, so the host is not stuck` |
| wrong-caller | A player who is not the host | No → 進入夜晚 button | `FE/gameViewHostPacing.test.ts › a player who is not the host gets no 進入夜晚 button` |

## Night start and turn order — `backend/.../game/night/NightOrchestrator.kt` (`initNight`, the role loop)

Rule: every night opens in WAITING while the night-entry cue plays; each role's turn opens (and its actions are accepted) only after that role's open-eyes cue, and the night never waits for an action that was already sent.

Links:

- Callers that start a night: `GamePhasePipeline.startNight` (night 1, with the WAITING pause), `VotingPipeline.goToNight` and `processGoToNightWithEventCollection` (every later night: after a vote result, a second PK tie, or `continueToNight` after a self-destruct day, a badge handover, a knight duel or a host declare-out). All of them go through `initNight`, so the rule is kept in one place.
- What reads the sub-phase: each role handler's sub-phase check (`WerewolfHandler`, `GargoyleHandler`, …), `NightPhase.vue` (WAITING shows the 「夜晚即將開始」 sleep screen), the mock night 2 in `frontend/src/mocks/index.ts` (already WAITING), the real e2e night drivers (they wait for each turn's sub-phase).

| Kind | Case | Required behaviour | Proof |
|---|---|---|---|
| wrong-caller | A wolf confirms a kill on night 2 while 「天黑請閉眼」 still plays | Refused; the wolves' turn opens after 「狼人請睜眼」 and the kill is taken then | `BE/integration/MechWolfMediumNightIntegrationTest.kt › night 2 - a wolf kill sent before wolf_open_eyes is refused, the turn opens after the cue` |
| rule | Night 2 on a standard board | Starts in WAITING; WEREWOLF_PICK is sent only after wolf_open_eyes | `BE/unit/service/NightOrchestratorTest.kt › night 2 starts in WAITING - the wolves' turn opens only after wolf_open_eyes` |
| rule | Night 2 on a gargoyle board (石像鬼 acts first) | Starts in WAITING; GARGOYLE_PICK is sent only after gargoyle_open_eyes | `BE/unit/service/NightOrchestratorTest.kt › night 2 on a gargoyle board starts in WAITING - the gargoyle's turn opens only after gargoyle_open_eyes` |
| rule | Night 1 | Starts in WAITING and pauses before the first turn | `BE/unit/service/NightOrchestratorTest.kt › startNightPhase with withWaiting=true - sub-phase starts as WAITING` |
| order | An action arrives between the turn's sub-phase write and the loop's await | Not lost: the turn ends | `BE/unit/service/NightOrchestratorTest.kt › an action that arrives while the loop sets up its await is never lost` |
| order | A late signal from the previous night | Does not end this night's first turn | `BE/unit/service/NightOrchestratorTest.kt › a stray action signal from before the night does not complete the wolves' turn` |
| fails | The loop fails before the first turn opens (night saved in WAITING) | It restarts; each cue plays once and the night reaches the day | `BE/unit/service/NightLoopRecoveryTest.kt › night 2 - a failure before the first turn opens restarts from WAITING, each cue played once` |
| fails | The loop keeps failing | It stops, marks the night stalled and tells the table once | `BE/unit/service/NightLoopRecoveryTest.kt › always failing - stops after max attempts, marks the night stalled and tells the table once` |
| slow | A living role's player does not act | The night waits for them (host-paced); it does not skip the turn | `BE/unit/service/NightOrchestratorTest.kt › REGRESSION - alive role blocks forever until submitAction is called` |
| teardown | The night is cancelled while the loop runs | Not restarted, not marked stalled | `BE/unit/service/NightLoopRecoveryTest.kt › a cancelled night is not restarted and not marked stalled` |
| two-at-once | The host resumes a night whose loop still runs | Refused: never two loops for one game | `BE/unit/service/NightLoopRecoveryTest.kt › resumeNight is rejected for a non-host, outside the night, and while the loop runs` |
