package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.enchantment.EnchantmentRevealClientState;
import com.meteorite.unsuspiciousblock.client.state.ReaderScanHudState;
import net.minecraft.core.BlockPos;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Wiki 场景读取实际客户端的 HUD 和附魔预览。 */
public final class WikiClientProbe {
    private WikiClientProbe() {}

    /** 返回当前阅读器 HUD 的目标、焦点和透明度。 */
    public static String readerHud() {
        return JournalSnapshot.json(readerSnapshot());
    }

    static Map<String, Object> readerSnapshot() {
        var snapshot = ReaderScanHudState.snapshot();
        var focused = ReaderScanHudState.focusedTarget();
        var targets = snapshot.blocks().stream().map(target -> {
            var entry = target.entry();
            var row = new LinkedHashMap<String, Object>();
            row.put("pos", position(target.pos()));
            row.put("id", entry.isEmpty() ? null : entry.itemId().toString());
            row.put("count", entry.count());
            return row;
        }).toList();
        var state = new LinkedHashMap<String, Object>();
        state.put("range", snapshot.range());
        state.put("born", snapshot.born());
        state.put("alpha", snapshot.alpha(ReaderScanHudState.now()));
        state.put("targets", targets);
        state.put("focused", focused == null ? null : position(focused.pos()));
        return state;
    }

    private static List<Integer> position(BlockPos pos) {
        return List.of(pos.getX(), pos.getY(), pos.getZ());
    }

    /** 读取当前菜单槽位的同步附魔列表，回包到达前返回 JSON null。 */
    public static String enchantments(int container, int slot, int cost) {
        var entries = EnchantmentRevealClientState.getList(container, slot);
        return JournalSnapshot.json(entries == null ? null : Map.of("cost", cost, "entries", entries.stream()
                .map(entry -> Map.of("id", entry.enchantId().toString(), "level", entry.level())).toList()));
    }
}
