package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.LootInvocationCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 返回调用说明及已受理的场景输入键，测量沿同一票据交付。 */
public record SyncLootInvocationPayload(long requestId, LootInvocationRef ref,
                                        @Nullable Descriptor descriptor, @Nullable String inputKey) implements CustomPacketPayload {
    public static final Type<SyncLootInvocationPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_loot_invocation_v3"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncLootInvocationPayload> STREAM_CODEC =
            StreamCodec.of(SyncLootInvocationPayload::write, SyncLootInvocationPayload::read);

    /** 双端用同一个版本化路由交付调用说明。 */
    @Override
    public @NotNull Type<SyncLootInvocationPayload> type() {
        return TYPE;
    }

    private static void write(RegistryFriendlyByteBuf buffer, SyncLootInvocationPayload payload) {
        buffer.writeVarLong(payload.requestId());
        LootInvocationCodec.REFERENCE.encode(buffer, payload.ref());
        var descriptor = payload.descriptor();
        buffer.writeBoolean(descriptor != null);
        if (descriptor == null) return;
        CatalogStreamCodec.writeDescriptor(buffer, descriptor);
        var inputKey = payload.inputKey();
        buffer.writeBoolean(inputKey != null);
        if (inputKey != null) buffer.writeUtf(inputKey);
    }

    private static SyncLootInvocationPayload read(RegistryFriendlyByteBuf buffer) {
        long requestId = buffer.readVarLong();
        var ref = LootInvocationCodec.REFERENCE.decode(buffer);
        if (!buffer.readBoolean()) return new SyncLootInvocationPayload(requestId, ref, null, null);
        var descriptor = CatalogStreamCodec.readDescriptor(buffer, ref);
        return new SyncLootInvocationPayload(requestId, ref, descriptor, buffer.readNullable(FriendlyByteBuf::readUtf));
    }
}
