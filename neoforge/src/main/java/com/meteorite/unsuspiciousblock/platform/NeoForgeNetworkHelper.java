package com.meteorite.unsuspiciousblock.platform;

import com.meteorite.unsuspiciousblock.core.network.payload.s2c.PanningStatePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncAnvilCostsPayload;
import com.meteorite.unsuspiciousblock.platform.services.INetworkHelper;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.connection.ConnectionType;

public class NeoForgeNetworkHelper implements INetworkHelper {

    @Override
    public RegistryFriendlyByteBuf canonicalBuffer(ByteBuf source, RegistryAccess registries) {
        return new RegistryFriendlyByteBuf(source, registries, ConnectionType.OTHER);
    }

    @Override
    public RegistryFriendlyByteBuf childBuffer(ByteBuf source, RegistryFriendlyByteBuf parent) {
        return new RegistryFriendlyByteBuf(source, parent.registryAccess(), parent.getConnectionType());
    }

    @Override
    public boolean supportsJournal(ServerPlayer player) { return true; }

    @Override
    public <T extends CustomPacketPayload> void sendToPlayer(ServerPlayer player, T payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }

    @Override
    public void sendAnvilCosts(ServerPlayer player, SyncAnvilCostsPayload payload) {
        if (player.connection.isAcceptingMessages() && player.connection.hasChannel(payload.type())) {
            this.sendToPlayer(player, payload);
        }
    }

    @Override
    public void broadcastPanningState(ServerPlayer player, PanningStatePayload payload) {
        PacketDistributor.sendToPlayersTrackingEntity(player, payload);
        this.sendPanningState(player, payload);
    }

    @Override
    public void sendPanningState(ServerPlayer observer, PanningStatePayload payload) {
        if (observer.connection.isAcceptingMessages()) {
            this.sendToPlayer(observer, payload);
        }
    }
}
