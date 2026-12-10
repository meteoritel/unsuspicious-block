package com.meteorite.unsuspiciousblock.platform.mixin.loot;

import net.neoforged.neoforge.attachment.AttachmentHolder;
import net.neoforged.neoforge.attachment.AttachmentType;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** 只由隔离假人清除上一次调用写入的附加数据，包括饰品背包。 */
@Mixin(value = AttachmentHolder.class, remap = false)
public interface LootProbeAttachmentAccess {
    /** 返回 NeoForge 按需分配的实体附加数据表。 */
    @Accessor("attachments")
    @Nullable Map<AttachmentType<?>, Object> unsuspiciousblock$attachments();

}
