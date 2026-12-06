package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * 命中收录规则却没有进入已发布目录的表清单。
 *
 * <p>清单只用于客户端的只读诊断提示：服务端不下发任何修复动作，
 * 客户端也不据此改写配置。</p>
 */
public record SyncUntrackedCatalogNoticePayload(long generation, int total, List<Entry> entries)
        implements CustomPacketPayload {
    public static final Type<SyncUntrackedCatalogNoticePayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "sync_untracked_catalog_notice"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SyncUntrackedCatalogNoticePayload> STREAM_CODEC =
            StreamCodec.of(SyncUntrackedCatalogNoticePayload::encode, SyncUntrackedCatalogNoticePayload::decode);

    /**
     * 装载阶段能直接读到的成因分类；仅供诊断，不承诺任何处理结果。
     */
    public enum Reason { DEBUG_FILTER, COMPILE_FAILED, PROJECTION_MISSING }

    /** 单张未进入目录的表及其成因。 */
    public record Entry(ResourceLocation tableId, Reason reason) {
    }

    private static void encode(RegistryFriendlyByteBuf buf, SyncUntrackedCatalogNoticePayload payload) {
        buf.writeVarLong(payload.generation());
        buf.writeVarInt(payload.total());
        buf.writeCollection(payload.entries(), (out, entry) -> {
            out.writeResourceLocation(entry.tableId());
            out.writeEnum(entry.reason());
        });
    }

    private static SyncUntrackedCatalogNoticePayload decode(RegistryFriendlyByteBuf buf) {
        long generation = buf.readVarLong();
        int total = buf.readVarInt();
        List<Entry> entries = buf.readList(in -> new Entry(in.readResourceLocation(), in.readEnum(Reason.class)));
        return new SyncUntrackedCatalogNoticePayload(generation, total, entries);
    }

    @Override
    public @NotNull Type<SyncUntrackedCatalogNoticePayload> type() {
        return TYPE;
    }
}
