package com.cubicguard;

import com.cubicguard.appeal.AppealManager;
import com.cubicguard.auth.AuthCommand;
import com.cubicguard.auth.AuthManager;
import com.cubicguard.autofill.AutofillAuthManager;
import com.cubicguard.ban.BanManager;
import com.cubicguard.ban.JoinGuard;
import com.cubicguard.blackroom.BlackRoomManager;
import com.cubicguard.cheat.CheatDetectionManager;
import com.cubicguard.command.CubicGuardCommand;
import com.cubicguard.core.ViolationHandler;
import com.cubicguard.guard.MovementGuard;
import com.cubicguard.guard.ReachGuard;
import com.cubicguard.observe.ObservationManager;
import com.cubicguard.packet.PacketGuard;
import com.cubicguard.rep.ReputationManager;
import com.cubicguard.restrict.RestrictedModeManager;
import com.cubicguard.vote.VoteManager;
import com.cubicguard.xray.XrayManager;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CubicGuard v1.2.0（MC 26.3）服务端反作弊 Mod 主入口。
 * 模块：反Xray / 300格过滤 / 位置请求阶梯封禁 / 同UUID拦截 / 爆炸校验 / 速度鞘翅监测 /
 * 黑屋局 / 128格指令区域 / 受限模式 / 申诉 / 观察列表 / 18类检测 / 触及限制 /
 * 作弊包拦截(IP永久封禁) / 投票解封。
 */
public class CubicGuardServer implements DedicatedServerModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("cubicguard");

    @Override
    public void onInitializeServer() {
        LOGGER.info("[CubicGuard] 初始化中……");
        CubicGuardConfig.load();
        LOGGER.info("[CubicGuard] 配置已加载");
        CubicGuardConfig.save();

        BanManager.init();
        ReputationManager.init();
        ViolationHandler.init();
        AppealManager.init();
        ObservationManager.init();
        VoteManager.init();
        XrayManager.init();
        JoinGuard.init();
        RestrictedModeManager.init();
        BlackRoomManager.init();
        ReachGuard.init();
        CheatDetectionManager.init();
        AuthManager.init();
        AuthCommand.init();
        CubicGuardCommand.init();
        if (CubicGuardConfig.autofillEnabled) AutofillAuthManager.init();

        ServerTickEvents.END_SERVER_TICK.register(CubicGuardServer::onServerTick);

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            try {
                var p = handler.getPlayer();
                var uuid = p.getUUID();
                MovementGuard.onPlayerLeave(uuid);
                PacketGuard.onPlayerLeave(uuid);
                ReachGuard.onPlayerLeave(uuid);
                AutofillAuthManager.onLeave(uuid);
                AuthManager.onLeave(uuid);
            } catch (Exception ignored) {}
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            try {
                if (CubicGuardConfig.autofillEnabled) AutofillAuthManager.onPlayerJoin(handler.getPlayer());
                AuthManager.onJoin(handler.getPlayer());
            } catch (Exception ignored) {}
        });

        LOGGER.info("[CubicGuard] 反Xray 已加载 {} 种矿石/矿物方块，视线判定={}", XrayManager.oreCount(), CubicGuardConfig.xrayRequireLineOfSight);
        LOGGER.info("[CubicGuard] 速度/鞘翅监测启用 普通上限={} 鞘翅上限={}", CubicGuardConfig.speedNormalMax, CubicGuardConfig.speedElytraMax);
        LOGGER.info("[CubicGuard] 爆炸范围校验启用，最大 power={}", CubicGuardConfig.explosionMaxPower);
        LOGGER.info("[CubicGuard] 触及限制启用 攻击={} 交互={} 方块={} 挖掘={}",
                CubicGuardConfig.reachAttackMax, CubicGuardConfig.reachEntityInteractMax,
                CubicGuardConfig.reachBlockInteractMax, CubicGuardConfig.reachBlockBreakMax);
        LOGGER.info("[CubicGuard] 作弊包拦截启用 → 异常包/作弊包/特殊指令包 = IP 永久封禁（仅投票解封）");
        LOGGER.info("[CubicGuard] 投票解封启用 需 4/5 同意，在线人数 ≥ {}，仅 4 级 OP/控制台发起", CubicGuardConfig.voteUnbanMinOnline);
        LOGGER.info("[CubicGuard] 初始化完成");
        LOGGER.info("[CubicGuard] 已启动，反作弊与黑屋局机制生效");
        if (CubicGuardConfig.authEnabled) {
            LOGGER.info("[CubicGuard] 密码认证启用：账号 {} 个，超时 {}s，会话 {} 分钟",
                    AuthManager.registeredCount(), CubicGuardConfig.authTimeoutSeconds,
                    CubicGuardConfig.authSessionMinutes);
        }
    }

    private static void onServerTick(MinecraftServer server) {
        try {
            CheatDetectionManager.tick(server);
            MovementGuard.tick(server);
            RestrictedModeManager.tick(server);
            AuthManager.tick(server);
            BlackRoomManager.tick(server);
            VoteManager.tick(server);
            long t = server.getTickCount();
            if (t % 100 == 0) {
                CheatDetectionManager.illegalItemCheck(server);
            }
        } catch (Exception e) {
            LOGGER.error("[CubicGuard] tick 处理异常", e);
        }
    }
}
