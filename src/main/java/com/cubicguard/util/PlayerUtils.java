package com.cubicguard.util;

import com.cubicguard.mixin.CommonPacketListenerConnectionAccessor;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

/** 玩家/连接工具：IP 提取等。 */
public final class PlayerUtils {
    private PlayerUtils() {}

    /** 从 ServerPlayer 提取 IP。 */
    public static String getIp(ServerPlayer player) {
        try {
            if (player == null || player.connection == null) return "";
            Connection conn = ((CommonPacketListenerConnectionAccessor) player.connection).cubicguard$getConnection();
            return getIpFromConnection(conn);
        } catch (Exception e) {
            return "";
        }
    }

    /** 从 ServerCommonPacketListenerImpl 提取 IP。 */
    public static String getIp(ServerCommonPacketListenerImpl handler) {
        try {
            if (handler == null) return "";
            Connection conn = ((CommonPacketListenerConnectionAccessor) handler).cubicguard$getConnection();
            return getIpFromConnection(conn);
        } catch (Exception e) {
            return "";
        }
    }

    /** 从登录阶段 handler 提取 IP。 */
    public static String getIp(ServerLoginPacketListenerImpl handler) {
        try {
            Connection conn = ((com.cubicguard.mixin.LoginConnectionAccessor) handler).cubicguard$getConnection();
            return getIpFromConnection(conn);
        } catch (Exception e) {
            return "";
        }
    }

    public static String getIpFromConnection(Connection conn) {
        try {
            if (conn == null) return "";
            SocketAddress addr = conn.getRemoteAddress();
            if (addr instanceof InetSocketAddress isa) {
                String host = isa.getAddress() != null ? isa.getAddress().getHostAddress() : isa.getHostString();
                return host == null ? "" : host;
            }
            String s = addr.toString();
            if (s.startsWith("/")) s = s.substring(1);
            int idx = s.lastIndexOf(':');
            return idx > 0 ? s.substring(0, idx) : s;
        } catch (Exception e) {
            return "";
        }
    }

    /** 规范化 IP（IPv6 本地等）。 */
    public static String normalizeIp(String ip) {
        if (ip == null || ip.isEmpty()) return ip;
        if (ip.equals("0:0:0:0:0:0:0:1") || ip.equals("::1")) return "127.0.0.1";
        return ip;
    }
}
