package com.werewolf.game.role

import com.werewolf.model.GamePlayer
import com.werewolf.model.LearnedSkill
import com.werewolf.model.NightPhase
import com.werewolf.model.NightSubPhase
import com.werewolf.model.PlayerRole

enum class MechNightSkill { LEARN, CHECK_ROLE, CHECK_ALIGNMENT, POISON, PROTECT, NONE }

/** Role predicates that depend on a player's state (a mechanical wolf's learned role), not just its role. */
object RoleRules {
    fun shootsOnDeath(p: GamePlayer): Boolean = p.role.shootsOnDeath || p.learnedRole?.shootsOnDeath == true

    /**
     * The side this player's personal result (rewards, tasks, stats) follows. The 混血兒 follows its
     * mentor's role, fixed on night 1 (it does not change if the mentor dies); with no mentor it is good (D7).
     * The win check, seer, gravekeeper and knight keep using [PlayerRole.isWolf].
     */
    fun onWolfSide(player: GamePlayer, players: List<GamePlayer>): Boolean =
        if (player.role == PlayerRole.MIXED_BLOOD) {
            player.mentorUserId?.let { id -> players.find { it.userId == id }?.role?.isWolf } ?: false
        } else player.role.isWolf

    /** What the medium sees: the mechanical wolf shows its learned role once it has one. */
    fun mediumSees(p: GamePlayer): PlayerRole = p.learnedRole ?: p.role

    /**
     * The wolves that make tonight's kill: the pack, or the lone wolf (mechanical wolf or gargoyle)
     * once it is the only wolf left. The two lone wolves never share a board.
     */
    fun wolfKillers(alive: List<GamePlayer>): List<GamePlayer> =
        alive.filter { it.role.isPackWolf }.ifEmpty { alive.filter { it.role.isWolf } }

    /**
     * The killers who act in the WEREWOLF turn: the living pack only. A lone wolf (mechanical wolf
     * or gargoyle) is not called by "狼人请睁眼" and kills in its own turn instead ([isLoneKiller]).
     */
    fun wolfTurnKillers(alive: List<GamePlayer>): List<GamePlayer> =
        wolfKillers(alive).filter { it.role.isPackWolf }

    /**
     * The living players a night turn of [role] waits for, who must be exactly the ones its
     * open-eyes audio wakes: the living pack for the WEREWOLF turn (「狼人请睁眼」), otherwise
     * the living holders of [role]. No one: the turn runs out like a dead role's.
     */
    fun nightTurnActors(role: PlayerRole, alive: List<GamePlayer>): List<GamePlayer> =
        if (role == PlayerRole.WEREWOLF) wolfTurnKillers(alive) else alive.filter { it.role == role }

    /**
     * The sub-phase of its own turn in which each lone wolf, once the last wolf, kills: the mechanical
     * wolf before its skill (MECH_WOLF_PICK), the gargoyle after its check (GARGOYLE_RESULT, 先验后刀).
     */
    val LONE_KILL_SUB_PHASES: Map<PlayerRole, NightSubPhase> = mapOf(
        PlayerRole.MECHANICAL_WOLF to NightSubPhase.MECH_WOLF_PICK,
        PlayerRole.GARGOYLE to NightSubPhase.GARGOYLE_RESULT,
    )

    /**
     * True when [player] is a lone wolf (mechanical wolf or gargoyle) and no pack wolf is alive:
     * it must kill in its own turn, at [LONE_KILL_SUB_PHASES], before that turn can end.
     */
    fun isLoneKiller(player: GamePlayer, alive: List<GamePlayer>): Boolean =
        player.role in LONE_KILL_SUB_PHASES && wolfKillers(alive).any { it.userId == player.userId }

    /** The player who 殉情 when [outUserId] goes out now: today's night charm, if [outUserId] is the
     *  Wolf Beauty and the charmed player is still alive. Callers never pass a duel or a declare-out. */
    fun charmVictim(outUserId: String, players: List<GamePlayer>, todaysNight: NightPhase?): String? =
        charmed(outUserId, players, todaysNight) { it.alive }

    /**
     * The night path: the 殉情 victim when the 狼美人 is among [nightKills], the deaths of [night].
     * "Still alive" means alive when that night began, because the dawn list is recomputed after its
     * kills are applied (the day view, the reveal advancer, the review).
     */
    fun charmVictimAtNight(night: NightPhase, players: List<GamePlayer>, nightKills: Collection<String>): String? {
        val beauty = players.find { it.role == PlayerRole.WOLF_BEAUTY && it.userId in nightKills } ?: return null
        return charmed(beauty.userId, players, night) { it.alive || (it.diedDay ?: 0) >= night.dayNumber }
    }

    private fun charmed(outUserId: String, players: List<GamePlayer>, night: NightPhase?, alive: (GamePlayer) -> Boolean): String? {
        if (players.find { it.userId == outUserId }?.role != PlayerRole.WOLF_BEAUTY) return null
        val charmedId = night?.wolfBeautyCharmUserId ?: return null
        return charmedId.takeIf { players.find { p -> p.userId == charmedId }?.let(alive) == true }
    }

    /** LEARN until learned, else the skill usable tonight or NONE (SHOOT is never a night action). */
    fun mechNightSkill(mech: GamePlayer, tonight: Int, allNights: List<NightPhase>): MechNightSkill {
        val learned = mech.learnedRole ?: return MechNightSkill.LEARN
        // A skill is usable from the night after learning.
        val learnNight = allNights.firstOrNull { it.mechLearnTargetUserId != null }?.dayNumber
            ?: error("mechanical wolf ${mech.userId} has learnedRole but no learn night")
        if (tonight <= learnNight) return MechNightSkill.NONE
        return when (learned.learnedSkill) {
            LearnedSkill.CHECK_ROLE -> MechNightSkill.CHECK_ROLE
            LearnedSkill.CHECK_ALIGNMENT -> MechNightSkill.CHECK_ALIGNMENT
            LearnedSkill.POISON ->
                if (allNights.any { it.mechPoisonTargetUserId != null }) MechNightSkill.NONE else MechNightSkill.POISON
            LearnedSkill.PROTECT ->
                if (allNights.any { it.mechGuardTargetUserId != null }) MechNightSkill.NONE else MechNightSkill.PROTECT
            LearnedSkill.SHOOT, LearnedSkill.NONE -> MechNightSkill.NONE
        }
    }
}
