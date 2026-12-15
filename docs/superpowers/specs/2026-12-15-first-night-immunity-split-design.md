# 首夜免死 split: 首夜免死 / 首夜免刀 / 首夜免毒 — design

Date: 2026-12-15. Status: waiting for owner review.

## Intent

Today the perk 首夜免死 (`NIGHT1_IMMUNITY`, 30◈) blocks **only the night-1 wolf knife**. The witch's poison still kills
the holder (`NightOrchestrator.computeKills`; `MixedBloodGameOverIntegrationTest` says so too).

The owner wants three perks:

| Perk | Code | Blocks on night 1 | Price |
|------|------|-------------------|-------|
| 首夜免死 | `NIGHT1_IMMUNITY` (kept) | wolf knife **and** witch poison | 50◈ (was 30) |
| 首夜免刀 | `NIGHT1_KNIFE_IMMUNITY` (new) | wolf knife only (= today's 首夜免死) | 30◈ |
| 首夜免毒 | `NIGHT1_POISON_IMMUNITY` (new) | witch poison only | 20◈ |

Charging is the same as today: pay at purchase; at game end the perk is CONSUMED if it took effect, else REFUNDED.

## Rules (owner-approved 2026-12-15)

1. Night 1 has only two death sources: the wolf knife and the witch poison. The mechanical wolf only learns on night 1;
   the 狼美人 cannot charm on night 1. So 首夜免死 = full night-1 protection.
2. A player may hold **at most one** of the three first-night perks. (Stops 免刀 + 免毒 = a cheaper 免死.) Buying a
   second one **switches** (owner, 2026-12-16): in one transaction the old one is refunded and the new one is charged.
   If the switch fails (new perk held by another player, not enough coins), nothing changes: the old perk stays.
3. Each perk code still has at most one holder per room (unchanged). So up to three players in a room can hold one each.
4. A holder dealt a wolf role: the perk is VOID and refunded at game end. Applies to all three (a wolf with 免毒 would
   be safe from the witch).
5. **It took effect** only when it blocked a hit that would have landed **and the holder is alive at dawn**.
   Example: holder of 免刀 is knifed and poisoned on night 1. The knife is blocked, the poison kills. The perk did not
   save the holder → refunded. (Today this case is charged — this is a deliberate change.)
6. The knife rule is unchanged: the perk saves even in 同守同救 (both guard and antidote on the target). The mechanical
   wolf's shield, if ever present on night 1, beats the perk (perk not charged).
7. A blocked poison: the witch's poison is still used up. The target simply does not die. Nothing tells the witch why
   (perk holders are public in the room before the game anyway).
8. A blocked poison has no effect at all (owner, 2026-12-16). Example: a hunter holds 免毒, is knifed and poisoned on
   night 1, and the knife lands. He died to the knife, so **he may shoot**, and the review gives the cause as WOLF.
   (A 黑狼王's perk is always VOID, so only the hunter is affected.)

## Approaches considered

- **A — three perk codes, one shared kill rule (chosen).** No schema change. Reuses purchase, void, settlement,
  refund and their race guards as they are.
- B — one code plus a "type" column on `perk_activations`. Schema change, more reads to update, no gain.
- C — 免死 stored as two rows (免刀 + 免毒). One purchase becomes two charges/refunds and two account-page rows.

## Design

### Backend

**Perk codes** (`PerkService.kt`): keep `PERK_NIGHT1_IMMUNITY`; add `PERK_NIGHT1_KNIFE_IMMUNITY`,
`PERK_NIGHT1_POISON_IMMUNITY`, and `NIGHT1_PERK_CODES` (the three).

**Kill rule** (`NightOrchestrator.computeKills`): replace `immuneUserIds: Set<String>` with a small value
`Night1Immunity(knife: Set<String>, poison: Set<String>)`.
- `knife` = holders of 免死 or 免刀; `poison` = holders of 免死 or 免毒 (status ACTIVE or CONSUMED, as today).
- Night 1 only: the wolf target is dropped if in `knife` (as today); a witch-poison target is dropped if in `poison`.
- Mech poison is not covered (it cannot happen on night 1; keep the code simple: only `witchPoisonTargetUserId`).
- `PerkService.night1ImmuneUserIds` → `night1Immunity(gameId): Night1Immunity`. All callers go through it
  (`resolveNightKills`, `computePendingKills(gameId, …)` used by GamePhasePipeline, SelfDestructService,
  HostDeclareOutService, GameService).

**Took effect** (`night1PerkDecisiveSaves`): returns `(userId, perkCode)` pairs. For each holder:
- blocked knife = wolf target, `wolfKillLands`, not mech-shielded, holder's perk covers knife;
- blocked poison = witch poison target, holder's perk covers poison;
- record only if a hit was blocked **and** the holder is not in the final kill list (rule 5).
`markNight1Triggered` stamps `triggered_at` per (gameId, code, user) with the existing `markTriggered` query.

**Night shot** (`DayRevealAdvancer`): inject `PerkService`. `nightShooterUserId(gameId)` passes
`perkService.night1Immunity(gameId)` to `nightShooterId`. There, the "poisoned → cannot shoot" check ignores a witch
poison on night 1 when the target is in `poison` (rule 8). `nightShooterId` has no other production caller.

**Purchase** (`PerkService.activate`): after the room lock and the existing "taken by another player" check, if
`perkCode` is in `NIGHT1_PERK_CODES` and this user holds another ACTIVE row with one of those codes, refund that row
(`refundActivation`) before the debit. `activate` is `@Transactional` and `WalletService.debit/credit` join it
(`REQUIRED`), so an `InsufficientCreditsException` from the debit rolls back the refund too: the old perk stays.
One `PERK_UPDATE` broadcast. Same perk code again: unchanged path ("taken" check rejects it; the UI withdraws instead). The room lock already serializes
this check. The frontend shows the backend `error` text (English is acceptable for errors).

**Void at deal** (`onGameStart`): call `voidWolfHolders` for each of the three codes (or change its query to
`perkCode IN :codes` — builder's call).

**Settlement** (`PerkSettlementService.tookEffect`): `perkCode in NIGHT1_PERK_CODES || isRolePickCode(...)`.

**Review** (`GameReviewService`, `GameReviewBuilder`, `PlayerReviewBuilder`):
- `night1PerkSaved` becomes a `Night1Immunity` built from **triggered** rows by code (免死 → both sets). Because a row
  is triggered only when it saved the holder, recomputing kills from it gives the real dawn.
- Label the knife save `PERK` only when the holder is in the triggered `knife` set **and** `wolfKillLands(n)`. A 免死
  row can now be triggered by a blocked poison alone; without this check a guard save would be shown as `PERK`.
- `Dawn` gets a new field `poisonSaved: NightSave?` (by = `PERK`), set on night 1 when the witch-poison target is in
  the triggered `poison` set **and** is not in `died`. Rows written before this change were stamped when the knife was
  blocked even if the poison then killed the holder; the `died` check keeps those old reviews right. The existing `saved` stays the knife save. Chosen over turning `saved` into a list: no
  change to existing fixtures.
- Death cause (`GameReviewBuilder.dawn`): on night 1, a witch-poison target who held 免毒 **and** was also the wolf
  target is not POISON; fall through to BOTH_SAVES / WOLF (rule 8). `GameReviewService` passes this holder set
  separately: the game's 免毒 rows with any status except VOID. Not only triggered rows: a 免毒 holder who died to the
  knife is refunded, so never triggered. 免死 rows are left out on purpose: a new 免死 holder cannot die on night 1 to
  the knife or the poison, and before V48 免死 did not block poison, so old 免死 rows must keep an old poison death's
  cause (final review, 2026-12-16).
- `PlayerReviewBuilder` (the per-player view): `saved` stays knife-only (only the wolves and witch were told of the
  attack). New (owner, 2026-12-16): `MyNightAction.Witch` gets `poisonBlocked: Boolean = false`, true on night 1 when
  her poison target is in the triggered `poison` set. The review opens only at GAME_OVER; during the game the witch
  sees nothing about perks (unchanged).

**Migration `V48__first_night_perk_split.sql`** (never edit V19/V20; portable SQL). Flyway is off in the test and e2e
profiles (`flyway.enabled: false`), so no automated test runs V48: run it by hand against a local Postgres before the
PR. Tests and `E2ePerkSeeder` seed the two new rows their own way.
- `UPDATE perks SET price_credits = 50, description = '…刀和毒都擋…' WHERE perk_code = 'NIGHT1_IMMUNITY';`
- insert `NIGHT1_KNIFE_IMMUNITY` 首夜免刀 30 and `NIGHT1_POISON_IMMUNITY` 首夜免毒 20, each guarded by
  `WHERE NOT EXISTS` so the migration is idempotent.
- descriptions follow the existing rows' wording (simplified Chinese, refund sentence included).

**`E2ePerkSeeder`**: add the two rows; update 免死's price and text (its text is older than V20: 「作废且不退款」).

### Frontend

- Perk panel in `RoomView.vue` becomes tick cards (prototype: https://claude.ai/artifact/QQ4J1dLsjA118RwYw2cqBE,
  artboard 新：勾選卡片). Each `perk-row` becomes a `<button>`; the 啟用／退還 buttons go. Tap an unselected card →
  activate (the backend switches); tap the selected card → withdraw. Selected: gold border `1.5px var(--gold)`,
  background `#fbf6ea`, a gold ✓ circle top-right. Held by another player: muted, disabled, 「已被 X 啟用」 as today.
  Panel title gains 「· 每人最多一張首夜道具」. Text sizes and colours stay as they are.
- `immunityPrice` (RoomView) → price of whichever first-night perk I hold; `rolePick.immunityHint` text becomes
  「拿到狼人時首夜道具無效，它的 {price}◈ 會在遊戲結束時退回。」(en likewise).
- `GameReview.vue`: render `dawn.poisonSaved` like `dawn.saved`. i18n `rv.saved.PERK` → 「首夜道具擋下狼刀」; new
  `rv.poisonSaved` → 「首夜道具擋下毒藥」(en likewise). `types/index.ts`: add `poisonSaved` to the review dawn.
- Role rules text (zh.ts / en.ts): guard and witch lines 「首夜免死特權除外」→「首夜免死／免刀特權除外」; witch: add
  「首夜毒藥擋不住持有首夜免死或免毒的玩家。」
- Help page (`helpContent.ts`): 首夜免死 section → three short subs with prices from `/api/help/facts`; update the
  「金幣可以花」lines. Rerun `frontend/scripts/help-screenshots.mjs` only if a screen /help shows changed.
- Mocks (`mocks/data.ts`) and tests that list the catalog: add the two perks, 免死 price 50.

## Tests (TDD)

- `computeKills`: knife/poison × 免死/免刀/免毒 × night 1/night 2; knifed+poisoned with 免刀 → dies; 同守同救 + 免刀 → lives.
- `nightShooterId`: 免毒 hunter knifed + poisoned on night 1 → shoots; without the perk → no shot; night 2 → no shot.
- review death cause: same case → WOLF.
- decisive saves: rule 5 refund case; 免死 blocks both → one trigger.
- `activate`: second first-night perk by same user → switch (old REFUNDED, new ACTIVE); switch to a perk another player
  holds, or without enough coins → rejected, old perk still ACTIVE, balance unchanged; different users → OK.
- player review: witch's `poisonBlocked` true only for a blocked night-1 poison.
- `onGameStart`: wolf holder of each code → VOID.
- settlement: each code CONSUMED when triggered, REFUNDED otherwise.
- review builder: `poisonSaved` set; recomputed dawn matches the live dawn.
- `MixedBloodGameOverIntegrationTest` "poison is not a knife: 首夜免死 does not help": the buyer must switch to
  `NIGHT1_KNIFE_IMMUNITY` to keep that scenario (with 免死 the poison is now blocked).
- frontend unit: review shows the poison save; role-pick hint uses the held perk's price.
- One real-backend E2E (optional, builder's call): witch poisons a 免毒 holder on night 1 → alive at dawn.

## Non-goals

- No change to role-pick cards, rewards, or the refund sweep.
- Rooms waiting to start at deploy time are out of scope (owner, 2026-12-16). Games already running at deploy time are
  out of scope too (my call, same reason: rare, and the new rule only adds cover).

## Left to the builder

- `voidWolfHolders` loop vs `IN :codes` query.
- Exact Chinese/English perk descriptions (owner reviews the PR).
