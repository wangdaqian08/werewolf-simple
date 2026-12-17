-- Speech order + per-speaker countdown.
-- 1. A paused countdown keeps what is left.
-- 2. Day-discussion / PK speeches keep their order and the current index on the game.
-- 3. New voting sub-phase PK_SPEECH (the tied players speak before the re-vote).
ALTER TABLE games ADD COLUMN IF NOT EXISTS timer_paused_remaining_ms BIGINT;
ALTER TABLE games ADD COLUMN IF NOT EXISTS speech_order VARCHAR(2048);
ALTER TABLE games ADD COLUMN IF NOT EXISTS speech_idx INTEGER;

-- Re-create the sub-phase CHECK listing the complete current set (V8/V27 pattern).
ALTER TABLE games DROP CONSTRAINT IF EXISTS games_sub_phase_check;
ALTER TABLE games
    ADD CONSTRAINT games_sub_phase_check
    CHECK (sub_phase IN ('RESULT_HIDDEN', 'RESULT_REVEALED',
                         'VOTING', 'PK_SPEECH', 'RE_VOTING', 'VOTE_RESULT', 'BADGE_HANDOVER'));
