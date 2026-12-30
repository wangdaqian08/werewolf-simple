// 功能介紹 page copy. Traditional Chinese only; kept out of the i18n catalogs on purpose
// (i18nParity needs en and zh to hold the same keys). Numbers come from /api/help/facts.
import type { HelpFacts, RewardGroup, RewardReason } from '@/types'

// k = feature name, red = limit/warning, gold = price, ok = refund, mut = side note, on/off = 開/關 tag
export type Style = 'k' | 'red' | 'gold' | 'ok' | 'mut' | 'on' | 'off'
export type Seg = string | { t: string; s: Style }
export type Block =
  | { kind: 'img'; src: string; alt: string }
  // function form = needs facts; hidden when facts are missing. `testid` marks a line tests look for.
  | { kind: 'line'; segs: Seg[] | ((f: HelpFacts) => Seg[]); testid?: string }
  | { kind: 'sub'; title: string; price?: string } // price = perk code shown beside the title
  | { kind: 'seal'; cases: string[]; note?: string; title?: string } // title defaults to SEAL_TITLE
  | { kind: 'steps'; steps: Seg[][] }
  | { kind: 'prices'; codes: string[] } // labels from PERK_LABELS, numbers from facts
  | { kind: 'rewards' } // rows from facts.rewards
  | { kind: 'roles' } // chips from ROLE_DEFINITIONS + roleName()

export interface HelpSection {
  id: string
  icon: string
  title: string
  sub: string
  blocks: Block[]
}

export const SEAL_TITLE = '沒生效，金幣全額退回'
export const CARD_SEAL_TITLE = '沒用上，卡留到下一局'
// A first-night card is never refunded in coins: unused, it stays for the next game.
const cardSeal = (cases: string[]) => ({
  kind: 'seal' as const,
  title: CARD_SEAL_TITLE,
  cases,
  note: '沒抽中、遊戲取消、開局前離開，也一樣。',
})

export const PERK_LABELS: Record<string, string> = {
  ROLE_PICK_VILLAGER: '村民',
  ROLE_PICK_GOD: '神',
  ROLE_PICK_WOLF: '狼人',
  ROLE_PICK_MIXED_BLOOD: '混血兒',
}

export const REWARD_GROUPS: Record<RewardGroup, string> = {
  BASE: '基本：三選一',
  BONUS: '加分：可以疊加',
  PENALTY: '扣分',
}

export const REWARD_LABELS: Record<RewardReason, { label: string; detail: string }> = {
  WIN: { label: '勝利', detail: '本局獲勝的陣營' },
  PARTICIPATION: { label: '參與', detail: '輸了的好人陣營' },
  WOLF_SURVIVAL: { label: '狼人存活', detail: '狼人輸了，活到第幾天算幾天' },
  SHERIFF: { label: '警長', detail: '當選警長，或之後接過警徽' },
  WOLF_VOTE: { label: '投出狼人', detail: '好人白天投中狼人，每天最多一次' },
}

const img = (name: string, alt: string): Block => ({
  kind: 'img',
  src: `/help-img/${name}.webp`,
  alt,
})
const line = (...segs: Seg[]): Block => ({ kind: 'line', segs })
const k = (t: string): Seg => ({ t, s: 'k' })
const red = (t: string): Seg => ({ t, s: 'red' })
const ok = (t: string): Seg => ({ t, s: 'ok' })
const ON: Seg = { t: '開', s: 'on' }
const OFF: Seg = { t: '關', s: 'off' }

export const HELP_SECTIONS: HelpSection[] = [
  {
    id: 'start',
    icon: '🚪',
    title: '1 快速開始',
    sub: '建房、加入、開局',
    blocks: [
      img('lobby', '大廳：輸入暱稱，創建房間，或輸入房間號加入'),
      line('輸入暱稱，點', k('「創建房間」'), '。'),
      line('有房間號？輸入後點', k('「加入」'), '。'),
      img('room-invite', '房間號和邀請按鈕'),
      line('點', k('「邀請」'), '，把房間發給朋友。'),
      img('room-seats', '座位：綠色已準備，2 號未準備，9 號空位'),
      line('點空位', k('入座'), '，再點', k('「準備」'), '。'),
      line('準備好的座位變', ok('綠色'), '。'),
      img('room-start', '開始遊戲按鈕'),
      line('房主點', k('「開始遊戲」'), '。'),
      line({ t: '全部人準備好，按鈕才會亮。', s: 'mut' }),
    ],
  },
  {
    id: 'settings',
    icon: '⚙️',
    title: '2 房間設置',
    sub: '房主建房時選，之後不能改',
    blocks: [
      img('set-sheriff', '警長競選開關'),
      line(ON, '第一天白天先', k('競選警長'), '。'),
      img('set-speech-order', '警長發言順序開關'),
      line(OFF, '系統', k('隨機'), '定發言順序；', ON, k('房主抽號'), '，選順／逆時針。'),
      img('set-witch-self-save', '女巫自救開關'),
      line(ON, '女巫', k('只有第一夜'), '可以救自己。'),
      img('set-no-kill', '空刀開關'),
      line(ON, '狼人晚上可以', k('不殺人'), '。'),
      img('set-guard-skip', '空守開關'),
      line(ON, '守衛晚上可以', k('不守任何人'), '。'),
      img('set-perks', '道具開關'),
      line(ON, '玩家可以花金幣用', k('點將卡、首夜道具、本局VIP'), '。'),
      img('set-win-condition', '勝利條件開關'),
      line(OFF, k('經典（屠邊）'), '：狼人殺光所有村民，或殺光所有神，就贏。'),
      line(ON, k('困難（屠城）'), '：狼人要殺光所有好人。'),
      line(ON, '白天投票後，狼人不少於好人，而且好人沒有反擊手段，狼人也贏。'),
      line('角色和人數可以在房間裡改。'),
      img('role-select-exclusive', '選擇角色頁：點通靈師時提示與預言家不能同時選'),
      line('選角色時，', red('互斥'), '的角色不能同時選，點了會提示原因。'),
    ],
  },
  {
    id: 'roles',
    icon: '🔮',
    title: '3 角色規則',
    sub: '點名字看規則',
    blocks: [{ kind: 'roles' }, line('遊戲裡點角色卡右上角的 ', k('ⓘ'), '，也能看到同一張說明。')],
  },
  {
    id: 'flow',
    icon: '🌙',
    title: '4 遊戲流程',
    sub: '一局怎麼進行',
    blocks: [
      img('phase-night', '夜晚：天黑請閉眼'),
      line(k('夜晚'), '自動進行，跟著語音閉眼、行動。'),
      img('phase-sheriff', '警長競選：發言卡片顯示誰在發言、倒計時和發言順序'),
      line(k('警長競選'), '：候選人輪流發言。'),
      line(k('平票'), '時，平票的候選人再發言一次，再重新投票；還是平票，由房主指定警長。'),
      line('發言人或房主點', k('「開始」'), '計時；時間到就換下一位。'),
      line(k('本局VIP'), '的發言人可以選', k('超長發言時長'), '。'),
      img('phase-day-reveal', '天亮公布昨晚出局的玩家，等待決定發言順序'),
      line(k('公布死訊'), '：天亮公布昨晚誰出局。'),
      img('phase-speech-order', '選發言順序：選死左或死右，按鈕上顯示誰先發言'),
      line(
        k('按順序發言'),
        '：昨晚一人出局，從他旁邊開始，選',
        k('死左或死右'),
        '；其餘情況有警長時選',
        k('警左或警右'),
        '。警長最後說，沒有警長時房主選。',
      ),
      line('所有人說完，房主點', k('「開始投票」'), '。'),
      img('day-notes', '白天點玩家頭像打開的筆記：上面是他的對局傾向，下面是你記的發言重點'),
      line(k('筆記'), '：白天點其他玩家的', k('頭像'), '，記下他的發言重點。免費。'),
      line('每人每天一條，前幾天的', k('一直看得到'), '。只有你自己看得到。'),
      img('phase-vote', '投票：選一個號碼投票或棄權，房主的公佈結果按鈕'),
      line(k('投票'), '：選一個號碼投票，或棄權。'),
      line(
        '人人都看得到誰',
        k('已投票'),
        '（綠色）、誰還沒投；投給誰要等公佈結果。警長投票也一樣。',
      ),
      line('房主點', k('「公佈結果」'), '。'),
      line(k('平票'), '時，平票的玩家先發言，再重新投票。'),
      img('phase-badge-handover', '警徽已銷燬，房主的進入夜晚按鈕'),
      line(k('警徽移交'), '：警長出局，把警徽交給別人或銷燬。'),
      line('然後房主點', k('「進入夜晚」'), '。'),
      img('phase-declare-out', '房主宣布玩家出局的確認框'),
      line(k('房主宣布出局'), '：有人中途要走，房主可以讓他出局。'),
      line('只能在白天用，', red('不能撤銷'), '。'),
      img('phase-result', '遊戲結束：公布所有身份，兩個復盤按鈕'),
      line(k('結果與複盤'), '：遊戲結束，公布所有身份。'),
      line('點', k('「上帝視角復盤」'), '或', k('「玩家視角復盤」'), '看整局經過。'),
    ],
  },
  {
    id: 'coins',
    icon: '◈',
    title: '5 金幣與戰績分',
    sub: '兩種不同的分數',
    blocks: [
      line(k('戰績分'), '用來上排行榜，', red('不能花'), '。'),
      line(k('金幣'), '可以花，買', k('點將卡'), '和', k('首夜道具'), '。'),
      line('每局結束，', k('自動發金幣'), '：'),
      { kind: 'rewards' },
      line('完成', k('單局任務'), ' → 得', k('戰績分'), '（', red('不是金幣'), '）'),
      img('account-wallet', '我的帳戶：金幣餘額和每筆進出'),
      line('在', k('「我的帳戶 → 金幣」'), '看餘額和每筆進出。'),
    ],
  },
  {
    id: 'perks',
    icon: '🎴',
    title: '6 點將卡 · 道具',
    sub: '點將卡生效才扣；道具沒用上會留著',
    blocks: [
      img('role-pick', '房間裡的點將卡面板：不使用、狼人、神、村民，已選狼人'),
      line('房主開了', k('「道具」'), '，準備前', red('必須選一張'), '點將卡。'),
      line('不想用就選', k('「不使用」'), '，免費。'),
      {
        kind: 'prices',
        codes: ['ROLE_PICK_VILLAGER', 'ROLE_PICK_GOD', 'ROLE_PICK_WOLF', 'ROLE_PICK_MIXED_BLOOD'],
      },
      line('想當同一陣營的人', k('多於名額'), '，系統', k('隨機抽籤'), '。'),
      line('選好就', k('凍結'), '金幣，', red('抽中才真的扣'), '。'),
      {
        kind: 'seal',
        cases: ['沒抽中', '本局無此陣營', '遊戲取消', '房間沒開局'],
        note: '自動退回，不用申請。',
      },
      { kind: 'sub', title: '首夜道具' },
      line('在房間裡點', k('「購買」'), '，扣金幣，卡留在你的帳戶。'),
      line('點', k('「準備」'), '時，選這一局用哪張。'),
      line('免死、免刀、免毒', k('一局只能用一張'), '；免查和本局VIP可以另外加。'),
      line('幾個人選了同一種卡，', k('開局隨機抽一人用'), '。'),
      line(
        '對你的身份沒用的卡（女巫的免毒、預言家的免查、狼美人的免刀）',
        k('不參加抽籤'),
        '，卡會保留。',
      ),
      line('別的玩家', red('看不到'), '你有什麼卡、選了什麼。'),
      line('拿到狼人，卡也有效：免刀擋自刀，免毒擋毒。'),
      line('房主關了道具：這一局不能用，也不能買，卡會保留。'),
      { kind: 'sub', title: '首夜免死', price: 'NIGHT1_IMMUNITY' },
      line('第一夜被狼人刀或被女巫毒，', k('你不會死'), '。'),
      cardSeal(['第一夜沒被刀也沒被毒', '刀被守衛或女巫救了，也沒被毒', '還是死了']),
      { kind: 'sub', title: '首夜免刀', price: 'NIGHT1_KNIFE_IMMUNITY' },
      line('第一夜被狼人刀，', k('你不會死'), '。'),
      cardSeal(['第一夜沒被刀', '被守衛或女巫救了', '還是死了']),
      { kind: 'sub', title: '首夜免毒', price: 'NIGHT1_POISON_IMMUNITY' },
      line('第一夜被女巫毒，', k('你不會死'), '。'),
      cardSeal(['第一夜沒被毒', '還是死了']),
      { kind: 'sub', title: '首夜免查', price: 'NIGHT1_CHECK_IMMUNITY' },
      line('第一夜預言家查驗你時，只會得到', k('「無法查驗」'), '。'),
      line('拿到狼人也有效。通靈師、石像鬼的查驗和機械狼的學習不受影響。'),
      cardSeal(['第一夜預言家沒有查驗你']),
      { kind: 'sub', title: '本局VIP', price: 'VOTE_INSIGHT' },
      line(
        '這一局買一次，成為',
        k('本局VIP'),
        '，得到兩樣：',
        k('對局傾向'),
        '和',
        k('超長發言時長'),
        '。',
      ),
      line(k('對局傾向'), '：看每位玩家', k('每一輪投了誰'), '，還有', k('誰最常和他同票'), '。'),
      line('你的筆記旁邊顯示他', k('當天的投票'), '，對照他說的和做的。'),
      line(k('「筆記與票型」'), '裡列出', k('最針對你'), '的玩家。'),
      line('只算', k('已公布'), '的投票。'),
      line(
        k('超長發言時長'),
        '：輪到你發言時，可以選更長的發言計時；房主替你開始時也一樣（你在發言時才買的，房主要先刷新頁面）。',
      ),
      line('對局中買：白天點玩家頭像，在筆記上面點', k('「他的對局傾向」'), '；'),
      line('或在', k('「筆記與票型」'), '的', k('「最針對你」'), '裡解鎖；'),
      line('或輪到你發言時，在發言卡片上點', k('「🔒 VIP」'), '。買一次，三處都有。'),
      line(red('解鎖就扣金幣'), '，', k('本局有效'), '。'),
      line('也可以在房間裡買', k('本局VIP卡'), '：點', k('「準備」'), '時勾選，這一局就是VIP。'),
      line(
        k('本局VIP卡'),
        '不抽籤，每個人都能用自己的。遊戲正常結束就用掉；',
        k('遊戲取消，卡會留著'),
        '。',
      ),
      { kind: 'seal', cases: ['遊戲取消'] },
      img('account-perks', '我的帳戶的道具記錄：使用中、已使用、沒有用上，保留、未使用、已退還'),
      line('在', k('「我的帳戶 → 我的道具」'), '看還有幾張卡。'),
      line('在', k('「我的帳戶 → 道具記錄」'), '看每張卡的結果。'),
      line(ok('已退還'), ' = 金幣已經回到你的餘額。'),
    ],
  },
  {
    id: 'topup',
    icon: '💳',
    title: '7 充值',
    sub: '買金幣',
    blocks: [
      img('buy-packs', '金幣包列表，價錢以澳元計'),
      line('在大廳或「我的帳戶」點', k('「＋ 充值」'), '，選一個金幣包。'),
      line('金幣不夠時，點將卡、道具和本局VIP旁邊有', k('「去充值」'), '。'),
      line({ t: '價錢以充值畫面為準。', s: 'mut' }),
      img('buy-terms', '購買條款說明'),
      line('購買即表示同意', k('服務條款'), '和', k('退款政策'), '。'),
      line('在遊戲中充值，你的座位會保留。'),
      line('付款後點', k('「返回房間」'), '或', k('「返回遊戲」'), '回去。'),
      line('餘額增加，收據在', k('「我的帳戶 → 充值記錄」'), '。'),
      line('訪客帳號', red('不能充值'), '，請用 Google 登錄。'),
    ],
  },
  {
    id: 'refund',
    icon: '↩︎',
    title: '8 退回 · 退款',
    sub: '兩種「退」不一樣',
    blocks: [
      line(k('金幣退回'), ' = 點將卡或本局VIP沒生效，', ok('金幣'), '回到餘額。'),
      line('首夜道具不退金幣：沒用上，卡留到下一局。'),
      line(k('充值退款'), ' = 把', red('錢'), '退回你的付款方式。'),
      { kind: 'sub', title: '金幣退回' },
      line('自動進行，看上面第 6 部分。'),
      { kind: 'sub', title: '充值退款' },
      img('account-orders', '充值記錄：已完成的訂單下有申請退款按鈕'),
      {
        kind: 'steps',
        steps: [
          ['到', k('「我的帳戶 → 充值記錄」'), '。'],
          ['點', k('「申請退款」'), '。'],
          ['確認退款金額和要扣回的金幣。'],
        ],
      },
      img('refund-confirm', '確認退款框：退還金額、扣回金幣、處理時間'),
      {
        kind: 'line',
        testid: 'help-refund-days',
        segs: (f) => ['付款後 ', red(`${f.refund.days} 天內`), '才能申請退款。'],
      },
      line('付款後', red('用過金幣'), '（已退回的不算），就不能自助退款。'),
      line('在房間裡不能申請，請先離開房間。'),
      {
        kind: 'line',
        segs: (f) => [k(`${f.refund.windowDays} 天內`), `只能自助退 ${f.refund.maxPerWindow} 次。`],
      },
      line('退款處理中，', red('不能進入遊戲'), '。'),
      line('錢一般 ', k('5–10 個工作日'), '回到原付款方式。'),
    ],
  },
  {
    id: 'faq',
    icon: '❓',
    title: '9 常見問題',
    sub: '沒聲音、斷線、加到主畫面',
    blocks: [
      { kind: 'sub', title: '沒有聲音？' },
      line('先', k('點一下畫面'), '，瀏覽器要點過才能播聲音。'),
      line('再看看是不是連著', k('藍牙耳機'), '。'),
      { kind: 'sub', title: '斷線了？' },
      line('重新打開網頁，在大廳點', k('「繼續遊戲」'), '回到房間。'),
      line('登入過期？點', k('「重新登入並返回」'), '。'),
      { kind: 'sub', title: '加到主畫面' },
      line('Safari：點', k('分享'), ' → ', k('「添加到主屏幕」'), '。'),
      line('從主畫面打開，', k('鎖屏後聲音更穩定'), '。'),
    ],
  },
]
