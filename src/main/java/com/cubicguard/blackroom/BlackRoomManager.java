package com.cubicguard.blackroom;

import com.cubicguard.CubicGuardConfig;
import com.cubicguard.CubicGuardServer;
import com.cubicguard.rep.ReputationManager;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 黑屋局机制：
 * - 信誉分 <= 80 的玩家进入黑屋局；
 * - 周围 32 格怪物瞬间传送到其周围 10 格，并被强化（血量 x2000%、伤害 x500%、基础护甲 40、减伤 75%）；
 * - 击杀任意玩家（不限目标是否违规、不限是谁）+5 信誉分；
 * - 每 10 分钟全服播报黑屋玩家位置（不限制玩家）。
 */
public final class BlackRoomManager {
    private BlackRoomManager() {}

    /** 已强化（黑屋怪）的实体 UUID 集合。 */
    private static final Set<UUID> BOOSTED_MOBS = new HashSet<>();
    private static int tickCounter = 0;
    private static long lastBroadcast = 0;

    public static void init() {
        // 击杀奖励：击杀任意玩家（非自己）+5
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, damageSource) -> {
            try {
                if (!(entity instanceof ServerPlayer victim)) return;
                if (victim.level() instanceof ServerLevel sl) {
                    Entity killer = damageSource.getEntity();
                    if (killer instanceof ServerPlayer pk && !pk.getUUID().equals(victim.getUUID())) {
                        String victimName = victim.getGameProfile().getName();
                        // 赎罪：击杀任意玩家（不限目标是否违规、不限是谁）即 +5 信誉分
                        int rep = ReputationManager.addRep(pk.getUUID(), CubicGuardConfig.reputationRewardPerKill);
                        pk.sendSystemMessage(Component.literal(
                                "§a[CubicGuard] 击杀玩家 " + victimName + "，信誉分 +" + CubicGuardConfig.reputationRewardPerKill
                                        + "（当前 " + rep + "）"));
                        CubicGuardServer.LOGGER.info("[CubicGuard] {} 击杀玩家 {}，信誉分+{}",
                                pk.getGameProfile().getName(), victimName, CubicGuardConfig.reputationRewardPerKill);
                    }
                }
            } catch (Exception e) {
                CubicGuardServer.LOGGER.error("[CubicGuard] 击杀奖励处理异常", e);
            }
        });
    }

    public static void tick(MinecraftServer server) {
        if (!CubicGuardConfig.blackRoomEnabled) return;
        tickCounter++;
        boolean doMobPull = tickCounter % 20 == 0; // 每秒

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!ReputationManager.isBlackRoom(player.getUUID())) continue;
            if (doMobPull) {
                pullMobs(player);
            }
            // 黑屋玩家低速/冻结提示（可选）
            if (tickCounter % 100 == 0) {
                player.sendSystemMessage(Component.literal(
                        "§c[CubicGuard] 你处于黑屋局！周围怪物已被强化并聚集到你身边。击杀任意玩家可 +" + CubicGuardConfig.reputationRewardPerKill + " 信誉分赎罪。"));
            }
        }

        // 每 10 分钟全服播报黑屋玩家位置
        if (CubicGuardConfig.blackRoomBroadcastEnabled) {
            long now = System.currentTimeMillis();
            if (now - lastBroadcast >= CubicGuardConfig.blackRoomBroadcastInterval * 50L) {
                lastBroadcast = now;
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    if (!ReputationManager.isBlackRoom(player.getUUID())) continue;
                    BlockPos p = player.blockPosition();
                    String msg = "§4[CubicGuard] 违规玩家 " + player.getGameProfile().getName()
                            + " 位于 " + p.getX() + " " + p.getY() + " " + p.getZ()
                            + "（维度 " + player.level().dimension().location() + "）";
                    for (ServerPlayer p2 : server.getPlayerList().getPlayers()) {
                        p2.sendSystemMessage(Component.literal(msg));
                    }
                    CubicGuardServer.LOGGER.warn("[CubicGuard] 黑屋玩家播报: {}", msg);
                }
            }
        }
    }

    /** 将玩家周围 32 格怪物传送到其周围 10 格并强化。 */
    private static void pullMobs(ServerPlayer player) {
        try {
            if (!(player.level() instanceof ServerLevel level)) return;
            Vec3 c = player.position();
            AABB box = new AABB(c.x - 32, c.y - 32, c.z - 32, c.x + 32, c.y + 32, c.z + 32);
            List<Mob> mobs = level.getEntitiesOfClass(Mob.class, box, m -> m.isAlive() && !m.isRemoved());
            int radius = CubicGuardConfig.blackRoomTeleportRadius;
            for (Mob mob : mobs) {
                double a = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
                double r = ThreadLocalRandom.current().nextDouble(2, radius);
                double tx = c.x + Math.cos(a) * r;
                double tz = c.z + Math.sin(a) * r;
                double ty = c.y;
                if (level.isOutsideBuildHeight(BlockPos.containing(tx, ty, tz))) {
                    ty = c.y + 1;
                }
                mob.setPos(tx, ty, tz);
                boostMob(mob);
            }
        } catch (Exception e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 黑屋怪物传送失败", e);
        }
    }

    /** 强化怪物：血量 x2000%、护甲 40；伤害/减伤在 mixin 中处理。 */
    private static void boostMob(Mob mob) {
        if (BOOSTED_MOBS.contains(mob.getUUID())) return;
        try {
            double mult = CubicGuardConfig.blackRoomHpMultiplier;
            AttributeInstance hp = mob.getAttribute(Attributes.MAX_HEALTH);
            if (hp != null) hp.setBaseValue(hp.getBaseValue() * mult);
            AttributeInstance armor = mob.getAttribute(Attributes.ARMOR);
            if (armor != null) armor.setBaseValue(CubicGuardConfig.blackRoomBaseArmor);
            mob.setHealth(mob.getMaxHealth());
            BOOSTED_MOBS.add(mob.getUUID());
        } catch (Exception e) {
            CubicGuardServer.LOGGER.error("[CubicGuard] 怪物强化失败", e);
        }
    }

    /** 是否为强化黑屋怪。 */
    public static boolean isBoostedMob(Entity entity) {
        return entity != null && BOOSTED_MOBS.contains(entity.getUUID());
    }

    /** 怪物受到伤害时的减伤系数（返回 1 - 减伤率）。 */
    public static double mobDamageTakenMultiplier() {
        return 1.0 - CubicGuardConfig.blackRoomDamageReduction;
    }

    /** 黑屋怪造成的伤害倍率。 */
    public static double mobDamageDealtMultiplier() {
        return CubicGuardConfig.blackRoomDamageMultiplier;
    }

    public static void onEntityRemoved(UUID uuid) {
        BOOSTED_MOBS.remove(uuid);
    }
}
