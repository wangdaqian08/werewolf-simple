# 2026-12-05 代码审计 — 跟踪表

来源：2026-12-05 全仓库审计（20 条 + 3 条小项）。owner 已逐条回复（2026-12-06）。
规则：
- 按把握程度分组执行，不一次全做。
- 一个 PR 一组；危险或涉及核心业务逻辑的问题单独一个 PR。
- 标 "先复现" 的：复现并证明是 bug 之后，才考虑修复。
- 标 "先确认方案" 的：写出方案，owner 批准后才改代码。
- 每完成一条，更新本表的 "状态" 和 "PR" 列。

状态值：`待做` · `调查中` · `等方案确认` · `等批准` · `PR 中` · `已合并` · `不改` · `已解释`

## A 组 — 已同意，改动小，风险低（先做）

| # | 问题 | owner 回复 | 下一步 | 状态 | PR |
|---|------|-----------|--------|------|----|
| 15 | 测试改写 git 跟踪的 12 张截图（`frontend/e2e/screenshots/*.png`） | 同意 | `git rm --cached` + `.gitignore` | 已合并 | #227 |
| 23 | `E2eProductSeeder` 用 `@Profile("e2e")`，缺 `& !prod` | 如果只是加 `& !prod` 且不引起回归，可以执行 | 加 `& !prod`；对齐 `E2ePerkSeeder` | 已合并 | #227 |
| 17 | 可调值写在代码里，违反 yml 规则（JwtUtil、GoogleOAuth、PerkRefundSweep、StaleRoomSweep、NightOrchestrator 默认值） | 同意 | 键移到 `application.yml`（加注释），删掉所有 `:default`；值保持不变。本 PR 做了：JwtUtil、GoogleOAuth 3 个 URI、两个 sweep 间隔、`STALE_AFTER_HOURS`（两处合成一个键 `werewolf.rooms.stale-after-hours`）。未做：夜晚计时默认值（`GameTimingProperties` 设计为 null = 用各角色默认值，改动牵涉 9 处测试和夜晚循环，另议）；AdminService 常量（随 #1 一起改） | 已合并 | #227 |
| 10 | 任何登录用户能读任何对局的事件日志（`GET /api/game/{id}/events`） | 同意 | 加与复盘接口相同的玩家校验 + 测试 | 已合并 | #228 |

## B 组 — 已同意，但要先确认不产生回归

| # | 问题 | owner 回复 | 下一步 | 状态 | PR |
|---|------|-----------|--------|------|----|
| 20 | VotingPhase 滚动锁写了两次 | 确定修复不会产生回归 | 删手写 `overflow` watch；验证历史面板 + 角色卡打开/关闭时页面锁定正常。mock E2E 改查 position: fixed | 已合并 | #229 |
| 14 | 前端死代码（`clampWolfCount`、`getProfile`、`getRoomList`、audioService 4 个函数） | 同意，确保不回归 | 全仓库 grep 后删除；跑 vitest + 类型检查（`vue-tsc -b`）。实际删 clampWolfCount、getProfile、getRoomList、audioService 5 个函数（审计写 4 个，grep 后实为 5 个）（pause、preload、isAudioEnabled、clearCache、isBgmPlaying）；保留 getNarrationState（控制台诊断用，等 owner 决定）；getNarrationState 也已删除（本 PR，#239） | 已合并 | #230 |
| 11 | 点玩家弹出 "Bad Request"（前端发 `SELECT_PLAYER`，后端没有此 action） | 同意，但先确保不影响现有功能，例如房主点击是否有操作 | 先列出所有点击路径（房主/玩家/各阶段），证明删除后无功能丢失，再改。PR 列出全部点击路径；无功能用到 SELECT_PLAYER，只产生错误提示 | 已合并 | #231 |
| 12 | 只为一个 toast 加载整个 Element Plus（1.19 MB JS）；`@element-plus/icons-vue` 未使用 | 同意，不要产生回归 | 只引入 `ElMessage` + 其样式；对比 toast 外观；单独 PR。主 JS 1,188→343 kB，CSS 370→31 kB；toast 截图前后逐字节相同 | 已合并 | #232 |
| 13 | 后端死代码（`advanceFromWaiting`、`advanceToSubPhase`、3 个 handler 的 `getAudioConfig` 等、`Perk.maxPerGame/params`） | 同意，不要产生回归 | 删除；把只测这些函数的测试改到真实路径；跑后端全量测试；单独 PR。数据库列 max_per_game / params 保留（不加 migration）；数据库列删除见后续 PR | 已合并 | #233 #240 |

## C 组 — 先复现，证明是 bug 后再定

| # | 问题 | owner 回复 | 下一步 | 状态 | PR |
|---|------|-----------|--------|------|----|
| 4 | 狼人夜晚格子不标记队友（后端发 `"3·Alice"`，前端用 `"Alice"` 比较） | 先验证复现。期望：一个狼选了目标，其余狼队友能看到所选目标；任何活着的狼点确认都可击杀。复现不了就按此期望改，但批复前不改代码 | 已复现（本地真后端，两只狼的浏览器）：原说法不成立——所选目标按 userId 传，期望 a（队友看到所选目标）和 b（任一活狼确认可击杀）都成立。真问题在旁边：`teammates` 是 `"座位·昵称"`，格子用昵称比较，队友座位从不标蓝。owner 2026-12-06 批准修：后端加 `teammateUserIds`，格子按 userId 标队友；加真后端 E2E `wolf-teammate-marking.spec.ts` | 已合并 | #238 |
| 2 | 房主计时器结束时可能覆盖阶段切换（整行写回旧 phase） | 没理解；先在本地 100% 复现确定是 bug，再考虑修复。2026-12-06：窗口只有几毫秒，低优先级，不做更改 | 不改 | 不改 | |
| 7 | 狼人击杀事务回滚后，击杀锁不释放，夜晚卡住 | 仔细检查并复现；证明是 bug 则修，修法需再确认 | 已复现（`WolfKillLockRollbackIntegrationTest`，击杀/空刀回滚后重试被拒）。方案已批准：`WerewolfHandler` 加锁时注册 `afterCompletion`，未提交就释放锁；加锁时机不变（防 prod game 15 双刀） | 已合并 | #237 |
| 8 | 对局取消后房间页显示旧数据（全员 READY / 循环跳转） | 复现确认是 bug 后修复 | 本地复现（取消对局 → 大厅 → 重新加入）；确认后修。已复现两种症状：RoomView 挂载时沿用 store 里开局前的房间（全员 READY）；局中重新加入过的玩家 store 为 IN_GAME → 房间→对局→结果循环。修复：RoomView 每次挂载都重新读取房间 | 已合并 | #236 |

## D 组 — 先确认方案，批准后才改

| # | 问题 | owner 回复 | 下一步 | 状态 | PR |
|---|------|-----------|--------|------|----|
| 1 | 任何人能以 "Ray" 登录管理员，4 位 PIN 是唯一防线（可被暴力破解） | 修复不大就修；担心现有 4 位 PIN 被暴力破解（只在周六晚开机接流量） | owner 批准推荐方案（2026-12-07）。本 PR：管理员 = `werewolf.admin.user-ids`（env `ADMIN_USER_IDS`，如 `google:<sub>`）；`guest:` 开头的 ID 启动即失败，访客 "Ray" 变成普通玩家；PIN + 锁定保留作第二道防线（现在只有管理员本人能走到 PIN 检查）。#17 留下的 3 个常量移到 yml（值不变）。上线后 owner 需设 `ADMIN_USER_IDS`（见 deploy/README） | 已合并 | #243 |
| 9 | 两次首次加币同时发生，可能让 Game Over 写入失败（钱包创建的 catch 不生效） | 要修，但不同意 `ON CONFLICT DO NOTHING`；用 retry，按最佳实践；确认方案后再改 | 已复现（并发测试：第二笔入账在 flush 时抛主键冲突，绕过 catch，整个外层事务回滚）。owner 2026-12-07 批准方案：`WalletService` 只重试"建空钱包"这一步，放在独立短事务（`TransactionTemplate` + `REQUIRES_NEW`，不加 `@Transactional` 注解）里，JdbcClient 普通 INSERT；Spring `RetryTemplate` 只对 `DuplicateKeyException` 重试 2 次、间隔 20 ms（`werewolf.wallet.*`）；入账 UPDATE 和流水不重试，不会重复发钱 | 已合并 | #244 |
| 6 | 踢人/清理与开局同时发生，导致免费卡 | 规则：卡已在游戏中使用则不退；使用前被强制退出则退 | 写方案：退款条件加 "尚未绑定到对局"，对照此规则；等批准 | PR 中 | #246 |
| 19 | 部分内存 Map 只增不减 | 需要看具体修复方案，确保不回归 | 方案 A 已批准（2026-12-07）：`AbandonedGameSweep` 每 10 分钟按数据库清理已结束对局（`endedAt != null`）的活动时间、狼刀锁、夜间回合记录、音频缓存；进行中的局不碰。payment 的 4 个 map 不动 | 已合并 | #241 |
| 3 | 夜晚循环出错后对局卡住 2 小时 | 发现 OK，不同意 "取消整局" 的修法，成本太高；2026-12-07 同意方案（默认值：重试 3 次、间隔 2 秒；120 分钟清理保留；重启后恢复不做） | 夜晚循环出错后从保存的子阶段自动重试（`werewolf.night-loop.*`），不重放音频、不重复已确认的回合；仍失败则房主看到「继续夜晚」（`HOST_RESUME_NIGHT`） | 已合并 | #242 |

## E 组 — 不改 / 只解释

| # | 问题 | owner 回复 | 结论 | 状态 |
|---|------|-----------|------|------|
| 18 | 过期房间清理可能关闭正在用的房间 | 不用更改 | 不改 | 不改 |
| 5 | 角色确认请求失败后无法重试，房主一直等 | 确认房主能否点用户右上角主动结束某人；先不改 | 可以：ROLE_REVEAL 阶段房主可用 "宣布出局"（`HostDeclareOutService.inWindow` 含 ROLE_REVEAL），该玩家被标记为已确认，游戏可继续；但该玩家会出局。玩家刷新页面也能重新确认 | 已解释，不改 |
| 16 | 角色卡代码写死在列表里 | 没理解 → 2026-12-06 听懂了，问方案 | 方案：`tookEffect` 里把 4 个卡名列表换成 `isRolePickCode(code)`，以后新增的点将卡只需在 `RolePickChoice` 加一项，触发后即算作 "已生效"。2026-12-08 批准 | PR 中（#245） |
| 22 | 用原生 WebSocket 替换 SockJS | 2026-12-06：可以改，99% 用户不在公司/学校网络使用 | 移到 B 组：前端改连 `/ws/websocket`，删 `sockjs-client` 等；先查 e2e 辅助代码；单独 PR。PR #234：后端保留 .withSockJS() 兼容旧客户端；生产 Cloudflare tunnel 未验证 | 已合并 |
| 21 | 夜晚信号竞态（人无法触发） | — | 未列入，不改 | 不改 |
