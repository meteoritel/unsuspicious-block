package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootCapture;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootTrackingContext;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootTrackingContextHolder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 把 NeoForge 修饰器实际触发的具名抽取纳入当前笔记会话。 */
public final class NeoForgeLootTracking {
    private static final ThreadLocal<LootTrackingContext> MODIFIER_HOST = new ThreadLocal<>();

    private NeoForgeLootTracking() {}

    /** 仅为正在执行该宿主的全局修饰器建立捕获作用域。 */
    public static <T> T applyModifiers(@Nullable ResourceLocation tableId, Supplier<T> apply) {
        var context = LootTrackingContextHolder.current();
        var previous = MODIFIER_HOST.get();
        var host = context != null && Objects.equals(tableId, context.currentTableId()) ? context : null;
        if (host == previous) return apply.get();
        setModifierHost(host);
        try {
            return apply.get();
        } finally {
            setModifierHost(previous);
        }
    }

    /** 只接入生效规则已识别的修饰器子表。子表内部的原生引用由公共入口捕获。 */
    public static void drawRaw(@Nullable ResourceLocation tableId, Consumer<ItemStack> output,
                               Consumer<Consumer<ItemStack>> draw) {
        var host = MODIFIER_HOST.get();
        if (host == null || host != LootTrackingContextHolder.current()) {
            draw.accept(output);
            return;
        }
        MODIFIER_HOST.remove();
        try {
            if (tableId != null && ArchaeologyJournalServerCatalog.hasModifierCall(host.player().server,
                    host.currentTableId(), tableId)) {
                LootCapture.captureChildItems(tableId, output, draw);
            } else {
                draw.accept(output);
            }
        } finally {
            MODIFIER_HOST.set(host);
        }
    }

    private static void setModifierHost(@Nullable LootTrackingContext host) {
        if (host == null) MODIFIER_HOST.remove();
        else MODIFIER_HOST.set(host);
    }
}
