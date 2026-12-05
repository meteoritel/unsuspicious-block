package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.ChildGroup;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import io.netty.handler.codec.DecoderException;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;

/** 返回调用说明及已受理的场景输入键，测量沿同一票据交付。 */
public record SyncLootInvocationPayload(long requestId, LootInvocationRef ref,
                                        @Nullable Descriptor descriptor, @Nullable String inputKey) implements CustomPacketPayload {
    public static final Type<SyncLootInvocationPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_loot_invocation_v2"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncLootInvocationPayload> STREAM_CODEC =
            StreamCodec.of(SyncLootInvocationPayload::write, SyncLootInvocationPayload::read);

    @Override
    public Type<SyncLootInvocationPayload> type() {
        return TYPE;
    }

    private static void write(RegistryFriendlyByteBuf buffer, SyncLootInvocationPayload payload) {
        buffer.writeVarLong(payload.requestId());
        LootInvocationCodec.REFERENCE.encode(buffer, payload.ref());
        var descriptor = payload.descriptor();
        buffer.writeBoolean(descriptor != null);
        if (descriptor == null) return;
        CatalogStreamCodec.writeOptions(buffer, descriptor.options());
        CatalogStreamCodec.writeBranches(buffer, descriptor.branches());
        CatalogStreamCodec.writeInvocations(buffer, descriptor.entries());
        buffer.writeVarInt(descriptor.children().size());
        for (ChildGroup group : descriptor.children()) {
            buffer.writeResourceLocation(group.tableId());
            buffer.writeVarInt(group.calls().size());
            group.calls().forEach(ref -> LootInvocationCodec.REFERENCE.encode(buffer, ref));
        }
        buffer.writeBoolean(payload.inputKey() != null);
        if (payload.inputKey() != null) buffer.writeUtf(payload.inputKey());
    }

    private static SyncLootInvocationPayload read(RegistryFriendlyByteBuf buffer) {
        long requestId = buffer.readVarLong();
        var ref = LootInvocationCodec.REFERENCE.decode(buffer);
        if (!buffer.readBoolean()) return new SyncLootInvocationPayload(requestId, ref, null, null);
        var options = CatalogStreamCodec.readOptions(buffer);
        var branches = CatalogStreamCodec.readBranches(buffer);
        var entries = CatalogStreamCodec.readInvocations(buffer);
        if (entries == null) throw new DecoderException("Missing invocation entries");
        int childCount = CatalogStreamCodec.readCount(buffer);
        var children = new ArrayList<ChildGroup>(childCount);
        for (int i = 0; i < childCount; i++) {
            var table = buffer.readResourceLocation();
            int callCount = CatalogStreamCodec.readCount(buffer);
            var calls = new ArrayList<LootInvocationRef>(callCount);
            for (int j = 0; j < callCount; j++) calls.add(LootInvocationCodec.REFERENCE.decode(buffer));
            children.add(new ChildGroup(table, calls));
        }
        String inputKey = buffer.readBoolean() ? buffer.readUtf() : null;
        return new SyncLootInvocationPayload(requestId, ref, new Descriptor(ref, options, branches, children, entries), inputKey);
    }
}
