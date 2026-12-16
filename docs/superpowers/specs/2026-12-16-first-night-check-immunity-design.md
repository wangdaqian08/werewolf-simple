# 首夜免查 (first-night check immunity) — design

Status: draft for owner review, 2026-12-16.

## Intent

A new perk, 首夜免查, price 20◈. It lets the holder hide their identity on night 1: a night-1 check on the holder
gives no result. It works for wolves too — hiding a wolf is the main use.

## Rules (owner decisions, 2026-12-16)

1. Perk code `NIGHT1_CHECK_IMMUNITY`, name 首夜免查, price 20◈.
2. It works for every role, wolves included. It is never VOIDed at the deal.
3. Night 1 only. From night 2, checks on the holder work as normal.
4. Covered checks on night 1: the seer (`SEER_CHECK`), the medium (`MEDIUM_CHECK`) and the gargoyle
   (`GARGOYLE_CHECK`). The mechanical wolf cannot check on night 1; its learn (`MECH_LEARN`) is not a check and is
   not blocked.
5. The checker may pick the holder (no greying out). The result is 「此人首夜無法查驗」 (en: "This player cannot be
   checked on night 1"). The check counts as used for that night.
6. Charging: the perk is charged when the game ends (not cancelled) and the game has a checker role — another player
   was dealt SEER, MEDIUM or GARGOYLE. Otherwise it is refunded at game end. Reason: holders are public in the room,
   so the perk's value is mostly that checkers avoid the holder, even if nobody checks.
7. 免查 is its own group. A player may hold 免查 and one of 免死/免刀/免毒 at the same time. Buying 免查 never
   switches out the 免死/免刀/免毒 card, and the reverse.
8. One 免查 per room, first come first served — the existing room lock, `PerkTakenException` check and the
   `ux_one_active_perk_per_room` index already do this per perk code.
9. The holder gets no in-game notice. The checker sees only the result in rule 5.
10. Post-game review: the checker's own review shows 「（你的查驗被首夜道具擋下）」; the global review shows the
    check as blocked by the perk.
11. Update the help page and the seer, medium and gargoyle rule texts (zh and en).

## Approaches

- **A — new perk code on the existing perk system (chosen, the only sensible one).** V49 inserts the perk row
  (idempotent, like V48). Purchase, one-per-room, settlement and refund reuse the existing code.
- B — a new column or a separate perk system: more schema change, no gain. Rejected.

## What changes

- **Migration V49:** insert `NIGHT1_CHECK_IMMUNITY`, 首夜免查, 20◈, active, with `WHERE NOT EXISTS`.
- **Perk group:** `NIGHT1_CHECK_IMMUNITY` must NOT be in `NIGHT1_PERK_CODES` (that set drives the switch, the wolf
  VOID, the kill rule and `markNight1Triggered`). The frontend `FIRST_NIGHT_PERKS` (wolf-void note price) also
  excludes it. Catalog order: 免死, 免刀, 免毒, 免查.
- **Check handlers (seer, medium, gargoyle):** on night 1, when the target holds an ACTIVE bound 免查 in this game,
  store the checked user id but no result, and send a "blocked" result to the checker. The builder picks how to
  carry "blocked" (for example a nullable result plus a derived check, or a flag on the event); a nullable result
  must not break the seer history, `RoleHistoryBuilder`, `GameService` state, or the reviews.
- **Settlement:** `tookEffect` for 免查 = game not cancelled and some other player was dealt SEER, MEDIUM or
  GARGOYLE.
- **Frontend:** the checker's result screen shows the rule-5 text; seer/medium/gargoyle history entries show
  "blocked"; the room panel shows the 免查 card as an independent tick card.
- **Help + role texts:** add 首夜免查 to the help page price list and to the three checker role texts.

## Calls I made (owner may change)

- **Holder is the only checker:** if the holder is the seer and no other player has a checker role, nobody can
  check them, so the perk is refunded ("another player" in rule 6).
- **Gargoyle repeat rule:** a blocked gargoyle check gives no information, so it does not count toward 「不能重複
  查驗」; the gargoyle may check that player again on a later night.
- **Refund timing:** at game end, with the other perks (not at the deal), so the balance never changes mid-game.

## Non-goals

- Night 2 and later. Hiding from day-time reveals (sheriff, idiot, hunter shot, review).
- Rooms waiting or games running at deploy time.
- Changing the other three perks.

## Tests the builder must add

- Each checker on night 1 vs a 免查 holder (wolf and good): blocked result, check used; night 2 check works.
- Mechanical wolf learn on a holder on night 1: not blocked.
- Buy 免查 while holding 免刀: both stay held, both debited; second player buying 免查 is rejected.
- Settlement: charged with a checker role; refunded with none; refunded when the holder is the only checker;
  refunded on a cancelled game; a wolf holder is charged (not VOID).
- Gargoyle: blocked check, then the same target on night 2 is allowed.
- Reviews: checker's line and global review show the blocked check.
