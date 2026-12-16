# 首夜免查 (first-night check immunity) — design

Status: approved by the owner, 2026-12-17 (rules pinned 2026-12-16/17 in a design grilling).

## Intent

A new perk, 首夜免查, price 20◈. It lets the holder hide their identity from the seer on night 1: a night-1 seer
check on the holder gives no result. It works for wolves too — hiding a wolf is the main use.

## Rules

1. **Code and price:** `NIGHT1_CHECK_IMMUNITY`, name 首夜免查, 20◈.
2. **Effect:** on night 1, a `SEER_CHECK` on the holder gives the seer 「無法查驗」 instead of good/wolf. The check
   counts as used for that night. From night 2, checks on the holder work as normal.
3. **Seer only.** The medium (`MEDIUM_CHECK`), the gargoyle (`GARGOYLE_CHECK`) and the mechanical wolf's learn
   (`MECH_LEARN`) are not affected: they see the role as normal, and the mechanical wolf learns the skill.
4. **Wolves:** it works for every role. It is never VOIDed at the deal. A player may buy it together with the
   role-pick card 狼人. The role-pick panel's hint 「拿到狼人時首夜道具無效」 must not count 免查.
5. **Charging (at game end):** charged when the game was not cancelled and **another** player was dealt SEER.
   Refunded when no player was dealt SEER (for example a board with the medium — 預↔通 are exclusive), when the
   holder is the seer, or when the game was cancelled. No refund at the deal, so the balance never changes mid-game.
6. **Own group:** a player may hold 免查 and one of 免死/免刀/免毒 at the same time. Buying 免查 never switches out
   the other card, and the reverse.
7. **One per room, first come first served:** the existing room lock (`findByIdForUpdate`), the
   `PerkTakenException` check and the `ux_one_active_perk_per_room` index already do this per perk code.
8. **Room panel:** the 免查 card goes below 免毒, the same tick card; clicking it does not change the other three.
   No explanation line under the panel.
9. **No in-game notice** to the holder. Night flow, waits and narration audio do not change (no tell).
10. **What the seer sees:** the night-1 result screen shows 「此人首夜無法查驗」, and the seer's check history shows
    「N號 → 無法查驗」.
11. **Post-game review:** the seer's own review shows 「（你的查驗被首夜道具擋下）」; the global review shows
    「N號 查驗 M號 → 被首夜免查擋下」.
12. **單局任務 「活著的每一晚都查驗到狼人」:** the blocked night does not count, as if the seer had no check that
    night. The other nights decide the task, and it pays for those nights only (owner, 2026-12-17).

## Texts (owner-approved wording)

- **Perk card description (DB, simplified Chinese like the other perks):**
  「第一夜预言家查验你时，只会看到"无法查验"。拿到狼人也有效。通灵师、石像鬼的查验和机械狼的学习不受影响。若本局没有其他玩家拿到预言家，游戏结束后自动退还积分。」
- **Role rules (zh, one line each, appended to `role.rules`):**
  - SEER: 「首夜查驗持有「首夜免查」的玩家，只會看到「無法查驗」，這次查驗算用掉。」
  - MECHANICAL_WOLF: 「首夜學習不受「首夜免查」影響，仍會看到對方身份並學到技能。」
  - MEDIUM: 「查驗不受「首夜免查」影響。」
  - GARGOYLE: 「查驗不受「首夜免查」影響。」
  - en: one line each with the same meaning.
- **Help page:** 「首夜免查 ◈20：第一夜預言家查驗你時，只會得到「無法查驗」。拿到狼人也有效。通靈師、石像鬼的查驗和機械狼的學習不受影響。本局沒有其他玩家拿到預言家時退款。」

## Approaches

- **A — new perk code on the existing perk system (chosen, the only sensible one).** V49 inserts the perk row
  (idempotent, like V48). Purchase, one-per-room, settlement and refund reuse the existing code.
- B — a new column on players or a separate perk system: more schema change, no gain. Rejected.

## What changes

- **Migration V49:** insert `NIGHT1_CHECK_IMMUNITY`, 首夜免查, the description above, 20◈, with `WHERE NOT EXISTS`.
- **Perk group:** `NIGHT1_CHECK_IMMUNITY` must NOT be in `NIGHT1_PERK_CODES` (that set drives the switch, the wolf
  VOID, the kill rule and `markNight1Triggered`). The frontend `FIRST_NIGHT_PERKS` (role-pick hint price) also
  excludes it. Catalog order: 免死, 免刀, 免毒, 免查.
- **Seer check (`SeerHandler`):** on night 1, when the target holds 免查 bound to this game (ACTIVE), store the
  checked user id but no good/wolf result, and send a "blocked" result to the seer. The carrier of "blocked" is the
  builder's choice; a missing result must not break `GameService` state, `RoleHistoryBuilder`, the night
  orchestrator's race logs, or the reviews.
- **Settlement (`PerkSettlementService.tookEffect`):** 免查 = not cancelled and another player in the game has role
  SEER.
- **Frontend:** seer result screen, seer history, review lines, room card order, role-pick hint, help page, role
  texts. Rerun `frontend/scripts/help-screenshots.mjs` if a screen shown on /help changes.

## Non-goals

- Night 2 and later. Medium, gargoyle and mechanical-wolf learn. Day-time reveals.
- Rooms waiting or games running at deploy time.
- Changing the other three perks.

## Tests the builder must add

- Seer on night 1 vs a 免查 holder (wolf and good): blocked result, check used; night 2 check works.
- Medium, gargoyle and mechanical-wolf learn on night 1 vs a holder: not blocked.
- Buy 免查 while holding 免刀: both held, both debited. A second player buying 免查 in the room is rejected.
- Settlement: charged with another seer; refunded with no seer; refunded when the holder is the seer; refunded on a
  cancelled game; a wolf holder is charged, not VOID.
- Reviews: the seer's line and the global line show the blocked check.
- Role-pick hint: holding 狼人 card + only 免查 shows no void hint.
