package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** 共享目录完整事务的内容，复用场景线路的表定义 codec。 */
public record JournalCatalogData(List<CatalogTableDto> catalog, CatalogStructure structure,
                                 Map<ResourceLocation, List<ResourceLocation>> itemVariants) {

    public JournalCatalogData {
        catalog = List.copyOf(catalog);
        itemVariants = Map.copyOf(itemVariants);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, JournalCatalogData> STREAM_CODEC =
            StreamCodec.of(JournalCatalogData::encode, JournalCatalogData::decode);

    private static void encode(RegistryFriendlyByteBuf buf, JournalCatalogData payload) {
        var profile = Constants.LOG.isEnabledForLevel(Constants.LOOT_PROFILE_LEVEL)
                ? new CatalogEncodingProfile(buf) : null;
        int start = buf.writerIndex();
        buf.writeVarInt(payload.catalog.size());
        int tableCountBytes = buf.writerIndex() - start;
        for (CatalogTableDto table : payload.catalog) {
            var tableProfile = profile == null ? null : new CatalogEncodingProfile(buf);
            CatalogStreamCodec.writeTable(buf, table, tableProfile);
            if (tableProfile != null) tableProfile.log(table.id(), profile);
        }
        start = buf.writerIndex();
        CatalogStreamCodec.writeStructure(buf, payload.structure());
        int categoryBytes = buf.writerIndex() - start;
        start = buf.writerIndex();
        buf.writeVarInt(payload.itemVariants.size());
        for (var item : payload.itemVariants.keySet().stream().sorted().toList()) {
            buf.writeResourceLocation(item);
            buf.writeCollection(payload.itemVariants.get(item), FriendlyByteBuf::writeResourceLocation);
        }
        if (profile != null) profile.logTotal(tableCountBytes, categoryBytes, buf.writerIndex() - start);
    }

    private static JournalCatalogData decode(RegistryFriendlyByteBuf buf) {
        int tableCount = CatalogStreamCodec.readCount(buf);
        List<CatalogTableDto> catalog = new ArrayList<>(tableCount);
        for (int i = 0; i < tableCount; i++) {
            catalog.add(CatalogStreamCodec.readTable(buf));
        }
        CatalogStructure structure = CatalogStreamCodec.readStructure(buf);
        int itemCount = CatalogStreamCodec.readCount(buf);
        Map<ResourceLocation, List<ResourceLocation>> itemVariants = new LinkedHashMap<>();
        for (int index = 0; index < itemCount; index++) {
            var item = buf.readResourceLocation();
            int count = CatalogStreamCodec.readCount(buf);
            List<ResourceLocation> components = new ArrayList<>(count);
            for (int component = 0; component < count; component++) components.add(buf.readResourceLocation());
            itemVariants.put(item, List.copyOf(components));
        }
        return new JournalCatalogData(catalog, structure, itemVariants);
    }
}
