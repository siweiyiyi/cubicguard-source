package com.cubicguard.command;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.appeal.AppealManager;
import com.cubicguard.ban.BanManager;
import com.cubicguard.observe.ObservationManager;
import com.cubicguard.rep.ReputationManager;
import com.cubicguard.vote.VoteManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * /cubicguard 命令集：
 * status / rep / banlist / reload / appeal / observe / voteunban / vote / votestatus。
 */
public final class CubicGuardCommand {
    private CubicGuardCommand() {}

    public static void init() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                register(dispatcher));
    }

    /** 判断玩家是否达到指定 OP 等级（3=COMMANDS_ADMIN，4=COMMANDS_OWNER）。 */
    public static boolean isAdminLevel(ServerPlayer player, int level) {
        if (player == null) return false;
        return player.hasPermissions(level);
    }

    private static boolean isOp4(CommandSourceStack source) {
        if (source.getEntity() == null) return true; // 控制台
        if (source.getEntity() instanceof ServerPlayer p) return isAdminLevel(p, 4);
        return false;
    }

    private static boolean isOp3(CommandSourceStack source) {
        if (source.getEntity() == null) return true;
        if (source.getEntity() instanceof ServerPlayer p) return isAdminLevel(p, 3);
        return false;
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = Commands.literal("cubicguard").requires(src -> true);

        root.then(Commands.literal("status")
                .executes(ctx -> {
                    CommandSourceStack src = ctx.getSource();
                    if (src.getEntity() instanceof ServerPlayer p) {
                        int rep = ReputationManager.getRep(p.getUUID());
                        src.sendSuccess(() -> Component.literal(
                                "§a[CubicGuard] 你的信誉分：" + rep + "（黑屋阈值 " + CubicGuardConfig.reputationThreshold + "）"
                                        + (ReputationManager.isBlackRoom(p.getUUID()) ? " §4【黑屋局中】" : "")
                                        + "\n受限：" + com.cubicguard.restrict.RestrictedModeManager.isRestricted(p)
                                        + "，观察：" + ObservationManager.isObserved(p.getUUID())), false);
                    } else {
                        src.sendSuccess(() -> Component.literal(
                                "§a[CubicGuard] v1.2.0 运行中。封禁记录 " + BanManager.listActive().size() + " 条。"), false);
                    }
                    return 1;
                }));

        root.then(Commands.literal("rep")
                .then(Commands.argument("player", EntityArgument.player())
                        .executes(ctx -> {
                            ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    target.getGameProfile().getName() + " 信誉分：" + ReputationManager.getRep(target.getUUID())
                                            + (ReputationManager.isBlackRoom(target.getUUID()) ? " §4【黑屋局中】" : "")), false);
                            return 1;
                        })
                        .then(Commands.argument("value", IntegerArgumentType.integer(0, 100))
                                .requires(CubicGuardCommand::isOp3)
                                .executes(ctx -> {
                                    ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
                                    int v = IntegerArgumentType.getInteger(ctx, "value");
                                    ReputationManager.setRep(target.getUUID(), v);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "已设置 " + target.getGameProfile().getName() + " 信誉分 = " + v), true);
                                    return 1;
                                }))));

        root.then(Commands.literal("banlist")
                .requires(CubicGuardCommand::isOp3)
                .executes(ctx -> {
                    StringBuilder sb = new StringBuilder("§c[CubicGuard] 封禁列表：\n");
                    for (BanManager.BanRecord r : BanManager.listActive()) {
                        sb.append(r.type).append(" | ").append(r.playerName).append(" | ")
                          .append(r.key).append(" | ")
                          .append(r.expiryEpochMs == 0 ? (r.voteOnly ? "永久(仅投票解封)" : "永久") : "剩余" + ((r.expiryEpochMs - System.currentTimeMillis()) / 3600000L) + "h")
                          .append(" | ").append(r.reason).append('\n');
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
                    return 1;
                }));

        root.then(Commands.literal("reload")
                .requires(CubicGuardCommand::isOp3)
                .executes(ctx -> {
                    CubicGuardConfig.load();
                    com.cubicguard.xray.XrayManager.loadOres();
                    ctx.getSource().sendSuccess(() -> Component.literal("§a[CubicGuard] 配置已重载。"), true);
                    return 1;
                }));

        // ---- 申诉 ----
        root.then(Commands.literal("appeal")
                .then(Commands.literal("submit")
                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    if (!(ctx.getSource().getEntity() instanceof ServerPlayer p)) {
                                        ctx.getSource().sendFailure(Component.literal("仅玩家可提交申诉。"));
                                        return 0;
                                    }
                                    String r = AppealManager.submit(p, StringArgumentType.getString(ctx, "reason"));
                                    if (r.startsWith("申诉已提交")) {
                                        ctx.getSource().sendSuccess(() -> Component.literal("§a[CubicGuard] " + r), true);
                                    } else {
                                        ctx.getSource().sendFailure(Component.literal("§c[CubicGuard] " + r));
                                    }
                                    return 1;
                                })))
                .then(Commands.literal("status")
                        .executes(ctx -> {
                            if (!(ctx.getSource().getEntity() instanceof ServerPlayer p)) return 0;
                            ctx.getSource().sendSuccess(() -> Component.literal(AppealManager.status(p)), false);
                            return 1;
                        }))
                .then(Commands.literal("review")
                        .requires(CubicGuardCommand::isOp3)
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(ctx -> {
                                    String r = AppealManager.autoReview(ctx.getSource().getPlayer(), StringArgumentType.getString(ctx, "player"));
                                    ctx.getSource().sendSuccess(() -> Component.literal(r), false);
                                    return 1;
                                })))
                .then(Commands.literal("approve")
                        .requires(CubicGuardCommand::isOp3)
                        .then(Commands.argument("player", StringArgumentType.word())
                                .then(Commands.argument("impact", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String r = AppealManager.approve(ctx.getSource().getPlayer(),
                                                    StringArgumentType.getString(ctx, "player"),
                                                    StringArgumentType.getString(ctx, "impact").toUpperCase(), "");
                                            ctx.getSource().sendSuccess(() -> Component.literal(r), true);
                                            return 1;
                                        })
                                        .then(Commands.argument("comment", StringArgumentType.greedyString())
                                                .executes(ctx -> {
                                                    String r = AppealManager.approve(ctx.getSource().getPlayer(),
                                                            StringArgumentType.getString(ctx, "player"),
                                                            StringArgumentType.getString(ctx, "impact").toUpperCase(),
                                                            StringArgumentType.getString(ctx, "comment"));
                                                    ctx.getSource().sendSuccess(() -> Component.literal(r), true);
                                                    return 1;
                                                })))))
                .then(Commands.literal("reject")
                        .requires(CubicGuardCommand::isOp3)
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(ctx -> {
                                    String r = AppealManager.reject(ctx.getSource().getPlayer(),
                                            StringArgumentType.getString(ctx, "player"), "");
                                    ctx.getSource().sendSuccess(() -> Component.literal(r), true);
                                    return 1;
                                }))));

        // ---- 观察列表 ----
        root.then(Commands.literal("observe")
                .requires(CubicGuardCommand::isOp3)
                .then(Commands.literal("list")
                        .executes(ctx -> {
                            StringBuilder sb = new StringBuilder("§6[CubicGuard] 观察列表：\n");
                            for (ObservationManager.ObserveRecord r : ObservationManager.all().values()) {
                                sb.append(r.name).append(" | ").append(r.level).append(" | ").append(r.reason).append('\n');
                            }
                            if (ObservationManager.all().isEmpty()) sb.append("（空）");
                            ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
                            return 1;
                        }))
                .then(Commands.literal("remove")
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> {
                                    ServerPlayer t = EntityArgument.getPlayer(ctx, "player");
                                    ObservationManager.remove(t.getUUID());
                                    ctx.getSource().sendSuccess(() -> Component.literal("已从观察列表移除 " + t.getGameProfile().getName()), true);
                                    return 1;
                                }))));

        // ---- 投票解封 ----
        root.then(Commands.literal("voteunban")
                .requires(CubicGuardCommand::isOp4)
                .then(Commands.argument("player", StringArgumentType.word())
                        .executes(ctx -> {
                            CommandSourceStack src = ctx.getSource();
                            ServerPlayer starter = src.getEntity() instanceof ServerPlayer sp ? sp : null;
                            String err = VoteManager.start(src.getServer(), starter, StringArgumentType.getString(ctx, "player"));
                            if (err == null) {
                                src.sendSuccess(() -> Component.literal("§a[CubicGuard] 已发起解封投票。"), true);
                            } else {
                                src.sendFailure(Component.literal("§c[CubicGuard] " + err));
                            }
                            return 1;
                        })));

        root.then(Commands.literal("vote")
                .then(Commands.literal("yes")
                        .executes(ctx -> {
                            if (!(ctx.getSource().getEntity() instanceof ServerPlayer p)) return 0;
                            String err = VoteManager.vote(p, true);
                            if (err != null) ctx.getSource().sendFailure(Component.literal("§c[CubicGuard] " + err));
                            return 1;
                        }))
                .then(Commands.literal("no")
                        .executes(ctx -> {
                            if (!(ctx.getSource().getEntity() instanceof ServerPlayer p)) return 0;
                            String err = VoteManager.vote(p, false);
                            if (err != null) ctx.getSource().sendFailure(Component.literal("§c[CubicGuard] " + err));
                            return 1;
                        })));

        root.then(Commands.literal("votestatus")
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(VoteManager.status()), false);
                    return 1;
                }));

        dispatcher.register(root);
    }
}
