package com.cubicguard.autofill;

import com.cubicguard.CubicGuardServer;
import com.cubicguard.CubicGuardConfig;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Imautofill / Lmautofill 字符串协议认证管理器（v1.2.1）
 *
 * 通道：lmautofill:cubicguard（字符串协议）
 * C2S 由 CommonPacketListenerMixin 拦截后转交 onClientMessage()
 * S2C 通过聊天栏发送带前缀消息（Imautofill 客户端解析）
 *
 * 握手流程：
 *   玩家进服 → 服务端聊天栏发 "[CF] HELLO"
 *   客户端回 "PASS 073189 Imautofill"（C2S 自定义包）
 *   服务端验证成功 → 聊天栏绿色 "[CF] TOKEN <10位二进制>"
 *   之后客户端发 "FILL <token> keepDurability=<n>" → 服务端代为给料+放置
 *   回执 "[CF] OK" / "[CF] ERR <原因>"
 */
public final class AutofillAuthManager {
    private AutofillAuthManager() {}

    public static final String CHANNEL = "lmautofill:cubicguard";
    private static final String EXPECTED_PASS = "PASS 073189 Imautofill";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Map<UUID, String> AUTHED = new ConcurrentHashMap<>();

    public static void init() {
        CubicGuardServer.LOGGER.info("[CubicGuard] Imautofill 字符串协议已加载（通道 {}）", CHANNEL);
    }

    /** 玩家进服：发 HELLO 挑战 */
    public static void onPlayerJoin(ServerPlayer player) {
        if (!CubicGuardConfig.autofillEnabled) return;
        send(player, "HELLO");
    }

    /**
     * C2S 消息入口（由 CommonPacketListenerMixin 调用）
     * @return true 表示该包已被本模块处理（应 cancel，不再走 PacketGuard 黑名单）
     */
    public static boolean onClientMessage(ServerPlayer player, String msg) {
        UUID uuid = player.getUUID();
        try {
            // 1. 认证请求
            if (!CubicGuardConfig.autofillEnabled || CubicGuardConfig.autofillSecret.isBlank()) return false;
            if (("PASS " + CubicGuardConfig.autofillSecret + " Imautofill").equals(msg)) {
                String token = genToken();
                AUTHED.put(uuid, token);
                send(player, "TOKEN " + token);
                player.sendSystemMessage(
                    Component.literal("[Imautofill] 认证成功 token=" + token).withColor(0x55FF55));
                CubicGuardServer.LOGGER.info("[CubicGuard] {} Imautofill 认证成功 token={}",
                    player.getName().getString(), token);
                return true;
            }

            // 2. 填充请求：FILL <token> keepDurability=<n>
            if (msg.startsWith("FILL ")) {
                if (!AUTHED.containsKey(uuid)) {
                    send(player, "ERR not_authed");
                    return true;
                }
                String[] parts = msg.split("\\s+");
                String clientToken = parts.length >= 2 ? parts[1] : "";
                if (!AUTHED.get(uuid).equals(clientToken)) {
                    send(player, "ERR bad_token");
                    return true;
                }
                int keepDur = 1;
                if (parts.length >= 3 && parts[2].startsWith("keepDurability=")) {
                    keepDur = Integer.parseInt(parts[2].substring("keepDurability=".length()));
                }
                AutofillHandler.handleFill(player, keepDur);
                send(player, "OK");
                return true;
            }
        } catch (Exception e) {
            send(player, "ERR " + e.getMessage());
            CubicGuardServer.LOGGER.warn("[CubicGuard] Imautofill 处理异常: {}", e.getMessage());
            return true;
        }
        return false;
    }

    private static String genToken() {
        StringBuilder sb = new StringBuilder(10);
        for (int i = 0; i < 10; i++) sb.append(RANDOM.nextInt(2));
        return sb.toString();
    }

    /** S2C：聊天栏发带前缀消息（Imautofill 客户端解析） */
    public static void send(ServerPlayer player, String msg) {
        player.sendSystemMessage(Component.literal("[CF] " + msg));
    }

    public static boolean isAuthed(UUID uuid) { return AUTHED.containsKey(uuid); }

    public static void onLeave(UUID uuid) { AUTHED.remove(uuid); }
}
