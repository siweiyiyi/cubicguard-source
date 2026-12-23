package com.cubicguard.core;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.util.PlayerUtils;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 违禁时段日志：所有违规事件持久化到 config/cubicguard/logs/violations.txt，
 * 供申诉展示与管理员审计。
 */
public final class ViolationLogManager {
    private ViolationLogManager() {}

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static Path LOG_FILE = Path.of(CubicGuardConfig.violationLogDir, "violations.txt");

    public static void init() {
        // 无初始化动作；目录在首次记录时创建
    }

    public static void record(ServerPlayer player, String type, String detail) {
        record(player, type, detail, player == null ? null : player.position().x() + "," + player.position().y() + "," + player.position().z());
    }

    public static void record(ServerPlayer player, String type, String detail, String pos) {
        if (!CubicGuardConfig.violationLogEnabled) return;
        try {
            LOG_FILE = Path.of(CubicGuardConfig.violationLogDir, "violations.txt");
            if (!Files.exists(LOG_FILE.getParent())) Files.createDirectories(LOG_FILE.getParent());
            String name = player == null ? "?" : player.getGameProfile().getName();
            String ip = player == null ? "" : PlayerUtils.getIp(player);
            String uuid = player == null ? "" : player.getUUID().toString();
            String line = LocalDateTime.now().format(FMT) + " | " + name + " | " + uuid + " | " + ip
                    + " | " + type + " | " + detail + " | " + (pos == null ? "-" : pos) + "\n";
            Files.writeString(LOG_FILE, line, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 违规日志写入失败", e);
        }
    }

    /** 提取某玩家最近 N 条违禁日志（供申诉展示）。 */
    public static String extractForPlayer(String playerName, int maxLines) {
        try {
            LOG_FILE = Path.of(CubicGuardConfig.violationLogDir, "violations.txt");
            if (!Files.exists(LOG_FILE)) return "（无违禁日志）";
            var lines = Files.readAllLines(LOG_FILE);
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (int i = lines.size() - 1; i >= 0 && count < maxLines; i--) {
                String l = lines.get(i);
                if (l.contains(playerName)) {
                    sb.append(l).append('\n');
                    count++;
                }
            }
            return sb.length() == 0 ? "（该玩家无违禁日志）" : sb.toString();
        } catch (IOException e) {
            return "（日志读取失败）";
        }
    }
}
