package com.cubicguard.appeal;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.ban.BanManager;
import com.cubicguard.core.ViolationLogManager;
import com.cubicguard.observe.ObservationManager;
import com.cubicguard.restrict.RestrictedModeManager;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 申诉解封流程：
 * 1) 违禁玩家进服受限（不能移动/使用/挖掘）；
 * 2) 上传证据：客户端违规数据 + 模组列表 + 录屏（三选二）；
 * 3) 机器审核（违禁时段日志核对）；
 * 4) 管理员（3 级 OP+）AI 判断分析 → 给出影响等级 → 批准解封；
 * 5) 影响等级较高 → 列入观察列表（禁用爆炸物/部分指令）。
 */
public final class AppealManager {
    private AppealManager() {}

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public static class Appeal {
        public UUID uuid;
        public String name;
        public String reason;
        public String evidencePath;   // 证据目录
        public String status;         // SUBMITTED / REVIEWED / APPROVED / REJECTED
        public String impactLevel;    // LOW / MEDIUM / HIGH
        public String adminName;
        public String adminComment;
        public long createdAt;
    }

    private static final Map<UUID, Appeal> APPEALS = new ConcurrentHashMap<>();
    private static Path APPEAL_DIR = Path.of(CubicGuardConfig.appealEvidenceDir);

    public static void init() {
        APPEAL_DIR = Path.of(CubicGuardConfig.appealEvidenceDir);
        load();
    }

    public static boolean isEnabled() {
        return CubicGuardConfig.appealEnabled;
    }

    /** 提交申诉：需已上传至少 2 项证据。返回错误信息（null=成功）。 */
    public static String submit(ServerPlayer player, String reason) {
        if (!isEnabled()) return "申诉功能未启用";
        UUID uuid = player.getUUID();
        Appeal existing = APPEALS.get(uuid);
        if (existing != null && (existing.status.equals("SUBMITTED") || existing.status.equals("REVIEWED"))) {
            return "已有待处理申诉，请耐心等待管理员审核。";
        }
        Path p = APPEAL_DIR.resolve(player.getGameProfile().getName());
        if (!Files.exists(p)) {
            try { Files.createDirectories(p); } catch (IOException e) {
                return "证据目录创建失败：" + e.getMessage();
            }
        }
        int evCount = 0;
        try (var stream = Files.list(p)) {
            evCount = (int) stream.filter(Files::isRegularFile).count();
        } catch (IOException e) {
            return "证据目录读取失败：" + e.getMessage();
        }
        if (evCount < CubicGuardConfig.appealEvidenceMin) {
            return "证据不足：请上传至少 " + CubicGuardConfig.appealEvidenceMin + " 项证据（客户端违规数据/模组列表/录屏 三选二）到目录 " + p;
        }
        Appeal a = new Appeal();
        a.uuid = uuid;
        a.name = player.getGameProfile().getName();
        a.reason = reason == null || reason.isBlank() ? "（未填写）" : reason;
        a.evidencePath = p.toString();
        a.status = "SUBMITTED";
        a.createdAt = System.currentTimeMillis();
        APPEALS.put(uuid, a);
        save();
        return "申诉已提交，机器审核中，请等待管理员处理。";
    }

    /** 机器审核：核对违禁日志。返回审核结论。 */
    public static String autoReview(ServerPlayer admin, String playerName) {
        Appeal a = findByName(playerName);
        if (a == null) return "未找到该玩家的申诉。";
        String logs = ViolationLogManager.extractForPlayer(playerName, 20);
        a.status = "REVIEWED";
        save();
        return "机器审核完成（违禁时段日志）：\n" + logs + "\n请根据 AI 分析给出影响等级（/cubicguard appeal approve <玩家> <LOW|MEDIUM|HIGH> [备注]）。";
    }

    /** 管理员审批解封（3 级 OP+）。impact 为影响等级。 */
    public static String approve(ServerPlayer admin, String playerName, String impact, String comment) {
        if (!isEnabled()) return "申诉功能未启用";
        if (!hasAdminLevel(admin)) return "权限不足：需要 3 级 OP 及以上。";
        Appeal a = findByName(playerName);
        if (a == null) return "未找到该玩家的申诉。";
        if (!impact.equals("LOW") && !impact.equals("MEDIUM") && !impact.equals("HIGH")) {
            return "影响等级必须为 LOW/MEDIUM/HIGH。";
        }
        a.impactLevel = impact;
        a.adminName = admin.getGameProfile().getName();
        a.adminComment = comment == null ? "" : comment;
        a.status = "APPROVED";
        // 解封（PACKET 类型不可用此通道）
        String ip = com.cubicguard.util.PlayerUtils.getIp(admin);
        BanManager.adminApprove(a.uuid, ip, "申诉批准，影响等级 " + impact);
        // 解除受限
        if (admin.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            ServerPlayer target = sl.getServer().getPlayerList().getPlayer(a.uuid);
            if (target != null) RestrictedModeManager.remove(a.uuid);
        }
        save();
        // 影响等级高 → 观察列表
        if ("HIGH".equals(impact) || "MEDIUM".equals(impact)) {
            ObservationManager.add(a.uuid, a.name, impact, "申诉解封后观察（原因：" + a.reason + "）");
        }
        return "已批准解封 " + playerName + "（影响等级 " + impact + "）。" + ("HIGH".equals(impact) ? "已列入观察列表，禁用爆炸物与部分指令。" : "");
    }

    /** 拒绝申诉。 */
    public static String reject(ServerPlayer admin, String playerName, String comment) {
        if (!hasAdminLevel(admin)) return "权限不足：需要 3 级 OP 及以上。";
        Appeal a = findByName(playerName);
        if (a == null) return "未找到该玩家的申诉。";
        a.status = "REJECTED";
        a.adminName = admin.getGameProfile().getName();
        a.adminComment = comment == null ? "" : comment;
        save();
        return "已拒绝 " + playerName + " 的申诉。";
    }

    public static boolean hasAdminLevel(ServerPlayer player) {
        return com.cubicguard.command.CubicGuardCommand.isAdminLevel(player, CubicGuardConfig.appealAdminLevel);
    }

    public static Appeal findByName(String name) {
        for (Appeal a : APPEALS.values()) {
            if (a.name.equalsIgnoreCase(name)) return a;
        }
        return null;
    }

    public static String status(ServerPlayer player) {
        Appeal a = APPEALS.get(player.getUUID());
        if (a == null) return "你当前没有申诉记录。";
        return "申诉状态：" + a.status + "\n原因：" + a.reason + "\n影响等级：" + (a.impactLevel == null ? "未评估" : a.impactLevel)
                + "\n管理员：" + (a.adminName == null ? "未处理" : a.adminName)
                + (a.adminComment == null || a.adminComment.isEmpty() ? "" : "\n备注：" + a.adminComment);
    }

    public static void save() {
        try {
            if (!Files.exists(APPEAL_DIR.getParent())) Files.createDirectories(APPEAL_DIR.getParent());
            Path f = APPEAL_DIR.resolve("appeals.txt");
            StringBuilder sb = new StringBuilder("# CubicGuard 申诉记录 (uuid|name|reason|status|impact|admin|comment|created)\n");
            for (Appeal a : APPEALS.values()) {
                sb.append(a.uuid).append('|').append(a.name.replace('|', '/')).append('|')
                  .append(a.reason.replace('|', '/')).append('|').append(a.status).append('|')
                  .append(a.impactLevel == null ? "-" : a.impactLevel).append('|')
                  .append(a.adminName == null ? "-" : a.adminName).append('|')
                  .append((a.adminComment == null ? "" : a.adminComment).replace('|', '/')).append('|')
                  .append(a.createdAt).append('\n');
            }
            Files.writeString(f, sb.toString());
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 申诉记录保存失败", e);
        }
    }

    public static void load() {
        APPEALS.clear();
        try {
            Path f = APPEAL_DIR.resolve("appeals.txt");
            if (!Files.exists(f)) return;
            for (String line : Files.readAllLines(f)) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 8) continue;
                Appeal a = new Appeal();
                try {
                    a.uuid = UUID.fromString(p[0]);
                    a.name = p[1];
                    a.reason = p[2];
                    a.status = p[3];
                    a.impactLevel = "-".equals(p[4]) ? null : p[4];
                    a.adminName = "-".equals(p[5]) ? null : p[5];
                    a.adminComment = p[6];
                    a.createdAt = Long.parseLong(p[7]);
                    APPEALS.put(a.uuid, a);
                } catch (Exception ignored) {}
            }
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 申诉记录加载失败", e);
        }
    }
}
