package com.cubicguard.core;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.ban.BanManager;
import com.cubicguard.rep.ReputationManager;
import com.cubicguard.restrict.RestrictedModeManager;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * 违规处理器：统一违规链路 —— 记日志 → 扣信誉分 → 按类型执行惩罚。
 */
public final class ViolationHandler {
    private ViolationHandler() {}

    public static void init() {}

    /** 位置请求类违规：扣分 + IP 阶梯封禁（进服受限，可申诉）。 */
    public static void onLocationViolation(ServerPlayer player, String command) {
        if (player == null) return;
        ReputationManager.addRep(player.getUUID(), -CubicGuardConfig.reputationPenaltyPerViolation);
        ViolationLogManager.record(player, "LOCATE", "位置请求指令: " + command);
        BanManager.applyStageBan(com.cubicguard.util.PlayerUtils.getIp(player), player.getGameProfile().getName(), "位置请求: " + command);
        RestrictedModeManager.add(player);
        player.sendSystemMessage(Component.literal(
                "§c[CubicGuard] 位置请求违规！IP 已进入阶梯封禁，进入受限模式。可上传证据提交申诉：/cubicguard appeal submit"));
        CubicGuardServer.LOGGER.warn("[CubicGuard] {} 位置请求违规: {}", player.getGameProfile().getName(), command);
    }

    /** 爆炸类违规：扣分 + 4 小时封禁（受限进服）。 */
    public static void onExplosionViolation(ServerPlayer player, String detail) {
        if (player == null) return;
        ReputationManager.addRep(player.getUUID(), -CubicGuardConfig.reputationPenaltyPerViolation);
        ViolationLogManager.record(player, "EXPLOSION", detail);
        BanManager.applyExplosionBan(com.cubicguard.util.PlayerUtils.getIp(player), player.getGameProfile().getName(), detail);
        RestrictedModeManager.add(player);
        CubicGuardServer.LOGGER.warn("[CubicGuard] {} 爆炸违规: {}", player.getGameProfile().getName(), detail);
    }

    /** 触及限制违规：拒绝执行 + 扣分 + 进入受限（可申诉）。 */
    public static void onReachViolation(ServerPlayer player, String detail) {
        if (player == null) return;
        ReputationManager.addRep(player.getUUID(), -CubicGuardConfig.reputationPenaltyPerViolation);
        ViolationLogManager.record(player, "REACH", detail);
        RestrictedModeManager.add(player);
        CubicGuardServer.LOGGER.warn("[CubicGuard] {} 触及限制违规: {}", player.getGameProfile().getName(), detail);
    }

    /** 通用作弊检测违规（18 类检测器）：扣分 + 受限。 */
    public static void onCheatViolation(ServerPlayer player, String type, String detail) {
        if (player == null) return;
        ReputationManager.addRep(player.getUUID(), -CubicGuardConfig.reputationPenaltyPerViolation);
        ViolationLogManager.record(player, "CHEAT_" + type, detail);
        RestrictedModeManager.add(player);
        CubicGuardServer.LOGGER.warn("[CubicGuard] {} 作弊检测 [{}]: {}", player.getGameProfile().getName(), type, detail);
    }
}
