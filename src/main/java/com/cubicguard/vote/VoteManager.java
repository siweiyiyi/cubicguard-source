package com.cubicguard.vote;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.ban.BanManager;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 投票解封机制（v1.2.0）：
 * - PACKET 永久封禁（作弊包/IP 封禁）只能通过全服投票解封；
 * - 仅 4 级 OP（COMMANDS_OWNER）或控制台可发起；
 * - 服务器在线人数 >= 3 才可发起；
 * - 在线玩家 4/5（80%）同意即通过；
 * - 投票时限 24 小时，超时作废。
 */
public final class VoteManager {
    private VoteManager() {}

    public static class VoteState {
        public String targetIp = "";
        public String targetName = "";
        public String reason = "";
        public String starterName = "";
        public int baseCount = 0;           // 发起时在线人数
        public long startMs = 0;
        public final Set<UUID> yes = new HashSet<>();
        public final Set<UUID> no = new HashSet<>();
        public boolean finished = false;
        public String result = "";          // PASSED / FAILED / EXPIRED
    }

    private static VoteState current = null;
    private static final Path VOTE_FILE = CubicGuardConfig.DATA_DIR.resolve("votes.txt");

    public static void init() {
        load();
    }

    /** 发起投票。starter 为 null 表示控制台。返回错误信息（null=成功）。 */
    public static String start(MinecraftServer server, ServerPlayer starter, String playerName) {
        if (!CubicGuardConfig.voteUnbanEnabled) return "投票解封功能未启用";
        if (current != null && !current.finished) return "已存在进行中的投票，请等待结束。";
        BanManager.BanRecord ban = findPacketBanByName(server, playerName);
        if (ban == null) return "未找到 " + playerName + " 的 PACKET 永久封禁记录（只有此类封禁可投票解封）。";
        if (starter != null && !isOp4(starter)) return "权限不足：只有 4 级 OP 或控制台可以发起解封投票。";
        int online = server.getPlayerList().getPlayers().size();
        if (online < CubicGuardConfig.voteUnbanMinOnline) {
            return "在线人数不足：当前 " + online + " 人，至少需要 " + CubicGuardConfig.voteUnbanMinOnline + " 人才能发起投票。";
        }
        VoteState v = new VoteState();
        v.targetIp = ban.key;
        v.targetName = playerName;
        v.reason = ban.reason;
        v.starterName = starter == null ? "控制台" : starter.getGameProfile().getName();
        v.baseCount = online;
        v.startMs = System.currentTimeMillis();
        current = v;
        save();
        broadcast(server, "§e[CubicGuard] " + v.starterName + " 发起解封投票：解除 " + playerName
                + " 的 PACKET 永久封禁（原因：" + ban.reason + "）。\n"
                + "§e输入 /cubicguard vote yes 同意 或 /cubicguard vote no 反对。需要 4/5（" + requiredYes(v) + "/" + v.baseCount + "）在线玩家同意。");
        return null;
    }

    /** 投票。 */
    public static String vote(ServerPlayer player, boolean yes) {
        if (current == null || current.finished) return "当前没有进行中的投票。";
        UUID uuid = player.getUUID();
        if (yes) {
            current.yes.add(uuid);
            current.no.remove(uuid);
        } else {
            current.no.add(uuid);
            current.yes.remove(uuid);
        }
        save();
        player.sendSystemMessage(Component.literal("§a[CubicGuard] 已投票：" + (yes ? "同意" : "反对")
                + "（同意 " + current.yes.size() + "/" + current.baseCount + "）"));
        return null;
    }

    public static String status() {
        if (current == null || current.finished) return "当前没有进行中的投票。";
        return "投票进行中：解封 " + current.targetName + "（原因：" + current.reason + "）\n"
                + "同意 " + current.yes.size() + "/" + current.baseCount + "，需要 " + requiredYes(current) + " 票。"
                + "发起人：" + current.starterName;
    }

    private static int requiredYes(VoteState v) {
        return (int) Math.ceil(v.baseCount * CubicGuardConfig.voteUnbanRatio);
    }

    /** 每 tick 判定。 */
    public static void tick(MinecraftServer server) {
        if (current == null || current.finished) return;
        VoteState v = current;
        // 超时
        if (System.currentTimeMillis() - v.startMs > CubicGuardConfig.voteUnbanTimeoutMs) {
            v.finished = true;
            v.result = "EXPIRED";
            broadcast(server, "§c[CubicGuard] 解封投票超时，已作废。");
            save();
            return;
        }
        // 统计在线玩家投票
        int required = requiredYes(v);
        int online = server.getPlayerList().getPlayers().size();
        int decided = v.yes.size() + v.no.size();
        if (v.yes.size() >= required) {
            v.finished = true;
            v.result = "PASSED";
            BanManager.voteUnban(v.targetIp, "全服投票通过（" + v.yes.size() + "/" + online + " 同意）");
            broadcast(server, "§a[CubicGuard] 解封投票通过！已解除 " + v.targetName + " 的永久封禁（同意 "
                    + v.yes.size() + "/" + online + "）。");
            save();
        } else if (decided >= online && online > 0 && v.yes.size() < required) {
            v.finished = true;
            v.result = "FAILED";
            broadcast(server, "§c[CubicGuard] 解封投票未通过（同意 " + v.yes.size() + "/" + online + "，未达 4/5）。");
            save();
        }
    }

    private static void broadcast(MinecraftServer server, String msg) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.sendSystemMessage(Component.literal(msg));
        }
        CubicGuardServer.LOGGER.info("[CubicGuard] {}", msg);
    }

    private static boolean isOp4(ServerPlayer player) {
        return player.hasPermissions(4);
    }

    /** 按玩家名查找 PACKET 永久封禁。 */
    private static BanManager.BanRecord findPacketBanByName(MinecraftServer server, String name) {
        for (BanManager.BanRecord r : BanManager.listActive()) {
            if (BanManager.TYPE_PACKET.equals(r.type) && r.playerName.equalsIgnoreCase(name)) return r;
        }
        return null;
    }

    public static void save() {
        try {
            if (!Files.exists(CubicGuardConfig.DATA_DIR)) Files.createDirectories(CubicGuardConfig.DATA_DIR);
            StringBuilder sb = new StringBuilder("# CubicGuard 投票状态 (ip|name|reason|starter|base|start|finished|result)\n");
            if (current != null) {
                sb.append(current.targetIp).append('|').append(current.targetName.replace('|', '/')).append('|')
                  .append(current.reason.replace('|', '/')).append('|')
                  .append(current.starterName.replace('|', '/')).append('|')
                  .append(current.baseCount).append('|').append(current.startMs).append('|')
                  .append(current.finished).append('|').append(current.result).append('\n');
            }
            Files.writeString(VOTE_FILE, sb.toString());
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 投票状态保存失败", e);
        }
    }

    public static void load() {
        try {
            if (!Files.exists(VOTE_FILE)) return;
            for (String line : Files.readAllLines(VOTE_FILE)) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 8) continue;
                try {
                    VoteState v = new VoteState();
                    v.targetIp = p[0];
                    v.targetName = p[1];
                    v.reason = p[2];
                    v.starterName = p[3];
                    v.baseCount = Integer.parseInt(p[4]);
                    v.startMs = Long.parseLong(p[5]);
                    v.finished = Boolean.parseBoolean(p[6]);
                    v.result = p[7];
                    current = v;
                } catch (Exception ignored) {}
            }
        } catch (IOException e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 投票状态加载失败", e);
        }
    }
}
