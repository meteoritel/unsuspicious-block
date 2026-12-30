package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.client.mixin.KeyMappingAccessor;
import com.meteorite.tools.probe.client.mixin.MinecraftAccessor;
import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.state.ReaderScanHudState;
import com.meteorite.unsuspiciousblock.core.blockentity.BrushableBlockEntityScanState;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 在客户端主线程关联单次使用键投递、实际按键消费与各手的方块交互结果。 */
public final class UseClientProbe {
    private static final List<HandResult> HANDS = new ArrayList<>();
    private static String pending;
    private static boolean processing;
    private static Receipt receipt;

    private UseClientProbe() {}

    /** 仅在使用键空闲时入队一次；返回投递时点，处理回执须另取。 */
    public static String useTracked(String actionId) {
        var client = Minecraft.getInstance();
        var use = client.options.keyUse;
        if (client.screen != null || client.getOverlay() != null || client.player.isUsingItem()
                || ((MinecraftAccessor) client).usbProbe$getRightClickDelay() > 0) {
            throw new IllegalStateException("客户端未就绪或右键间隔未结束");
        }
        if (pending != null || use.isDown() || use.isUnbound() || ((KeyMappingAccessor) use).usbProbe$getClickCount() != 0) {
            throw new IllegalStateException("使用键有未完成的输入或未绑定");
        }
        pending = actionId;
        receipt = null;
        KeyMapping.click(use.getKey());
        return JournalSnapshot.json(Map.of("actionId", actionId, "tick", client.player.tickCount));
    }

    /** 只接受消费点击队列后进入的交互，排除持续按住时的自动使用。 */
    public static void beginClick() {
        processing = pending != null;
    }

    /** 按原版调用次序保留主手让位与副手处理结果。 */
    public static void onBlockUse(InteractionHand hand, BlockHitResult hit, InteractionResult result) {
        if (processing) {
            HANDS.add(new HandResult(hand, result, position(hit.getBlockPos())));
        }
    }

    /** 没有方块交互结果时保持缺证，避免用后续输入补齐本次回执。 */
    public static void endClick() {
        if (processing && !HANDS.isEmpty()) {
            var client = Minecraft.getInstance();
            var use = client.options.keyUse;
            var last = HANDS.getLast();
            receipt = new Receipt(pending, client.player.tickCount, use.getName(), use.saveString(),
                    last.target(), last.hand(), last.result(), List.copyOf(HANDS));
        }
        cancelTracking();
    }

    /** 清理跟踪状态，不消费或重发游戏输入。 */
    public static void cancelTracking() {
        pending = null;
        processing = false;
        HANDS.clear();
    }

    /** 只读查询最近一次动作的回执，未处理或动作身份不符时返回 JSON null。 */
    public static String useReceipt(String actionId) {
        return JournalSnapshot.json(receipt != null && receipt.actionId().equals(actionId) ? receipt : null);
    }

    /** 实际命中方块没有同步扫描状态时，授权返回 null 而不是未授权。 */
    public static String scanView() {
        var client = Minecraft.getInstance();
        var player = client.player;
        var window = client.getWindow();
        var state = new LinkedHashMap<String, Object>();
        var target = client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                ? hit.getBlockPos() : null;
        var entity = target == null ? null : client.level.getBlockEntity(target);
        state.put("target", target == null ? null : position(target));
        state.put("block", target == null ? null : BuiltInRegistries.BLOCK.getKey(client.level.getBlockState(target).getBlock()).toString());
        state.put("scanned", entity instanceof BrushableBlockEntityScanState scan
                ? scan.unsuspiciousblock$isScanner(player.getUUID()) : null);
        state.put("tick", player.tickCount);
        state.put("position", List.of(player.getX(), player.getY(), player.getZ()));
        state.put("mainHand", BuiltInRegistries.ITEM.getKey(player.getMainHandItem().getItem()).toString());
        state.put("offHand", BuiltInRegistries.ITEM.getKey(player.getOffhandItem().getItem()).toString());
        state.put("rightClickDelay", ((MinecraftAccessor) client).usbProbe$getRightClickDelay());
        state.put("screen", client.screen == null ? null : client.screen.getClass().getName());
        state.put("loading", client.getOverlay() != null);
        state.put("window", List.of(window.getWidth(), window.getHeight()));
        state.put("guiScale", window.getGuiScale());
        state.put("language", client.getLanguageManager().getSelected());
        state.put("hideGui", client.options.hideGui);
        state.put("hudEnabled", ReaderScanHudState.isHudEnabled());
        state.put("hud", WikiClientProbe.readerSnapshot());
        return JournalSnapshot.json(state);
    }

    private static List<Integer> position(BlockPos pos) {
        return List.of(pos.getX(), pos.getY(), pos.getZ());
    }

    private record HandResult(InteractionHand hand, InteractionResult result, List<Integer> target) {}

    private record Receipt(String actionId, int tick, String key, String binding, List<Integer> target,
                           InteractionHand hand, InteractionResult result, List<HandResult> hands) {}
}
