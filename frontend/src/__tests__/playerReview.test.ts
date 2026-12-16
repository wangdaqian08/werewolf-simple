/**
 * PlayerReview.vue — the viewer's own replay (玩家視角復盤): their night turn, a dawn
 * that names the dead without the cause, and a stop line where their game ended.
 */
import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import PlayerReview from '@/components/PlayerReview.vue'
import type { KnownCamp, PlayerReview as PlayerReviewData, PlayerRole, PlayerSeat } from '@/types'

const seat = (
  seatIndex: number,
  nickname: string,
  role: PlayerRole | null = null,
  camp: KnownCamp | null = null,
): PlayerSeat => ({ userId: `u${seatIndex}`, nickname, seatIndex, role, camp })

/** Seat 4 is the seer; they checked seat 1 and found a wolf, and seat 2 died that night. */
function review(over: Partial<PlayerReviewData> = {}): PlayerReviewData {
  return {
    winner: 'WEREWOLF',
    me: seat(4, 'Dana', 'SEER'),
    seats: [seat(1, 'Alice', null, 'WOLF'), seat(2, 'Bob'), seat(4, 'Dana', 'SEER')],
    rounds: [
      {
        day: 1,
        night: {
          action: { type: 'SEER', target: seat(1, 'Alice', null, 'WOLF'), isWerewolf: true },
          dawn: { deaths: [seat(2, 'Bob')], saved: null },
        },
        events: [],
      },
    ],
    diedOnDay: null,
    reward: null,
    ...over,
  }
}

describe('PlayerReview', () => {
  it('names my own role and shows my own night turn', () => {
    const text = mount(PlayerReview, { props: { review: review() } }).text()
    expect(text).toContain('我的身份：4號 預言家')
    expect(text).toContain('🔮 我查驗 1號 Alice → 狼人')
  })

  it('a seer check blocked by 首夜免查 says so', () => {
    const r = review()
    r.rounds[0]!.night!.action = {
      type: 'SEER',
      target: seat(1, 'Alice', null, 'WOLF'),
      isWerewolf: null,
    }
    const text = mount(PlayerReview, { props: { review: r } }).text()
    expect(text).toContain('（你的查驗被首夜道具擋下）')
    expect(text).not.toContain('→ 好人')
  })

  it('player review shows MechWolf and Medium night actions', () => {
    const asMech = (action: NonNullable<PlayerReviewData['rounds'][number]['night']>['action']) => {
      const r = review({ me: seat(10, 'Mia', 'MECHANICAL_WOLF') })
      r.rounds[0]!.night!.action = action
      return mount(PlayerReview, { props: { review: r } }).text()
    }
    const medium = review({ me: seat(11, 'Meg', 'MEDIUM') })
    medium.rounds[0]!.night!.action = {
      type: 'MEDIUM',
      target: seat(2, 'Bob', 'VILLAGER'),
      role: 'VILLAGER',
    }
    expect(mount(PlayerReview, { props: { review: medium } }).text()).toContain(
      '👻 我驗 2號 Bob〔村民〕',
    )
    medium.rounds[0]!.night!.action = { type: 'MEDIUM', target: null, role: null }
    expect(mount(PlayerReview, { props: { review: medium } }).text()).toContain('👻 我未查驗')

    const base = {
      learned: null,
      learnedRole: null,
      check: null,
      checkRole: null,
      poison: null,
      protect: null,
      kill: null,
    }
    expect(
      asMech({
        type: 'MECHANICAL_WOLF',
        ...base,
        learned: seat(4, 'Dana', 'SEER'),
        learnedRole: 'SEER',
      }),
    ).toContain('⚙ 我學 4號 Dana〔預言家〕')
    // role check: the role is told
    expect(
      asMech({
        type: 'MECHANICAL_WOLF',
        ...base,
        check: seat(2, 'Bob', 'HUNTER'),
        checkRole: 'HUNTER',
      }),
    ).toContain('⚙ 我驗 2號 Bob〔獵人〕')
    expect(
      asMech({
        type: 'MECHANICAL_WOLF',
        ...base,
        poison: seat(2, 'Bob'),
        protect: seat(4, 'Dana'),
        kill: seat(1, 'Alice', null, 'WOLF'),
      }),
    ).toContain('⚙ 我毒 2號 Bob，守 4號 Dana，刀 1號 Alice〔狼人〕')
  })

  it('player review shows the gargoyle night action: the seat it checked and the exact role', () => {
    const r = review({ me: seat(13, 'Gar', 'GARGOYLE') })
    const text = (action: NonNullable<PlayerReviewData['rounds'][number]['night']>['action']) => {
      r.rounds[0]!.night!.action = action
      return mount(PlayerReview, { props: { review: r } }).text()
    }
    expect(
      text({ type: 'GARGOYLE', target: seat(2, 'Bob', 'SEER'), role: 'SEER', kill: null }),
    ).toContain('🗿 我驗 2號 Bob〔預言家〕')
    expect(text({ type: 'GARGOYLE', target: null, role: null, kill: null })).toContain(
      '🗿 我未查驗',
    )
    // G8: as the lone wolf it checks first, then knifes.
    expect(
      text({
        type: 'GARGOYLE',
        target: seat(2, 'Bob', 'SEER'),
        role: 'SEER',
        kill: seat(4, 'Dana', null, 'GOOD'),
      }),
    ).toContain('🗿 我驗 2號 Bob〔預言家〕，刀 4號 Dana〔好人〕')
    expect(
      text({ type: 'GARGOYLE', target: null, role: null, kill: seat(4, 'Dana', null, 'GOOD') }),
    ).toContain('🗿 我未查驗，刀 4號 Dana〔好人〕')
  })

  it('player review shows the gravekeeper night action: the exiled seat with the camp told', () => {
    const gk = review({ me: seat(12, 'Gia', 'GRAVEKEEPER') })
    const text = (action: NonNullable<PlayerReviewData['rounds'][number]['night']>['action']) => {
      gk.rounds[0]!.night!.action = action
      return mount(PlayerReview, { props: { review: gk } }).text()
    }
    expect(
      text({ type: 'GRAVEKEEPER', exiled: seat(1, 'Alice', null, 'WOLF'), result: 'WOLF' }),
    ).toContain('⚰ 昨日放逐 1號 Alice〔狼人〕')
    expect(
      text({ type: 'GRAVEKEEPER', exiled: seat(2, 'Bob', null, 'GOOD'), result: 'GOOD' }),
    ).toContain('⚰ 昨日放逐 2號 Bob〔好人〕')
    expect(text({ type: 'GRAVEKEEPER', exiled: null, result: 'NONE' })).toContain('⚰ 無人被放逐')
    // A gravekeeper who was already dead that night has nothing stored.
    expect(text({ type: 'GRAVEKEEPER', exiled: null, result: null })).toContain('⚰ 無人被放逐')
  })

  it('player review shows the 狼美人 charm and a day 殉情 with the beauty named', () => {
    const r = review({ me: seat(14, 'Bea', 'WOLF_BEAUTY') })
    r.rounds[0]!.night!.action = {
      type: 'WOLF_BEAUTY',
      teammates: [],
      target: seat(2, 'Bob'),
      selfKill: false,
      charm: seat(4, 'Dana'),
    }
    r.rounds[0]!.events = [
      { type: 'CHARM_DEATH', beauty: seat(14, 'Bea'), victim: seat(4, 'Dana') },
    ]
    const text = mount(PlayerReview, { props: { review: r } }).text()
    expect(text).toContain('🌹 我魅惑 4號 Dana')
    expect(text).toContain('🌹 14號 Bea 出局，殉情帶走 4號 Dana')
  })

  it('player review: a learned alignment check shows wolf or good, never a role', () => {
    const r = review({ me: seat(10, 'Mia', 'MECHANICAL_WOLF') })
    const base = {
      learned: null,
      learnedRole: null,
      checkRole: null,
      poison: null,
      protect: null,
      kill: null,
    }
    r.rounds[0]!.night!.action = {
      type: 'MECHANICAL_WOLF',
      ...base,
      check: seat(1, 'Alice', null, 'WOLF'),
    }
    expect(mount(PlayerReview, { props: { review: r } }).text()).toContain(
      '⚙ 我驗 1號 Alice → 狼人',
    )
    r.rounds[0]!.night!.action = {
      type: 'MECHANICAL_WOLF',
      ...base,
      check: seat(2, 'Bob', null, 'GOOD'),
    }
    const text = mount(PlayerReview, { props: { review: r } }).text()
    expect(text).toContain('⚙ 我驗 2號 Bob → 好人')
    expect(text).not.toContain('2號 Bob〔')
    r.rounds[0]!.night!.action = { type: 'MECHANICAL_WOLF', ...base, check: null }
    expect(mount(PlayerReview, { props: { review: r } }).text()).toContain('⚙ 我無行動')
  })

  it('the witch line shows her poison was blocked', () => {
    const r = review({ me: seat(5, 'Wit', 'WITCH') })
    const text = (poisonBlocked: boolean) => {
      r.rounds[0]!.night!.action = {
        type: 'WITCH',
        attacked: null,
        antidote: null,
        poison: seat(3, 'Cy'),
        poisonBlocked,
      }
      return mount(PlayerReview, { props: { review: r } }).text()
    }
    expect(text(true)).toContain('你的毒藥被首夜道具擋下')
    expect(text(false)).not.toContain('你的毒藥被首夜道具擋下')
  })

  it('dawn names the dead seat but never the role or the cause', () => {
    const text = mount(PlayerReview, { props: { review: review() } }).text()
    expect(text).toContain('☀ 天亮 2號 Bob 出局')
    // The god replay would say 被刀出局 and tag the role; the table only hears that they are out.
    expect(text).not.toContain('被刀')
    expect(text).not.toContain('2號 Bob〔')
  })

  it('a villager sleeps through the night, so only dawn is shown', () => {
    const r = review({ me: seat(2, 'Bob', 'VILLAGER') })
    r.rounds[0]!.night!.action = null
    const text = mount(PlayerReview, { props: { review: r } }).text()
    expect(text).not.toContain('🔮')
    expect(text).toContain('☀ 天亮')
  })

  it('a replay cut short by my death says where it stopped', () => {
    const text = mount(PlayerReview, { props: { review: review({ diedOnDay: 2 }) } }).text()
    expect(text).toContain('你於第2天出局，復盤到此結束')
  })

  it('a player who survived to the end gets no stop line', () => {
    const text = mount(PlayerReview, { props: { review: review() } }).text()
    expect(text).not.toContain('復盤到此結束')
  })

  it('points: each line of the total is spelled out, with a 合計', () => {
    const r = review({
      reward: {
        total: 28,
        items: [
          { reason: 'WIN', amount: 20, count: null, each: null, days: null, perDay: null },
          { reason: 'SHERIFF', amount: 5, count: 1, each: 5, days: null, perDay: null },
          { reason: 'WOLF_VOTE', amount: 3, count: 1, each: 3, days: null, perDay: null },
        ],
      },
    })
    const text = mount(PlayerReview, { props: { review: r } }).text()

    expect(text).toContain('勝利方獎勵')
    expect(text).toContain('當選／持有警徽')
    expect(text).toContain('投出狼人')
    expect(text).toContain('合計')
    expect(text).toContain('+28')
  })

  it('points: a line earned more than once shows the rate', () => {
    const r = review({
      reward: {
        total: 11,
        items: [
          { reason: 'PARTICIPATION', amount: 5, count: null, each: null, days: null, perDay: null },
          { reason: 'WOLF_VOTE', amount: 6, count: 2, each: 3, days: null, perDay: null },
        ],
      },
    })
    expect(mount(PlayerReview, { props: { review: r } }).text()).toContain('投出狼人 2 次 × 3 分')
  })

  it('points: a losing wolf score is explained by the days survived and the rate', () => {
    const r = review({
      reward: {
        total: 12,
        items: [
          { reason: 'WOLF_SURVIVAL', amount: 12, count: null, each: null, days: 3, perDay: 4 },
        ],
      },
    })
    expect(mount(PlayerReview, { props: { review: r } }).text()).toContain(
      '狼人失利，存活 3 天 × 4 分/天',
    )
  })

  it('points: only the total shows when the working no longer adds up', () => {
    const r = review({ reward: { total: 99, items: [] } })
    const text = mount(PlayerReview, { props: { review: r } }).text()

    expect(text).toContain('合計')
    expect(text).toContain('+99')
    expect(text).not.toContain('勝利方獎勵')
  })

  it('points: a vote that earned credit shows it on that very line', () => {
    const r = review({
      rounds: [
        {
          day: 1,
          night: null,
          events: [
            {
              type: 'VOTE',
              kind: 'EXILE',
              round: 1,
              tally: [],
              abstain: [],
              result: seat(1, 'Alice', null, 'WOLF'),
              appointed: false,
              points: 3,
            },
          ],
        },
      ],
    })

    expect(mount(PlayerReview, { props: { review: r } }).text()).toContain('被投出 +3')
  })

  it('KNIGHT_DUEL day event renders, wolf and good outcomes', () => {
    const r = review({
      rounds: [
        {
          day: 2,
          night: null,
          events: [
            {
              type: 'KNIGHT_DUEL',
              knight: seat(3, 'Kay', 'KNIGHT'),
              target: seat(1, 'Alice', null, 'WOLF'),
              targetIsWolf: true,
            },
            {
              type: 'KNIGHT_DUEL',
              knight: seat(3, 'Kay', 'KNIGHT'),
              target: seat(2, 'Bob'),
              targetIsWolf: false,
            },
          ],
        },
      ],
    })
    const text = mount(PlayerReview, { props: { review: r } }).text()
    expect(text).toContain('3號 Kay〔騎士〕 翻牌決鬥 1號 Alice〔狼人〕，是狼人，出局')
    expect(text).toContain('3號 Kay〔騎士〕 翻牌決鬥 2號 Bob，是好人，騎士出局')
  })

  it('points: no block at all when the game was never settled', () => {
    expect(mount(PlayerReview, { props: { review: review() } }).text()).not.toContain('對局獎勵')
  })

  it('shows my task and its outcome', () => {
    const w = mount(PlayerReview, {
      props: {
        review: review({
          task: {
            player: { userId: 'me', nickname: 'Me', seatIndex: 3, role: 'SEER' },
            task: 'HOLD_BADGE',
            score: 10,
            done: true,
          },
        }),
      },
    })
    expect(w.get('[data-testid="my-task"] [data-testid="task-name"]').text()).toBe(
      '當選警長或接過警徽',
    )
    expect(w.get('[data-testid="my-task"] [data-testid="task-status"]').text()).toBe('已完成')
  })

  it('no task block when I had none', () => {
    expect(
      mount(PlayerReview, { props: { review: review() } })
        .find('[data-testid="my-task"]')
        .exists(),
    ).toBe(false)
  })

  it('my done per-night task shows what it paid', () => {
    const w = mount(PlayerReview, {
      props: {
        review: review({
          task: {
            player: { userId: 'me', nickname: 'Me', seatIndex: 3, role: 'SEER' },
            task: 'SEER_WOLF_EVERY_NIGHT',
            score: 10,
            done: true,
            perNight: true,
            earned: 20,
          },
        }),
      },
    })
    expect(w.get('[data-testid="my-task"] [data-testid="task-score"]').text()).toBe('+20 戰績分')
  })
  it('player review shows the 混血兒 pick and the personal result', () => {
    const r = review({ me: seat(3, 'Mix', 'MIXED_BLOOD') })
    r.rounds[0]!.night!.action = { type: 'MIXED_BLOOD', target: seat(5, 'Eve', 'WEREWOLF') }
    r.mixedBlood = { wolfSide: true, won: false }
    const w = mount(PlayerReview, { props: { review: r } })
    expect(w.text()).toContain('選擇 5號 · Eve（狼人）為榜樣')
    const line = () => w.find('[data-testid="my-mixed-blood"]').text().replace(/\s+/g, ' ')
    expect(line()).toBe('跟隨 5號（狼人陣營） · 失敗')
  })
  it('player review of a 混血兒 who never picked keeps the plain camp line', () => {
    const r = review({ me: seat(3, 'Mix', 'MIXED_BLOOD') })
    r.rounds[0]!.night!.action = { type: 'MIXED_BLOOD', target: null }
    r.mixedBlood = { wolfSide: false, won: true }
    const w = mount(PlayerReview, { props: { review: r } })
    expect(w.find('[data-testid="my-mixed-blood"]').text().replace(/\s+/g, ' ')).toBe(
      '你屬於好人陣營 · 勝利',
    )
  })
})
