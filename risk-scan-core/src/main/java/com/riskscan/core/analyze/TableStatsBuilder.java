package com.riskscan.core.analyze;

import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.TableStats;
import com.riskscan.core.util.NameUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Aggregates per-table access statistics from the flat list of {@link DbCall}s.
 * Pure logic, no PSI dependency - fully unit-testable.
 */
public final class TableStatsBuilder {

    private TableStatsBuilder() {}

    public static List<TableStats> build(List<DbCall> dbCalls,
                                         List<DistributedLock> distributedLocks,
                                         List<OptimisticLockInfo> optimisticLocks) {
        if (dbCalls == null) {
            dbCalls = Collections.emptyList();
        }
        Map<String, Builder> byTable = new LinkedHashMap<>();

        for (DbCall call : dbCalls) {
            String table = normalize(call.getTableName());
            if (table == null || table.equals("unknown")) {
                continue;
            }
            Builder b = byTable.computeIfAbsent(table, Builder::new);
            b.modules.add(call.getModuleName());
            if (call.isWrite()) {
                b.writeCount++;
                b.writeModules.add(call.getModuleName());
            } else {
                b.readCount++;
            }
        }

        List<TableStats> result = new ArrayList<>();
        for (Builder b : byTable.values()) {
            boolean hasOptLock = anyOptLockForTable(optimisticLocks, b.table);
            boolean hasDistLock = anyDistLockForTable(distributedLocks, b.table);
            result.add(new TableStats(
                    b.table, b.readCount, b.writeCount,
                    b.modules, b.writeModules, hasOptLock, hasDistLock));
        }
        result.sort(Comparator
                .comparingInt((TableStats t) -> t.getWriteCount()).reversed()
                .thenComparing(Comparator
                        .comparingInt((TableStats t) -> t.getReadCount()).reversed()));
        return result;
    }

    private static boolean anyOptLockForTable(List<OptimisticLockInfo> locks, String table) {
        if (locks == null) return false;
        for (OptimisticLockInfo l : locks) {
            if (l.getTableName() != null && l.getTableName().equalsIgnoreCase(table)) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyDistLockForTable(List<DistributedLock> locks, String table) {
        if (locks == null) return false;
        for (DistributedLock l : locks) {
            if (NameUtil.lockKeyMentionsTable(l.getLockKey(), table)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String table) {
        return table == null ? null : table.trim().toLowerCase(Locale.ROOT);
    }

    private static final class Builder {
        final String table;
        final Set<String> modules = new HashSet<>();
        final Set<String> writeModules = new HashSet<>();
        int readCount = 0;
        int writeCount = 0;

        Builder(String table) {
            this.table = table;
        }
    }
}
