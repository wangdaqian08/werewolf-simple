package com.werewolf.game.phase

import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.role.RoleRules
import com.werewolf.model.DaySubPhase
import com.werewolf.model.Game
import com.werewolf.model.GamePlayer
import com.werewolf.model.NightPhase
import com.werewolf.model.PlayerRole
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.Night1Immunity
import com.werewolf.service.PerkService
import org.springframework.stereotype.Component

/**
 * Decides the next [DaySubPhase] during the day-reveal flow after any death
 * event (the host's REVEAL_NIGHT_RESULT, a badge handover, or a shot), and who
 * gets the private night-death shot. Centralises the rules so [GamePhasePipeline]
 * and [com.werewolf.game.voting.VotingPipeline] agree.
 *
 * A pending shot never shows in the sub-phase: it lives in
 * [Game.pendingShooterUserId], seen only by the shooter. The public flow is:
 *   1. An unhandled dead sheriff hands over the badge → BADGE_HANDOVER.
 *   2. Otherwise the day simply shows its result → RESULT_REVEALED.
 *
 * Always reads FRESH from the DB: a caller's in-memory GameContext is stale
 * once applyNightKills / badge handover have flipped alive flags.
 */
@Component
class DayRevealAdvancer(
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    private val nightPhaseRepository: NightPhaseRepository,
    private val perkService: PerkService,
) {
    /** The next day sub-phase given the current persisted state of [gameId]. */
    fun nextSubPhase(gameId: Int): DaySubPhase {
        val game = gameRepository.findById(gameId).orElse(null) ?: return DaySubPhase.RESULT_REVEALED
        val players = gamePlayerRepository.findByGameId(gameId)

        // After a handover the sheriff points at an alive heir (or null), so this clears.
        val sheriff = game.sheriffUserId
        if (sheriff != null && players.find { it.userId == sheriff }?.alive == false) {
            return DaySubPhase.BADGE_HANDOVER
        }
        return DaySubPhase.RESULT_REVEALED
    }

    /** The wolf-killed shooter who gets a private shot at this morning's reveal, or null. */
    fun nightShooterUserId(gameId: Int): String? {
        val game = gameRepository.findById(gameId).orElse(null) ?: return null
        val players = gamePlayerRepository.findByGameId(gameId)
        val nightPhase = nightPhaseRepository.findByGameIdAndDayNumber(gameId, game.dayNumber).orElse(null)
        return nightShooterId(game, nightPhase, players, perkService.night1Immunity(gameId))
    }

    /**
     * Pure predicate: the wolf-target userId when that player
     * [PlayerRole.shootsOnDeath], actually died to the wolves this night
     * ([NightOrchestrator.wolfKillLands], so 同守同救 counts), was NOT also
     * poisoned by the witch or the mechanical wolf (poison disables the gun; a night-1
     * witch poison blocked by 免毒 never happened, so it does not), was
     * not shielded by the mechanical wolf's guard, and did not 自爆 or get taken by the
     * White Wolf King during the sheriff campaign. Otherwise null.
     */
    fun nightShooterId(game: Game, nightPhase: NightPhase?, players: List<GamePlayer>, immunity: Night1Immunity = Night1Immunity()): String? {
        val wolfTarget = nightPhase?.wolfTargetUserId ?: return null
        if (!NightOrchestrator.wolfKillLands(nightPhase)) return null
        if (wolfTarget == nightPhase.mechGuardTargetUserId) return null // shielded: the kill never lands
        val witchPoisonBlocked = nightPhase.dayNumber == 1 && wolfTarget in immunity.poison // 免毒: that poison had no effect
        if (wolfTarget == nightPhase.mechPoisonTargetUserId) return null // poisoned → cannot shoot
        if (wolfTarget == nightPhase.witchPoisonTargetUserId && !witchPoisonBlocked) return null
        // 殉情 → cannot shoot (W6). Night 1 has no charm, so the perk-free kill set is enough here.
        if (wolfTarget == RoleRules.charmVictimAtNight(nightPhase, players, NightOrchestrator.computeKills(nightPhase, Night1Immunity(), players))) return null
        // Self-destructed or taken (the night victim is still alive in the sheriff campaign) → no shot.
        if (wolfTarget == game.selfDestructUserId || wolfTarget == game.selfDestructTakenUserId) return null
        val player = players.find { it.userId == wolfTarget } ?: return null
        if (player.alive) return null // survived (e.g. night-1 immunity perk)
        if (player.removedByHost) return null // left the game: declared out during the sheriff campaign
        return if (RoleRules.shootsOnDeath(player)) wolfTarget else null
    }
}
