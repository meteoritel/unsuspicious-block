package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.ProbeBridge;
import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogIdentity;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestCatalogPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioSimulationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestTableDetailPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Cancel;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncCatalogHashPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioResultPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncSimulationAssistPayload;
import com.mojang.logging.LogUtils;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/** 在启用战利品性能日志时记录真实连接上的目录信封及票据。 */
@EventBusSubscriber(modid = ProbeBridge.ID, value = Dist.CLIENT)
public final class JournalTransferProbe extends ChannelDuplexHandler {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String HANDLER = "usb_probe_journal_transfer";
    private volatile @Nullable CatalogIdentity announcement;
    private volatile @Nullable ScenarioRequestRejectedPayload rejection;
    private volatile @Nullable SyncSimulationAssistPayload assist;

    /** 游戏连接进入 Play 阶段后，在包处理器前观察已解码的消息。 */
    @SubscribeEvent
    public static void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        if (Boolean.getBoolean("usb.loot.profile")) {
            event.getConnection().channel().pipeline().addBefore("packet_handler", HANDLER, new JournalTransferProbe());
        }
    }

    static @Nullable CatalogIdentity announcement(Minecraft minecraft) {
        var connection = minecraft.getConnection();
        if (connection == null) return null;
        var observer = connection.getConnection().channel().pipeline().get(JournalTransferProbe.class);
        return observer == null ? null : observer.announcement;
    }

    /** 返回当前连接最后一条实际场景拒绝回包，无回包时返回 JSON null。 */
    public static String rejection(Minecraft minecraft) {
        var observer = minecraft.getConnection().getConnection().channel().pipeline().get(JournalTransferProbe.class);
        var payload = observer.rejection;
        if (payload == null) return "null";
        return JournalSnapshot.json(Map.of("ticket", Long.toString(payload.requestId()), "reason", payload.reason().name(),
                "generation", Long.toString(payload.currentGeneration()), "table", payload.ref().address().tableId().toString(),
                "input", payload.inputKey()));
    }

    /** 在客户端主线程读取实际玩家助手回包与本地化提示。 */
    public static String playerAssist(Minecraft minecraft) {
        var observer = minecraft.getConnection().getConnection().channel().pipeline().get(JournalTransferProbe.class);
        var payload = observer.assist;
        if (payload == null) return "null";
        var result = new LinkedHashMap<String, Object>();
        result.put("ticket", Long.toString(payload.requestId()));
        result.put("found", payload.found());
        var selection = payload.selection();
        result.put("conditions", selection.enabledConditions());
        result.put("environment", selection.environment().name());
        result.put("input", selection.input().key());
        result.put("table", selection.ref().address().tableId().toString());
        result.put("notes", payload.notes().stream().map(note -> note.getString()).toList());
        result.put("noteKeys", payload.notes().stream().map(note ->
                note.getContents() instanceof TranslatableContents contents
                        ? contents.getKey() : note.getString()).toList());
        return JournalSnapshot.json(result);
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        observe(message);
        context.fireChannelRead(message);
    }

    @Override
    public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
        if (message instanceof ServerboundCustomPayloadPacket packet) {
            switch (packet.payload()) {
                case RequestCatalogPayload request -> LOG.info("[usb-journal-wire] request kind=CATALOG ticket={}", request.ticket());
                case RequestTableDetailPayload request -> LOG.info(
                        "[usb-journal-wire] request kind=TABLE_DETAIL ticket={} generation={} table={} hash={}",
                        request.ticket(), request.generation(), request.table(), request.hash());
                case RequestLootInvocationPayload request -> LOG.info(
                        "[usb-journal-wire] request kind=LOOT_INVOCATION ticket={} table={}",
                        request.requestId(), request.ref().address().tableId());
                case RequestScenarioSimulationPayload request -> LOG.info(
                        "[usb-journal-wire] request kind=SCENARIO ticket={} table={}",
                        request.requestId(), request.selection().ref().address().tableId());
                case Cancel cancel -> LOG.info("[usb-journal-wire] cancel stream={} ticket={}", cancel.stream(), cancel.ticket());
                default -> {}
            }
        }
        context.write(message, promise);
    }

    private void observe(Object message) {
        if (message instanceof BundlePacket<?> bundle) {
            bundle.subPackets().forEach(this::observe);
        } else if (message instanceof ClientboundCustomPayloadPacket packet) {
            switch (packet.payload()) {
                case SyncCatalogHashPayload hash -> announcement = hash.identity();
                case JournalTransferPayload piece -> logFragment(piece);
                case SyncLootInvocationPayload invocation -> logFragment(invocation.asTransfer());
                case SyncSimulationAssistPayload incoming -> assist = incoming;
                case ScenarioRequestRejectedPayload rejected -> {
                    rejection = rejected;
                    LOG.info("[usb-journal-wire] rejected generation={} table={} request={} reason={}",
                            rejected.currentGeneration(), rejected.ref().address().tableId(), rejected.requestId(), rejected.reason());
                }
                case SyncScenarioResultPayload result -> LOG.info(
                        "[usb-journal-wire] measurement generation={} table={} request={} simulation={} input={} wire_bytes={}",
                        result.ref().generation(), result.ref().address().tableId(), result.requestId(),
                        result.simulation(), result.inputKey(), result.wire().length);
                default -> {}
            }
        }
    }

    private static void logFragment(JournalTransferPayload piece) {
        var bytes = piece.bytes();
        // 压缩信封第一片的编码标识及正文长度来自线路原始字节。
        boolean hasHeader = switch (piece.kind()) {
            case CATALOG, TABLE_DETAIL, LOOT_INVOCATION -> piece.offset() == 0 && bytes.length >= Byte.BYTES + Integer.BYTES;
            default -> false;
        };
        int encoding = hasHeader ? Byte.toUnsignedInt(bytes[0]) : -1;
        int body = hasHeader ? ByteBuffer.wrap(bytes).getInt(Byte.BYTES) : -1;
        LOG.info("[usb-journal-wire] fragment kind={} ticket={} revision={} total={} offset={} bytes={} encoding={} body={}",
                piece.kind(), piece.ticket(), piece.revision(), piece.total(), piece.offset(), bytes.length, encoding, body);
    }
}
