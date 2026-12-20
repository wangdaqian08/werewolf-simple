-- 投票倾向 (VOTE_INSIGHT) is renamed 本局VIP: one purchase per player and game makes the buyer a VIP of
-- that game, with two things: the 对局倾向 (the vote view, unchanged) and the VIP speech lengths
-- (werewolf.host-timer.vip-presets-seconds). Code, price, purchases and refunds are unchanged.
UPDATE perks
SET name = '本局VIP',
    description = '本局成为VIP：查看对局倾向（每位玩家在已公布投票中投了谁、最常和谁同票，以及谁最针对你），发言时可选超长发言时长。游戏被取消时自动退还积分。'
WHERE perk_code = 'VOTE_INSIGHT';
