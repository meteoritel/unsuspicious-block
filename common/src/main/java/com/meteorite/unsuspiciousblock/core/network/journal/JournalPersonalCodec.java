package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState.ItemProgress;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState.TableProgress;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry.ExcavationContext;
import com.meteorite.unsuspiciousblock.core.journal.state.ExcavationLogEntry.GameTimestamp;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation.ClearHistories;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation.TableChange;
import com.meteorite.unsuspiciousblock.core.journal.state.LootSourceType;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Preview;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Table;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogSummary.Totals;
import com.meteorite.unsuspiciousblock.core.network.payload.JournalTargetCodec;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** 个人流只投影当前玩家的公开身份和统计，历史条目可独立于目录解码。 */
public final class JournalPersonalCodec {
    private JournalPersonalCodec() {}

    /** 登录或恢复时的全表摘要。 */
    public record Summary(Totals totals, Map<ResourceLocation, Table> tables) {}

    /** 查询截点的有序历史。 */
    public record History(ResourceLocation table, List<ExcavationLogEntry> entries) {}

    /** 单表移除时保留表地址，清空操作与仅上限变化均无需传输条目。 */
    public record Delta(Totals totals, @Nullable ClearHistories clear, @Nullable ResourceLocation table,
                        @Nullable Table summary, @Nullable TableChange detail) {}

    static byte @Nullable [] encode(Kind kind, long revision, long ticket, Consumer<FriendlyByteBuf> writer) {
        try {
            return JournalWireCompression.encode(kind.maxBytes(), out ->
                    JournalWireCompression.writeRegistry(out, RegistryAccess.EMPTY, writer::accept)).bytes();
        } catch (EncoderException exception) {
            Constants.LOG.warn("{}Journal publication failed: kind={} revision={} ticket={}",
                    Constants.LOG_TAG, kind, revision, ticket, exception);
            return null;
        }
    }

    /** 仅在完整消费正文后交付，异常由分片会话触发恢复。 */
    public static <T> T decode(byte[] bytes, Kind kind, Function<FriendlyByteBuf, T> reader) {
        var buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(JournalWireCompression.decode(bytes, kind.maxBytes())));
        try {
            T result = reader.apply(buf);
            if (buf.isReadable()) throw new DecoderException("Trailing journal data");
            return result;
        } finally {
            buf.release();
        }
    }

    private static <T> void optional(FriendlyByteBuf buf, @Nullable T value, BiConsumer<FriendlyByteBuf, T> writer) {
        buf.writeBoolean(value != null);
        if (value != null) writer.accept(buf, value);
    }

    private static @Nullable LootSourceType readSource(FriendlyByteBuf buf) {
        return buf.readBoolean() ? LootSourceType.fromId(buf.readResourceLocation().toString()) : null;
    }

    private static int size(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > buf.readableBytes()) throw new DecoderException("Invalid journal collection");
        return count;
    }

    static void writeProgress(FriendlyByteBuf buf, ArchaeologyJournalState state, Set<ResourceLocation> ids) {
        var present = ids.stream().filter(id -> state.getTable(id) != null).toList();
        buf.writeVarInt(present.size());
        for (var id : present) {
            var table = ArchaeologyJournalServerCatalog.projectProgress(state.getTable(id));
            buf.writeResourceLocation(id);
            buf.writeBoolean(table.isUnlocked());
            buf.writeBoolean(table.isAllItemsUnlocked());
            buf.writeBoolean(table.isCompletionRewardClaimed());
            var signatures = table.getItemSignatures();
            buf.writeVarInt(signatures.size());
            for (var signature : signatures) {
                var item = Objects.requireNonNull(table.getItemProgress(signature));
                JournalTargetCodec.write(buf, signature);
                buf.writeBoolean(item.isUnlocked());
                buf.writeVarInt(item.getCount());
            }
        }
    }

    /** 基线与脏表增量使用相同的完整表投影。 */
    public static Map<ResourceLocation, TableProgress> readProgress(FriendlyByteBuf buf) {
        var tables = new LinkedHashMap<ResourceLocation, TableProgress>();
        for (int i = size(buf); i > 0; i--) {
            var id = buf.readResourceLocation();
            boolean unlocked = buf.readBoolean();
            boolean all = buf.readBoolean();
            boolean claimed = buf.readBoolean();
            var items = new LinkedHashMap<LootResultSignature, ItemProgress>();
            for (int j = size(buf); j > 0; j--) {
                var signature = JournalTargetCodec.read(buf);
                if (items.put(signature, ItemProgress.published(buf.readBoolean(), buf.readVarInt())) != null)
                    throw new DecoderException("Duplicate progress target");
            }
            if (tables.put(id, TableProgress.published(unlocked, all, claimed, items)) != null)
                throw new DecoderException("Duplicate progress table");
        }
        return tables;
    }

    private static void writeTime(FriendlyByteBuf buf, GameTimestamp time) {
        buf.writeVarLong(time.gameTime());
        buf.writeVarLong(time.dayTime());
    }

    private static GameTimestamp readTime(FriendlyByteBuf buf) {
        return new GameTimestamp(buf.readVarLong(), buf.readVarLong());
    }

    private static void writeLoot(FriendlyByteBuf buf, Map<String, Integer> loot) {
        buf.writeVarInt(loot.size());
        loot.forEach((key, count) -> {
            var identity = LootResultSignature.fromStoredKey(key);
            if (identity == null) throw new EncoderException("Invalid history target");
            JournalTargetCodec.write(buf, identity);
            buf.writeVarInt(count);
        });
    }

    private static Map<String, Integer> readLoot(FriendlyByteBuf buf) {
        var loot = new LinkedHashMap<String, Integer>();
        for (int i = size(buf); i > 0; i--) {
            var key = JournalTargetCodec.read(buf).toStoredKey();
            int count = buf.readVarInt();
            if (count <= 0) throw new DecoderException("Invalid history count");
            loot.merge(key, count, Math::addExact);
        }
        return loot;
    }

    private static void writeEntry(FriendlyByteBuf buf, ExcavationLogEntry entry) {
        buf.writeUUID(entry.entryId());
        optional(buf, entry.lootSource(), (out, source) -> out.writeResourceLocation(source.id()));
        buf.writeResourceLocation(entry.dimensionId());
        optional(buf, entry.context().sourceBlockId(), FriendlyByteBuf::writeResourceLocation);
        optional(buf, entry.structureId(), FriendlyByteBuf::writeResourceLocation);
        buf.writeResourceLocation(entry.biomeId());
        buf.writeBlockPos(entry.pos());
        writeTime(buf, entry.created());
        writeTime(buf, entry.lastUpdated());
        writeLoot(buf, entry.expectedLoot());
        writeLoot(buf, entry.actualLoot());
        buf.writeUtf(entry.note(), JournalLogMutation.MAX_NOTE_LENGTH);
        buf.writeCollection(entry.tableStack() == null ? List.of() : entry.tableStack(), FriendlyByteBuf::writeResourceLocation);
    }

    private static ExcavationLogEntry readEntry(FriendlyByteBuf buf) {
        UUID id = buf.readUUID();
        var source = readSource(buf);
        var context = new ExcavationContext(buf.readResourceLocation(), buf.readNullable(FriendlyByteBuf::readResourceLocation),
                buf.readNullable(FriendlyByteBuf::readResourceLocation), buf.readResourceLocation(), buf.readBlockPos());
        var created = readTime(buf);
        var updated = readTime(buf);
        var expected = readLoot(buf);
        var actual = readLoot(buf);
        var note = buf.readUtf(JournalLogMutation.MAX_NOTE_LENGTH);
        var stack = new ArrayList<ResourceLocation>();
        for (int i = size(buf); i > 0; i--) stack.add(buf.readResourceLocation());
        return new ExcavationLogEntry(id, source, context, created, updated, expected, actual, note, stack.isEmpty() ? null : stack);
    }

    static void writeHistory(FriendlyByteBuf buf, ResourceLocation id, List<ExcavationLogEntry> entries) {
        buf.writeResourceLocation(id);
        buf.writeCollection(entries, JournalPersonalCodec::writeEntry);
    }

    /** 历史仅包含界面需要的条目，表级数据由摘要提供。 */
    public static History readHistory(FriendlyByteBuf buf) {
        var id = buf.readResourceLocation();
        var entries = new ArrayList<ExcavationLogEntry>();
        for (int i = size(buf); i > 0; i--) entries.add(readEntry(buf));
        return new History(id, entries);
    }

    private static void writeTable(FriendlyByteBuf buf, Table table) {
        optional(buf, table.firstGameTime(), FriendlyByteBuf::writeVarLong);
        optional(buf, table.firstDayTime(), FriendlyByteBuf::writeVarLong);
        optional(buf, table.firstSource(), (out, source) -> out.writeResourceLocation(source.id()));
        optional(buf, table.latest(), JournalPersonalCodec::writeTime);
        buf.writeVarInt(table.count());
        buf.writeVarInt(table.noted());
        buf.writeVarInt(table.retention());
    }

    private static Table readTable(FriendlyByteBuf buf) {
        return new Table(buf.readNullable(FriendlyByteBuf::readVarLong), buf.readNullable(FriendlyByteBuf::readVarLong),
                readSource(buf), buf.readNullable(JournalPersonalCodec::readTime),
                buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
    }

    static void writeTotals(FriendlyByteBuf buf, Totals totals) {
        buf.writeVarInt(totals.limit());
        buf.writeVarInt(totals.count());
        buf.writeVarInt(totals.noted());
        var sourceCounts = totals.sourceCounts();
        buf.writeVarInt(sourceCounts.size());
        sourceCounts.forEach((sourceId, count) -> {
            buf.writeResourceLocation(sourceId);
            buf.writeVarLong(count);
        });
        optional(buf, totals.latest(), (out, preview) -> {
            out.writeResourceLocation(preview.tableId());
            writeTime(out, preview.updated());
            writeLoot(out, preview.loot());
        });
    }

    private static Totals readTotals(FriendlyByteBuf buf) {
        int limit = buf.readVarInt();
        int count = buf.readVarInt();
        int noted = buf.readVarInt();
        var sourceCounts = new LinkedHashMap<ResourceLocation, Long>();
        for (int i = size(buf); i > 0; i--) {
            ResourceLocation sourceId = buf.readResourceLocation();
            long sourceCount = buf.readVarLong();
            if (sourceCount <= 0L || sourceCounts.put(sourceId, sourceCount) != null) {
                throw new DecoderException("Invalid log source count");
            }
        }
        Preview latest = buf.readNullable(in -> new Preview(in.readResourceLocation(), readTime(in), readLoot(in)));
        var totals = new Totals(limit, count, noted, sourceCounts, latest);
        if (totals.limit() < 1 || totals.noted() < 0 || totals.noted() > totals.count()) {
            throw new DecoderException("Invalid log totals");
        }
        return totals;
    }

    static void writeSummary(FriendlyByteBuf buf, Map<ResourceLocation, JournalLogSummary.Projection> tables, int limit) {
        writeTotals(buf, JournalLogSummary.totals(tables, limit));
        buf.writeVarInt(tables.size());
        tables.forEach((id, projection) -> {
            buf.writeResourceLocation(id);
            writeTable(buf, projection.summary());
        });
    }

    /** 摘要不携带未选中表的历史。 */
    public static Summary readSummary(FriendlyByteBuf buf) {
        var totals = readTotals(buf);
        var tables = new LinkedHashMap<ResourceLocation, Table>();
        for (int i = size(buf); i > 0; i--) {
            if (tables.put(buf.readResourceLocation(), readTable(buf)) != null) throw new DecoderException("Duplicate log table");
        }
        return new Summary(totals, tables);
    }

    static void writeDelta(FriendlyByteBuf buf, Delta delta) {
        writeTotals(buf, delta.totals());
        optional(buf, delta.clear(), FriendlyByteBuf::writeEnum);
        optional(buf, delta.table(), FriendlyByteBuf::writeResourceLocation);
        if (delta.table() == null) return;
        optional(buf, delta.summary(), JournalPersonalCodec::writeTable);
        optional(buf, delta.detail(), (out, change) -> {
            optional(out, change.entry(), JournalPersonalCodec::writeEntry);
            out.writeCollection(change.removedEntryIds(), (buffer, id) -> buffer.writeUUID(id));
            out.writeBoolean(change.clearEntries());
        });
    }

    /** 变更随总计一次提交。 */
    public static Delta readDelta(FriendlyByteBuf buf) {
        var totals = readTotals(buf);
        var clear = buf.readNullable(in -> in.readEnum(ClearHistories.class));
        var table = buf.readNullable(FriendlyByteBuf::readResourceLocation);
        if (table == null) return new Delta(totals, clear, null, null, null);
        if (clear != null) throw new DecoderException("Conflicting log operations");
        var summary = buf.readNullable(JournalPersonalCodec::readTable);
        var detail = buf.readNullable(in -> {
            var entry = in.readNullable(JournalPersonalCodec::readEntry);
            var removed = new ArrayList<UUID>();
            for (int i = size(in); i > 0; i--) removed.add(in.readUUID());
            return new TableChange(table, entry, removed, in.readBoolean());
        });
        return new Delta(totals, null, table, summary, detail);
    }
}
