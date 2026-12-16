# 首夜免查 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the perk 首夜免查 (`NIGHT1_CHECK_IMMUNITY`, 20◈): a night-1 seer check on the holder gives 「無法查驗」.

**Architecture:** A new perk code on the existing perk system (V49 row; purchase, one-per-room, settlement reused).
"Took effect" is stamped at the deal (`onGameStart`) when another player is dealt SEER, like a role pick. The seer
handler stores the checked id with a `null` result for a blocked check; `null` = blocked flows through state,
history and reviews as `isWerewolf: null`.

**Tech Stack:** Kotlin Spring Boot 4 + JPA + Flyway (backend), Vue 3 + TS + Vitest (frontend).

**Spec:** `docs/superpowers/specs/2026-12-16-first-night-check-immunity-design.md` (owner-approved). Read it first.

## Global Constraints

- Perk code `NIGHT1_CHECK_IMMUNITY`, name 首夜免查, price 20, description exactly as in the spec's "Texts".
- `NIGHT1_CHECK_IMMUNITY` is NOT added to `NIGHT1_PERK_CODES` (backend) or `FIRST_NIGHT_PERKS` (frontend).
- Only `SEER_CHECK` on night 1 (`dayNumber == 1`) is blocked. Medium, gargoyle, mechanical-wolf learn: unchanged.
- Never edit V1–V48. V49 is idempotent (`INSERT … WHERE NOT EXISTS`), portable SQL (H2 + Postgres).
- No `!!` in backend `src/main`. No new `FOR UPDATE`, no new `@Transactional` for concurrency.
- Backend tests run on H2 locally and on one shared Postgres in CI: a test that seeds a perk row forces its price and
  restores it after (see `PerkServiceIntegrationTest.ensureFirstNightPerks`).
- zh UI text is Traditional Chinese only; en UI text is English only. Role texts: one rule per line in `role.rules`.
- Exact zh strings: night result 「此人首夜無法查驗」; history 「無法查驗」; seer's own review 「（你的查驗被首夜道具擋下）」;
  global review 「 → 被首夜免查擋下」; role lines and help text exactly as in the spec.
- Night flow, waits and narration do not change.
- Commits end with the attribution lines the session provides.

## Review Focus

1. A reconnecting seer (state refetch during `SEER_RESULT`) must see 「無法查驗」, never 「好人」 — Task 2 GameService
   state test, Task 3 NightPhase test.
2. A holder who withdrew before the game (row REFUNDED, not bound) is checked normally — Task 2 test.
3. Night 2 check on the holder gives the real result — Task 2 test.
4. A blocked check is not a wolf hit in 单局任务. For 「活著的每一晚都查驗到狼人」 the blocked night does not count (owner, 2026-12-17) — Task 2 test.
5. A cancelled game refunds even when the card was stamped at the deal — Task 1 test.

---

### Task 1: Perk row, deal stamp, settlement

**Files:**
- Create: `backend/src/main/resources/db/migration/V49__first_night_check_immunity.sql`
- Modify: `backend/src/main/kotlin/com/werewolf/service/PerkService.kt` (constant, `catalog()` order, `onGameStart`)
- Modify: `backend/src/main/kotlin/com/werewolf/service/PerkSettlementService.kt` (`tookEffect`)
- Test: `backend/src/test/kotlin/com/werewolf/integration/PerkServiceIntegrationTest.kt`,
  `backend/src/test/kotlin/com/werewolf/integration/PerkSettlementServiceIntegrationTest.kt`,
  `backend/src/test/kotlin/com/werewolf/unit/service/PerkSettlementTookEffectTest.kt`

**Interfaces:**
- Produces: `const val PERK_NIGHT1_CHECK_IMMUNITY = "NIGHT1_CHECK_IMMUNITY"` in `PerkService.kt`.

- [ ] **Step 1: Write failing tests**
  - `catalog lists the first-night perks in a fixed order` (existing): extend to expect
    `NIGHT1_IMMUNITY, NIGHT1_KNIFE_IMMUNITY, NIGHT1_POISON_IMMUNITY, NIGHT1_CHECK_IMMUNITY` (seed 免查 at 20 in
    `ensureFirstNightPerks`, restored after).
  - `check immunity is held together with knife immunity`: buy 免刀 then 免查 → both ACTIVE, balance −30 −20.
  - `check immunity is one per room`: second player buying 免查 → `PerkTakenException`.
  - `onGameStart stamps check immunity when another player is the seer`: holder VILLAGER + another SEER →
    `triggeredAt != null`, status ACTIVE (wolf holder: same, and status ACTIVE, not VOID).
  - `onGameStart does not stamp check immunity without another seer`: no SEER → null; holder is the SEER → null.
  - Settlement: stamped + not cancelled → CONSUMED, no refund; unstamped → REFUNDED +20; stamped + cancelled → REFUNDED.
  - `PerkSettlementTookEffectTest`: ACTIVE + stamped `NIGHT1_CHECK_IMMUNITY` → took effect.

- [ ] **Step 2: Run them, expect FAIL**
  Run: `cd backend && ./gradlew test --tests '*PerkService*' --tests '*PerkSettlement*'`

- [ ] **Step 3: Implement**
  - V49: insert the row (name, spec description, 20) `WHERE NOT EXISTS`.
  - `catalog()` order: append `PERK_NIGHT1_CHECK_IMMUNITY` after the three codes in the sort key (a local ordered list;
    do not touch `NIGHT1_PERK_CODES`).
  - `onGameStart`: after the role-pick stamp and before the wolf VOID block, if any player has role `SEER`, call
    `markTriggered(gameId, PERK_NIGHT1_CHECK_IMMUNITY, players.filter { it.role != PlayerRole.SEER }.map { it.userId })`.
    Mind the existing early `return` when there are no wolves: the stamp must run before it.
  - `PerkSettlementService.tookEffect`: also accept `PERK_NIGHT1_CHECK_IMMUNITY`.

- [ ] **Step 4: Run, expect PASS** (same command)

- [ ] **Step 5: Commit** `feat(perk): 首夜免查 perk row, deal stamp and settlement`

### Task 2: Seer check blocked on night 1 (backend)

**Files:**
- Modify: `backend/src/main/kotlin/com/werewolf/service/PerkService.kt` (new query)
- Modify: `backend/src/main/kotlin/com/werewolf/game/role/SeerHandler.kt`
- Modify: `backend/src/main/kotlin/com/werewolf/game/DomainEvent.kt` (`SeerResult.isWerewolf: Boolean?`)
- Modify: `backend/src/main/kotlin/com/werewolf/service/GameService.kt:206-221`,
  `service/RoleHistoryBuilder.kt:55-56`, `service/PlayerReviewBuilder.kt:107,239`, `service/GameReviewBuilder.kt:102`
  (and the `SeerTurn` / `MyNightAction.Seer` data classes: `isWerewolf: Boolean?`)
- Test: `unit/role/RoleHandlerTest.kt`, `unit/service/NightOrchestratorTest.kt`,
  `unit/night/NightTurnCallInvariantTest.kt` (constructor update only), `unit/service/RoleHistoryBuilderTest.kt`,
  `unit/service/GameReviewBuilderTest.kt`, `unit/service/PlayerReviewBuilderTest.kt`, `GameTasksTest`, and
  `integration/NightImmunityIntegrationTest.kt`

**Interfaces:**
- Consumes: `PERK_NIGHT1_CHECK_IMMUNITY` (Task 1).
- Produces: `PerkService.night1CheckImmune(gameId: Int): Set<String>` — user ids with an ACTIVE
  `NIGHT1_CHECK_IMMUNITY` row bound to the game. `SeerHandler(nightPhaseRepository, perkService)`.
- Produces (API, consumed by Task 3): `isWerewolf: null` means blocked, in `seerResult.isWerewolf`,
  `seerResult.history[].isWerewolf`, role-history SEER `entries[].isWerewolf`, review `seer.isWerewolf`, and the
  player-review SEER action `isWerewolf`.

- [ ] **Step 1: Write failing tests**
  - RoleHandlerTest: night 1, target in `night1CheckImmune` → `seerCheckedUserId == target`,
    `seerResultIsWerewolf == null`, event `SeerResult(gameId, target, null)`; same target night 2 → real result;
    target not a holder on night 1 → real result.
  - Integration (NightImmunityIntegrationTest style): wolf holder checked night 1 → blocked; a holder who withdrew
    before start → real result; `MEDIUM_CHECK`, `GARGOYLE_CHECK` and `MECH_LEARN` on a holder night 1 → real role.
  - GameService state for the seer during `SEER_RESULT` after a blocked check: `seerResult.isWerewolf == null`.
  - RoleHistoryBuilder: blocked entry has `isWerewolf == null`.
  - GameReviewBuilder / PlayerReviewBuilder: blocked check → `isWerewolf == null`; PlayerReviewBuilder adds no
    known camp for the blocked target.
  - GameTasks: a blocked night-1 check does not count as a wolf found.

- [ ] **Step 2: Run, expect FAIL** — `cd backend && ./gradlew test --tests '*RoleHandler*' --tests '*NightImmunity*' --tests '*ReviewBuilder*' --tests '*RoleHistory*' --tests '*GameTasks*'`

- [ ] **Step 3: Implement**
  - `SeerHandler`: `val blocked = nightPhase.dayNumber == 1 && target in perkService.night1CheckImmune(context.gameId)`;
    store `seerResultIsWerewolf = if (blocked) null else isWerewolf`; keep the `[race]` log (log `blocked`).
  - Replace every `seerResultIsWerewolf ?: false` above with the nullable value; `PlayerReviewBuilder:107` skips a
    null result.
  - Update every `SeerHandler(` constructor in tests.

- [ ] **Step 4: Run, expect PASS**, then the full backend suite: `cd backend && ./gradlew test`

- [ ] **Step 5: Commit** `feat(seer): night-1 check on a 首夜免查 holder gives no result`

### Task 3: Frontend — seer screens, reviews, texts, help

**Files:**
- Modify: `frontend/src/types/index.ts` (seer `isWerewolf: boolean | null` at the seer result, `SeerHistoryEntry`,
  review `seer`, player-review `SEER` action; `RoleHistoryEntry.isWerewolf?: boolean | null`)
- Modify: `frontend/src/components/NightPhase.vue:180-210`, `components/RoleHistory.vue:42-55`,
  `components/PlayerReview.vue:197`, `components/GameReview.vue:195`
- Modify: `frontend/src/views/RoomView.vue:163` (panel header text), `views/help/helpContent.ts:178-190`
- Modify: `frontend/src/i18n/locales/zh.ts`, `frontend/src/i18n/locales/en.ts`
- Test: `frontend/src/__tests__/` (NightPhase, RoleHistory, PlayerReview, GameReview, RoomViewPerks, help content)

**Interfaces:**
- Consumes: Task 2's `isWerewolf: null` = blocked.

- [ ] **Step 1: Write failing tests**
  - NightPhase: `seerResult.isWerewolf: null` → card `data-alignment="blocked"` and text 「此人首夜無法查驗」;
    history entry null → 「無法查驗」.
  - RoleHistory: SEER entry null → result 「無法查驗」 (not 好人).
  - PlayerReview: SEER action null → 「（你的查驗被首夜道具擋下）」.
  - GameReview: seer turn null → 「 → 被首夜免查擋下」.
  - RoomViewPerks: holding 免刀 and 免查 → both cards ticked; the role-pick hint price counts only 免刀.
  - en: each new key has an English value.

- [ ] **Step 2: Run, expect FAIL** — `cd frontend && npx vitest run`

- [ ] **Step 3: Implement**
  - New i18n keys (zh / en): `night.isBlocked` 「此人首夜無法查驗」 / "This player cannot be checked on night 1";
    `night.histBlocked` and `roleHistory.blocked` 「無法查驗」 / "Cannot be checked"; `pr.seerCheckBlocked`
    「（你的查驗被首夜道具擋下）」 / "(Your check was blocked by a first-night perk)"; `rv.toCheckBlocked`
    「 → 被首夜免查擋下」 / " → blocked by a night-1 perk".
  - Role rules: append the spec's four zh lines to SEER, MECHANICAL_WOLF, MEDIUM, GARGOYLE `role.rules`; en lines
    with the same meaning.
  - Help (`helpContent.ts`, after 免毒): `{ kind: 'sub', title: '首夜免查', price: 'NIGHT1_CHECK_IMMUNITY' }`;
    `line('第一夜預言家查驗你時，只會得到', k('「無法查驗」'), '。')`;
    `line('拿到狼人也有效。通靈師、石像鬼的查驗和機械狼的學習不受影響。')`;
    `{ kind: 'seal', cases: ['本局沒有其他玩家拿到預言家'] }`.
  - Panel header and help line: the owner's wording in the section "Owner decision" below.
  - If any `/help` screenshot shows the perk cards, rerun `frontend/scripts/help-screenshots.mjs` and commit the
    new `public/help-img/*.webp`.

- [ ] **Step 4: Run, expect PASS**: `npx vitest run`, `npx vue-tsc -b`, `npx prettier --check src`,
  `npx eslint -c eslint.e2e-waits.config.js e2e`

- [ ] **Step 5: Commit** `feat(ui): 首夜免查 seer result, history, reviews, texts and help`

### Task 4: Verify and open the PR

- [ ] **Step 1:** Full backend suite and frontend checks pass (commands above).
- [ ] **Step 2:** Live check on the e2e profile (backend on a free port, not 8080; never the local Postgres
  container): buy 免刀 + 免查; seer checks the holder on night 1 → 「此人首夜無法查驗」; refetch (reload) shows the
  same; night 2 check gives the real result; game end → 免查 已使用 with a seer, 已退還 on a board without one.
  Phone width only.
- [ ] **Step 3:** `graphify update .`; push the branch; open the PR (body ends with the session's PR line). Do not merge.

## Owner decision: one-per-player wording (2026-12-17)

The old 「每人最多一張首夜道具」 is wrong once 免查 exists. Use exactly:
- Room panel header (`room.perkOnePerPlayer`): zh 「免死／免刀／免毒限一張」, en "One of immunity/knife/poison".
  The header renders as 「道具 · 免死／免刀／免毒限一張」.
- Help line: 「免死、免刀、免毒每人最多一張；免查可以另外再買。」
