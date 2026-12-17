-- 投票记录 (VOTE_INSIGHT): bought during a game, many buyers per room, one per player per game.
INSERT INTO perks (perk_code, name, description, price_credits)
SELECT 'VOTE_INSIGHT', '投票记录', '本局内查看每位玩家在已公布投票中投了谁、最常和谁同票，以及谁最针对你。游戏被取消时自动退还积分。', 150
WHERE NOT EXISTS (SELECT 1 FROM perks WHERE perk_code = 'VOTE_INSIGHT');

DROP INDEX IF EXISTS ux_one_active_perk_per_room;
CREATE UNIQUE INDEX ux_one_active_perk_per_room ON perk_activations (room_id, perk_code)
    WHERE status = 'ACTIVE' AND perk_code NOT LIKE 'ROLE_PICK_%' AND perk_code <> 'VOTE_INSIGHT';
-- The guard against a double charge on a double tap (VoteInsightService.unlock).
CREATE UNIQUE INDEX IF NOT EXISTS ux_one_vote_insight_per_player ON perk_activations (game_id, user_id)
    WHERE status = 'ACTIVE' AND perk_code = 'VOTE_INSIGHT';
