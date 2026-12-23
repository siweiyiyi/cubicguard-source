package com.cubicguard.auth;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.util.PlayerUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端密码认证（AuthMe 风格，纯服务端、原版客户端可用）。
 *
 * 流程：JOIN 后进入 pending 状态 → 冻结位置、拦截移动/聊天/指令 →
 * /register &lt;密码&gt; 或 /login &lt;密码&gt; → 解除 pending。
 *
 * 存储：config/cubicguard/data/accounts.txt
 * 格式：name|uuid|saltHex|hashHex|iterations|createdAt|lastLogin|lastIp
 * 只保存 PBKDF2-HMAC-SHA256 派生值，不保存明文。
 */
public final class AuthManager {
    private AuthManager() {}

    private static final Object LOCK = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, Account> ACCOUNTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_NOTIFY = new ConcurrentHashMap<>();
    private static final Map<String, Attempt> ATTEMPTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Session> SESSIONS = new ConcurrentHashMap<>();

    private static final int ITERATIONS = 210_000;
    private static final int KEY_BITS = 256;
    private static final int SALT_BYTES = 16;

    private record Account(String name, String uuid, String saltHex, String hashHex,
                           int iterations, long created, long lastLogin, String lastIp) {}

    private record Pending(Vec3 pos, long deadline, String ip) {}

    private record Session(String ip, long expires) {}

    private static final class Attempt {
        long windowStart;
        int failures;
        long lockUntil;
    }

    public static void init() {
        if (!CubicGuardConfig.authEnabled) return;
        load();
        CubicGuardServer.LOGGER.info("[CubicGuard] 密码认证启用：已注册账号 {} 个，超时 {}s，会话 {} 分钟",
                ACCOUNTS.size(), CubicGuardConfig.authTimeoutSeconds, CubicGuardConfig.authSessionMinutes);
    }

    public static boolean isEnabled() {
        return CubicGuardConfig.authEnabled;
    }

    public static boolean isPending(ServerPlayer player) {
        return player != null && isEnabled() && PENDING.containsKey(player.getUUID());
    }

    public static boolean isPending(ServerGamePacketListenerImpl handler) {
        try {
            return handler != null && isPending(handler.player);
        } catch (Exception e) {
            return false;
        }
    }

    /** 未认证时只允许这几条指令。 */
    public static boolean isAuthCommand(String commandName) {
        if (commandName == null) return false;
        String n = commandName.toLowerCase(Locale.ROOT);
        if (n.startsWith("/")) n = n.substring(1);
        return n.equals("login") || n.equals("register") || n.equals("logout");
    }

    public static void onJoin(ServerPlayer player) {
        if (!isEnabled()) return;
        String name = player.getGameProfile().getName();
        String ip = PlayerUtils.normalizeIp(PlayerUtils.getIp(player));
        String key = ip + "|" + name.toLowerCase(Locale.ROOT);

        Attempt attempt = ATTEMPTS.get(key);
        if (attempt != null && attempt.lockUntil > System.currentTimeMillis()) {
            long left = (attempt.lockUntil - System.currentTimeMillis()) / 1000;
            player.connection.disconnect(Component.literal(
                    "§c[CubicGuard] 该账号尝试次数过多，已临时锁定，请 " + left + " 秒后再试。"));
            return;
        }

        Session session = SESSIONS.get(player.getUUID());
        if (session != null && session.expires > System.currentTimeMillis()) {
            if (!CubicGuardConfig.authRequireIpMatch || session.ip.equals(ip)) {
                CubicGuardServer.LOGGER.info("[CubicGuard] 会话免登录：{}（IP {}）", name, ip);
                player.sendSystemMessage(Component.literal("§a[CubicGuard] 登录会话有效，已自动通过认证。"));
                return;
            }
        }

        Account account = ACCOUNTS.get(name.toLowerCase(Locale.ROOT));
        PENDING.put(player.getUUID(), new Pending(player.position(), System.currentTimeMillis()
                + CubicGuardConfig.authTimeoutSeconds * 1000L, ip));

        if (account == null) {
            if (!CubicGuardConfig.authAllowRegistration) {
                player.connection.disconnect(Component.literal(
                        "§c[CubicGuard] 本服未开放自助注册，请联系管理员开通账号。"));
                return;
            }
            player.sendSystemMessage(Component.literal(
                    "§e[CubicGuard] 首次进服请注册：§f/register <密码>§e（至少 "
                            + CubicGuardConfig.authMinPasswordLength + " 位，不能含空格）"));
        } else {
            player.sendSystemMessage(Component.literal(
                    "§e[CubicGuard] 请登录：§f/login <密码>§e（" + CubicGuardConfig.authTimeoutSeconds + " 秒内完成）"));
        }
    }

    public static void onLeave(UUID uuid) {
        PENDING.remove(uuid);
        LAST_NOTIFY.remove(uuid);
    }

    public static int register(ServerPlayer player, String password) {
        if (!isEnabled()) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 密码认证未启用。"));
            return 0;
        }
        if (!isPending(player)) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 你已通过认证，无需重复注册。"));
            return 0;
        }
        String name = player.getGameProfile().getName();
        String key = name.toLowerCase(Locale.ROOT);
        if (ACCOUNTS.containsKey(key)) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 该账号已注册，请使用 /login <密码>。"));
            return 0;
        }
        if (!CubicGuardConfig.authAllowRegistration) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 本服未开放自助注册。"));
            return 0;
        }
        String err = validatePassword(password);
        if (err != null) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] " + err));
            return 0;
        }
        String saltHex = randomSaltHex();
        String hashHex = hash(password, saltHex, ITERATIONS);
        long now = System.currentTimeMillis();
        Account account = new Account(name, player.getUUID().toString(), saltHex, hashHex,
                ITERATIONS, now, now, PlayerUtils.normalizeIp(PlayerUtils.getIp(player)));
        synchronized (LOCK) {
            ACCOUNTS.put(key, account);
            save();
        }
        PENDING.remove(player.getUUID());
        LAST_NOTIFY.remove(player.getUUID());
        clearAttempts(player);
        player.sendSystemMessage(Component.literal("§a[CubicGuard] 注册成功，已登录。下次进服使用 /login <密码>。"));
        CubicGuardServer.LOGGER.info("[CubicGuard] 新账号注册：{}（IP {}）", name, PlayerUtils.getIp(player));
        return 1;
    }

    public static int login(ServerPlayer player, String password) {
        if (!isEnabled()) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 密码认证未启用。"));
            return 0;
        }
        if (!isPending(player)) {
            player.sendSystemMessage(Component.literal("§a[CubicGuard] 你已通过认证。"));
            return 0;
        }
        String name = player.getGameProfile().getName();
        String key = name.toLowerCase(Locale.ROOT);
        String ip = PlayerUtils.normalizeIp(PlayerUtils.getIp(player));
        Attempt attempt = ATTEMPTS.computeIfAbsent(ip + "|" + key, k -> new Attempt());
        long now = System.currentTimeMillis();
        if (attempt.lockUntil > now) {
            player.connection.disconnect(Component.literal(
                    "§c[CubicGuard] 尝试次数过多，已临时锁定，请稍后再试。"));
            return 0;
        }
        Account account = ACCOUNTS.get(key);
        if (account == null) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 该账号未注册，请使用 /register <密码>。"));
            return 0;
        }
        if (password == null || !verify(password, account)) {
            if (now - attempt.windowStart > CubicGuardConfig.authLockMinutes * 60_000L) {
                attempt.windowStart = now;
                attempt.failures = 0;
            }
            attempt.failures++;
            if (attempt.failures >= CubicGuardConfig.authMaxAttempts) {
                attempt.lockUntil = now + CubicGuardConfig.authLockMinutes * 60_000L;
                player.connection.disconnect(Component.literal(
                        "§c[CubicGuard] 密码错误次数过多，账号临时锁定 "
                                + CubicGuardConfig.authLockMinutes + " 分钟。"));
                CubicGuardServer.LOGGER.warn("[CubicGuard] 登录锁定：{}（IP {}）", name, ip);
                return 0;
            }
            int left = CubicGuardConfig.authMaxAttempts - attempt.failures;
            CubicGuardServer.LOGGER.warn("[CubicGuard] 登录失败：{}（IP {}，剩余 {} 次）", name, ip, left);
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 密码错误，还可尝试 " + left + " 次。"));
            return 0;
        }
        if (account.uuid != null && !account.uuid.isEmpty()
                && !account.uuid.equalsIgnoreCase(player.getUUID().toString())) {
            player.sendSystemMessage(Component.literal("§c[CubicGuard] 账号 UUID 与当前登录身份不匹配，已拒绝。"));
            CubicGuardServer.LOGGER.warn("[CubicGuard] UUID 不匹配：{} 账号={} 当前={}",
                    name, account.uuid, player.getUUID());
            return 0;
        }
        if (account.uuid == null || account.uuid.isEmpty()) {
            account = new Account(account.name, player.getUUID().toString(), account.saltHex,
                    account.hashHex, account.iterations, account.created, account.lastLogin, account.lastIp);
            synchronized (LOCK) {
                ACCOUNTS.put(key, account);
            }
        }
        synchronized (LOCK) {
            ACCOUNTS.put(key, new Account(account.name, account.uuid, account.saltHex, account.hashHex,
                    account.iterations, account.created, now, ip));
            save();
        }
        PENDING.remove(player.getUUID());
        LAST_NOTIFY.remove(player.getUUID());
        ATTEMPTS.remove(ip + "|" + key);
        if (CubicGuardConfig.authSessionMinutes > 0) {
            SESSIONS.put(player.getUUID(), new Session(ip,
                    now + CubicGuardConfig.authSessionMinutes * 60_000L));
        }
        player.sendSystemMessage(Component.literal("§a[CubicGuard] 登录成功。"));
        CubicGuardServer.LOGGER.info("[CubicGuard] 登录成功：{}（IP {}）", name, ip);
        return 1;
    }

    public static int logout(ServerPlayer player) {
        if (!isEnabled()) return 0;
        if (!isPending(player)) {
            PENDING.put(player.getUUID(), new Pending(player.position(),
                    System.currentTimeMillis() + CubicGuardConfig.authTimeoutSeconds * 1000L,
                    PlayerUtils.normalizeIp(PlayerUtils.getIp(player))));
            SESSIONS.remove(player.getUUID());
            CubicGuardServer.LOGGER.info("[CubicGuard] 已登出：{}（IP {}）",
                    player.getGameProfile().getName(), PlayerUtils.normalizeIp(PlayerUtils.getIp(player)));
            player.sendSystemMessage(Component.literal("§e[CubicGuard] 已登出，请重新 /login <密码>。"));
        }
        return 1;
    }

    /** 清除某账号的登录失败计数与临时锁定，不删除账号。 */
    public static boolean adminReset(String rawName) {
        if (!isEnabled() || rawName == null || rawName.isEmpty()) return false;
        String key = rawName.toLowerCase(Locale.ROOT);
        synchronized (LOCK) {
            if (!ACCOUNTS.containsKey(key)) return false;
            ATTEMPTS.entrySet().removeIf(e -> e.getKey().endsWith("|" + key));
        }
        return true;
    }

    /** 彻底删除某账号（玩家下次需重新注册）。 */
    public static boolean adminDelete(String rawName) {
        if (!isEnabled() || rawName == null || rawName.isEmpty()) return false;
        String key = rawName.toLowerCase(Locale.ROOT);
        boolean removed;
        synchronized (LOCK) {
            removed = ACCOUNTS.remove(key) != null;
            if (removed) {
                ATTEMPTS.entrySet().removeIf(e -> e.getKey().endsWith("|" + key));
                save();
            }
        }
        return removed;
    }

    public static boolean adminSet(String rawName, String password) {
        if (!isEnabled() || rawName == null || rawName.isEmpty()) return false;
        if (validatePassword(password) != null) return false;
        String key = rawName.toLowerCase(Locale.ROOT);
        String saltHex = randomSaltHex();
        String hashHex = hash(password, saltHex, ITERATIONS);
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            Account old = ACCOUNTS.get(key);
            String uuid = old == null ? "" : old.uuid;
            String display = old == null ? rawName : old.name;
            ACCOUNTS.put(key, new Account(display, uuid, saltHex, hashHex, ITERATIONS,
                    old == null ? now : old.created, old == null ? 0 : old.lastLogin,
                    old == null ? "" : old.lastIp));
            save();
        }
        return true;
    }

    public static int registeredCount() {
        return ACCOUNTS.size();
    }

    public static void tick(MinecraftServer server) {
        if (!isEnabled() || PENDING.isEmpty()) return;
        long now = System.currentTimeMillis();
        long tick = server.getTickCount();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Pending p = PENDING.get(player.getUUID());
            if (p == null) continue;
            if (now >= p.deadline) {
                PENDING.remove(player.getUUID());
                player.connection.disconnect(Component.literal(
                        "§c[CubicGuard] 登录超时，请在 " + CubicGuardConfig.authTimeoutSeconds + " 秒内完成认证。"));
                continue;
            }
            player.setDeltaMovement(Vec3.ZERO);
            if (tick % 10 == 0) {
                player.teleportTo(p.pos.x, p.pos.y, p.pos.z);
            }
            if (tick % 100 == 0) {
                notifyPending(player);
            }
        }
    }

    public static void notifyPending(ServerPlayer player) {
        if (player == null) return;
        long now = System.currentTimeMillis();
        Long last = LAST_NOTIFY.get(player.getUUID());
        if (last != null && now - last < 3000) return;
        LAST_NOTIFY.put(player.getUUID(), now);
        Account account = ACCOUNTS.get(player.getGameProfile().getName().toLowerCase(Locale.ROOT));
        if (account == null) {
            player.sendSystemMessage(Component.literal(
                    "§c[CubicGuard] 请先注册：§f/register <密码>§c，注册后才能移动/聊天/使用指令。"));
        } else {
            player.sendSystemMessage(Component.literal(
                    "§c[CubicGuard] 请先登录：§f/login <密码>§c，登录后才能移动/聊天/使用指令。"));
        }
    }

    private static String validatePassword(String password) {
        if (password == null) return "密码不能为空。";
        if (password.length() < CubicGuardConfig.authMinPasswordLength) {
            return "密码至少 " + CubicGuardConfig.authMinPasswordLength + " 位。";
        }
        if (password.length() > 64) return "密码不能超过 64 位。";
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c < 0x21 || c > 0x7E) return "密码只能使用可见 ASCII 字符，且不能含空格。";
        }
        return null;
    }

    private static void clearAttempts(ServerPlayer player) {
        ATTEMPTS.remove(PlayerUtils.normalizeIp(PlayerUtils.getIp(player)) + "|"
                + player.getGameProfile().getName().toLowerCase(Locale.ROOT));
    }

    private static String randomSaltHex() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return HexFormat.of().formatHex(salt);
    }

    private static String hash(String password, String saltHex, int iterations) {
        try {
            byte[] salt = HexFormat.of().parseHex(saltHex);
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS);
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            spec.clearPassword();
            return HexFormat.of().formatHex(key);
        } catch (Exception e) {
            throw new IllegalStateException("password hash failed", e);
        }
    }

    private static boolean verify(String password, Account account) {
        try {
            String computed = hash(password, account.saltHex, account.iterations);
            return MessageDigest.isEqual(computed.getBytes(StandardCharsets.UTF_8),
                    account.hashHex.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    private static Path file() {
        return Path.of("config", "cubicguard", "data", "accounts.txt");
    }

    private static void load() {
        ACCOUNTS.clear();
        Path f = file();
        if (!Files.exists(f)) return;
        try {
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            for (String line : lines) {
                if (line == null || line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 5) continue;
                try {
                    String name = p[0];
                    String uuid = p[1];
                    String salt = p[2];
                    String hash = p[3];
                    int iter = Integer.parseInt(p[4]);
                    long created = p.length > 5 ? Long.parseLong(p[5]) : 0;
                    long last = p.length > 6 ? Long.parseLong(p[6]) : 0;
                    String ip = p.length > 7 ? p[7] : "";
                    ACCOUNTS.put(name.toLowerCase(Locale.ROOT),
                            new Account(name, uuid, salt, hash, iter, created, last, ip));
                } catch (Exception rowError) {
                    CubicGuardServer.LOGGER.warn("[CubicGuard] 忽略损坏的账号行：{}", line);
                }
            }
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 读取账号文件失败", e);
        }
    }

    private static void save() {
        Path f = file();
        try {
            Files.createDirectories(f.getParent());
            List<String> lines = new ArrayList<>();
            lines.add("# CubicGuard accounts: name|uuid|salt|hash|iterations|created|lastLogin|lastIp");
            for (Account a : ACCOUNTS.values()) {
                lines.add(String.join("|", a.name, a.uuid == null ? "" : a.uuid,
                        a.saltHex, a.hashHex, String.valueOf(a.iterations),
                        String.valueOf(a.created), String.valueOf(a.lastLogin),
                        a.lastIp == null ? "" : a.lastIp));
            }
            Path tmp = f.resolveSibling("accounts.txt.tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailed) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 写入账号文件失败", e);
        }
    }
}
