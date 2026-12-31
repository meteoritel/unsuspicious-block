package com.meteorite.unsuspiciousblock.core.network;

import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload;
import com.meteorite.unsuspiciousblock.core.journal.catalog.PersonalLootSessions;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestTableDetailPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioCachePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioCachePayload;

import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestSimulationAssistPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncSimulationAssistPayload;
import com.meteorite.unsuspiciousblock.core.network.journal.SimulationAssistHandler;
import com.meteorite.unsuspiciousblock.core.cat.CatNetworkHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalCatalogHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.LootTableManagementHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalStateHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.ReaderScanLevelHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.ScenarioSimulationHandler;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.CatLightStepTogglePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.DeleteJournalLogPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestCatalogPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestJournalLogPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestJournalStateFullPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestLootTableManagementPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioSimulationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogNotePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateJournalLogRetentionPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateLootTableTranslationsPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateReaderScanLevelPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateTrackedLootTablePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncCatalogHashPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncCatFavorPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncEnchantmentRevealListPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncAnvilCostsPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncReaderScanResultPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioResultPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootTableManagementPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncUntrackedCatalogNoticePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootManagementDataPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.NotifyTableCompletionRewardPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalLogEditResultPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.PanningStatePayload;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.resources.ResourceLocation;

import java.util.function.BiConsumer;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload;

/**
 * 公共网络声明：维护通道类型、codec 与 C2S 服务端处理函数。
 */
public final class ModPayloads {
    /** 公共下行声明和请求格式使用的网络协议版本。 */
    public static final String PROTOCOL_VERSION = "4.70";

    private ModPayloads() {
    }

    /**
     * C2S payload 描述：类型 + 编解码 + 服务端处理函数
     */
    public record C2S<T extends CustomPacketPayload>(
            CustomPacketPayload.Type<T> type,
            StreamCodec<RegistryFriendlyByteBuf, T> streamCodec,
            BiConsumer<ServerPlayer, T> handler) {
    }

    /**
     * C2S payload 列表（服务端处理）
     */
    public static final List<C2S<?>> C2S_PAYLOADS = List.of(
            new C2S<>(RequestSimulationAssistPayload.TYPE, RequestSimulationAssistPayload.STREAM_CODEC, SimulationAssistHandler::handle),
            new C2S<>(UpdateReaderScanLevelPayload.TYPE, UpdateReaderScanLevelPayload.STREAM_CODEC,
                    (player, payload) -> ReaderScanLevelHandler.handleUpdateReaderScanLevel(payload, player)),
            new C2S<>(RequestCatalogPayload.TYPE, RequestCatalogPayload.STREAM_CODEC,
                    JournalCatalogHandler::handleRequestCatalog),
            new C2S<>(RequestTableDetailPayload.TYPE, RequestTableDetailPayload.STREAM_CODEC,
                    JournalCatalogHandler::handleRequestDetail),
            new C2S<>(JournalTransferPayload.Cancel.TYPE, JournalTransferPayload.Cancel.STREAM_CODEC,
                    JournalCatalogHandler::handleCancel),
            new C2S<>(RequestLootTableManagementPayload.TYPE, RequestLootTableManagementPayload.STREAM_CODEC,
                    LootTableManagementHandler::handleRequest),
            new C2S<>(UpdateTrackedLootTablePayload.TYPE, UpdateTrackedLootTablePayload.STREAM_CODEC,
                    LootTableManagementHandler::handleUpdate),
            new C2S<>(UpdateLootTableTranslationsPayload.TYPE,
                    UpdateLootTableTranslationsPayload.STREAM_CODEC,
                    LootTableManagementHandler::handleTranslationUpdate),
            new C2S<>(RequestJournalStateFullPayload.TYPE, RequestJournalStateFullPayload.STREAM_CODEC,
                    JournalStateHandler::handleRequestFull),
            new C2S<>(RequestJournalLogPayload.TYPE, RequestJournalLogPayload.STREAM_CODEC,
                    JournalLogHandler::handleRequest),
            new C2S<>(UpdateJournalLogNotePayload.TYPE, UpdateJournalLogNotePayload.STREAM_CODEC,
                    JournalLogHandler::handleUpdateNote),
            new C2S<>(DeleteJournalLogPayload.TYPE, DeleteJournalLogPayload.STREAM_CODEC,
                    JournalLogHandler::handleDeleteLogs),
            new C2S<>(UpdateJournalLogRetentionPayload.TYPE, UpdateJournalLogRetentionPayload.STREAM_CODEC,
                    JournalLogHandler::handleUpdateRetention),
            new C2S<>(CatLightStepTogglePayload.TYPE, CatLightStepTogglePayload.STREAM_CODEC,
                    (player, payload) -> CatNetworkHandler.handleLightStepToggle(player)),
            new C2S<>(RequestLootInvocationPayload.TYPE, RequestLootInvocationPayload.STREAM_CODEC,
                    ScenarioSimulationHandler::handleInvocation),
            new C2S<>(RequestScenarioCachePayload.TYPE, RequestScenarioCachePayload.STREAM_CODEC,
                    ScenarioSimulationHandler::handleCache),
            new C2S<>(RequestPersonalScenarioPayload.TYPE, RequestPersonalScenarioPayload.STREAM_CODEC,
                    PersonalLootSessions::handle),
            new C2S<>(RequestScenarioSimulationPayload.TYPE, RequestScenarioSimulationPayload.STREAM_CODEC,
                    ScenarioSimulationHandler::handleRequest)
    );

    /**
     * 下行通道声明：类型与编解码由公共网络层持有，客户端接收绑定留在 client。
     */
    public record S2C<T extends CustomPacketPayload>(
            CustomPacketPayload.Type<T> type,
            StreamCodec<RegistryFriendlyByteBuf, T> streamCodec) {

    }

    /**
     * 公共 codec 注册与客户端绑定直接引用同一类型化声明。
     */
    public static final S2C<SyncCatalogHashPayload> SYNC_CATALOG_HASH =
            new S2C<>(SyncCatalogHashPayload.TYPE, SyncCatalogHashPayload.STREAM_CODEC);
    public static final S2C<SyncLootTableManagementPayload> SYNC_LOOT_TABLE_MANAGEMENT =
            new S2C<>(SyncLootTableManagementPayload.TYPE, SyncLootTableManagementPayload.STREAM_CODEC);
    public static final S2C<SyncLootManagementDataPayload> SYNC_LOOT_MANAGEMENT_DATA =
            new S2C<>(SyncLootManagementDataPayload.TYPE, SyncLootManagementDataPayload.STREAM_CODEC);
    public static final S2C<JournalTransferPayload> JOURNAL_TRANSFER =
            new S2C<>(JournalTransferPayload.TYPE, JournalTransferPayload.STREAM_CODEC);
    public static final S2C<JournalLogEditResultPayload> JOURNAL_LOG_EDIT_RESULT =
            new S2C<>(JournalLogEditResultPayload.TYPE, JournalLogEditResultPayload.STREAM_CODEC);
    public static final S2C<SyncCatFavorPayload> SYNC_CAT_FAVOR =
            new S2C<>(SyncCatFavorPayload.TYPE, SyncCatFavorPayload.STREAM_CODEC);
    public static final S2C<SyncReaderScanResultPayload> SYNC_READER_SCAN_RESULT =
            new S2C<>(SyncReaderScanResultPayload.TYPE, SyncReaderScanResultPayload.STREAM_CODEC);
    public static final S2C<SyncReaderScanResultPayload.Emptied> READER_SCAN_EMPTIED =
            new S2C<>(SyncReaderScanResultPayload.Emptied.TYPE, SyncReaderScanResultPayload.Emptied.STREAM_CODEC);
    public static final S2C<SyncEnchantmentRevealListPayload> SYNC_ENCHANTMENT_REVEAL_LIST =
            new S2C<>(SyncEnchantmentRevealListPayload.TYPE, SyncEnchantmentRevealListPayload.STREAM_CODEC);
    public static final S2C<SyncAnvilCostsPayload> SYNC_ANVIL_COSTS =
            new S2C<>(SyncAnvilCostsPayload.TYPE, SyncAnvilCostsPayload.STREAM_CODEC);
    public static final S2C<NotifyTableCompletionRewardPayload> NOTIFY_TABLE_COMPLETION_REWARD =
            new S2C<>(NotifyTableCompletionRewardPayload.TYPE, NotifyTableCompletionRewardPayload.STREAM_CODEC);
    public static final S2C<SyncLootInvocationPayload> SYNC_LOOT_INVOCATION =
            new S2C<>(SyncLootInvocationPayload.TYPE, SyncLootInvocationPayload.STREAM_CODEC);
    public static final S2C<SyncScenarioCachePayload> SYNC_SCENARIO_CACHE =
            new S2C<>(SyncScenarioCachePayload.TYPE, SyncScenarioCachePayload.STREAM_CODEC);
    public static final S2C<SyncPersonalScenarioPayload> SYNC_PERSONAL_SCENARIO =
            new S2C<>(SyncPersonalScenarioPayload.TYPE, SyncPersonalScenarioPayload.STREAM_CODEC);
    public static final S2C<SyncScenarioResultPayload> SYNC_SCENARIO_RESULT =
            new S2C<>(SyncScenarioResultPayload.TYPE, SyncScenarioResultPayload.STREAM_CODEC);
    public static final S2C<ScenarioRequestRejectedPayload> SCENARIO_REQUEST_REJECTED =
            new S2C<>(ScenarioRequestRejectedPayload.TYPE, ScenarioRequestRejectedPayload.STREAM_CODEC);
    public static final S2C<SyncSimulationAssistPayload> SYNC_SIMULATION_ASSIST =
            new S2C<>(SyncSimulationAssistPayload.TYPE, SyncSimulationAssistPayload.STREAM_CODEC);
    public static final S2C<PanningStatePayload> PANNING_STATE =
            new S2C<>(PanningStatePayload.TYPE, PanningStatePayload.STREAM_CODEC);
    public static final S2C<SyncUntrackedCatalogNoticePayload> SYNC_UNTRACKED_CATALOG_NOTICE =
            new S2C<>(SyncUntrackedCatalogNoticePayload.TYPE, SyncUntrackedCatalogNoticePayload.STREAM_CODEC);

    public static final List<S2C<?>> S2C_PAYLOADS = List.of(
            SYNC_CATALOG_HASH,
            SYNC_LOOT_TABLE_MANAGEMENT,
            SYNC_LOOT_MANAGEMENT_DATA,
            JOURNAL_TRANSFER,
            JOURNAL_LOG_EDIT_RESULT,
            SYNC_CAT_FAVOR,
            SYNC_READER_SCAN_RESULT,
            READER_SCAN_EMPTIED,
            SYNC_ENCHANTMENT_REVEAL_LIST,
            SYNC_ANVIL_COSTS,
            NOTIFY_TABLE_COMPLETION_REWARD,
            SYNC_LOOT_INVOCATION,
            SYNC_SCENARIO_CACHE,
            SYNC_PERSONAL_SCENARIO,
            SYNC_SCENARIO_RESULT,
            SCENARIO_REQUEST_REJECTED,
            SYNC_SIMULATION_ASSIST,
            PANNING_STATE,
            SYNC_UNTRACKED_CATALOG_NOTICE
    );

    static {
        checkUniqueChannels("C2S", C2S_PAYLOADS.stream().map(payload -> payload.type().id()).toList());
        checkUniqueChannels("S2C", S2C_PAYLOADS.stream().map(payload -> payload.type().id()).toList());
    }

    private static void checkUniqueChannels(String direction, List<ResourceLocation> channels) {
        Set<ResourceLocation> seen = new HashSet<>();
        for (ResourceLocation channel : channels) {
            if (!seen.add(channel)) {
                throw new IllegalStateException("Duplicate " + direction + " payload channel: " + channel);
            }
        }
    }

}
