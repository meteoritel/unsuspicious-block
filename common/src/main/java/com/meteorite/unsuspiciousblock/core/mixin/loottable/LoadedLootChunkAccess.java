package com.meteorite.unsuspiciousblock.core.mixin.loottable;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** 枚举已在服务端区块图里的区块，供试抽定位。 */
@Mixin(ChunkMap.class)
public interface LoadedLootChunkAccess {
    /** 返回当前可见的区块持有者。 */
    @Invoker("getChunks")
    Iterable<ChunkHolder> unsuspiciousblock$visibleChunks();
}
