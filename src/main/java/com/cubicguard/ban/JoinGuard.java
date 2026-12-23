package com.cubicguard.ban;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.restrict.RestrictedModeManager;
import com.cubicguard.util.PlayerUtils;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 进服守卫：
 * 1) 登录阶段：PACKET 永久封禁 IP → 直接拒绝进服（不可解封，仅投票）；
 * 2) 游戏阶段：其他封禁 → 受限模式进服（可申诉）；同 UUID 在线去重。
 */
public final class JoinGuard {
    private JoinGuard() {}

    private static final Set<UUID> ONLINE = new HashSet<>();

    public static void init() {
        ServerLoginConnectionEvents.QUERY_START.register((handler, server, sender, synchronizer) -> {
            try {
                String ip = PlayerUtils.getIp(handler);
                if (BanManager.isPacketPermanentBan(ip, null)) {
                    handler.disconnect(Component.literal(
                            "你的 IP 因发送作弊包/异常包已被永久封禁。解封需全服玩家投票（4/5 同意），由 4 级 OP 或控制台发起。"));
                }
            } catch (Exception e) {
                CubicGuardServer.LOGGER.error("[CubicGuard] 登录检查异常", e);
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            UUID uuid = player.getUUID();
            if (BanManager.isPacketPermanentBan(PlayerUtils.getIp(player), uuid)) {
                player.connection.disconnect(Component.literal(
                        "你的 IP 或账号因发送作弊包/异常包已被永久封禁。解封需全服玩家投票（4/5 同意），由 4 级 OP 或控制台发起。"));
                return;
            }
            // 同 UUID 在线去重
            synchronized (ONLINE) {
                if (ONLINE.contains(uuid)) {
                    player.connection.disconnect(Component.literal("已有同 UUID 的玩家在线，禁止重复进服。"));
                    return;
                }
                ONLINE.add(uuid);
            }
            // 普通封禁（LOCATE/EXPLOSION）→ 受限模式进服
            String ip = PlayerUtils.getIp(player);
            BanManager.BanRecord ban = BanManager.getActiveBan(ip, uuid);
            if (ban != null && !ban.voteOnly) {
                RestrictedModeManager.add(player);
                player.sendSystemMessage(Component.literal(
                        "§c[CubicGuard] 你当前处于封禁受限状态（" + ban.type + "：" + ban.reason + "）。" +
                        "可正常进服但不能移动/使用物品/挖掘。请上传证据后使用 /cubicguard appeal submit 提交申诉。"));
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            try {
                ONLINE.remove(handler.getPlayer().getUUID());
            } catch (Exception ignored) {}
        });
    }

    public static boolean isOnline(UUID uuid) {
        synchronized (ONLINE) {
            return ONLINE.contains(uuid);
        }
    }
}
