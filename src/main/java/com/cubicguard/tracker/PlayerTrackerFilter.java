package com.cubicguard.tracker;

import com.cubicguard.CubicGuardConfig;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 玩家数据包发送过滤：只有接收方与发送目标玩家距离 <= playerTrackerMaxDistance（300）格，
 * 才允许把该玩家的数据包发送给接收方。
 */
public final class PlayerTrackerFilter {
    private PlayerTrackerFilter() {}

    public static boolean isEnabled() {
        return CubicGuardConfig.playerTrackerEnabled;
    }

    /** 是否允许把 entity（玩家）的包发送给 viewer（接收方）。 */
    public static boolean shouldSendTo(ServerPlayer viewer, Entity entity) {
        if (!isEnabled()) return true;
        if (!(entity instanceof ServerPlayer)) return true; // 仅过滤玩家
        if (viewer == entity) return true;
        Vec3 a = viewer.position();
        Vec3 b = entity.position();
        double distSq = a.distanceToSqr(b);
        int max = CubicGuardConfig.playerTrackerMaxDistance;
        return distSq <= (double) max * max;
    }
}
