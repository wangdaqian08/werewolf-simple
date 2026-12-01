package com.werewolf.unit.service

import com.werewolf.config.RewardProperties
import com.werewolf.model.CreditTxType
import com.werewolf.model.Game
import com.werewolf.model.GamePlayer
import com.werewolf.model.PlayerRole
import com.werewolf.model.WinnerSide
import com.werewolf.model.Vote
import com.werewolf.model.VoteContext
import com.werewolf.repository.GameEventRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.GameSettlementRepository
import com.werewolf.repository.SheriffElectionRepository
import com.werewolf.repository.VoteRepository
import com.werewolf.service.PerkSettlementService
import com.werewolf.service.RewardSettlementService
import com.werewolf.service.StompPublisher
import com.werewolf.service.WalletService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.assertj.core.api.Assertions.assertThat
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RewardSettlementServiceTest {

    @Mock lateinit var gameSettlementRepository: GameSettlementRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var walletService: WalletService
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var perkSettlementService: PerkSettlementService
    @Mock lateinit var voteRepository: VoteRepository
    @Mock lateinit var sheriffElectionRepository: SheriffElectionRepository
    @Mock lateinit var gameEventRepository: GameEventRepository

    private lateinit var service: RewardSettlementService

    private val gameId = 7
    private val rewards = RewardProperties(
        winBonus = 20, participation = 5, wolfPerDaySurvived = 4, sheriffBonus = 5, wolfVoteBonus = 3,
    )

    @BeforeEach
    fun setUp() {
        service = RewardSettlementService(
            gameSettlementRepository, gamePlayerRepository, gameRepository,
            walletService, stompPublisher, rewards, perkSettlementService,
            voteRepository, sheriffElectionRepository, gameEventRepository,
            mock(), mock(),
        )
        whenever(gameSettlementRepository.tryInsert(gameId)).thenReturn(1)
        whenever(walletService.credit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenReturn(100)
    }

    private fun game(dayNumber: Int = 3) = Game(roomId = 1, hostUserId = "host:001").also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.dayNumber = dayNumber
    }

    private fun player(userId: String, role: PlayerRole, diedDay: Int? = null) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = 0, role = role).also { it.diedDay = diedDay }

    private fun stub(
        players: List<GamePlayer>,
        finalDay: Int = 3,
        votes: List<Vote> = emptyList(),
        electedSheriff: String? = null,
    ) {
        whenever(gameRepository.findById(gameId)).thenReturn(Optional.of(game(finalDay)))
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(players)
        whenever(voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.ELIMINATION)).thenReturn(votes)
        whenever(sheriffElectionRepository.findByGameId(gameId)).thenReturn(
            Optional.ofNullable(electedSheriff?.let {
                com.werewolf.model.SheriffElection(gameId = gameId).also { e -> e.electedSheriffUserId = it }
            }),
        )
        whenever(gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)).thenReturn(emptyList())
    }

    private fun exileVote(day: Int, voter: String, target: String?) = Vote(
        gameId = gameId,
        voteContext = VoteContext.ELIMINATION,
        dayNumber = day,
        voterUserId = voter,
        targetUserId = target,
    )

    @Test
    fun `the badge and a correct wolf vote are banked on top of the base`() {
        stub(
            listOf(player("v1", PlayerRole.VILLAGER), player("w1", PlayerRole.WEREWOLF, diedDay = 2)),
            votes = listOf(exileVote(1, "v1", "w1"), exileVote(2, "v1", null)),
            electedSheriff = "v1",
        )

        service.settle(gameId, WinnerSide.VILLAGER)

        // 20 win + 5 badge + 3 for the day-1 vote that found a wolf; the abstain pays nothing.
        verify(walletService).credit(eq("v1"), eq(28), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
        verify(walletService).credit(eq("w1"), eq(8), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `villager win - villagers get winBonus, dead wolf gets per-day-survived`() {
        stub(
            listOf(
                player("v1", PlayerRole.VILLAGER),
                player("v2", PlayerRole.SEER, diedDay = 2),
                player("w1", PlayerRole.WEREWOLF, diedDay = 2),
            ),
        )
        service.settle(gameId, WinnerSide.VILLAGER)

        verify(walletService).credit(eq("v1"), eq(20), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
        // dead villager-side player still won — full win bonus
        verify(walletService).credit(eq("v2"), eq(20), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
        // losing wolf died day 2 → 4 × 2 = 8
        verify(walletService).credit(eq("w1"), eq(8), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `wolf win - wolves get winBonus, losing villagers get participation`() {
        stub(
            listOf(
                player("w1", PlayerRole.WEREWOLF),
                player("v1", PlayerRole.VILLAGER, diedDay = 1),
                player("v2", PlayerRole.WITCH),
            ),
        )
        service.settle(gameId, WinnerSide.WEREWOLF)

        verify(walletService).credit(eq("w1"), eq(20), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
        verify(walletService).credit(eq("v1"), eq(5), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
        verify(walletService).credit(eq("v2"), eq(5), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `wolf win - WHITE_WOLF_KING is paid as a winning wolf`() {
        stub(listOf(player("k1", PlayerRole.WHITE_WOLF_KING), player("v1", PlayerRole.VILLAGER)))
        service.settle(gameId, WinnerSide.WEREWOLF)

        verify(walletService).credit(eq("k1"), eq(20), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `losing wolf that survived to the end is scaled by the final day`() {
        stub(listOf(player("w1", PlayerRole.WEREWOLF)), finalDay = 4)
        service.settle(gameId, WinnerSide.VILLAGER)
        // alive wolf on a day-4 villager win → 4 × 4 = 16
        verify(walletService).credit(eq("w1"), eq(16), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `losing wolf on a day-1 finish still earns one day's worth (coerceAtLeast 1)`() {
        // diedDay null + finalDay 1 → 4 × 1 = 4, never 0.
        stub(listOf(player("w1", PlayerRole.WEREWOLF)), finalDay = 1)
        service.settle(gameId, WinnerSide.VILLAGER)
        verify(walletService).credit(eq("w1"), eq(4), eq(CreditTxType.GAME_REWARD), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `second settle is a no-op (insert-first guard)`() {
        whenever(gameSettlementRepository.tryInsert(gameId)).thenReturn(0)
        service.settle(gameId, WinnerSide.VILLAGER)
        verify(walletService, never()).credit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `cancelled game (winner null) is never settled for rewards but perks are still settled`() {
        service.settle(gameId, null)
        verify(gameSettlementRepository, never()).tryInsert(any())
        verify(walletService, never()).credit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        // Perk settlement is the choke point — it runs even on cancellations.
        verify(perkSettlementService).settleForGame(gameId, cancelled = true)
    }

    @Test
    fun `normal settle also settles perks with cancelled = false`() {
        stub(listOf(player("v1", PlayerRole.VILLAGER)))
        service.settle(gameId, WinnerSide.VILLAGER)
        verify(perkSettlementService).settleForGame(gameId, cancelled = false)
    }

    @Test
    fun `settle writes wolfSide only on the mixed blood row`() {
        fun settledWolfSide(mentor: PlayerRole?): Map<String, Boolean?> {
            val wolf = player("w1", PlayerRole.WEREWOLF)
            val mb = player("mb", PlayerRole.MIXED_BLOOD).also { m -> m.mentorUserId = mentor?.let { if (it.isWolf) "w1" else "v1" } }
            val v = player("v1", PlayerRole.VILLAGER)
            stub(listOf(wolf, mb, v))
            service.settle(gameId, WinnerSide.VILLAGER)
            return listOf(wolf, mb, v).associate { it.userId to it.wolfSide }
        }
        assertThat(settledWolfSide(PlayerRole.WEREWOLF)).containsEntry("mb", true).containsEntry("w1", null).containsEntry("v1", null)
        assertThat(settledWolfSide(PlayerRole.VILLAGER)).containsEntry("mb", false)
        assertThat(settledWolfSide(null)).containsEntry("mb", false)
    }
}
