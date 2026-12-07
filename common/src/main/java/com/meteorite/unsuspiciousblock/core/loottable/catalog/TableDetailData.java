package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;

import java.util.List;

/** 内容寻址的静态表详情，调用签发信息随目录索引下发。 */
public record TableDetailData(TableDefinition definition, ProjectionCoverage nativeCoverage, List<Integer> nativePathCounts) {
    public TableDetailData {
        nativePathCounts = List.copyOf(nativePathCounts);
    }
}
