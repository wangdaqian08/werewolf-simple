-- Audit #13 follow-up: Perk.maxPerGame and Perk.params left the entity in PR #233.
-- No code reads these columns: max_per_game was always the default 1, params always NULL.
ALTER TABLE perks DROP COLUMN IF EXISTS max_per_game;
ALTER TABLE perks DROP COLUMN IF EXISTS params;
