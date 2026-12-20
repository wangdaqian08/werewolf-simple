-- 投票倾向 (VOTE_INSIGHT) is renamed 本局VIP: one purchase per player and game makes the buyer a VIP of
-- that game, with two things: the 对局倾向 (the vote view, unchanged) and the VIP speech lengths
-- (werewolf.host-timer.vip-presets-seconds). Code, price, purchases and refunds are unchanged.
-- It is also sold in the room as a kept card (PerkService.KEPT_PERK_CODES); the text fits both.
UPDATE perks
SET name = '本局VIP',
    description = '这一局成为VIP：对局倾向 ＋ 超长发言时长。'
WHERE perk_code = 'VOTE_INSIGHT';
