# 混血兒 (Mixed Blood): design

Date: 2026-11-29. Branch: `feat/mixed-blood`.

## Why

The owner wants the 12-player board **预女猎白混**: 4 狼人 / 预言家、女巫、猎人、白痴 / 3 平民 + 混血兒.
混血兒 is the one role of that board the game does not have.

On 2026-11-18 the owner rejected 混血兒, because its camp is set during the game and `PlayerRole.isWolf`
is fixed. This design removes that problem (approach A below): in the engine the 混血兒 is always a good
seat. Only the 混血兒's own result follows the camp of the player it picks.

The owner's process: rules from web sources first; the owner decides only what the sources cannot answer.
Rules were settled on 2026-11-29. The UI prototype was approved the same day:
https://claude.ai/artifact/6icbcpnaK1CHQ5jRTPYTgC

Sources:

1. [烂柯游艺社: 经典版型 No.02 预女猎白混](https://lanke.fun/classic-templates/) (main source: class 「民」, 【认父】 skill text)
2. [werewolves.games: 预女猎白混](https://werewolves.games/yu-nv-lie-bai-hun/)
3. [每日頭條: 12人預女獵白混血兒配置](https://kknews.cc/game/5o3bkg3.html) (seen as a search excerpt only; the page returns 403)
4. [18183: 天天狼人杀混血儿](https://m.18183.com/ttlrs/201810/1296784.html), [飞鸟游戏网: 混血儿攻略](https://www.skyibis.com/yxgl/55082.html)

## Goals

- A new role `MIXED_BLOOD` that a host can add to a room.
- The rules below, enforced on the server. The frontend only shows state and sends actions.
- A new 点将卡 option for 混血兒.
- Every existing board plays the same as before.

## Non-goals

- A 混血兒 单局任务. The owner deferred it: **remind the owner when 混血兒 is complete** (decision D2).
- A "预女猎白混" board preset in room setup.
- A third camp, or any change to who wins the game.

## Anti-goals (a failure even if it works)

- **A leak of the pick.** The state API, a STOMP broadcast, the public 游戏记录 or the role-leak E2E helper
  shows any player other than the 混血兒 whom it picked, before the game ends.
- **The frontend decides a result.** The browser must not work out whether the 混血兒 won. The server
  sends it.
- **A changed win check.** `WinConditionChecker` gives a different winner for any existing board.

## Approaches

| | Approach | Trade-off |
|---|---|---|
| **A (chosen)** | Always a good seat in the engine (`isWolf = false`). Only the 混血兒's personal result (win/loss, 战绩分, 金币, stats) follows the picked player's camp. | Small change. Win check, seer, gravekeeper, knight, HARD_MODE counts all work as they are. Sources agree: the seer sees 好人, and the role counts as 民. |
| B | A runtime camp: after night 1 the 混血兒 counts as a wolf when its pick is a wolf. | Every `isWolf` call site (57) needs the game state. The seer would need a special case to still show 好人. This is the reason for the 11-18 rejection. |
| C | A third camp with its own win condition. | No source describes it. Every win check changes. |

The owner approved A with the prototype.

## The rules (confirmed)

Term: the picked player is the 混血兒's **榜樣** (zh) / **role model** (en).

| # | Rule | Source |
|---|---|---|
| M1 | Good seat in the engine: `isWolf = false`, `isGod = false`. It counts as **村民 (民)** in the CLASSIC 屠边 check: the villager side is wiped only when every `VILLAGER` **and** the 混血兒 are dead. In HARD_MODE it counts as a human. | 1 (「· 民」), 3 (平民陣營：平民×3、混血兒) |
| M2 | Night 1 only, it wakes **first** in the night, before the 石像鬼. It **must** pick one living player **other than itself**. No skip. Once per game. It never wakes again. | 1 (「第一夜，你行动时，必须选择一名其他玩家」; order 「混血儿，普狼，预言家…」) |
| M3 | Its personal camp = the 榜樣's camp at the time of the pick (`role.isWolf`). It does not change later, also not when the 榜樣 dies. | 1, 2 (「榜样死亡后不改变已确定阵营」) |
| M4 | The 混血兒 is not told the 榜樣's role or camp. The 榜樣 is not told it was picked. | 1 (「混血儿不会得知其血亲的阵营」), 2 |
| M5 | It wins when the 榜樣's camp wins, alive or dead. | 1, 4 |
| M6 | A wolf-side 混血兒 does not know the pack, is not in the wolf kill, gets no wolf events, cannot self-destruct, and the pack does not know it. | 4 (skyibis) |
| M7 | The seer and the gravekeeper see it as **好人**. The medium and the gargoyle see **混血兒** (exact role). | 1 (seer); gravekeeper/medium/gargoyle follow from M1 (owner agreed) |
| M8 | A knight's duel on it: it is not a wolf, so the **knight** dies. | from M1 (owner agreed) |
| M9 | Exclusion: only `MIXED_BLOOD ↔ MECHANICAL_WOLF`. No source says what a mechanical wolf learns from it (same reason as decision D4 of the knight/gravekeeper spec). All 14 other roles may share a game. | owner, 2026-11-29 |
| M10 | The post-game review shows 「混血兒 N號 選擇 M號（〈身份〉）為榜樣」. The public 游戏记录 never shows it. | owner, 2026-11-29 (sources silent) |
| M11 | It takes one villager seat. No minimum player count, and it is not a special wolf or a god for the setup limits. | M1 |

The 首夜免死 perk is voided only for `isWolf` roles (`PerkService.kt:145`), so a wolf-side 混血兒 keeps it. This follows approach A.

What the other roles do with it needs no new code: the witch saves or poisons it, the guard protects it, the
hunter and 黑狼王 can shoot it, 白狼王 can take it, 狼美人 can charm it (it is not a pack wolf), and any player,
wolves included, can be its 榜樣.

### Decisions (owner, 2026-11-29)

| # | Decision |
|---|---|
| D1 | **点将卡**: a new option **点将卡·混血兒** buys the 混血兒 seat. The existing **点将卡·村民 never gives the 混血兒** (only plain `VILLAGER`). |
| D2 | No 混血兒 单局任务 now. Ask the owner again when 混血兒 is complete. |
| D3 | Stats: a 混血兒 game counts as a 狼人局 or 好人局 by its 榜樣's camp. |
| D4 | UI as in the prototype: 🧬, the 「村民」 group in room setup, no skip button, a confirm card after the pick (no result sub-phase), a 「我的榜樣」 section in the in-game role sheet, a 「你的結果」 card on the result page. |
| D5 | Tasks: only the camp-free shared tasks (`SURVIVE_TO_DAY3`, `HOLD_BADGE`). |
| D6 | 点将卡·混血兒 costs 30. |
| D7 | A 混血兒 that never picked (declared out by the host during `ROLE_REVEAL`, so dead when night 1 starts; its night-1 turn plays like any dead role's) counts as **good** for its personal result. `onWolfSide` returns false when `mentor_user_id` is null. |

## Role text ([[role-text-layers]]: every rule in `rules`, short `desc` / `descShort`)

zh:
- name: 混血兒. Tag: `MIXED BLOOD`.
- descShort: 首夜選一名玩家當榜樣，勝負跟隨榜樣的陣營。
- desc: 首夜選擇一名其他玩家作為榜樣，你的勝負跟隨榜樣的陣營。你不知道榜樣是好人還是狼人；預言家查驗你的結果是好人。
- rules (one per line):
  1. 陣營：跟隨榜樣的陣營（好人或狼人），你自己不知道是哪一邊；屠邊時算村民。
  2. 預言家、守墓人查驗你的結果是好人；通靈師、石像鬼查驗顯示為混血兒。
  3. 首夜第一個睜眼，必須選一名其他玩家當榜樣，不能跳過；整局只選一次。
  4. 榜樣不知道自己被選中；榜樣出局後，你的陣營不變。
  5. 榜樣是狼人時，你不認識狼隊，不參與襲擊，不能自爆。
  6. 榜樣的陣營獲勝，你就獲勝，不論你和榜樣是否存活。
  7. 狼人全部出局時好人獲勝，即使你跟隨狼人並且存活；狼人屠民時，你也必須出局。
  8. 騎士決鬥你時，騎士出局。

en: the same content. Name `Mixed Blood`. The builder writes the English lines; keep the same line count.

Existing roles whose `rules` become false: none found. The builder checks `VILLAGER`, `SEER`, `GRAVEKEEPER`,
`KNIGHT`, `MECHANICAL_WOLF` and changes only a `rules` line if one is now wrong.

## Wire contract

| Item | Value |
|---|---|
| Role | `PlayerRole.MIXED_BLOOD` / `'MIXED_BLOOD'`. `isWolf = false`; `isGod` must return false for it (today `isGod = !isWolf && this != VILLAGER`). |
| Room flag | `rooms.has_mixed_blood` / `Room.hasMixedBlood`; set through the room's `roles` list like the other roles. |
| Sub-phase | `NightSubPhase.MIXED_BLOOD_PICK`, night 1 only. |
| Action | `MIXED_BLOOD_PICK` (target required) in `MIXED_BLOOD_PICK`; it ends the turn. There is no skip action. |
| Stored pick | `game_players.mentor_user_id` on the 混血兒's row (null for everyone else). Source for the review, the result page and the settlement. |
| Stored personal side | Written once at settlement (`RewardSettlementService.settle`, which already writes `scoreEarned`): a nullable `game_players` boolean, e.g. `wolf_side`, for the 混血兒 only. Both stats queries (`findFinishedResultsFor`, `findRankedRecords`, `repository/Repositories.kt:140,151`) read it instead of `role` when it is set. D7's null rule then lives in one place. |
| Personal side | One server helper, e.g. `RoleRules.onWolfSide(player, players)`: for `MIXED_BLOOD` the 榜樣's `role.isWolf`, else `player.role.isWolf`. Every personal-result site uses it (list below). The win check and the seer/gravekeeper/knight checks keep using `role.isWolf`. |
| Private state (the 混血兒 only) | During night 1: who can be picked, and the pick once made (for the confirm card). During the whole game: `mentor = { userId, seatIndex, nickname }` for the 「我的榜樣」 section. After the game ends: also `mentorRole`, the camp, and `won` for the 「你的結果」 card. Nobody else gets any of it before GAME_OVER. At GAME_OVER every viewer gets the 混血兒's `mentorSeatIndex` on its `players[]` entry (roles are public then), so every result page shows 「→ M號」. |
| Narration | `mixed_blood_open_eyes.mp3` (「混血兒請睜眼，請選擇你的榜樣」), `mixed_blood_close_eyes.mp3` (「混血兒請閉眼」). Commit 0-byte placeholders; the owner records them (ttsmaker, voice 「1506-AI 阿乐」, then loudnorm). The client already skips a cue it cannot decode. |
| 点将卡 | `RolePickChoice.MIXED_BLOOD("ROLE_PICK_MIXED_BLOOD")`. `campOf(MIXED_BLOOD) = MIXED_BLOOD`, so `VILLAGER.matches(MIXED_BLOOD)` is false (D1). New `perks` row. Offered only when the room has 混血兒. Same draw, charge-on-effect and refund rules as the other cards. Price **30** (owner, 2026-11-29). |
| Migration | `V45__mixed_blood.sql`: room flag, `game_players.mentor_user_id`, role CHECK constraints re-created with the complete role set (V33/V37 pattern), the sub-phase CHECK with `MIXED_BLOOD_PICK`, the action CHECK if one exists, the perk row, and the role-pick choice CHECK (inline in V31, so drop it by its generated name `room_players_role_pick_check`). No action CHECK exists. `room_players.role_pick` is `VARCHAR(10)` (V31) and `'MIXED_BLOOD'` has 11 characters: widen the column **and** `model/RoomPlayer.kt:45` (`length = 10`), because tests build the schema from the entity. Never edit an older V file. |
| Perk settlement | `service/PerkSettlementService.kt:57` lists each role-pick perk code by hand: add `ROLE_PICK_MIXED_BLOOD`, or the card is never marked used. Also `config/E2ePerkSeeder.kt`. |

## Personal-result sites (must use the helper)

Found by grep on main 266aa79; the builder re-greps for `isWolf` and `winner` before the change.

| File | Today | Change |
|---|---|---|
| `service/RewardBreakdown.kt` `itemsFor` | `won` from `role.isWolf`; losing wolf gets `WOLF_SURVIVAL`, losing good gets `PARTICIPATION` | Use the personal side for `won` and for the losing branch. `itemsFor` has no player list: add the wolf-side user ids to `RewardBreakdown.Facts`, built in `RewardSettlementService.facts` (`:139`), which also feeds `GameReviewService.getPlayerReview`. |
| `service/RewardBreakdown.kt` `wolfVoteDays` | Voter must be `!isWolf` | Builder's call, my proposal: voter's personal side must be good (a wolf-side 混血兒 gets no 投出狼人 bonus). |
| `service/UserStatsService.kt` `FinishedResult.won`, wolf/good split; `findFinishedResultsFor` and `findRankedRecords` (JPQL) | `role.isWolf` | Use the stored personal side (D3, row "Stored personal side"). |
| `service/PlayerReviewBuilder.kt`, `service/GameReviewBuilder.kt` | DTOs carry only `winner` (`GameReviewDtos.kt:14`, `PlayerReviewDtos.kt:19`) | New DTO fields: the M10 pick line, and the 混血兒's personal side and result. The 榜樣's own PlayerReview does not say it was picked (it did not know). |
| `service/GameTasks.kt` | Every role gets `SURVIVE_TO_DAY3` (+ `HOLD_BADGE` with a sheriff); every non-wolf also gets `VOTE_WOLF_TWICE`, `NEVER_VOTE_GOOD` (`GameTasks.kt:51-79`). Tasks are dealt at game start, before the pick. | No 混血兒-specific task (D2). It gets only the camp-free shared tasks `SURVIVE_TO_DAY3` and `HOLD_BADGE` (D5), never the good-camp voting tasks. Test it on `GameTasks.eligible(MIXED_BLOOD, …)`; the `GameTasksTest` guard table maps task → roles, so add the 混血兒 to each shared task it may get. |
| `service/RoleHistoryBuilder.kt` | per-role history | Builder checks; show the pick like other night actions if this view lists them. |

## Touchpoints

Templates: the 石像鬼 PR #203 (`3bbf4f8`) for a full single-role file list; `WolfBeautyTurn.vue` for a
pick grid; the 点将卡 PR (spec `2026-11-06-role-pick-card-design.md`) for the card.

Backend
- `model/Enums.kt`: role, `isGod`, sub-phase, action, `RolePickChoice.MIXED_BLOOD`.
- `model/Room.kt`, `model/GamePlayer.kt`, `V45__mixed_blood.sql`, `FlywayMigrationsIntegrationTest`.
- `game/role/MixedBloodHandler.kt`: ordered before `GargoyleHandler` (`@Order(0)` today). Validates: night 1, actor is the living 混血兒, target alive, target ≠ self, no earlier pick.
- `game/night/NightOrchestrator.kt`: `activeNightRoles` adds 混血兒 **on night 1 only**. Give `activeNightRoles` / `nightSequence` / `firstSubPhase` an explicit `nightNumber` parameter: pass `newDayNumber` from `initNightInternal` and `dayNumber` from `nightRoleLoop`. **Never read `context.game.dayNumber` for this**: `initNightInternal` calls `firstSubPhase` and the `onNightInit` filter (`:819`, `:827`) before it sets `game.dayNumber` (`:833`), so night 2 would still read 1.
- `MixedBloodHandler` gets `@Order(-1)` (the gargoyle is `@Order(0)`).
- `game/action/GameActionDispatcher.kt`, `game/RoleDealer.kt`: `roleList` adds the 混血兒 **before** the villager-fill loop; the deal loop and `campSeats` include the new card.
- `game/phase/WinConditionChecker.kt`: villager wipe counts `VILLAGER` and `MIXED_BLOOD` (M1).
- `service/RoomService.kt`: role mapping, `validateRoleComposition` exclusion; the god count must not count it, but the seat check must: `wolfCount + godCount + (MIXED_BLOOD in roles ? 1 : 0) ≤ totalPlayers`, else `roleList` returns one role too many and `deal` silently drops a random one. `buildGameConfig` role delays (`:549-559`) add `MIXED_BLOOD to timing.applyTo(MIXED_BLOOD)`, so E2E timings apply to it.
- `service/RolePickService.kt` (`seats()` uses `roleList`), `service/RewardSettlementService.kt`, `model/RoomPlayer.kt`.
- `service/GameService.kt`: start check for the exclusion, private state.
- `service/PerkService.kt` / role-pick code: new card, offered only with the role in the room.
- Audio: `audio/impl/MixedBloodAudioConfig.kt`, `RoleAudioConfiguration.kt`, `AudioService.kt`, `RoleDelayConfig.kt`.
- Reviews and history (table above), `GameStateLogger.kt`, `scripts/act.sh`, `scripts/roles.sh`.

Frontend
- `types/index.ts`, `utils/roleDefinitions.ts` (🧬, `BLOCKED_WITH` both ways), i18n zh/en.
- `RoomSetupPanel.vue`: today `GOD_IDS` = every optional non-wolf role (`:247`), so the 混血兒 would become a god in `enabledGodCount`, `godRange`, `canAddWolf`, `canToggle`, `fitRolesToBoard`, `cardClass`, `ROLE_GROUPS`. Add a camp flag (e.g. `villager: true`) in `roleDefinitions.ts`, keep it out of `GOD_IDS`, put it in the 「村民」 group, and compute `villagerCount = total − wolves − gods − (混血兒 on ? 1 : 0)`. It can be turned on only while at least 1 plain 村民 remains (my call), and the backend enforces the same.
- `RoleComposition.vue` (`:44-57`, fixed `GOD_IDS`): a 混血兒 chip, and the villager chip without it.
- `views/GameView.vue` (`:614-636`) `NIGHT_TURN_ACTIONS` adds `MIXED_BLOOD_PICK`.
- `components/MixedBloodTurn.vue` (pick grid, own seat disabled, one confirm button) and `NightPhase.vue`; the confirm card stays in the 混血兒's night view until night 1 ends.
- `RoleCardSheet.vue`: 「我的榜樣」 section. Its label class must show it as 村民-side (green), not god (gold).
- `views/ResultView.vue`: 「你的結果」 card from the server's fields, and 「→ M號」 on the 混血兒's reveal card.
- `RolePickPanel.vue`: the new option, **hidden** when the room has no 混血兒 (the `cards` list is fixed today, `:77-82`). Its i18n key must not come from `cap('MIXED_BLOOD')` (gives `campMixed_blood`). Type unions: `types/index.ts:162` `RolePickChoice`, `PaidRolePick`, `:459`.
- `RoleRevealCard.vue`, `RoleComposition.vue`, `GameReview.vue`, `PlayerReview.vue`, narration mapping (`services/audioService.ts`, `composables/useAudioService.ts`, `utils/nightNarration.ts`), mocks, `DemoView.vue`.

E2E and CI
- `frontend/e2e/real/helpers/`: audio manifest (`audio-manifest.ts:73-75` assumes every role plays every night; the 混血兒 files play on night 1 only), `invariants.ts` (`NIGHT_SUBS` adds `MIXED_BLOOD_PICK`), `state-polling.ts`, multi-browser, shell-runner, role-leak (`role-leak.ts` only flags `*Id` + `*role` pairs: add `MIXED_BLOOD` to `PLAYER_ROLES`, exempt the 混血兒's own mentor block, and add a scan that fails any other page carrying a mentor key before GAME_OVER), `frontend/e2e/real/mixed-blood-flow.spec.ts`, and a shard for it in `.github/workflows/ci.yml` (a grep-free shard; check the `--list` output).

Docs
- This spec; `docs/new-role.md` status table; `docs/narration-scripts.md`; `docs/adr/audio.md` night order.

## Acceptance (all must pass)

| Layer | Rule coverage |
|---|---|
| Backend unit | M1 `isGod` false, villager wipe needs 混血兒 dead too, HARD_MODE counts it as human; M2 night-1-only turn, first in order, self rejected, dead target rejected, second pick rejected, no skip action accepted, wrong night rejected; M3 camp fixed after the 榜樣 dies; M7 seer and gravekeeper see good, medium and gargoyle see `MIXED_BLOOD`; M8 knight dies; M9 pair rejected (room create/update and game start); M11 setup limits; D1 村民 card never deals it, 混血兒 card deals it, two buyers → one wins, the other is refunded, card not offered without the role; D5 it is dealt only `SURVIVE_TO_DAY3` / `HOLD_BADGE`, never a voting task; rewards and stats follow the personal side for both camps; private state never in another player's view. |
| Backend integration | Full night 1 order with the 混血兒 first; night 2 has no 混血兒 step; a game won by wolves with a wolf-side 混血兒 (its win and rewards) and one won by good; M10 review contents; the public event log has no pick. |
| Frontend unit | Turn UI (own seat disabled, no skip, confirm card), setup card and exclusion, villager count, role sheet section, result card from server fields, role-pick option, i18n texts, review rendering. |
| Real-backend E2E `mixed-blood-flow.spec.ts` | From the 混血兒's browser: night 1 pick (own seat disabled, no skip) → role sheet shows the 榜樣 → game ends → 「你的結果」 matches the server → review shows the pick. Another player's browser never shows the pick. Runs with 0-byte audio; the night does not stall. |
| Gates | Backend + frontend unit suites, lint, e2e-waits lint, `vue-tsc -b`, mock-UI E2E, CI green. Prototype check at desktop and phone width before reporting done. |

## Left to the builder

- Column and DTO field names, as long as the contract above holds.
- Where the confirm card reads its data (night private state or the game state).
- English text.
- How the stats query gets the 榜樣's camp.

## Open questions (owner)

None. All settled on 2026-11-29.
