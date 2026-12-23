package com.cubicguard.ban;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.util.PlayerUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 封禁管理。
 * 类型：LOCATE（位置请求/指令，IP 阶梯封禁）、EXPLOSION（爆炸）、PACKET（作弊包 → IP 永久封禁，仅投票解封）。
 * 数据持久化 data/bans.txt。
 */
public final class BanManager {
    private BanManager() {}

    public static final Path BAN_FILE = CubicGuardConfig.DATA_DIR.resolve("bans.txt");

    public static final String TYPE_LOCATE = "LOCATE";
    public static final String TYPE_EXPLOSION = "EXPLOSION";
    public static final String TYPE_PACKET = "PACKET"; // 包作弊：IP 永久封禁，不可直接解封，仅投票

    public static final Map<String, BanRecord> BANS = new ConcurrentHashMap<>();

    public static class BanRecord {
        public String key;           // IP 或 UUID 字符串
        public String type;          // LOCATE / EXPLOSION / PACKET
        public String playerName;
        public String reason;
        public long expiryEpochMs;   // 0 = 永久
        public boolean voteOnly;     // true = 仅可通过投票解封
        public long createdAt;

        public BanRecord() {}

        public BanRecord(String key, String type, String playerName, String reason, long expiryEpochMs, boolean voteOnly) {
            this.key = key;
            this.type = type;
            this.playerName = playerName == null ? "" : playerName;
            this.reason = reason == null ? "" : reason;
            this.expiryEpochMs = expiryEpochMs;
            this.voteOnly = voteOnly;
            this.createdAt = System.currentTimeMillis();
        }

        public boolean isActive() {
            return expiryEpochMs == 0 || expiryEpochMs > System.currentTimeMillis();
        }
    }

    public static void init() {
        load();
        CubicGuardServer.LOGGER.info("[CubicGuard] 封禁管理已加载（{} 条记录）", BANS.size());
    }

    /** 阶梯封禁（位置请求/爆炸类）。按违规次数累加时长。 */
    public static void applyStageBan(String ip, String playerName, String reason) {
        if (!CubicGuardConfig.ipBanEnabled) return;
        ip = PlayerUtils.normalizeIp(ip);
        if (ip.isEmpty()) return;
        int stage = getBanStage(ip);
        long expiry = computeStageExpiry(stage);
        BanRecord rec = new BanRecord(ip, TYPE_LOCATE, playerName, reason, expiry, false);
        BANS.put(ip, rec);
        // 同时按 UUID 记录（同 UUID 拦截）
        save();
        CubicGuardServer.LOGGER.warn("[CubicGuard] IP 阶梯封禁 第{}次: {} ({}) 时长={}", stage, ip, playerName, expiry == 0 ? "永久" : (expiry - System.currentTimeMillis()) / 86400000L + "天");
    }

    /** 爆炸封禁（4 小时）。 */
    public static void applyExplosionBan(String ip, String playerName, String reason) {
        if (!CubicGuardConfig.ipBanEnabled) return;
        ip = PlayerUtils.normalizeIp(ip);
        if (ip.isEmpty()) return;
        BanRecord rec = new BanRecord(ip, TYPE_EXPLOSION, playerName, reason, System.currentTimeMillis() + 4L * 3600_000L, false);
        BANS.put(ip, rec);
        save();
        CubicGuardServer.LOGGER.warn("[CubicGuard] 爆炸违规封禁 4 小时: {} ({})", ip, playerName);
    }

    /** 作弊包拦截：IP 永久封禁（不可解封，仅投票）。 */
    public static void applyPacketBan(String ip, String playerName, String reason) {
        applyPacketBan(ip, null, playerName, reason);
    }

    /** Packet ban: record IP and UUID, log once per active record. */
    public static void applyPacketBan(String ip, UUID uuid, String playerName, String reason) {
        if (!CubicGuardConfig.packetGuardEnabled) return;
        ip = PlayerUtils.normalizeIp(ip);
        if (ip.isEmpty()) return;
        BanRecord existing = BANS.get(ip);
        boolean already = existing != null && TYPE_PACKET.equals(existing.type) && existing.isActive();
        if (!already) {
            BanRecord rec = new BanRecord(ip, TYPE_PACKET, playerName, reason, 0, true);
            BANS.put(ip, rec);
            CubicGuardServer.LOGGER.error("[CubicGuard] packet ban -> IP permanent ban: {} ({}) reason={}", ip, playerName, reason);
        }
        if (uuid != null) {
            recordUuidBan(uuid, ip, TYPE_PACKET, playerName, reason, true);
        }
        save();
    }
    /** 按 UUID 记录封禁（用于同 UUID 拦截与进服判断）。 */
    public static void recordUuidBan(UUID uuid, String ip, String type, String playerName, String reason, boolean permanent) {
        if (uuid == null) return;
        BanRecord rec = new BanRecord(uuid.toString(), type, playerName, reason, permanent ? 0 : computeStageExpiry(getBanStage(ip)), false);
        BANS.put(uuid.toString(), rec);
    }

    /** 当前封禁次数（IP 记录数，含已过期，用于阶梯累加）。 */
    public static int getBanStage(String ip) {
        ip = PlayerUtils.normalizeIp(ip);
        int stage = 0;
        for (BanRecord r : BANS.values()) {
            if (r.key.equals(ip) && TYPE_LOCATE.equals(r.type)) stage++;
        }
        return stage + 1; // 本次是第 stage+1 次
    }

    public static long computeStageExpiry(int stage) {
        long now = System.currentTimeMillis();
        long day = 86400000L;
        return switch (stage) {
            case 1 -> now + CubicGuardConfig.banStage1Days * day;
            case 2 -> now + CubicGuardConfig.banStage2Days * day;
            case 3 -> now + CubicGuardConfig.banStage3Days * day;
            case 4 -> now + CubicGuardConfig.banStage4Days * day;
            case 5 -> now + CubicGuardConfig.banStage5Days * day;
            case 6 -> now + CubicGuardConfig.banStage6Days * day;
            default -> 0; // 第 7 次起永久
        };
    }

    /** 是否处于封禁中（IP 或 UUID）。返回 null 表示未封禁。 */
    public static BanRecord getActiveBan(String ip, UUID uuid) {
        ip = PlayerUtils.normalizeIp(ip);
        BanRecord r = BANS.get(ip);
        if (r != null && r.isActive()) return r;
        if (uuid != null) {
            r = BANS.get(uuid.toString());
            if (r != null && r.isActive()) return r;
        }
        return null;
    }

    /** 是否 PACKET 永久封禁（仅投票可解）。 */
    public static boolean isPacketPermanentBan(String ip) {
        return isPacketPermanentBan(ip, null);
    }

    /** Permanent packet ban check over IP and UUID. */
    public static boolean isPacketPermanentBan(String ip, UUID uuid) {
        ip = PlayerUtils.normalizeIp(ip);
        BanRecord r = BANS.get(ip);
        if (r != null && TYPE_PACKET.equals(r.type) && r.isActive()) return true;
        if (uuid != null) {
            r = BANS.get(uuid.toString());
            if (r != null && TYPE_PACKET.equals(r.type) && r.isActive()) return true;
        }
        return false;
    }

    /** 投票解封：清除 PACKET 封禁（IP + UUID 关联记录）。 */
    public static void voteUnban(String ip, String note) {
        ip = PlayerUtils.normalizeIp(ip);
        BanRecord r = BANS.get(ip);
        if (r != null && TYPE_PACKET.equals(r.type)) {
            r.expiryEpochMs = 0;
            r.reason = r.reason + " [已由全服投票解封" + (note == null || note.isEmpty() ? "" : "：" + note) + "]";
            r.voteOnly = false;
            // 改为已解封标记：expiry 置 1（非永久但已过去）
            r.expiryEpochMs = System.currentTimeMillis() - 1;
            BANS.put(ip, r);
        }
        // 清除该 IP 关联的 UUID 记录（重名匹配：playerName 相同且类型 PACKET）
        for (Map.Entry<String, BanRecord> e : BANS.entrySet()) {
            if (e.getValue().type.equals(TYPE_PACKET) && !e.getKey().equals(ip) && e.getValue().reason.contains(r != null ? r.playerName : "\u0000")) {
                e.getValue().expiryEpochMs = System.currentTimeMillis() - 1;
            }
        }
        save();
        CubicGuardServer.LOGGER.info("[CubicGuard] 全服投票通过，已解封 IP {}", ip);
    }

    /** 管理员审批解封（申诉流程，不适用于 PACKET 类型）。 */
    public static void adminApprove(UUID uuid, String ip, String note) {
        if (uuid != null) {
            BanRecord r = BANS.get(uuid.toString());
            if (r != null && !r.voteOnly) {
                r.expiryEpochMs = 0;
                r.reason = (r.reason == null ? "" : r.reason) + " [已由管理员审批解封" + (note == null || note.isEmpty() ? "" : "：" + note) + "]";
                r.expiryEpochMs = System.currentTimeMillis() - 1;
                BANS.put(uuid.toString(), r);
            }
        }
        if (ip != null && !ip.isEmpty()) {
            ip = PlayerUtils.normalizeIp(ip);
            BanRecord r = BANS.get(ip);
            if (r != null && !r.voteOnly) {
                r.expiryEpochMs = System.currentTimeMillis() - 1;
                BANS.put(ip, r);
            }
        }
        save();
    }

    public static List<BanRecord> listActive() {
        List<BanRecord> out = new CopyOnWriteArrayList<>();
        for (BanRecord r : BANS.values()) {
            if (r.isActive()) out.add(r);
        }
        return out;
    }

    public static void load() {
        BANS.clear();
        try {
            if (!Files.exists(BAN_FILE)) return;
            List<String> lines = Files.readAllLines(BAN_FILE);
            for (String line : lines) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 6) continue;
                try {
                    BanRecord r = new BanRecord();
                    r.key = p[0];
                    r.type = p[1];
                    r.playerName = p[2];
                    r.reason = p[3];
                    r.expiryEpochMs = Long.parseLong(p[4]);
                    r.voteOnly = Boolean.parseBoolean(p[5]);
                    r.createdAt = p.length > 6 ? Long.parseLong(p[6]) : 0;
                    BANS.put(r.key, r);
                } catch (NumberFormatException ignored) {}
            }
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 封禁数据加载失败", e);
        }
    }

    public static void save() {
        try {
            if (!Files.exists(CubicGuardConfig.DATA_DIR)) Files.createDirectories(CubicGuardConfig.DATA_DIR);
            StringBuilder sb = new StringBuilder("# CubicGuard 封禁记录 (key|type|player|reason|expiry|voteOnly|created)\n");
            for (BanRecord r : BANS.values()) {
                sb.append(r.key).append('|').append(r.type).append('|')
                  .append(r.playerName.replace('|', '/')).append('|')
                  .append(r.reason.replace('|', '/')).append('|')
                  .append(r.expiryEpochMs).append('|').append(r.voteOnly).append('|')
                  .append(r.createdAt).append('\n');
            }
            Files.writeString(BAN_FILE, sb.toString());
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 封禁数据保存失败", e);
        }
    }
}
