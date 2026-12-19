-- Perk cards are kept (owner 2026-12-19): a bought card is OWNED with no room, chosen for a room before
-- the game (ACTIVE), and at game end used up (CONSUMED) or given back (RETURNED + a new OWNED row).
-- Several players may choose the same card; the game start draws one. Role picks and 投票倾向 unchanged.

ALTER TABLE perk_activations ALTER COLUMN room_id DROP NOT NULL;
-- When the card was chosen for its room: the stale-room sweep goes by this, not by the buy time.
ALTER TABLE perk_activations ADD COLUMN IF NOT EXISTS chosen_at TIMESTAMP;

ALTER TABLE perk_activations DROP CONSTRAINT IF EXISTS perk_activations_status_check;
ALTER TABLE perk_activations ADD CONSTRAINT perk_activations_status_check
    CHECK (status IN ('ACTIVE', 'CONSUMED', 'VOID', 'REFUNDED', 'OWNED', 'RETURNED'));

-- The draw replaces first come, first served.
DROP INDEX IF EXISTS ux_one_active_perk_per_room;

-- Cards chosen in a room that has not started go back to their owners.
UPDATE perk_activations
SET status = 'OWNED', room_id = NULL
WHERE status = 'ACTIVE' AND game_id IS NULL
  AND perk_code IN ('NIGHT1_IMMUNITY', 'NIGHT1_KNIFE_IMMUNITY', 'NIGHT1_POISON_IMMUNITY', 'NIGHT1_CHECK_IMMUNITY');

UPDATE perks SET description = '第一夜狼人的刀和女巫的毒都杀不死你（与被救无法区分）。没用上的道具留到下一局。'
WHERE perk_code = 'NIGHT1_IMMUNITY';
UPDATE perks SET description = '第一夜狼人的刀杀不死你（与被救无法区分）。没用上的道具留到下一局。'
WHERE perk_code = 'NIGHT1_KNIFE_IMMUNITY';
UPDATE perks SET description = '第一夜女巫的毒杀不死你。没用上的道具留到下一局。'
WHERE perk_code = 'NIGHT1_POISON_IMMUNITY';
UPDATE perks SET description = '第一夜预言家查验你时，只会看到"无法查验"。拿到狼人也有效。通灵师、石像鬼的查验和机械狼的学习不受影响。没用上的道具留到下一局。'
WHERE perk_code = 'NIGHT1_CHECK_IMMUNITY';
