# WOLF MASTER feature investigation: speech-order strip and spectator bench

Date: 2026-12-17. Status: investigation only, no design and no code yet.

The owner wants three features from WOLF MASTER (a single-process Node + socket.io judge tool, v3.9) in werewolf-simple:

1. Speech-order strip — this file, part 1.
2. Speech countdown — designed separately, prototype at `design/speech-countdown-prototype.html`.
3. Spectator bench — this file, part 2.

All findings come from reading code. Nothing was run. Line numbers are from commit `480ca29d` and will drift. Backend paths are under `backend/src/main/kotlin/com/werewolf/`, frontend paths under `frontend/src/`.

WOLF MASTER source: Google Drive folder `1Q9P05nnTux0tSOiAmM8I7E4QqI01pVoy` (`app/engine.js`, `app/server.js`, `app/public/{player,host,common}.js`). Read-only access.

---

## Part 1 — Speech-order strip

The feature: in a speech phase every player sees `3 → 4 → 5 → 6`. The current speaker is highlighted. Seats that finished have a strike-through.

### How WOLF MASTER does it

- One object: `speech = {mode, order, idx, seconds, endsAt, pausedLeft, startedAt}` (engine.js:1000). `order` is a list of seats. `idx >= order.length` means the speeches are over.
- The server computes the order once, in `startSpeech(mode, order)`:
  - `discussion`: random start and random direction over living seats (`discussionOrder`, :1037). With a living sheriff, the sheriff picks the direction and speaks last (`orderFrom`, :1030).
  - `sheriff`: candidates, random start and direction (:647).
  - `sheriffpk` and `pk`: the tied seats.
  - `words` (last words): the queue of dead seats.
- `idx` advances on three paths, each `idx++` then `beginSpeaker()`: the speaker ends their own speech (`endSpeech`, :879, with a stale-`idx` guard), the host presses next (`nextSpeaker`, :1011), or timeout (`checkSpeechTimeout`, :1017).
- The whole `speech` object goes out in `publicView`. One function, `speechBlock` (common.js:45-58), renders it for player, host and spectator pages. All five modes use it.

### werewolf-simple today

| Speech type | Backend knows order and current speaker? | Evidence |
|---|---|---|
| Sheriff campaign | Yes | `model/SheriffElection.kt:27,31` (`speakingOrder` CSV of userIds, `currentSpeakerIdx`). Order set in `service/SheriffService.kt:478-489` (RANDOM) or `:496-521` (HOST_DRAW). Sent as `speakingOrder` + `currentSpeakerId` (`:134-135`). |
| Day discussion | No | `DaySubPhase` is only `RESULT_HIDDEN, RESULT_REVEALED, BADGE_HANDOVER` (`model/Enums.kt:78`). `DayPhaseState` has no order fields (`types/index.ts:941-954`). |
| Tie / PK speeches | No | A vote tie goes straight to `RE_VOTING` (`game/voting/VotingPipeline.kt:156-160`). Only `pkCandidateUserIds` exists (`model/Game.kt:77`). |
| Last words | No | No sub-phase or state. |

- Who advances: only the host, only in the sheriff campaign (`SHERIFF_ADVANCE_SPEECH`, `SheriffService.kt:308-349`, called from `views/GameView.vue:843`). It skips candidates who quit.
- Existing order UI: `components/SheriffElection.vue:190-207` and `:265-282`, a vertical list. No arrows. The only strike-through is for a candidate who quit (`:1401-1404`). `components/DayPhase.vue` shows no order.

### Gaps

Backend:
- No day speaking order or current index on `Game` (two columns, one new Flyway migration).
- No action to start or advance day speeches.
- No order fields in the `dayPhase` map (`service/GameService.kt:411`).
- No PK-speech or last-words stage.

Frontend:
- No horizontal strip component.
- No order fields on `DayPhaseState`.
- No "next speaker" control in `DayPhase.vue`.
- Mocks in `mocks/` have no day order.

### Smallest change

1. Frontend only: one `SpeechOrderStrip.vue` (props `seats: number[]`, `currentIdx`). Use it in `SheriffElection.vue` first, fed by the existing `speakingOrder` and `currentSpeakerId`.
2. Day discussion, copy the sheriff pattern: add `daySpeakingOrder` and `daySpeakerIdx` to `Game`; compute the order when the day reaches `RESULT_REVEALED`; add an advance action that broadcasts the existing `PhaseChanged` (frontend refetches, no new event type); expose `speakingOrder` and `currentSpeakerId` in `dayPhase`.
3. Skip PK speeches and last words. Neither is a stage today; adding them changes game flow.

### Open questions for the owner

1. Day order rule: random start and direction, sheriff picks the direction, or reuse the `sheriffSpeechOrder` room setting?
2. Is a player who dies mid-day (自爆, knight duel, host declare-out) skipped, as quit candidates are?
3. Are PK speeches and last words wanted as real stages?
4. Does the strip replace the vertical sheriff list or sit above it?

Already answered on 2026-12-17 by the countdown decisions: the speaker and the host can start and pause the timer, only the host can force-end, and at zero the next speaker is shown but must confirm the start. So "who advances" = timer expiry or host force-end.

### Not verified

- The next Flyway version number.
- Whether `HostDeclareOutService` and `SelfDestructService` need to touch a day order.

---

## Part 2 — Spectator bench

The owner's words: "观战席可以替换玩家". This has three readings. Their costs differ a lot.

### How WOLF MASTER does it

State: `s.spectators = [{token, pin, name, id}]`, apart from `s.players`.

- **A — bench.** `spectate` (engine 195-208): a seated player moves to the bench in the lobby only; a stranger can join the bench at any time, also mid-game. `unspectate` (209-218): lobby only, empty seat. A spectator's view is `publicView()` plus `me:{spectator:true}` and `action:null`: no role, no notes. `backToLobby()` keeps players and spectators ("再来一局").
- **B — swap.** `requestSwap` → `answerSwap` → `swapSeats` (223-245). Host can swap two seats directly. Lobby only.
- **C — mid-game takeover (a loophole, not a designed feature).** Every known token, spectators included, receives the room code (server.js:230). `recover(seat)` issues a new token for a seat and the role is inherited. Guards (server.js:269-283): correct room code, 10 wrong tries per IP per 10 minutes, the seat's old token must be offline, not a bot. No host approval.

### werewolf-simple today

- No spectator concept (grep finds only comments).
- `model/RoomPlayer.kt:13-47`: `seatIndex` nullable, unique (room,user) and (room,seat). `model/GamePlayer.kt:21-29`: `userId`, `seatIndex`, `role` are `val`.
- Join (`service/RoomService.kt:102-157`): a member can rejoin at any stage; a new user needs WAITING and a free place. A member with no seat already exists as a row with `seatIndex = null`. A late arrival to a running game gets "Room is not open".
- Seat (`claimSeat` 331-351): WAITING only, empty seat only. No swap, no way to release a seat.
- Kick / leave: WAITING only, both refund unbound perks.
- Start (`service/GameService.kt:64-78`): needs exactly `totalPlayers` members, all seated, all ready. A benched member would block the start.
- `getGameState` has no membership check; a non-member gets public state with `role = null`. The comment at GameService 619-620 says this is intended.
- STOMP (`config/WebSocketConfig.kt:100-111`): the game topic needs a GamePlayer row, the room topic needs a RoomPlayer row.
- Absent player mid-game: only `HostDeclareOutService` (the player dies, no replacement).
- Play again: a normal end never resets the room; it stays IN_GAME. `ResultView.vue:182-185` only goes to the lobby. There is no rematch with the same roster.
- Economy is keyed by userId: `PerkService`, `PerkSettlementService.kt:34-47`, `RewardSettlementService.kt:57-90`.

### Gaps

| | Backend | Frontend |
|---|---|---|
| **A** | Spectator flag or table + migration. Join as spectator when IN_GAME. Sit / stand-up API. Start check must ignore spectators. Refund perks and clear rolePick on stand-up. Let spectators subscribe to the game topic. Audit every `/topic/game` event for private data. Rematch: room back to WAITING after a normal end. | Bench list in RoomView, "去观战" and tap-seat-to-sit, read-only GameView, mid-game join entry, rematch button. |
| **B** | Swap request state, request / answer / host-swap API, ROOM_UPDATE. The unique (room,seat) constraint needs a two-step update. | Tap an occupied seat → request, accept / decline prompt, host swap. |
| **C** | `GamePlayer.userId` must become mutable, and every userId-keyed column re-keyed (RoomPlayer, PerkActivation, `Game.hostUserId`, `sheriffUserId`, `pendingShooterUserId`, night-phase targets, GameEvent targets, in-memory orchestrator state). Host-approved API. Resend the private role. | Host "replace" dialog, takeover prompt, role reveal for the newcomer. |

### Risks specific to werewolf-simple

- **Leak.** `/topic/game/{id}` is one shared topic. Before spectators may subscribe, every payload must be checked for role data. This audit was not done.
- **C and money.** Night-1 perks and role-pick cards are bound to the leaver's userId. Rewards, 战绩分, tasks and stats go to `GamePlayer.userId`. Who is paid and who is charged needs a rule.
- **C and cheating.** A spectator sits at the table, may have seen a neighbour's phone, then inherits a role. The leaver still knows their role.

### Smallest first version

- **A1:** a seated player can release the seat in WAITING (`seatIndex = null`, refund perks); unseated members show as "观战席". No migration. Does not cover mid-game arrivals.
- **A2:** mid-game spectators and rematch. This is the real cost: topic audit and room reset.
- **B:** host-only swap of two seats in WAITING. Player requests later.
- **C:** recommended not to build. `HOST_DECLARE_OUT` already keeps the game moving.

### Open questions for the owner

1. Which reading is wanted: late arrivals who watch (A2), bench rotation between games (A1 + rematch), seat swap (B), or filling a dropped seat (C)?
2. Should a room survive a normal game end with the same roster and code?
3. May spectators exceed `totalPlayers`? Is there a cap? Can the host kick them?
4. For C: who gets the rewards, the score and the perk charge? Is host approval required?
5. For B: is a host-only swap enough?

### Not verified

- Whether a seated player can already move to another empty seat.
- The full list of userId-keyed columns in NightPhase / Game.
- The content of all STOMP game events.
- The RoomView seat UI was not read in detail.
