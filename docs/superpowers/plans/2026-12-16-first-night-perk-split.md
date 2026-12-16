# 首夜免死 / 首夜免刀 / 首夜免毒 Implementation Plan

> **Execution (owner, 2026-12-16):** subagent-driven, with this session's built-in subagents.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Split the night-1 perk into 首夜免死 (knife + poison, 50◈), 首夜免刀 (knife, 30◈) and 首夜免毒 (poison, 20◈), charged only when it saved the holder.

**Architecture:** Three perk codes share one kill rule. `computeKills` takes a `Night1Immunity(knife, poison)` value instead of one id set. Purchase, void, settlement and refund keep their existing race-safe paths; only the code checks widen from one code to three.

**Tech Stack:** Kotlin / Spring Boot 4 / JPA (H2 locally, Postgres in CI), Flyway; Vue 3 + TypeScript + Vitest.

**Spec:** `docs/superpowers/specs/2026-12-15-first-night-immunity-split-design.md`

## Global Constraints

- Codes: `NIGHT1_IMMUNITY` 首夜免死 50◈ (knife + witch poison); `NIGHT1_KNIFE_IMMUNITY` 首夜免刀 30◈; `NIGHT1_POISON_IMMUNITY` 首夜免毒 20◈.
- Night 1 only. Only the witch poison (`witchPoisonTargetUserId`) is covered, not mech poison.
- One first-night perk per player per room; buying another **switches** (old refunded, new charged, one transaction; on failure the old one stays). Each code one holder per room (unchanged).
- Wolf role → all three VOID, refunded at game end.
- Took effect (charged) = it blocked a hit that would have landed **and** the holder is not in the night's kill list.
- A blocked poison has no effect: a knifed hunter holding 免毒/免死 who was also poisoned may shoot; review cause = WOLF / BOTH_SAVES.
- Never edit a merged `V*.sql`; never `!!` in `src/main`; no `getByText` in e2e; no fixed sleeps in e2e.
- Witch's own review (after GAME_OVER) shows 「（你的毒藥被首夜道具擋下）」 after her night-1 poison when the perk blocked it; nothing during the game.
- Perk panel UI = prototype https://claude.ai/artifact/QQ4J1dLsjA118RwYw2cqBE (artboard 新：勾選卡片); check the build against it at phone width.
- Player-facing text: zh UI Chinese only, en UI English only. Backend error text may be English.
- Branch `feat/first-night-perk-split`, one PR; the spec and this plan are committed in that PR.

## Review Focus

1. Holder of 免刀 knifed **and** poisoned → dies, refunded, review shows no perk save. (Task 1, Task 4)
2. Holder of 免死, guard stops the knife, witch poisons him → lives; review shows `saved` = GUARD and `poisonSaved` = PERK. (Task 4)
3. Switch from 免毒 to 免死 without enough coins → rejected, 免毒 still held, balance unchanged; switch to a card another player just took → same. (Task 2)
4. Old game reviews (rows stamped before this change, knife blocked but poisoned dead) → no `poisonSaved`. (Task 4)
5. Night 2 poison on a 免毒 holder → dies; night-2 knifed + poisoned 免毒 hunter → no shot. (Task 1, Task 3)

---

### Task 1: Kill rule with knife/poison immunity

**Files:**
- Modify: `backend/src/main/kotlin/com/werewolf/service/PerkService.kt` (codes, `Night1Immunity`, `night1Immunity`, `markNight1Triggered`)
- Modify: `backend/src/main/kotlin/com/werewolf/game/night/NightOrchestrator.kt:77-125,315-326,532-560`
- Modify (type only: `Set<String>` → `Night1Immunity`): `GameReviewService.kt`, `GameReviewBuilder.kt`, `PlayerReviewBuilder.kt` (keep their current behaviour; Task 4 changes it)
- Test: `backend/src/test/kotlin/com/werewolf/unit/service/Night1ImmunityTest.kt`, `unit/night/NightKillMatrixTest.kt`, `integration/NightImmunityIntegrationTest.kt`, `integration/MixedBloodGameOverIntegrationTest.kt`
- Mechanical test updates (`emptySet()` → `Night1Immunity()`; `night1ImmuneUserIds` stubs → `night1Immunity`): every test file found by `grep -rln "computeKills(\|computePendingKills(\|night1ImmuneUserIds\|night1PerkDecisiveSaves" backend/src/test`

**Interfaces:**
- Produces (in `PerkService.kt`, top level):
  - `const val PERK_NIGHT1_KNIFE_IMMUNITY = "NIGHT1_KNIFE_IMMUNITY"`, `const val PERK_NIGHT1_POISON_IMMUNITY = "NIGHT1_POISON_IMMUNITY"`
  - `val NIGHT1_PERK_CODES = setOf(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY)`
  - `data class Night1Immunity(val knife: Set<String> = emptySet(), val poison: Set<String> = emptySet())`
  - `fun night1ImmunityOf(rows: List<PerkActivation>): Night1Immunity` — 免死 → both sets, 免刀 → knife, 免毒 → poison; ignores other codes. Callers filter rows first.
  - `PerkService.night1Immunity(gameId: Int): Night1Immunity` (replaces `night1ImmuneUserIds`; rows ACTIVE or CONSUMED, as today)
  - `PerkService.markNight1Triggered(gameId: Int, userIds: Set<String>)` — calls `markTriggered(gameId, code, userIds)` for each code in `NIGHT1_PERK_CODES` (a user holds one, so one row updates)
  - `NightOrchestrator.computeKills(nightPhase, immunity: Night1Immunity, players)`; `computePendingKills(nightPhase, immunity, players)`
  - `NightOrchestrator.night1PerkDecisiveSaves(nightPhase: NightPhase, immunity: Night1Immunity, players: List<GamePlayer>): Set<String>`

- [ ] **Step 0: Branch** — `git checkout -b feat/first-night-perk-split`

- [ ] **Step 1: Write the failing tests** in `Night1ImmunityTest` (night 1 unless stated; helper builds a `NightPhase`):
  - `poison on a 免毒 holder is blocked on night 1`: `computeKills(np(poison="v"), Night1Immunity(poison=setOf("v")), [])` is empty.
  - `poison on a 免刀 holder still kills`: `Night1Immunity(knife=setOf("v"))`, poison on v → `["v"]`.
  - `免死 blocks knife and poison on the same player`: wolf=v, poison=v, `Night1Immunity(setOf("v"), setOf("v"))` → empty; decisive saves → `{"v"}`.
  - `免刀 holder knifed and poisoned dies and is not charged`: wolf=v, poison=v, `Night1Immunity(knife=setOf("v"))` → kills `["v"]`, decisive saves empty.
  - `poison immunity does not apply on night 2`: dayNumber=2, poison=v, poison set {v} → `["v"]`.
  - `同守同救 on a 免刀 holder - perk saves and is charged`: wolf=v, guard=v, antidote → kills empty, decisive `{"v"}`.
  - `blocked poison on 免毒 holder is charged`: poison=v → decisive `{"v"}`.
  - Rewrite the existing `setOf("victim")` cases as `Night1Immunity(knife = setOf("victim"))`, same assertions.

- [ ] **Step 2: Run, expect compile failure** — `cd backend && ./gradlew test --tests '*Night1ImmunityTest*'` → FAIL (`Night1Immunity` unresolved).

- [ ] **Step 3: Implement** the Interfaces above. In `computeKills`, on night 1 skip a witch-poison target in `immunity.poison` (mech poison unchanged). `night1PerkDecisiveSaves`:

```kotlin
if (nightPhase.dayNumber != 1) return emptySet()
val shield = nightPhase.mechGuardTargetUserId
val knife = nightPhase.wolfTargetUserId?.takeIf { it in immunity.knife && it != shield && wolfKillLands(nightPhase) }
val poison = nightPhase.witchPoisonTargetUserId?.takeIf { it in immunity.poison && it != shield }
return setOfNotNull(knife, poison) - computeKills(nightPhase, immunity, players).toSet()
```

  `resolveNightKills` passes `context.players`. Update the KDoc that says "immunity does not cover it" (poison). Then fix every caller and test listed under Files until the backend compiles.

- [ ] **Step 4: Run** — `./gradlew test --tests '*Night1ImmunityTest*' --tests '*NightKillMatrixTest*'` → PASS.

- [ ] **Step 5: Integration test** in `NightImmunityIntegrationTest`: `night 1 - witch poisons a 免毒 holder - holder lives and the trigger is recorded` (holder buys `NIGHT1_POISON_IMMUNITY`; assert holder not in kills, its row `triggeredAt != null`). Seed the two new perk rows the way the file seeds `NIGHT1_IMMUNITY`.

- [ ] **Step 6: Keep the 混血兒 scenario** — in `MixedBloodGameOverIntegrationTest` the test "wolves win - … poison is not a knife: 首夜免死 does not help" must buy `NIGHT1_KNIFE_IMMUNITY` for the 混血兒 (seed that row); update the comment. Assertions unchanged.

- [ ] **Step 7: Run** — `./gradlew test --tests '*NightImmunityIntegrationTest*' --tests '*MixedBlood*'` → PASS.

- [ ] **Step 8: Commit** — `feat(perks): night-1 kill rule covers knife and poison separately`

---

### Task 2: Purchase limit, wolf void, settlement, catalog

**Files:**
- Modify: `backend/src/main/kotlin/com/werewolf/service/PerkService.kt` (`activate`, `onGameStart`)
- Modify: `backend/src/main/kotlin/com/werewolf/service/PerkSettlementService.kt:55-58`
- Create: `backend/src/main/resources/db/migration/V48__first_night_perk_split.sql`
- Modify: `backend/src/main/kotlin/com/werewolf/config/E2ePerkSeeder.kt`
- Test: `integration/PerkServiceIntegrationTest.kt`, `unit/service/PerkSettlementTookEffectTest.kt`, `unit/config/E2ePerkSeederTest.kt`, `integration/controller/HelpControllerTest.kt` (if it lists prices)

**Interfaces:**
- Consumes: `NIGHT1_PERK_CODES` (Task 1).
- Produces: `activate` on a first-night code while the user holds another first-night code switches: old row REFUNDED (wallet credit), new row ACTIVE (debit), one `PERK_UPDATE`. Failures keep the old row (transaction rollback). No controller change.

- [ ] **Step 1: Failing tests**
  - `PerkServiceIntegrationTest`:
    - `buying a second first-night perk switches` — balance 100; buy `NIGHT1_POISON_IMMUNITY`, then `NIGHT1_KNIFE_IMMUNITY` → 免毒 row REFUNDED, 免刀 row ACTIVE, balance 70.
    - `a switch without enough coins keeps the old perk` — balance 40; buy 免毒 (20 left), then `NIGHT1_IMMUNITY` → `InsufficientCreditsException`; 免毒 still ACTIVE, balance 20, no new row.
    - `a switch to a perk another player holds keeps the old perk` — B holds 免刀; A holds 免毒, buys 免刀 → `PerkTakenException`; A's 免毒 still ACTIVE, A's balance unchanged.
    - `two players may hold different first-night perks` → both succeed.
  - `PerkServiceIntegrationTest`: `a wolf holder of each first-night perk is voided at the deal` — three wolf holders, one per code → all VOID after `onGameStart`.
  - `PerkSettlementTookEffectTest`: triggered ACTIVE `NIGHT1_KNIFE_IMMUNITY` and `NIGHT1_POISON_IMMUNITY` → CONSUMED, no credit; untriggered → REFUNDED with credit.
  - `E2ePerkSeederTest`: expected map gains `NIGHT1_KNIFE_IMMUNITY` 30, `NIGHT1_POISON_IMMUNITY` 20; `NIGHT1_IMMUNITY` 50.

- [ ] **Step 2: Run, expect FAIL** — `./gradlew test --tests '*PerkServiceIntegrationTest*' --tests '*PerkSettlementTookEffectTest*' --tests '*E2ePerkSeederTest*'`.

- [ ] **Step 3: Implement**
  - `activate`: after the existing "taken" check, if `perkCode in NIGHT1_PERK_CODES`, refund (`refundActivation`) the user's other ACTIVE row whose code is in `NIGHT1_PERK_CODES`, then save + debit as today. `refundActivation` clears the persistence context: read `existing` before it, and nothing from it after. Wallet calls join the transaction (`REQUIRED`), so a failed debit rolls the refund back.
  - `onGameStart`: `NIGHT1_PERK_CODES.sumOf { voidWolfHolders(gameId, it, wolfUserIds) } > 0` replaces the single call.
  - `tookEffect`: `(a.perkCode in NIGHT1_PERK_CODES || isRolePickCode(a.perkCode)) && …`.
  - `E2ePerkSeeder`: 免死 price 50 and new text; add the two rows. Text (same as V48):
    - 首夜免死: `第一夜狼人的刀和女巫的毒都杀不死你（与被救无法区分）。若道具未生效（首夜没被刀或毒、被其他方式救下、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。`
    - 首夜免刀: `第一夜狼人的刀杀不死你（与被救无法区分）。若道具未生效（首夜没被刀、被其他方式救下、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。`
    - 首夜免毒: `第一夜女巫的毒杀不死你。若道具未生效（首夜没被毒、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。`
  - `V48__first_night_perk_split.sql`: `UPDATE perks SET price_credits = 50, description = '<免死 text>' WHERE perk_code = 'NIGHT1_IMMUNITY';` then for each new row `INSERT INTO perks (perk_code, name, description, price_credits) SELECT '<code>', '<name>', '<text>', <price> WHERE NOT EXISTS (SELECT 1 FROM perks WHERE perk_code = '<code>');`

- [ ] **Step 4: Run** the Step 2 command → PASS.

- [ ] **Step 5: Check V48 on Postgres by hand** (Flyway is off in test/e2e): start the local dev Postgres, run the backend once with the dev profile (or `./gradlew flywayMigrate` if configured), then `SELECT perk_code, price_credits FROM perks WHERE perk_code LIKE 'NIGHT1%';` → three rows, 50/30/20. Run V48's SQL a second time by hand → no error, still three rows.

- [ ] **Step 6: Commit** — `feat(perks): 首夜免刀 and 首夜免毒, one first-night perk per player, 免死 50◈`

---

### Task 3: Hunter keeps the shot when the poison was blocked

**Files:**
- Modify: `backend/src/main/kotlin/com/werewolf/game/phase/DayRevealAdvancer.kt:29-77`
- Test: `unit/service/DayRevealAdvancerTest.kt`, `integration/HunterNightDeathShootIntegrationTest.kt`

**Interfaces:**
- Consumes: `PerkService.night1Immunity(gameId)`, `Night1Immunity` (Task 1).
- Produces: `DayRevealAdvancer(gameRepository, gamePlayerRepository, nightPhaseRepository, perkService: PerkService)`; `nightShooterId(game, nightPhase, players, immunity: Night1Immunity = Night1Immunity()): String?`.

- [ ] **Step 1: Failing tests** in `DayRevealAdvancerTest` (fix its constructor with a mocked `PerkService`):
  - `night 1 - knifed and poisoned hunter holding 免毒 may shoot` — hunter dead, wolf = poison = hunter, immunity poison {hunter} → `nightShooterId` = hunter.
  - `night 1 - knifed and poisoned hunter without a perk cannot shoot` → null.
  - `night 2 - poison immunity does not restore the shot` → null.
  - `HunterNightDeathShootIntegrationTest`: `night-1 免毒 hunter both wolf-targeted and poisoned can shoot` — model on "hunter both wolf-targeted and poisoned cannot shoot" (line 346), hunter buys `NIGHT1_POISON_IMMUNITY` first; assert the shoot prompt / `pendingShooterUserId` = hunter, and the hunter is dead.

- [ ] **Step 2: Run, expect FAIL** — `./gradlew test --tests '*DayRevealAdvancerTest*' --tests '*HunterNightDeathShootIntegrationTest*'`.

- [ ] **Step 3: Implement** — `nightShooterUserId` passes `perkService.night1Immunity(gameId)`. In `nightShooterId`, the witch-poison part of the "poisoned → cannot shoot" check is skipped when `nightPhase.dayNumber == 1 && wolfTarget in immunity.poison`; mech poison still disables. Update the W6 comment ("The night-1 perk is left out…").

- [ ] **Step 4: Run** the Step 2 command → PASS.

- [ ] **Step 5: Commit** — `feat(perks): a blocked night-1 poison does not take the hunter's shot`

---

### Task 4: Review shows the poison save and the right causes

**Files:**
- Modify: `backend/src/main/kotlin/com/werewolf/dto/GameReviewDtos.kt:91`
- Modify: `backend/src/main/kotlin/com/werewolf/service/GameReviewService.kt:37-100`
- Modify: `backend/src/main/kotlin/com/werewolf/service/GameReviewBuilder.kt:26-160`
- Modify: `backend/src/main/kotlin/com/werewolf/dto/PlayerReviewDtos.kt:116`, `backend/src/main/kotlin/com/werewolf/service/PlayerReviewBuilder.kt:240-244`
- Test: `unit/service/GameReviewBuilderTest.kt`, `unit/service/PlayerReviewBuilderTest.kt` (or the existing player-review test file), `integration/GameReviewIntegrationTest.kt`, `integration/JsonWireFormatTest.kt` (if it pins the `Dawn` JSON)

**Interfaces:**
- Consumes: `Night1Immunity`, `night1ImmunityOf`, `NIGHT1_PERK_CODES` (Task 1).
- Produces:
  - `data class Dawn(val deaths: List<NightDeath>, val saved: NightSave?, val poisonSaved: NightSave? = null)`
  - `GameReviewBuilder.build(…, night1PerkSaved: Night1Immunity, night1PoisonCovered: Set<String> = emptySet(), rewards, …)`
  - `GameReviewService`: `night1PerkSaved = night1ImmunityOf(rows with triggeredAt != null)`; `night1PoisonCovered` = users of non-VOID `NIGHT1_POISON_IMMUNITY` rows (narrowed from 免死+免毒 by the final review: old 免死 rows must not relabel old poison deaths).
  - `MyNightAction.Witch(attacked, antidote, poison, poisonBlocked: Boolean = false)`; `PlayerReviewBuilder` sets it `n.dayNumber == 1 && n.witchPoisonTargetUserId in night1PerkSaved.poison`.

- [ ] **Step 1: Failing tests** in `GameReviewBuilderTest` (night 1):
  - `a blocked poison shows as poisonSaved by PERK` — poison = v, v alive, `Night1Immunity(poison=setOf("v"))` → `dawn.poisonSaved == NightSave(v, PERK)`, no death.
  - `免死 holder - guard stops the knife and the perk stops the poison` — wolf = v, guard = v, poison = v, perk sets {v}/{v} → `saved.by == GUARD`, `poisonSaved.by == PERK`.
  - `an old row stamped for the knife while the poison killed shows no poisonSaved` — wolf = v, poison = v, v died, `Night1Immunity(setOf("v"), setOf("v"))` → `poisonSaved == null`.
  - `a 免毒 holder knifed and poisoned dies to the WOLF` — wolf = v, poison = v, v died, `night1PoisonCovered = setOf("v")`, perk sets empty → cause WOLF.
  - Existing `without the perk record …` and `… keeps the 首夜免死 save from the perk record` tests: switch to `Night1Immunity(knife = …)`, same assertions.
  - Player review: `the witch sees her night-1 poison was blocked` — witch poisons v on night 1, perk-saved poison {v} → `Witch.poisonBlocked == true`; no perk → false; night 2 → false.

- [ ] **Step 2: Run, expect FAIL** — `./gradlew test --tests '*GameReviewBuilderTest*' --tests '*PlayerReview*'`.

- [ ] **Step 3: Implement** in `GameReviewBuilder.dawn`:
  - cause: the POISON branch applies unless `n.dayNumber == 1 && p.userId in night1PoisonCovered && p.userId == n.wolfTargetUserId` (then fall through to BOTH_SAVES / WOLF).
  - `saved` PERK branch: `n.dayNumber == 1 && p.userId in perkSaved.knife && NightOrchestrator.wolfKillLands(n)`.
  - `poisonSaved`: `n.witchPoisonTargetUserId` on night 1, in `perkSaved.poison`, not in `died` → `NightSave(p, SaveSource.PERK)`.

- [ ] **Step 4: Run** — `./gradlew test --tests '*GameReviewBuilderTest*' --tests '*PlayerReview*' --tests '*GameReviewIntegrationTest*' --tests '*JsonWireFormatTest*'` → PASS.

- [ ] **Step 5: Commit** — `feat(review): show a blocked night-1 poison; blocked poison is not the cause of death`

---

### Task 5: Frontend

**Files:**
- Modify: `frontend/src/types/index.ts:412-418` — `poisonSaved?: { player: ReviewPlayer; by: 'PERK' } | null`
- Modify: `frontend/src/components/GameReview.vue:282-296` — after the `saved` block, push the same segments for `d.poisonSaved` with `t('rv.poisonSaved')`
- Modify: `frontend/src/views/RoomView.vue:161-195,440-445,943-1007` — tick-card perk panel (below); `immunityPrice` = price of the catalog perk whose code is one of the three and `iHold(code)`, else `null`
- Modify: `frontend/src/components/PlayerReview.vue:200-206` + `types/index.ts` witch action — `poisonBlocked?: boolean`; when true, append `t('pr.witchPoisonBlocked')` after the poison target
- Modify: `frontend/src/i18n/locales/zh.ts`, `en.ts`
- Modify: `frontend/src/views/help/helpContent.ts:99,151,179-181`
- Modify: `frontend/src/mocks/data.ts:1712` (catalog: 50 / add two rows)
- Test: `__tests__/gameReview.test.ts`, `__tests__/playerReview.test.ts`, `__tests__/RoomViewPerks.test.ts`, `__tests__/RoomViewRolePick.test.ts`, `__tests__/HelpView.test.ts`

Tick-card panel (match the prototype; keep today's text sizes and colours):
- each `.perk-row` becomes `<button class="perk-row perk-card" :class="{ selected: iHold(code), taken: holder && !iHold(code) }" :data-testid="`perk-card-${code}`" :aria-pressed="iHold(code)" :disabled="perkBusy || (holder && !iHold(code))">`; click → `iHold(code) ? handleWithdrawPerk(code) : handleActivatePerk(code)`.
- remove the two `perk-btn` buttons and `.perk-btn` CSS; `perk-activate-btn` / `perk-withdraw-btn` are used only by the two unit tests above.
- `.perk-card`: reset button styles, full width, left-aligned, `min-height: 44px`, `padding: 8px 32px 8px 10px`, `border: 1px solid var(--border-l)`, `border-radius: 6px`, `background: var(--card)`. `.selected`: `border: 1.5px solid var(--gold)`, `background: #fbf6ea`, plus a `span.perk-check` (18px gold circle, white stroke tick SVG, `aria-hidden`) at top 8px / right 8px. `.taken`: `background: var(--paper)`, muted name/desc, `cursor: not-allowed`.
- the panel title gets `{{ $t('room.perkOnePerPlayer') }}` after `account.perks`, joined by ` · `.

Copy (exact):

| Key | zh | en |
|-----|----|----|
| `rv.saved.PERK` | 首夜道具擋下狼刀 | the night-1 perk stopped the knife |
| `rv.poisonSaved` (new) | 首夜道具擋下毒藥 | the night-1 perk stopped the poison |
| `pr.witchPoisonBlocked` (new) | （你的毒藥被首夜道具擋下） | (your poison was stopped by a night-1 perk) |
| `room.perkOnePerPlayer` (new) | 每人最多一張首夜道具 | One night-1 perk per player |
| `rolePick.immunityHint` | 提示：拿到狼人時首夜道具無效，它的 {price}◈ 會在遊戲結束時退回。 | Tip: if you are dealt a wolf, your night-1 perk is void and its {price}◈ is refunded at game end. |
| guard + witch rules, phrase | 首夜免死特權除外 → 首夜免死／免刀特權除外 | night-1 immunity perk excepted → 免死/免刀 perk excepted (use the en names already used for perks, else "night-1 immunity or knife-immunity perk") |
| witch rules, new line | 首夜的毒藥毒不死持有首夜免死或首夜免毒的玩家。 | On night 1, the poison does not kill a holder of the night-1 immunity or poison-immunity perk. |

Help page: line 99 `點將卡、首夜免死` → `點將卡、首夜道具`; line 151 `首夜免死` → `首夜道具`; replace the 首夜免死 sub (179–181) with three subs:
- `首夜免死` price `NIGHT1_IMMUNITY`: `第一夜被狼人刀或被女巫毒，`k(`你不會死`)`。`; seal cases `['第一夜沒被刀也沒被毒', '被守衛或女巫救了', '還是死了', '你拿到狼人']`
- `首夜免刀` price `NIGHT1_KNIFE_IMMUNITY`: `第一夜被狼人刀，`k(`你不會死`)`。`; seal `['第一夜沒被刀', '被守衛或女巫救了', '還是死了', '你拿到狼人']`
- `首夜免毒` price `NIGHT1_POISON_IMMUNITY`: `第一夜被女巫毒，`k(`你不會死`)`。`; seal `['第一夜沒被毒', '還是死了', '你拿到狼人']`
- add one line after them: `每人`k(`最多一張`)`首夜道具。`

- [ ] **Step 1: Failing tests**
  - `gameReview.test.ts`: `shows a blocked poison` — dawn `{ deaths: [], saved: null, poisonSaved: { player: P3, by: 'PERK' } }` → text contains `首夜道具擋下毒藥`.
  - `RoomViewPerks.test.ts`: `tapping a card activates it` (calls `activatePerk(roomId, code)`); `tapping the selected card withdraws it` (calls `withdrawPerk`); `the selected card has aria-pressed=true and shows the tick`; `a card held by another player is disabled and shows 已被 X 啟用`; replace the old `perk-activate-btn` / `perk-withdraw-btn` cases.
  - `playerReview.test.ts`: `the witch line shows her poison was blocked` — witch action `{ poison: P3, poisonBlocked: true }` → text contains `你的毒藥被首夜道具擋下`; `poisonBlocked: false` → not shown.
  - `RoomViewRolePick.test.ts`: `the wolf hint shows the price of the held 免毒` — catalog with the three perks, I hold `NIGHT1_POISON_IMMUNITY` → hint text contains `20◈`.
  - `HelpView.test.ts`: price list has the three perks; page shows `首夜免刀` and `首夜免毒`.
- [ ] **Step 2: Run, expect FAIL** — `cd frontend && npx vitest run src/__tests__/gameReview.test.ts src/__tests__/playerReview.test.ts src/__tests__/RoomViewPerks.test.ts src/__tests__/RoomViewRolePick.test.ts src/__tests__/HelpView.test.ts`.
- [ ] **Step 3: Implement** the Files list and copy table.
- [ ] **Step 4: Run** — Step 2 command → PASS; then `npx vue-tsc -b` and `npm run lint` → no errors.
- [ ] **Step 5: Help screenshots** — the mock catalog and perk panel change, so rerun `frontend/scripts/help-screenshots.mjs` (see its header) and commit the changed `public/help-img/*.webp`.
- [ ] **Step 6: Commit** — `feat(ui): 首夜免刀 / 首夜免毒 in review, room hint and help page`

---

### Task 6: Full verification and PR

- [ ] **Step 1:** `cd backend && ./gradlew test` → all pass.
- [ ] **Step 2:** `cd frontend && npx vitest run && npx vue-tsc -b && npx eslint -c eslint.e2e-waits.config.js e2e` → all pass. Afterwards `git restore frontend/e2e/screenshots` if a mocked run rewrote them.
- [ ] **Step 3: Prototype check (phone width 417, production build `npm run build && npx vite preview`):** compare the perk panel with the prototype artboard 新：勾選卡片 — selected border colour/width, tick position, taken state, tap-to-cancel, tap-to-switch. Report a short table (point, prototype, build).
- [ ] **Step 4: Live check (phone width, dev stack, bot scripts join-room.sh / act.sh):** create a room with perks on; tap 免刀 (−30), tap 免毒 → switched (balance −20 total; 免刀 refunded). Play night 1 with the witch poisoning the 免毒 holder → alive at dawn; the witch's screen shows nothing about perks. Game over → review shows 「首夜道具擋下毒藥」, the witch's own review shows 「（你的毒藥被首夜道具擋下）」, account page shows 免毒 as 已使用 and 免刀 as 已退還.
- [ ] **Step 5:** `graphify update .`
- [ ] **Step 6:** Commit the spec and this plan with the code; push; open the PR (body ends with the attribution line the session provides). Do not merge until the owner asks.
