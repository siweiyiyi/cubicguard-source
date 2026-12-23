package com.cubicguard.restrict;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.auth.AuthManager;
import com.cubicguard.CubicGuardServer;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 受限模式：被封禁玩家可进服，但不能移动/使用物品/交互/挖掘/攻击，
 * 用于上传证据提交申诉。每 tick 冻结位置。
 */
public final class RestrictedModeManager {
    private RestrictedModeManager() {}

    private static final Map<UUID, Vec3> LOCKED = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_NOTIFY = new ConcurrentHashMap<>();
    private static int tickCounter = 0;

    public static void init() {
        registerEvents();
    }

    public static void add(ServerPlayer player) {
        if (!CubicGuardConfig.restrictedModeEnabled) return;
        LOCKED.put(player.getUUID(), player.position());
        CubicGuardServer.LOGGER.info("[CubicGuard] {} 进入受限模式（违禁待审）", player.getGameProfile().getName());
    }

    public static void remove(UUID uuid) {
        LOCKED.remove(uuid);
        LAST_NOTIFY.remove(uuid);
    }

    public static boolean isRestricted(ServerPlayer player) {
        return LOCKED.containsKey(player.getUUID());
    }

    private static boolean blocked(ServerPlayer player) {
        return isRestricted(player) || AuthManager.isPending(player);
    }

    private static void notifyOnce(ServerPlayer player) {
        if (AuthManager.isPending(player)) {
            AuthManager.notifyPending(player);
            return;
        }
        long now = System.currentTimeMillis();
        Long last = LAST_NOTIFY.get(player.getUUID());
        if (last == null || now - last > 5000) {
            LAST_NOTIFY.put(player.getUUID(), now);
            player.sendSystemMessage(Component.literal(
                    "§c[CubicGuard] 受限模式：不能移动/使用物品/交互/挖掘。上传证据后 /cubicguard appeal submit 提交申诉。"));
        }
    }

    private static void registerEvents() {
        UseItemCallback.EVENT.register((player, level, hand) -> {
            if (player instanceof ServerPlayer sp && blocked(sp)) {
                notifyOnce(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        UseBlockCallback.EVENT.register((player, level, hand, hitResult) -> {
            if (player instanceof ServerPlayer sp && blocked(sp)) {
                notifyOnce(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer sp && blocked(sp)) {
                notifyOnce(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        AttackBlockCallback.EVENT.register((player, level, hand, pos, direction) -> {
            if (player instanceof ServerPlayer sp && blocked(sp)) {
                notifyOnce(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer sp && blocked(sp)) {
                notifyOnce(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, be) -> {
            if (player instanceof ServerPlayer sp && blocked(sp)) {
                notifyOnce(sp);
                return false;
            }
            return true;
        });
    }

    public static void tick(MinecraftServer server) {
        if (!CubicGuardConfig.restrictedModeEnabled || LOCKED.isEmpty()) return;
        tickCounter++;
        boolean doSnap = tickCounter % Math.max(1, CubicGuardConfig.restrictedFreezeTicks) == 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Vec3 lock = LOCKED.get(player.getUUID());
            if (lock == null) continue;
            player.setDeltaMovement(Vec3.ZERO);
            if (doSnap) {
                player.teleportTo(lock.x, lock.y, lock.z);
            }
        }
    }
}
