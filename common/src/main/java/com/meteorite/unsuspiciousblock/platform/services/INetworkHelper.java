package com.meteorite.unsuspiciousblock.platform.services;

import com.meteorite.unsuspiciousblock.core.network.payload.s2c.PanningStatePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncAnvilCostsPayload;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** 注册表缓冲区上下文和服务端下行消息的平台能力。 */
public interface INetworkHelper {
    /** 包装跨连接复用的规范正文，由调用方释放。 */
    RegistryFriendlyByteBuf canonicalBuffer(ByteBuf source, RegistryAccess registries);

    /** 以父缓冲区的注册表和连接上下文包装独立正文，由调用方释放。 */
    RegistryFriendlyByteBuf childBuffer(ByteBuf source, RegistryFriendlyByteBuf parent);

    /** 玩家是否通告当前笔记下行通道。 */
    boolean supportsJournal(ServerPlayer player);

    /** 向指定玩家发送消息，调用方保持服务器线程约定。 */
    <T extends CustomPacketPayload> void sendToPlayer(ServerPlayer player, T payload);

    /** 向支持铁砧报价频道的玩家发送当前菜单费用。 */
    void sendAnvilCosts(ServerPlayer player, SyncAnvilCostsPayload payload);

    /** 向本人及支持淘洗状态频道的观察者同步会话。 */
    void broadcastPanningState(ServerPlayer player, PanningStatePayload payload);

    /** 向新开始追踪玩家的观察者补发会话。 */
    void sendPanningState(ServerPlayer observer, PanningStatePayload payload);
}
