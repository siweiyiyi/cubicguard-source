# CubicGuard — 非核心防御源码披露

本仓库公开的是 CubicGuard 的**非核心防御源码**，仅用于学习、审计以及安全测试。

## 声明

CubicGuard 对“外挂”深恶痛绝，因此**不会公开核心防御手段**，仅披露非核心防御部分的源码。
同时，我们非常欢迎并支持对非核心源码进行攻击、劫持本模组的测试；如发现问题，欢迎提交 Issue。

## 本仓库包含

- `appeal/` 申诉与解封流程
- `auth/` 玩家账号认证
- `autofill/` Imautofill 协议认证与自动填充
- `ban/` 封禁管理与进服守卫
- `blackroom/` 黑屋局机制
- `command/` 管理命令
- `core/` 违规日志与处罚分发
- `observe/` 观察列表
- `rep/` 信誉分
- `restrict/` 受限模式
- `tracker/` 玩家数据包距离过滤（非核心辅助过滤）
- `util/` 玩家连接工具
- `vote/` 投票解封
- `CubicGuardServer.java` 主入口初始化
- `mixin/` 仅包含两个用于读取连接对象的 Accessor 接口
- `resources/fabric.mod.json`

## 未公开（核心防御）

以下核心检测与防御逻辑不在此仓库中，也不会公开：

- 反 Xray / 矿石视线判定
- 作弊检测引擎（CheatDetectionManager 等）
- 触及距离、移动/鞘翅、爆炸、指令区域等 Guard 实现
- PacketGuard 作弊数据包拦截
- 所有检测/拦截用 Mixin 实现
- 核心配置参数与阈值

因此本仓库为**部分源码快照，不能独立构建**；引用到未公开模块的符号属于预期情况。

## 版本与许可

- 基线：CubicGuard 1.4.0（Minecraft 1.21.5 源码快照）
- 许可：MIT（见 `LICENSE`）

欢迎针对本仓库公开的非核心源码进行攻击、劫持测试；测试时请自行承担风险，勿影响他人的正常服务器。
