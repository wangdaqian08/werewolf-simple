-- Mixed blood (混血兒): a villager-side role that picks a mentor on night 1 and joins the mentor's camp.

-- 1. Room toggle. It is a villager-side seat (counts as 民 for 屠边).
ALTER TABLE rooms ADD COLUMN has_mixed_blood BOOLEAN NOT NULL DEFAULT FALSE;

-- 2. Per-player: the mentor picked, and the camp joined (TRUE = wolf side). Both NULL until the pick.
ALTER TABLE game_players ADD COLUMN mentor_user_id VARCHAR(128);
ALTER TABLE game_players ADD COLUMN wolf_side BOOLEAN;

-- 3. Re-create the role CHECKs listing the COMPLETE current role set (V38 pattern).
ALTER TABLE game_players DROP CONSTRAINT game_players_role_check;
ALTER TABLE game_players
    ADD CONSTRAINT game_players_role_check
        CHECK (role IN ('WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER', 'GUARD', 'IDIOT', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'MECHANICAL_WOLF', 'MEDIUM', 'KNIGHT', 'GRAVEKEEPER', 'GARGOYLE', 'WOLF_BEAUTY', 'MIXED_BLOOD'));

ALTER TABLE elimination_history DROP CONSTRAINT elimination_history_eliminated_role_check;
ALTER TABLE elimination_history DROP CONSTRAINT elimination_history_hunter_shot_role_check;
ALTER TABLE elimination_history
    ADD CONSTRAINT elimination_history_eliminated_role_check
        CHECK (eliminated_role IN ('WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER', 'GUARD', 'IDIOT', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'MECHANICAL_WOLF', 'MEDIUM', 'KNIGHT', 'GRAVEKEEPER', 'GARGOYLE', 'WOLF_BEAUTY', 'MIXED_BLOOD'));
ALTER TABLE elimination_history
    ADD CONSTRAINT elimination_history_hunter_shot_role_check
        CHECK (hunter_shot_role IN ('WEREWOLF', 'VILLAGER', 'SEER', 'WITCH', 'HUNTER', 'GUARD', 'IDIOT', 'WHITE_WOLF_KING', 'BLACK_WOLF_KING', 'MECHANICAL_WOLF', 'MEDIUM', 'KNIGHT', 'GRAVEKEEPER', 'GARGOYLE', 'WOLF_BEAUTY', 'MIXED_BLOOD'));

-- 4. Night sub-phase CHECK with MIXED_BLOOD_PICK.
ALTER TABLE night_phases DROP CONSTRAINT night_phases_sub_phase_check;
ALTER TABLE night_phases
    ADD CONSTRAINT night_phases_sub_phase_check
        CHECK (sub_phase IN ('WAITING', 'MIXED_BLOOD_PICK', 'GARGOYLE_PICK', 'GARGOYLE_RESULT', 'WEREWOLF_PICK', 'WOLF_BEAUTY_PICK', 'MECH_WOLF_PICK', 'MECH_WOLF_RESULT', 'SEER_PICK', 'SEER_RESULT', 'MEDIUM_PICK', 'MEDIUM_RESULT', 'GRAVEKEEPER_RESULT', 'WITCH_ACT', 'GUARD_PICK', 'COMPLETE'));

-- 5. 点将卡 for the mixed blood. 'MIXED_BLOOD' is 11 chars: widen role_pick (V31 made it VARCHAR(10)).
ALTER TABLE room_players ALTER COLUMN role_pick TYPE VARCHAR(20);
ALTER TABLE room_players DROP CONSTRAINT room_players_role_pick_check;
ALTER TABLE room_players
    ADD CONSTRAINT room_players_role_pick_check
        CHECK (role_pick IN ('NONE', 'WOLF', 'GOD', 'VILLAGER', 'MIXED_BLOOD'));
INSERT INTO perks (perk_code, name, description, price_credits) VALUES
 ('ROLE_PICK_MIXED_BLOOD', '点将卡·混血兒', '发牌时优先成为混血兒；想当混血兒的人多于名额时随机抽签。未如愿或游戏取消，积分在游戏结束时退回。', 30);
