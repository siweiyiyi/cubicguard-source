package com.cubicguard.observe;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 观察列表：影响等级较高的解封玩家进入观察，禁用放置爆炸物与部分指令。
 */
public final class ObservationManager {
    private ObservationManager() {}

    public static class ObserveRecord {
        public UUID uuid;
        public String name;
        public String level;    // MEDIUM / HIGH
        public String reason;
        public long createdAt;
    }

    private static final Map<UUID, ObserveRecord> OBSERVE = new ConcurrentHashMap<>();
    private static final Path OBS_FILE = CubicGuardConfig.DATA_DIR.resolve("observation.txt");

    public static void init() {
        load();
    }

    public static void add(UUID uuid, String name, String level, String reason) {
        ObserveRecord r = new ObserveRecord();
        r.uuid = uuid;
        r.name = name;
        r.level = level;
        r.reason = reason;
        r.createdAt = System.currentTimeMillis();
        OBSERVE.put(uuid, r);
        save();
        CubicGuardServer.LOGGER.warn("[CubicGuard] {} 已列入观察列表（{}）：{}", name, level, reason);
    }

    public static void remove(UUID uuid) {
        OBSERVE.remove(uuid);
        save();
    }

    public static boolean isObserved(UUID uuid) {
        ObserveRecord r = OBSERVE.get(uuid);
        return r != null && !"LOW".equals(r.level);
    }

    public static ObserveRecord get(UUID uuid) {
        return OBSERVE.get(uuid);
    }

    /** 是否禁用爆炸物（观察中默认禁用）。 */
    public static boolean blocksExplosives(UUID uuid) {
        return CubicGuardConfig.observeBlockExplosives && isObserved(uuid);
    }

    public static boolean blocksCommands(UUID uuid) {
        return CubicGuardConfig.observeBlockCommands && isObserved(uuid);
    }

    public static Map<UUID, ObserveRecord> all() {
        return OBSERVE;
    }

    public static void save() {
        try {
            if (!Files.exists(CubicGuardConfig.DATA_DIR)) Files.createDirectories(CubicGuardConfig.DATA_DIR);
            StringBuilder sb = new StringBuilder("# CubicGuard 观察列表 (uuid|name|level|reason|created)\n");
            for (ObserveRecord r : OBSERVE.values()) {
                sb.append(r.uuid).append('|').append(r.name.replace('|', '/')).append('|')
                  .append(r.level).append('|').append(r.reason.replace('|', '/')).append('|')
                  .append(r.createdAt).append('\n');
            }
            Files.writeString(OBS_FILE, sb.toString());
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 观察列表保存失败", e);
        }
    }

    public static void load() {
        OBSERVE.clear();
        try {
            if (!Files.exists(OBS_FILE)) return;
            for (String line : Files.readAllLines(OBS_FILE)) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 5) continue;
                try {
                    ObserveRecord r = new ObserveRecord();
                    r.uuid = UUID.fromString(p[0]);
                    r.name = p[1];
                    r.level = p[2];
                    r.reason = p[3];
                    r.createdAt = Long.parseLong(p[4]);
                    OBSERVE.put(r.uuid, r);
                } catch (Exception ignored) {}
            }
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 观察列表加载失败", e);
        }
    }
}
