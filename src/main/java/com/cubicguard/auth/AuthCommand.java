package com.cubicguard.auth;

import com.cubicguard.command.CubicGuardCommand;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * 认证指令：
 * /login &lt;密码&gt;、/register &lt;密码&gt;、/logout
 * /auth reset &lt;玩家名&gt;、/auth delete &lt;玩家名&gt;、/auth set &lt;玩家名&gt; &lt;密码&gt;、/auth status
 */
public final class AuthCommand {
    private AuthCommand() {}

    public static void init() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                register(dispatcher));
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("login")
                .then(Commands.argument("password", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayer();
                            if (player == null) return 0;
                            return AuthManager.login(player, StringArgumentType.getString(ctx, "password"));
                        })));

        dispatcher.register(Commands.literal("register")
                .then(Commands.argument("password", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayer();
                            if (player == null) return 0;
                            return AuthManager.register(player, StringArgumentType.getString(ctx, "password"));
                        })));

        dispatcher.register(Commands.literal("logout")
                .executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    return player == null ? 0 : AuthManager.logout(player);
                }));

        dispatcher.register(Commands.literal("auth")
                .requires(src -> {
                    if (src.getEntity() == null) return true;
                    return src.getEntity() instanceof ServerPlayer p
                            && CubicGuardCommand.isAdminLevel(p, 4);
                })
                .then(Commands.literal("status")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "§a[CubicGuard] 已注册账号：" + AuthManager.registeredCount()
                                            + "，认证开关：" + AuthManager.isEnabled()), false);
                            return 1;
                        }))
                .then(Commands.literal("reset")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(ctx -> {
                                    String name = StringArgumentType.getString(ctx, "player");
                                    boolean ok = AuthManager.adminReset(name);
                                    ctx.getSource().sendSuccess(() -> Component.literal(ok
                                            ? "§a[CubicGuard] 已清除登录锁定与失败计数：" + name
                                            : "§c[CubicGuard] 未找到账号：" + name), false);
                                    return ok ? 1 : 0;
                                })))
                .then(Commands.literal("delete")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(ctx -> {
                                    String name = StringArgumentType.getString(ctx, "player");
                                    boolean ok = AuthManager.adminDelete(name);
                                    ctx.getSource().sendSuccess(() -> Component.literal(ok
                                            ? "§a[CubicGuard] 已删除账号：" + name
                                            : "§c[CubicGuard] 未找到账号：" + name), false);
                                    return ok ? 1 : 0;
                                })))
                .then(Commands.literal("set")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .then(Commands.argument("password", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            String name = StringArgumentType.getString(ctx, "player");
                                            String pass = StringArgumentType.getString(ctx, "password");
                                            boolean ok = AuthManager.adminSet(name, pass);
                                            ctx.getSource().sendSuccess(() -> Component.literal(ok
                                                    ? "§a[CubicGuard] 已设置账号密码：" + name
                                                    : "§c[CubicGuard] 设置失败（检查密码规则）"), false);
                                            return ok ? 1 : 0;
                                        })))));
    }
}
