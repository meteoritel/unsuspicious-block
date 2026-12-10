package com.meteorite.unsuspiciousblock.core.network.payload.s2c;

import com.meteorite.unsuspiciousblock.Constants;
import io.netty.buffer.ByteBuf;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.EnumMap;

/** 在写入时记录每层的实际字节及静态池引用复用率。 */
final class CatalogEncodingProfile {
    enum Section {HEADER, SYMBOLS, STRUCTURE, DECLARATIONS, ITEMS, PATHS, CONDITIONS, FUNCTIONS, CHILDREN, HINTS, MEASUREMENTS}

    private final ByteBuf buffer;
    private final int start;
    private final EnumMap<Section, Integer> bytes = new EnumMap<>(Section.class);
    private final BitSet conditions = new BitSet();
    private final BitSet functions = new BitSet();
    private int conditionNodes;
    private int functionNodes;
    private int conditionRefs;
    private int functionRefs;

    private CatalogEncodingProfile(ByteBuf buffer) {
        this.buffer = buffer;
        this.start = buffer.writerIndex();
    }

    static @Nullable CatalogEncodingProfile start(ByteBuf buffer) {
        return Constants.LOOT_PROFILE_ENABLED ? new CatalogEncodingProfile(buffer) : null;
    }

    static int mark(@Nullable CatalogEncodingProfile profile) {
        return profile == null ? 0 : profile.buffer.writerIndex();
    }

    static void section(@Nullable CatalogEncodingProfile profile, Section section, int start) {
        if (profile != null) profile.bytes(section, profile.buffer.writerIndex() - start);
    }

    void bytes(Section section, int count) {
        bytes.merge(section, count, Integer::sum);
    }

    void pool(int conditionCount, int functionCount) {
        conditionNodes = conditionCount;
        functionNodes = functionCount;
    }

    void reference(boolean condition, int id) {
        if (condition) {
            conditionRefs++;
            conditions.set(id);
        } else {
            functionRefs++;
            functions.set(id);
        }
    }

    void log(String layer, Object scope) {
        int size = buffer.writerIndex() - start + bytes.getOrDefault(Section.SYMBOLS, 0);
        Constants.LOG.info("{}Archaeology catalog encoding: layer={} scope={} bytes={} sections={} "
                                + "condition_nodes={} condition_refs={} repeated_condition_refs={} "
                                + "function_nodes={} function_refs={} repeated_function_refs={}",
                Constants.LOG_TAG, layer, scope, size, bytes,
                conditionNodes, conditionRefs, conditionRefs - conditions.cardinality(),
                functionNodes, functionRefs, functionRefs - functions.cardinality());
    }
}
