package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/** 目录分片事务只承载可独立初始化首屏的索引。 */
public final class JournalCatalogData {
    private JournalCatalogData() {}

    public static final StreamCodec<RegistryFriendlyByteBuf, CatalogIndexData> STREAM_CODEC =
            StreamCodec.of(CatalogStreamCodec::writeIndex, CatalogStreamCodec::readIndex);
}
