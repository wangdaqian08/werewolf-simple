-- The client's id for one card buy: a retry after a lost answer sends the same id and is not charged again.
ALTER TABLE perk_activations ADD COLUMN IF NOT EXISTS request_id VARCHAR(64);
-- One buy per id and player. NULL (an old client) never collides.
CREATE UNIQUE INDEX IF NOT EXISTS ux_perk_buy_request ON perk_activations (user_id, request_id);
