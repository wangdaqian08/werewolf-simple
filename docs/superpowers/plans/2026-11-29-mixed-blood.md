# 混血兒 (Mixed Blood) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the role `MIXED_BLOOD` (混血兒): a night-1-only pick of a 榜樣, an engine-side good seat whose personal result follows the 榜樣's camp, plus a 点将卡·混血兒.

**Architecture:** Approach A of the spec. In the engine the role is a plain good seat (`isWolf = false`, not a god, counts as 民 in 屠边). Its pick is stored on its own `game_players` row; one helper (`RoleRules.onWolfSide`) gives its personal side for rewards, tasks, reviews and the result card; settlement stores that side once so the stats queries read it.

**Tech Stack:** Kotlin + Spring Boot 4 + JPA + Flyway (Postgres in CI, H2 locally), Vue 3 + TypeScript + Pinia + vitest, Playwright real-backend E2E.

**Spec:** `docs/superpowers/specs/2026-11-29-mixed-blood-design.md` (read it first; rule ids M1–M11, decisions D1–D7 below refer to it).

## Global Constraints

- Branch `feat/mixed-blood`, one PR. TDD: every task writes its failing test first.
- Migration number **V45** (`V45__mixed_blood.sql`). Never edit V1–V44.
- No `!!` in `src/main` Kotlin; use `?: error("...")`.
- Every new `DomainEvent` subclass needs `@JsonTypeName("ClassName")` (this plan adds none; the pick has no private push).
- Tunable values go in `application.yml` under `werewolf.*`, no `@Value` fallback.
- E2E: no `waitForTimeout` / sleeps; locate by `getByTestId` only; `npx eslint -c eslint.e2e-waits.config.js e2e` must pass.
- Type-check with `npx vue-tsc -b`, never `--noEmit`.
- Role text: every rule in `role.rules.MIXED_BLOOD` (one per line); `desc` ≤ 2 sentences; `descShort` 1 line. zh text is fixed by the spec section "Role text"; copy it verbatim.
- Terms: zh 「榜樣」, en "role model". Emoji 🧬. Tag `MIXED BLOOD`. Name zh 混血兒, en Mixed Blood.
- 点将卡·混血兒: perk code `ROLE_PICK_MIXED_BLOOD`, price **30**, name `点将卡·混血兒`.
- Narration files: `mixed_blood_open_eyes.mp3`, `mixed_blood_close_eyes.mp3`, 0-byte placeholders.
- The win check, seer, gravekeeper and knight keep using `role.isWolf`. Only personal-result code uses `onWolfSide`.
- Nothing about the pick reaches any player other than the 混血兒 before `GAME_OVER`.

## Review Focus

1. **Night 2 starts after a night-1 pick** → no `MIXED_BLOOD_PICK` in night 2's row, broadcast or state (spec review H1: `game.dayNumber` is stale inside `initNightInternal`). Test in Task 3.
2. **Room with wolves + gods = all seats, then 混血兒 turned on** → rejected by the server; never a silently dropped role (H2). Test in Task 2.
3. **A non-混血兒 player polls state during night 1 and during day 1** → no `mixedBlood` key, no mentor id anywhere. Test in Task 5 (unit) and Task 8 (role-leak scan).
4. **The 混血兒 is declared out in ROLE_REVEAL** → night 1 walks `MIXED_BLOOD_PICK` with the dead-role delay, the night does not stall, its result counts as good (D7). Test in Task 3 and Task 4.
5. **Two players buy 点将卡·混血兒** → exactly one gets the seat, the other is charged nothing; a 村民 card holder never gets it. Test in Task 2 and Task 4.

---

### Task 1: Role, enums, schema, engine camp

**Files:**
- Modify: `backend/src/main/kotlin/com/werewolf/model/Enums.kt` (PlayerRole, `isGod`, NightSubPhase, ActionType, RolePickChoice)
- Modify: `backend/src/main/kotlin/com/werewolf/model/Room.kt`, `model/GamePlayer.kt`, `model/RoomPlayer.kt:45`
- Create: `backend/src/main/resources/db/migration/V45__mixed_blood.sql`
- Modify: `backend/src/main/kotlin/com/werewolf/game/phase/WinConditionChecker.kt:106`
- Test: `unit/model/PlayerRoleTest.kt`, `unit/phase/WinConditionCheckerTest.kt`, `integration/FlywayMigrationsIntegrationTest.kt`, `integration/JsonWireFormatTest.kt`

**Interfaces:**
- Produces: `PlayerRole.MIXED_BLOOD` (`isWolf=false`, `isGod=false`, `isPackWolf=false`, `learnedSkill=NONE`); `NightSubPhase.MIXED_BLOOD_PICK` (first entry after `WAITING`); `ActionType.MIXED_BLOOD_PICK`; `RolePickChoice.MIXED_BLOOD("ROLE_PICK_MIXED_BLOOD")` with `campOf(MIXED_BLOOD) == RolePickChoice.MIXED_BLOOD`; `Room.hasMixedBlood: Boolean` (`has_mixed_blood`); `GamePlayer.mentorUserId: String?` (`mentor_user_id`); `GamePlayer.wolfSide: Boolean?` (`wolf_side`); `RoomPlayer.rolePick` column length 20.

- [ ] **Step 1: Failing tests**
  - `PlayerRoleTest`: `MIXED_BLOOD.isWolf == false`, `.isGod == false`, `.isPackWolf == false`, `.learnedSkill == NONE`; `RolePickChoice.campOf(MIXED_BLOOD) == MIXED_BLOOD`; `RolePickChoice.VILLAGER.matches(MIXED_BLOOD) == false`; `RolePickChoice.MIXED_BLOOD.matches(MIXED_BLOOD) == true`; `RolePickChoice.fromPerkCode("ROLE_PICK_MIXED_BLOOD") == MIXED_BLOOD`.
  - `WinConditionCheckerTest` (CLASSIC): `villagers dead but mixed blood alive is not a wolf win` (roster 1 WEREWOLF, 1 SEER, 1 VILLAGER, 1 MIXED_BLOOD; alive WEREWOLF, SEER, MIXED_BLOOD → `null`); `villagers and mixed blood dead is a wolf win` (alive WEREWOLF, SEER → `WEREWOLF`); `mixed blood never counts as a god` (roster SEER + MIXED_BLOOD, SEER dead, MIXED_BLOOD alive → `WEREWOLF`); HARD_MODE `mixed blood counts as a human` (alive 1 WEREWOLF + 1 MIXED_BLOOD, POST_VOTE, no counterplay → `WEREWOLF` by parity, and alive 1 WEREWOLF + 2 humans incl. MIXED_BLOOD → `null`).
  - `FlywayMigrationsIntegrationTest`: V45 applies; `rooms.has_mixed_blood` default false; insert a `game_players` row with role `MIXED_BLOOD` and `mentor_user_id`; `night_phases.sub_phase = 'MIXED_BLOOD_PICK'` accepted; `room_players.role_pick = 'MIXED_BLOOD'` accepted; perk row `ROLE_PICK_MIXED_BLOOD` has price 30.
  - `JsonWireFormatTest`: `MIXED_BLOOD` and `MIXED_BLOOD_PICK` serialize as their names.
  - Other roles treat it as good, with no code change expected (pin it): `SeerHandlerTest` checking a `MIXED_BLOOD` → not a werewolf; `GravekeeperHandlerTest` a voted-out `MIXED_BLOOD` → `GOOD`; `MediumHandlerTest` and `GargoyleHandlerTest` → role `MIXED_BLOOD`; `KnightDuelServiceTest` duel on it → the knight dies (M8); `SelfDestructServiceTest` it cannot self-destruct; `WerewolfHandlerPackTest` it is never a pack teammate (M6).

- [ ] **Step 2: Run, expect FAIL**
  Run: `cd backend && ./gradlew test --tests '*PlayerRoleTest' --tests '*SeerHandlerTest' --tests '*GravekeeperHandlerTest' --tests '*MediumHandlerTest' --tests '*GargoyleHandlerTest' --tests '*KnightDuelServiceTest' --tests '*SelfDestructServiceTest' --tests '*WerewolfHandlerPackTest' --tests '*WinConditionCheckerTest' --tests '*FlywayMigrationsIntegrationTest' --tests '*JsonWireFormatTest'`
  Expected: compile errors / failures on `MIXED_BLOOD`.

- [ ] **Step 3: Implement**
  - `isGod` = `!isWolf && this != VILLAGER && this != MIXED_BLOOD`.
  - `checkClassicWolfWin`: villagers side = `it == VILLAGER || it == MIXED_BLOOD`.
  - `V45__mixed_blood.sql` follows `V37__gargoyle.sql`: `rooms.has_mixed_blood BOOLEAN NOT NULL DEFAULT FALSE`; `game_players.mentor_user_id VARCHAR(…)` (same type as `user_id`) and `game_players.wolf_side BOOLEAN NULL`; re-create every role CHECK with the complete role set incl. `MIXED_BLOOD`; sub-phase CHECK incl. `MIXED_BLOOD_PICK`; `ALTER TABLE room_players ALTER COLUMN role_pick TYPE VARCHAR(20)`; drop `room_players_role_pick_check` and re-add it with `MIXED_BLOOD`; `INSERT INTO perks (perk_code, name, description, price_credits) VALUES ('ROLE_PICK_MIXED_BLOOD', '点将卡·混血兒', '发牌时优先成为混血兒；想当混血兒的人多于名额时随机抽签。未如愿或游戏取消，积分在游戏结束时退回。', 30)` (match V31's column list). Postgres-only SQL is fine here; tests use H2 with `create-drop` from entities.

- [ ] **Step 4: Run, expect PASS** (same command).

- [ ] **Step 5: Commit** `feat(mixed-blood): role, enums, V45 schema, 屠边 counts it as 民`

---

### Task 2: Room setup, composition rules, dealing, 点将卡 seats, delays

**Files:**
- Modify: `backend/src/main/kotlin/com/werewolf/service/RoomService.kt` (create/update mapping, `validateRoleComposition:485`, `buildGameConfig:544-559`)
- Modify: `backend/src/main/kotlin/com/werewolf/service/GameService.kt` (start-time exclusion check, next to the gargoyle one)
- Modify: `backend/src/main/kotlin/com/werewolf/game/RoleDealer.kt`
- Modify: `backend/src/main/kotlin/com/werewolf/model/RoleDelayConfig.kt`
- Modify: `backend/src/main/kotlin/com/werewolf/service/RolePickService.kt` only if `seats()` needs it (it uses `roleList` + `campSeats`)
- Test: `unit/service/RoomServiceTest.kt`, `unit/game/RoleDealerTest.kt`, `unit/service/GameServiceStartTest.kt`, the existing role-pick service test

**Interfaces:**
- Consumes: Task 1 enums and `Room.hasMixedBlood`.
- Produces: `RoleDealer.roleList` puts `MIXED_BLOOD` after the gods and **before** the villager fill; `RoleDealer.campSeats` returns keys `WOLF, GOD, VILLAGER, MIXED_BLOOD`; `deal` draws `MIXED_BLOOD` holders after `VILLAGER`; `RoleDelayConfig.MIXED_BLOOD_DEFAULT` (= `SEER_DEFAULT`).

- [ ] **Step 1: Failing tests**
  - `RoomServiceTest`: `mixed blood with mechanical wolf is rejected` (create and update; message `"Mechanical Wolf and Mixed Blood cannot be on the same board"`); `mixed blood takes a seat` (12 seats, 4 wolves, 7 gods-worth roles incl. seer..gravekeeper so wolves+gods = 11, + MIXED_BLOOD → accepted; 4 wolves + 8 gods = 12 + MIXED_BLOOD → `InvalidRoleCompositionException`); `mixed blood needs one plain villager` (wolves + gods + 1 == seats with MIXED_BLOOD → rejected, message contains `"at least one Villager"`); `mixed blood is not a god` (god count excludes it); `buildGameConfig has a MIXED_BLOOD delay from werewolf.timing`.
  - `RoleDealerTest`: `roleList has mixed blood and one fewer villager` (12 seats, 4 wolves, seer/witch/hunter/idiot, hasMixedBlood → 3 VILLAGER + 1 MIXED_BLOOD, size 12); `campSeats counts mixed blood apart from villagers` (`VILLAGER=3, MIXED_BLOOD=1`); `villager card never deals mixed blood` (3 players hold VILLAGER over 200 seeded deals → none gets MIXED_BLOOD); `mixed blood card deals mixed blood` and `two mixed blood buyers → exactly one gets it`.
  - `GameServiceStartTest`: a stored room with both `hasMechanicalWolf` and `hasMixedBlood` cannot start.

- [ ] **Step 2: Run, expect FAIL**
  Run: `cd backend && ./gradlew test --tests '*RoomServiceTest' --tests '*RoleDealerTest' --tests '*GameServiceStartTest'`

- [ ] **Step 3: Implement**
  - Seat check: `wolfCount + godCount + (if (MIXED_BLOOD in roles) 1 else 0) > totalPlayers` → reject; with the 混血兒, also reject when no plain villager seat is left (`wolfCount + godCount + 1 == totalPlayers`). Message: `"Mixed Blood needs at least one Villager seat"`.
  - Exclusion message `"Mechanical Wolf and Mixed Blood cannot be on the same board"` at the three points (RoomService create/update, GameService start). Add a KDoc line to the rule list in `validateRoleComposition`.
  - `buildGameConfig`: `PlayerRole.MIXED_BLOOD to timing.applyTo(PlayerRole.MIXED_BLOOD)`.

- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `feat(mixed-blood): room composition, exclusion, dealing and 点将卡 seats`

---

### Task 3: Night-1 turn (handler, orchestrator, dispatcher, audio)

**Files:**
- Create: `backend/src/main/kotlin/com/werewolf/game/role/MixedBloodHandler.kt` (`@Order(-1)`)
- Modify: `game/night/NightOrchestrator.kt` (`activeNightRoles:144`, `nightSequence:157`, `firstSubPhase:168`, `initNightInternal:819-827`, `nightRoleLoop:704`)
- Modify: `game/action/GameActionDispatcher.kt` (dispatch + `TURN_SUB_PHASE`)
- Create: `audio/impl/MixedBloodAudioConfig.kt`; Modify: `audio/RoleAudioConfiguration.kt`, `service/AudioService.kt`, `service/GameStateLogger.kt`
- Create: `backend/src/main/resources/static/audio/mixed_blood_open_eyes.mp3`, `mixed_blood_close_eyes.mp3` (0 bytes)
- Test: create `unit/role/MixedBloodHandlerTest.kt`; modify `unit/service/NightOrchestratorTest.kt`, `unit/service/GameActionDispatcherTest.kt`, `unit/service/AudioPhaseMappingTest.kt`, `unit/role/RoleHandlerTest.kt`; create `integration/MixedBloodNightIntegrationTest.kt`

**Interfaces:**
- Consumes: Task 1 enums, `GamePlayer.mentorUserId`.
- Produces: `NightOrchestrator.activeNightRoles(room: Room, nightNumber: Int): List<PlayerRole>` (MIXED_BLOOD first, only when `room.hasMixedBlood && nightNumber == 1`); `nightSequence(context: GameContext, nightNumber: Int)`; `firstSubPhase(context: GameContext, nightNumber: Int)`. Every caller passes the night number explicitly; none reads `context.game.dayNumber` for it.

- [ ] **Step 1: Failing tests**
  - `MixedBloodHandlerTest`: `pick stores mentor on the actor row` (night 1, target alive, ≠ self → `Success`, `actor.mentorUserId == target`); rejects: `self`, `dead target`, `actor not MIXED_BLOOD`, `actor dead`, `second pick` (mentor already set → `"Role model already chosen"`), `not in MIXED_BLOOD_PICK`, `target required`; `acceptedActions` = `{MIXED_BLOOD_PICK}` only in `NIGHT/MIXED_BLOOD_PICK`, no skip action exists; `nightSubPhases() == [MIXED_BLOOD_PICK]`.
  - `NightOrchestratorTest`: `night 1 sequence starts with MIXED_BLOOD_PICK before GARGOYLE_PICK`; `night 2 sequence has no MIXED_BLOOD_PICK`; **`initNight for night 2 after night 1 never saves MIXED_BLOOD_PICK`** (game row still has `dayNumber = 1` when `initNight(gameId, 2, …, withWaiting=false)` runs → saved NightPhase `subPhase != MIXED_BLOOD_PICK`); `dead mixed blood on night 1 walks MIXED_BLOOD_PICK with the dead-role delay`.
  - `GameActionDispatcherTest`: `MIXED_BLOOD_PICK` routes to the handler and maps to `NightSubPhase.MIXED_BLOOD_PICK`; the result sends **no** private push and no broadcast of the target.
  - `AudioPhaseMappingTest`: `MIXED_BLOOD_PICK` opens with `mixed_blood_open_eyes.mp3`, closes with `mixed_blood_close_eyes.mp3`.
  - `MixedBloodNightIntegrationTest` (real Spring context): full night 1 order `MIXED_BLOOD_PICK → (GARGOYLE_PICK if on) → WEREWOLF_PICK → …`; night 2 has no 混血兒 step; the public `/events` log has no entry naming the mentor; a 混血兒 declared out in ROLE_REVEAL → night 1 completes.

- [ ] **Step 2: Run, expect FAIL**
  Run: `cd backend && ./gradlew test --tests '*MixedBlood*' --tests '*NightOrchestratorTest' --tests '*GameActionDispatcherTest' --tests '*AudioPhaseMappingTest' --tests '*RoleHandlerTest'`

- [ ] **Step 3: Implement**
  - Handler follows `GargoyleHandler` (same validation shape); saves the actor `GamePlayer` via `GamePlayerRepository`.
  - In `initNightInternal` pass `newDayNumber`; in `nightRoleLoop` pass its `dayNumber` argument; the `onNightInit` filter uses the same night-aware list.
  - Audio config and delay follow the gargoyle (`SEER_DEFAULT`).

- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `feat(mixed-blood): night-1-only 榜樣 pick, first in the night`

---

### Task 4: Personal side — rewards, tasks, settlement, stats, 点将卡 settlement

**Files:**
- Modify: `game/role/RoleRules.kt`
- Modify: `service/RewardBreakdown.kt` (`Facts`, `itemsFor:131`, `wolfVoteDays:112`)
- Modify: `service/RewardSettlementService.kt` (`facts:139`, `settle:60-76`)
- Modify: `service/GameTasks.kt` (`eligible:51`)
- Modify: `service/UserStatsService.kt` (`FinishedResult`), `repository/Repositories.kt:140-154`
- Modify: `service/PerkSettlementService.kt:57`, `config/E2ePerkSeeder.kt`
- Test: `unit/role/RoleRulesTest.kt`, `unit/service/RewardBreakdownTest.kt` (or the existing reward test), `unit/service/GameTasksTest.kt`, `unit/service/UserStatsServiceTest.kt`, the perk settlement test, a settlement integration test

**Interfaces:**
- Consumes: `GamePlayer.mentorUserId`, `GamePlayer.wolfSide` (Task 1).
- Produces: `RoleRules.onWolfSide(player: GamePlayer, players: List<GamePlayer>): Boolean` — for `MIXED_BLOOD`: the mentor's `role.isWolf`, `false` when `mentorUserId == null` (D7); else `player.role.isWolf`. `RewardBreakdown.Facts.wolfSideUserIds: Set<String>` (every player on the wolf side by `onWolfSide`). `FinishedResult(gameId, role, winner, endedAt, wolfSide: Boolean?)` with `won = (wolfSide ?: role.isWolf) == (winner == WEREWOLF)`.

- [ ] **Step 1: Failing tests**
  - `RoleRulesTest`: `onWolfSide follows a wolf mentor`, `follows a good mentor`, `is false with no mentor`, `is role.isWolf for every other role`, `does not change when the mentor dies`.
  - Reward test: wolf-side 混血兒, wolves win → `WIN`; wolf-side, good wins → `WOLF_SURVIVAL` per day; good-side, good wins → `WIN`; good-side, wolves win → `PARTICIPATION`; a wolf-side 混血兒 voting out a wolf gets no `WOLF_VOTE`; a good-side one does.
  - `GameTasksTest`: `eligible(MIXED_BLOOD, true) == [SURVIVE_TO_DAY3, HOLD_BADGE]`, `eligible(MIXED_BLOOD, false) == [SURVIVE_TO_DAY3]`; add `MIXED_BLOOD` to the guard table rows of those two shared tasks only.
  - Settlement test: `settle writes wolfSide only on the mixed blood row` (true for a wolf mentor; false for none / good; null for everyone else).
  - `UserStatsServiceTest`: a 混血兒 game with `wolfSide = true` and a wolf win counts as a won 狼人局; with `wolfSide = false` and a wolf win, a lost 好人局; ranked records count the same way.
  - Perk settlement test: a used `ROLE_PICK_MIXED_BLOOD` is charged; a missed one is refunded.

- [ ] **Step 2: Run, expect FAIL**
  Run: `cd backend && ./gradlew test --tests '*RoleRulesTest' --tests '*Reward*' --tests '*GameTasksTest' --tests '*UserStats*' --tests '*PerkSettlement*'`

- [ ] **Step 3: Implement**
  - `itemsFor` uses `player.userId in facts.wolfSideUserIds` instead of `player.role.isWolf`.
  - `wolfVoteDays` voter test: `who !in wolfSideUserIds` (pass the set in); target test stays `role.isWolf`.
  - `GameTasks.eligible`: `MIXED_BLOOD` returns before the camp branch with only the shared tasks.
  - JPQL: replace `gp.role in :wolves` by `(gp.wolfSide = true or (gp.wolfSide is null and gp.role in :wolves))` and its negation in both queries; select `gp.wolfSide` into `FinishedResult`.
  - Wolf/good split in `statsFor` uses `wolfSide ?: role.isWolf`.

- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `feat(mixed-blood): personal side drives rewards, tasks, stats and settlement`

---

### Task 5: State API and reviews

**Files:**
- Modify: `service/GameService.kt` (top-level state ~`:618-632`, `players[]` `:652-664`)
- Modify: `service/GameReviewBuilder.kt`, `service/PlayerReviewBuilder.kt`, `dto/GameReviewDtos.kt`, `dto/PlayerReviewDtos.kt`, `service/RoleHistoryBuilder.kt`
- Test: `unit/service/GameServiceNightPhaseTest.kt` (or the state test that covers `myTask`), `unit/service/GameReviewBuilderTest.kt`, `unit/service/PlayerReviewBuilderTest.kt`, `unit/service/RoleHistoryBuilderTest.kt`

**Interfaces:**
- Consumes: `RoleRules.onWolfSide` (Task 4), `mentorUserId`.
- Produces (wire, the 混血兒 requester only, else absent/null):
  `"mixedBlood": { "mentor": { "userId", "seatIndex", "nickname" } | null, "mentorRole": String | null, "wolfSide": Boolean | null, "won": Boolean | null }` — `mentorRole`, `wolfSide`, `won` are non-null only at `GAME_OVER` with a winner.
  `players[i].mentorSeatIndex: Int | null` — set only on the 混血兒's entry and only at `GAME_OVER`.
  Game review DTO: per night a `mixedBlood: { actor: ReviewPlayer, target: ReviewPlayer } | null` (night 1 only) and a result entry `{ player, wolfSide, won }` for the 混血兒. Player review DTO: the 混血兒's night-1 line `{ target: ReviewPlayer }` and its personal `wolfSide` / `won`; the 榜樣's own player review has no such line.

- [ ] **Step 1: Failing tests**
  - State: `mixed blood sees its mentor during the game`; `another player never gets mixedBlood or mentorSeatIndex before GAME_OVER` (assert the serialized state JSON of a seer and of the mentor contains neither the key `mixedBlood` with data nor the mentor's userId under any `mentor*` key); `at GAME_OVER every viewer sees mentorSeatIndex on the mixed blood entry`; `won is server-computed` (wolf mentor + wolf win → `won=true`; + good win → `won=false`; no mentor → `wolfSide=false`).
  - Reviews: `game review shows the night-1 pick with the mentor's role`; `player review of the mixed blood shows its pick and personal result`; `player review of the mentor does not mention the pick`.
  - Role history: the 混血兒's own history lists night 1 「選擇 N號 為榜樣」 if the view lists night actions.

- [ ] **Step 2: Run, expect FAIL**
  Run: `cd backend && ./gradlew test --tests '*GameService*' --tests '*ReviewBuilder*' --tests '*RoleHistoryBuilder*'`
- [ ] **Step 3: Implement** the fields above; reuse `displayNameFor` and the existing `ReviewPlayer` shape.
- [ ] **Step 4: Run, expect PASS**, then the full backend suite: `cd backend && ./gradlew test` (all green).
- [ ] **Step 5: Commit** `feat(mixed-blood): private state, result fields and review lines`

---

### Task 6: Frontend — role definitions, room setup, composition, 点将卡 panel, texts

**Files:**
- Modify: `frontend/src/types/index.ts` (`:162` `RolePickChoice`, `PaidRolePick`, `:459` choice unions, `GameState.mixedBlood`, `GamePlayer.mentorSeatIndex`, `NightSubPhase`)
- Modify: `frontend/src/utils/roleDefinitions.ts` (entry `{ id: 'MIXED_BLOOD', emoji: '🧬', required: false, villager: true }`, `BLOCKED_WITH` both ways with `MECHANICAL_WOLF`, comment line with the reason)
- Modify: `frontend/src/components/RoomSetupPanel.vue` (`GOD_IDS:247`, `ROLE_GROUPS:358-362`, `villagerCount`, `canToggle`, `fitRolesToBoard`, `cardClass`)
- Modify: `frontend/src/components/RoleComposition.vue:44-57`, `RoleCardSheet.vue:86` (team class), `RoleRevealCard.vue` (team label)
- Modify: `frontend/src/components/RolePickPanel.vue:76-85`
- Modify: `frontend/src/i18n/locales/zh.ts`, `en.ts`
- Test: `__tests__/roleDefinitions.test.ts`, `__tests__/RoomSetupPanelRoles.test.ts`, `__tests__/roleComposition.test.ts`, `__tests__/roleCardSheet.test.ts`, `__tests__/roleRevealCard.test.ts`, the RolePickPanel test

**Interfaces:**
- Consumes: wire names from Tasks 1 and 5.
- Produces: `RoleDefinition.villager?: boolean`; `isVillagerSideRole(id): boolean` (VILLAGER or `villager: true`) used by the team-label code; i18n keys `role.MIXED_BLOOD`, `role.desc.MIXED_BLOOD`, `role.descShort.MIXED_BLOOD`, `role.rules.MIXED_BLOOD` (8 lines), `rolePick.mixedBlood`, `rolePick.mixedBloodDesc`, setup hint for the one-villager rule.

- [ ] **Step 1: Failing tests**
  - `roleDefinitions`: `MIXED_BLOOD` blocks `MECHANICAL_WOLF` and back; not wolf; villager-side.
  - `RoomSetupPanelRoles`: card is in the 村民 group; turning it on makes 機械狼 `card-blocked` with `⛓` tag and vice versa; villager count drops by 1; god count and god range unchanged; it cannot be turned on when only one villager seat is left (toast); `fitRolesToBoard` never adds or removes it when the player count changes.
  - `roleComposition`: a 🧬 chip and a villager chip of N−1.
  - `roleCardSheet` / `roleRevealCard`: label class `village` (green) for `MIXED_BLOOD`; rules list has 8 lines; first two lines contain 「陣營」 and 「預言家」.
  - RolePickPanel: the 混血兒 card shows only when `view.seats.MIXED_BLOOD > 0`; price ◈30 from `view.prices`; label key `rolePick.mixedBlood` (not `campMixed_blood`).

- [ ] **Step 2: Run, expect FAIL** — `cd frontend && npx vitest run src/__tests__/roleDefinitions.test.ts src/__tests__/RoomSetupPanelRoles.test.ts src/__tests__/roleComposition.test.ts src/__tests__/roleCardSheet.test.ts src/__tests__/roleRevealCard.test.ts`
- [ ] **Step 3: Implement.** zh texts verbatim from the spec; en texts with the same line count. Keep the 村民 card `required: true` behaviour unchanged.
- [ ] **Step 4: Run, expect PASS**, then `npx vue-tsc -b && npm run lint`.
- [ ] **Step 5: Commit** `feat(mixed-blood): role card, room setup, composition and 点将卡 option`

---

### Task 7: Frontend — night turn, role sheet, result page, reviews, narration

**Files:**
- Create: `frontend/src/components/MixedBloodTurn.vue` (styles from `assets/night-turn.css`, layout of `WolfBeautyTurn.vue`)
- Modify: `components/NightPhase.vue`, `views/GameView.vue:614-636` (`NIGHT_TURN_ACTIONS` adds `MIXED_BLOOD_PICK`)
- Modify: `components/DayPhase.vue`, `components/VotingPhase.vue`, `components/SheriffElection.vue` (pass the mentor to `RoleCardSheet`), `components/RoleCardSheet.vue` (new optional prop `mentor?: GamePlayer`, section 「我的榜樣」, `data-testid="rc-mentor"`)
- Modify: `views/ResultView.vue` (card `data-testid="my-mixed-blood-result"`; 「→ M號」 on the reveal card from `player.mentorSeatIndex`, `data-testid="reveal-mentor-<seat>"`)
- Modify: `components/GameReview.vue`, `components/PlayerReview.vue`
- Modify: `services/audioService.ts`, `composables/useAudioService.ts`, `utils/nightNarration.ts`
- Modify: `mocks/data.ts`, `views/DemoView.vue`
- Test: create `__tests__/mixedBloodTurn.test.ts`; modify `nightPhase.test.ts`, `gameViewNightTurns.test.ts`, `roleCardSheet.test.ts`, a ResultView test, `gameReview.test.ts`, `playerReview.test.ts`, `nightNarration.test.ts`, `useAudioService.test.ts`

**Interfaces:**
- Consumes: `GameState.mixedBlood`, `GamePlayer.mentorSeatIndex`, review DTO fields (Task 5); i18n keys (Task 6).
- Produces: `MixedBloodTurn` props `{ players: GamePlayer[]; myUserId: string; mentor: {userId; seatIndex; nickname} | null; actionPending?: boolean }`, emits `action: ['MIXED_BLOOD_PICK', targetUserId]`; test ids `mixed-blood-turn`, `mixed-blood-target-<seat>`, `mixed-blood-confirm`, `mixed-blood-picked`.

- [ ] **Step 1: Failing tests**
  - `mixedBloodTurn`: own seat disabled, dead seats disabled; no skip button exists; confirm disabled until a seat is picked; emits `MIXED_BLOOD_PICK` with the target; with `mentor` set it shows `mixed-blood-picked` 「你的榜樣：N號 · 名字」 and no grid.
  - `nightPhase` / `gameViewNightTurns`: `MIXED_BLOOD_PICK` shows the turn to the 混血兒 and the eyes-closed view to everyone else.
  - `roleCardSheet`: `rc-mentor` shows 「N號 · 名字」 when `mentor` is given, and is absent otherwise.
  - ResultView: `my-mixed-blood-result` renders camp and 勝利/失敗 **from `state.mixedBlood.won`** (a test sets `won` opposite to what the roles would suggest and expects the server's value); absent for other players; `reveal-mentor-3` shows 「→ 5號」 when `mentorSeatIndex` is set.
  - Reviews: night-1 line 「🧬 混血兒 3號 選擇 5號（狼人）為榜樣」; player review line 「選擇 5號 · 名字（狼人）為榜樣」 and personal result.
  - Narration: `MIXED_BLOOD_PICK` maps to the two mp3 keys.

- [ ] **Step 2: Run, expect FAIL** — `cd frontend && npx vitest run src/__tests__/mixedBloodTurn.test.ts src/__tests__/nightPhase.test.ts src/__tests__/roleCardSheet.test.ts src/__tests__/gameReview.test.ts src/__tests__/playerReview.test.ts`
- [ ] **Step 3: Implement** to the prototype (https://claude.ai/artifact/6icbcpnaK1CHQ5jRTPYTgC, screens ④–⑧). The confirm card stays in the 混血兒's night view until night 1 ends (it reads `state.mixedBlood.mentor`).
- [ ] **Step 4: Run, expect PASS**, then `npx vitest run && npx vue-tsc -b && npm run lint`.
- [ ] **Step 5: Commit** `feat(mixed-blood): night turn, 我的榜樣, result card, review lines, narration`

---

### Task 8: Real-backend E2E, helpers, scripts, CI shard, docs

**Files:**
- Modify: `frontend/e2e/real/helpers/audio-manifest.ts:73-75` (night-1-only files), `invariants.ts:61-77` (`NIGHT_SUBS` + `MIXED_BLOOD_PICK`), `role-leak.ts` (`PLAYER_ROLES` + `MIXED_BLOOD`; own-page exemption for the 混血兒's `mixedBlood` block; new scan `assertNoMentorLeak(page, mixedBloodUserId)` that fails any other page whose state has a `mixedBlood` value or a `mentorSeatIndex` before GAME_OVER), `state-polling.ts`, `multi-browser.ts`, `shell-runner.ts`
- Modify: `scripts/act.sh`, `scripts/roles.sh` (accept `MIXED_BLOOD_PICK`)
- Create: `frontend/e2e/real/mixed-blood-flow.spec.ts`
- Modify: `.github/workflows/ci.yml` (add the spec to a grep-free integration shard, e.g. the one with `gargoyle-flow.spec.ts`; confirm with `npx playwright test --config=playwright.real.config.ts --list` under bash)
- Modify: `docs/new-role.md` (status row), `docs/narration-scripts.md` (two lines), `docs/adr/audio.md` (night order)

**Interfaces:**
- Consumes: test ids from Task 7, the e2e-only swap-roles endpoint `POST /api/test-support/games/{gameId}/swap-roles` to force the 混血兒 seat onto a browser page.

- [ ] **Step 1: Write the spec** (read `.claude` skill `write-real-e2e-test` and memory "e2e-ci-vs-local" first). Board: 12 players, 4 wolves, SEER/WITCH/HUNTER/IDIOT, MIXED_BLOOD (include WITCH: setupGame trap). One browser is the 混血兒, one is the seer, bots for the rest. Tests:
  - `mixed blood picks its role model on night 1` — `waitForNightSubPhase('MIXED_BLOOD_PICK')`; own seat `mixed-blood-target-<own>` disabled; no element `mixed-blood-skip`; pick a wolf seat; `mixed-blood-picked` visible; seer page passes `assertNoMentorLeak`; night 2 reaches `WEREWOLF_PICK` first (`waitForNightSubPhase`) with no `MIXED_BLOOD_PICK` seen in between (poll the sub-phase log).
  - `role sheet shows the role model` — open the role chip on day 1, `rc-mentor` has the seat.
  - `result follows the role model` — drive to a wolf win (or good win), assert `my-mixed-blood-result` text equals the server's `mixedBlood.won` from `fetchGameState`, and `reveal-mentor-<seat>` on the seer's page.
  - `review shows the pick` — open 上帝視角復盤, the night-1 line names the mentor.
- [ ] **Step 2: Run locally** — backend with the e2e profile, then `cd frontend && npx playwright test --config=playwright.real.config.ts e2e/real/mixed-blood-flow.spec.ts --trace off`. Expected: all pass with 0-byte audio, no stall.
- [ ] **Step 3: Gates** — `npx eslint -c eslint.e2e-waits.config.js e2e`; `npm run test:e2e:ui -- --trace off` (mocked UI) passes.
- [ ] **Step 4: Commit** `test(mixed-blood): real-backend flow, leak scan, CI shard, docs`

---

### Task 9: Whole-branch verification and prototype check

- [ ] **Step 1:** `cd backend && ./gradlew test` → all pass. `cd frontend && npx vitest run && npx vue-tsc -b && npm run lint && npx eslint -c eslint.e2e-waits.config.js e2e` → all pass.
- [ ] **Step 2:** Production build (`npm run build`, `npm run preview`) with the mock backend; compare against the prototype at 417×614 and 1280 wide, screens ①–⑧. Measure: setup card group and blocked state, villager count, no skip button, confirm card text, 「我的榜樣」 section, result card, review line. Report a table (prototype vs build, same/different). Fix or report every difference.
- [ ] **Step 3:** Push `feat/mixed-blood` only when the owner asks; open the PR only when asked. Wait for CI green.
- [ ] **Step 4:** Tell the owner: (a) record the two narration lines (ttsmaker 「1506-AI 阿乐」, loudnorm); (b) **reminder D2: decide on a 混血兒 单局任务 now that 混血兒 is complete.**
