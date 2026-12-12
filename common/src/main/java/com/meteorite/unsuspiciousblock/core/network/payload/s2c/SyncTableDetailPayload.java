package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.TableDetailData;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;

/** 单表分片的规范正文，与目录索引中公告的内容摘要共用线格式。 */
public final class SyncTableDetailPayload {
    private SyncTableDetailPayload() {}

    /** 网络与本地缓存共用表身份、内容摘要及正文边界的校验。 */
    public static TableDetailData decodeCanonical(byte[] body, ResourceLocation table, String hash,
                                                  RegistryAccess registries) {
        if (!hash.equals(CatalogIdentity.digest(body, 0))) {
            throw new DecoderException("Table detail digest mismatch");
        }
        var detail = JournalWireCompression.readRegistry(body, registries, CatalogStreamCodec::readDetail,
                "Invalid table detail body");
        if (!detail.definition().id().equals(table)) {
            throw new DecoderException("Invalid table detail body");
        }
        return detail;
    }
}
