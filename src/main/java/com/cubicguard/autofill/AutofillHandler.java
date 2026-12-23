package com.cubicguard.autofill;

import com.cubicguard.CubicGuardServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 自动填充处理器（v1.2.1）
 */
public final class AutofillHandler {
    private AutofillHandler() {}

    private static final double MAX_REACH = 6.0;

    public static void handleFill(ServerPlayer player, int keepDurability) {
        try {
            ServerLevel level = (ServerLevel) player.level();

            Vec3 eye = player.getEyePosition(1.0f);
            Vec3 look = player.getLookAngle();
            Vec3 end = eye.add(look.scale(MAX_REACH));

            BlockHitResult hit = level.clip(new ClipContext(
                eye, end,
                ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE,
                player
            ));

            if (hit.getType() != HitResult.Type.BLOCK) {
                AutofillAuthManager.send(player, "ERR no_target");
                return;
            }

            BlockPos target = hit.getBlockPos().relative(hit.getDirection());
            BlockState existing = level.getBlockState(target);
            if (!existing.canBeReplaced()) {
                AutofillAuthManager.send(player, "ERR occupied");
                return;
            }

            ItemStack hand = player.getMainHandItem();
            if (hand.isEmpty()) {
                AutofillAuthManager.send(player, "ERR empty_hand");
                return;
            }

            Block block = BuiltInRegistries.BLOCK.stream()
                .filter(b -> b.asItem() == hand.getItem())
                .findFirst().orElse(null);
            if (block == null) {
                AutofillAuthManager.send(player, "ERR not_placeable");
                return;
            }

            BlockState placeState = block.defaultBlockState();
            boolean ok = level.setBlock(target, placeState, 3);
            if (!ok) {
                AutofillAuthManager.send(player, "ERR place_failed");
                return;
            }

            hand.shrink(1);
            deductDurability(player, keepDurability);

            CubicGuardServer.LOGGER.debug("[CubicGuard] {} 自动填充 {} @ {}，剩余={}",
                player.getName().getString(), block, target, hand.getCount());

        } catch (Exception e) {
            AutofillAuthManager.send(player, "ERR " + e.getMessage());
            CubicGuardServer.LOGGER.warn("[CubicGuard] 自动填充异常: {}", e.getMessage());
        }
    }

    private static void deductDurability(ServerPlayer player, int keepDurability) {
        try {
            ItemStack tool = player.getMainHandItem();
            if (tool.isEmpty() || !tool.isDamageableItem()) return;

            int cur = tool.getDamageValue();
            int max = tool.getMaxDamage();
            if (max <= 0) return;

            int dmg = 1;
            if (keepDurability >= 0) {
                int maxAllowed = max - keepDurability;
                if (cur + dmg > maxAllowed) dmg = Math.max(0, maxAllowed - cur);
            }
            if (dmg > 0) tool.setDamageValue(cur + dmg);
        } catch (Exception e) {
            CubicGuardServer.LOGGER.warn("[CubicGuard] 耐久扣除失败: {}", e.getMessage());
        }
    }
}
