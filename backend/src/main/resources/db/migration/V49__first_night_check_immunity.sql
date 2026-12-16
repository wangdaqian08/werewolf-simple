-- 首夜免查: night-1 seer check on the holder shows "cannot check". 20 credits, one per room (existing index).
INSERT INTO perks (perk_code, name, description, price_credits)
SELECT 'NIGHT1_CHECK_IMMUNITY', '首夜免查',
       '第一夜预言家查验你时，只会看到"无法查验"。拿到狼人也有效。通灵师、石像鬼的查验和机械狼的学习不受影响。若本局没有其他玩家拿到预言家，游戏结束后自动退还积分。', 20
WHERE NOT EXISTS (SELECT 1 FROM perks WHERE perk_code = 'NIGHT1_CHECK_IMMUNITY');
