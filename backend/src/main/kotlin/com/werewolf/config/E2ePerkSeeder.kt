package com.werewolf.config

import com.werewolf.model.Perk
import com.werewolf.repository.PerkRepository
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * The e2e profile runs on H2 with Flyway disabled, so the perk catalog that
 * V19 (NIGHT1_IMMUNITY), V48 (首夜免刀 / 首夜免毒), V49 (首夜免查) and V31 (role-pick cards, priced by V36) seed in real
 * databases is empty. Mirror those rows here, at production prices, so
 * real-backend specs can buy perks.
 */
@Component
@Profile("e2e & !prod")
class E2ePerkSeeder(private val perks: PerkRepository) : ApplicationRunner {

    override fun run(args: ApplicationArguments) {
        CATALOG.filterNot { perks.existsById(it.perkCode) }.forEach { perks.save(it) }
    }

    companion object {
        val CATALOG = listOf(
            Perk("NIGHT1_IMMUNITY", "首夜免死", "第一夜狼人的刀和女巫的毒都杀不死你（与被救无法区分）。若道具未生效（首夜没被刀或毒、被其他方式救下、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。", 50),
            Perk("NIGHT1_KNIFE_IMMUNITY", "首夜免刀", "第一夜狼人的刀杀不死你（与被救无法区分）。若道具未生效（首夜没被刀、被其他方式救下、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。", 30),
            Perk("NIGHT1_POISON_IMMUNITY", "首夜免毒", "第一夜女巫的毒杀不死你。若道具未生效（首夜没被毒、仍然死亡，或你被分配为狼人），游戏结束后自动退还积分。", 20),
            Perk("NIGHT1_CHECK_IMMUNITY", "首夜免查", "第一夜预言家查验你时，只会看到\"无法查验\"。拿到狼人也有效。通灵师、石像鬼的查验和机械狼的学习不受影响。若本局没有其他玩家拿到预言家，游戏结束后自动退还积分。", 20),
            Perk("VOTE_INSIGHT", "投票倾向", "本局内查看每位玩家在已公布投票中投了谁、最常和谁同票，以及谁最针对你。游戏被取消时自动退还积分。", 150),
            Perk("ROLE_PICK_WOLF", "点将卡·狼人", "发牌时优先进入狼人阵营；想当狼的人多于名额时随机抽签。未如愿或游戏取消，积分在游戏结束时退回。", 30),
            Perk("ROLE_PICK_GOD", "点将卡·神", "发牌时优先成为神职；想当神的人多于名额时随机抽签。未如愿或游戏取消，积分在游戏结束时退回。", 25),
            Perk("ROLE_PICK_MIXED_BLOOD", "点将卡·混血兒", "发牌时优先成为混血兒；想当混血兒的人多于名额时随机抽签。未如愿或游戏取消，积分在游戏结束时退回。", 30),
            Perk("ROLE_PICK_VILLAGER", "点将卡·村民", "发牌时优先成为村民；想当村民的人多于名额时随机抽签。未如愿或游戏取消，积分在游戏结束时退回。", 10),
        )
    }
}
