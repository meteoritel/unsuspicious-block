package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Target;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/** 常规黑箱试抽的持久身份，复用已捕获的调用、场景和测量规则输入。 */
public record BlackboxProbeFingerprint(ResourceLocation table, LootCacheDigest digest) {
    static final int FORMAT_VERSION = 4;
    private static final int ALGORITHM_VERSION = 3;

    /** 稳定输入与可编码修改器齐备时签发键，目标群系按规范顺序参与摘要。 */
    public static @Nullable BlackboxProbeFingerprint capture(@Nullable MeasurementFingerprint measurement, Target target) {
        if (measurement == null || target.livePosition()
                || target.modifiers().stream().anyMatch(rule -> rule.domain().codecDigest() == null)) {
            return null;
        }
        var digest = LootCacheDigest.of(writer -> {
            writer.integer(FORMAT_VERSION);
            writer.integer(ALGORITHM_VERSION);
            writer.text("ordered_final:identity:signature:source:prefix_v1");
            writer.integer(target.replayBiomes().size());
            for (var biome : target.replayBiomes()) {
                writer.text(biome.unwrapKey().orElseThrow().location().toString());
            }
            writer.digest(measurement.digest());
            writer.text(target.key().dimension().location().toString());
            writer.integer(target.key().biomes().size());
            target.key().biomes().forEach(biome -> writer.text(biome.toString()));

            writer.integer(target.modifiers().size());
            for (var rule : target.modifiers()) {
                var domain = rule.domain();
                writer.text(rule.id().toString());
                writer.text(rule.owner());
                writer.text(domain.provenance().sourceId());
                writer.text(domain.provenance().semanticVersion());
                writer.text(Objects.requireNonNull(domain.codecDigest()));
            }
        });
        return new BlackboxProbeFingerprint(measurement.table(), digest);
    }
}
