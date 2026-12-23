package com.cubicguard.rep;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 信誉分管理（黑屋局机制）。
 * 每次违规 -20；击杀其他违规玩家（信誉分<100，非观察者） +5。
 * <=80 进入黑屋局。数据持久化 data/reputation.txt。
 */
public final class ReputationManager {
    private ReputationManager() {}

    public static final Path REP_FILE = CubicGuardConfig.DATA_DIR.resolve("reputation.txt");
    private static final ConcurrentMap<UUID, Integer> REP = new ConcurrentHashMap<>();

    public static void init() {
        load();
    }

    public static int getRep(UUID uuid) {
        return REP.getOrDefault(uuid, CubicGuardConfig.reputationStart);
    }

    public static int addRep(UUID uuid, int delta) {
        int cur = getRep(uuid);
        int next = Math.max(0, Math.min(CubicGuardConfig.reputationMax, cur + delta));
        REP.put(uuid, next);
        save();
        return next;
    }

    public static void setRep(UUID uuid, int value) {
        int next = Math.max(0, Math.min(CubicGuardConfig.reputationMax, value));
        REP.put(uuid, next);
        save();
    }

    /** 是否处于黑屋局：信誉分 <= 阈值。 */
    public static boolean isBlackRoom(UUID uuid) {
        return getRep(uuid) <= CubicGuardConfig.reputationThreshold;
    }

    /** 是否为可赎罪击杀目标（违规玩家）：信誉分 <100 即视为违规玩家，不限制是哪一个玩家。 */
    public static boolean isViolatingPlayer(UUID uuid, String name) {
        return getRep(uuid) < CubicGuardConfig.reputationMax;
    }

    public static ConcurrentMap<UUID, Integer> all() {
        return REP;
    }

    public static void save() {
        try {
            if (!Files.exists(CubicGuardConfig.DATA_DIR)) Files.createDirectories(CubicGuardConfig.DATA_DIR);
            StringBuilder sb = new StringBuilder("# CubicGuard 信誉分 (uuid|score)\n");
            REP.forEach((uuid, score) -> sb.append(uuid).append('|').append(score).append('\n'));
            Files.writeString(REP_FILE, sb.toString());
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 信誉分保存失败", e);
        }
    }

    public static void load() {
        REP.clear();
        try {
            if (!Files.exists(REP_FILE)) return;
            for (String line : Files.readAllLines(REP_FILE)) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\\|");
                if (p.length < 2) continue;
                try {
                    REP.put(UUID.fromString(p[0]), Integer.parseInt(p[1]));
                } catch (Exception ignored) {}
            }
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 信誉分加载失败", e);
        }
    }
}
