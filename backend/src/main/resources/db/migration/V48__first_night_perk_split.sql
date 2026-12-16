-- First-night perk split: 免死 (knife + poison) 50, new 免刀 (knife) 30 and 免毒 (poison) 20.
UPDATE perks
SET price_credits = 50,
    description   = '第一夜狼人的刀和女巫的毒都杀不死你（与被救无法区分）。若道具未生效（首夜没被刀或毒、被其他方式救下、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。'
WHERE perk_code = 'NIGHT1_IMMUNITY';

INSERT INTO perks (perk_code, name, description, price_credits)
SELECT 'NIGHT1_KNIFE_IMMUNITY', '首夜免刀',
       '第一夜狼人的刀杀不死你（与被救无法区分）。若道具未生效（首夜没被刀、被其他方式救下、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。', 30
WHERE NOT EXISTS (SELECT 1 FROM perks WHERE perk_code = 'NIGHT1_KNIFE_IMMUNITY');

INSERT INTO perks (perk_code, name, description, price_credits)
SELECT 'NIGHT1_POISON_IMMUNITY', '首夜免毒',
       '第一夜女巫的毒杀不死你。若道具未生效（首夜没被毒、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。', 20
WHERE NOT EXISTS (SELECT 1 FROM perks WHERE perk_code = 'NIGHT1_POISON_IMMUNITY');
