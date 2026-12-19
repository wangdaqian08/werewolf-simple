-- A tied sheriff election gets a second round (as the exile vote's PK): the candidates of
-- the re-vote, in seat order, comma-separated userIds. NULL in round 1.
ALTER TABLE sheriff_elections ADD COLUMN pk_candidate_user_ids TEXT;
