package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.Dependencies;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence;
import java.util.HashSet;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Target;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;


/** 常规黑箱试抽的持久身份，复用已捕获的调用、场景和测量规则输入。 */
public record BlackboxProbeFingerprint(ResourceLocation table, LootCacheDigest digest) {
    static final int FORMAT_VERSION = 7;

    /** 规则链、宿主、静态依赖与黑箱可选依赖分开编码，读取时只枚举有限轴组合。 */
    public record Inputs(ResourceLocation table, LootCacheDigest fixed, LootCacheDigest tool, float luck,
                         Target target, boolean readsTool, boolean readsLuck, boolean readsWorld) {
        /** 定位依赖集合与当前输入相容的已收敛批次。 */
        public @Nullable BlackboxLootEvidence lookup(BlackboxLootData store) {
            var seen = new HashSet<BlackboxProbeFingerprint>();
            for (boolean withTool : FLAGS) {
                for (boolean withLuck : FLAGS) {
                    for (boolean withBiome : FLAGS) {
                        var key = fingerprint(new Dependencies(withTool, withLuck, withBiome, false));
                        if (seen.add(key)) {
                            var evidence = store.lookup(key);
                            if (evidence != null && key.equals(fingerprint(evidence.dependencies()))) {
                                return evidence;
                            }
                        }
                    }
                }
            }
            return null;
        }

        /** 已建模前缀用到的轴始终参与键，防止前缀分布变化时复用终表频率。 */
        public BlackboxProbeFingerprint fingerprint(Dependencies dependencies) {
            var digest = LootCacheDigest.of(out -> {
                out.integer(FORMAT_VERSION);
                out.digest(fixed);
                out.text(target.key().dimension().location().toString());
                if (readsTool || dependencies.tool()) {
                    out.text("tool");
                    out.digest(tool);
                }
                if (readsLuck || dependencies.luck()) {
                    out.text("luck");
                    out.integer(Float.floatToIntBits(luck));
                }
                if (readsWorld || dependencies.biome()) {
                    out.text("biome");
                    target.key().biomes().forEach(id -> out.text(id.toString()));
                }
            });
            return new BlackboxProbeFingerprint(table, digest);
        }
    }

    private static final boolean[] FLAGS = {true, false};
}
