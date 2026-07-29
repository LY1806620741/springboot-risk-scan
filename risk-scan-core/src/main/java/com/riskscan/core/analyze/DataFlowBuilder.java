package com.riskscan.core.analyze;

import com.riskscan.core.model.CallChain;
import com.riskscan.core.model.CallChainNode;
import com.riskscan.core.model.DataFlow;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.EntryPoint;
import com.riskscan.core.model.WritePoint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Builds {@link DataFlow} descriptors from call chains and write points, and
 * attaches conflict peers (other entry points writing the same sink target).
 *
 * <p>Pure logic over already-collected call chains and write points - no PSI
 * dependency, fully unit-testable.</p>
 */
public final class DataFlowBuilder {

    private DataFlowBuilder() {}

    /**
     * @param entryPoints all entry points (looked up by key)
     * @param callChains  call chains rooted at entry points (carrying the optional tree)
     * @param writePoints all write points (for computing conflict peers)
     * @return one DataFlow per (entry point, DB write) reachable from the call chain
     */
    public static List<DataFlow> build(List<EntryPoint> entryPoints,
                                       List<CallChain> callChains,
                                       List<WritePoint> writePoints) {
        // index entry points by their key (className.methodName)
        Map<String, EntryPoint> epByKey = new HashMap<>();
        for (EntryPoint ep : entryPoints) {
            epByKey.put(ep.key(), ep);
        }

        // map: table (lowercased) -> set of entry-point keys that write it (for conflict peers)
        Map<String, Set<String>> writersByTable = new LinkedHashMap<>();
        for (WritePoint wp : writePoints) {
            String t = wp.table();
            if (t == null || t.equalsIgnoreCase("unknown")) {
                continue;
            }
            writersByTable
                    .computeIfAbsent(t.toLowerCase(Locale.ROOT), k -> new HashSet<>())
                    .add(wp.getEntryPointKey());
        }

        List<DataFlow> flows = new ArrayList<>();
        for (CallChain chain : callChains) {
            EntryPoint ep = epByKey.get(chain.getEntryPoint());
            if (ep == null) {
                // build a lightweight synthetic entry point so we still emit the flow
                ep = syntheticEntry(chain.getEntryPoint());
            }

            if (chain.hasTree()) {
                // walk the tree: emit one DataFlow per DB leaf, with the full path
                List<List<CallChainNode>> paths = new ArrayList<>();
                collectDbLeafPaths(chain.getRoot(), new ArrayList<>(), paths);
                for (List<CallChainNode> path : paths) {
                    CallChainNode leaf = path.get(path.size() - 1);
                    DbCall sink = leaf.getDbCall();
                    List<String> methodKeys = new ArrayList<>();
                    for (CallChainNode n : path) {
                        methodKeys.add(n.getMethodKey());
                    }
                    flows.add(makeFlow(ep, sink, methodKeys, writersByTable));
                }
            } else {
                // flat fallback: one DataFlow per DbCall, path = [entryPoint, sink]
                for (DbCall sink : chain.getDbCalls()) {
                    List<String> path = new ArrayList<>();
                    path.add(ep.key());
                    path.add(sink.getClassName() + "." + sink.getMethodName());
                    flows.add(makeFlow(ep, sink, path, writersByTable));
                }
            }
        }
        return Collections.unmodifiableList(flows);
    }

    private static DataFlow makeFlow(EntryPoint ep, DbCall sink, List<String> path,
                                     Map<String, Set<String>> writersByTable) {
        String dataItem = inferDataItem(sink);
        List<String> peers = computePeers(ep, sink, writersByTable);
        return new DataFlow(path, ep, sink, dataItem, peers);
    }

    private static List<String> computePeers(EntryPoint ep, DbCall sink,
                                             Map<String, Set<String>> writersByTable) {
        if (sink.getTableName() == null) {
            return Collections.emptyList();
        }
        Set<String> writers = writersByTable.get(sink.getTableName().toLowerCase(Locale.ROOT));
        if (writers == null || writers.size() < 2) {
            return Collections.emptyList();
        }
        List<String> peers = new ArrayList<>();
        for (String w : writers) {
            if (!w.equals(ep.key())) {
                peers.add(w);
            }
        }
        Collections.sort(peers);
        return peers;
    }

    private static String inferDataItem(DbCall sink) {
        if (sink.getTableName() == null) {
            return "unknown";
        }
        return sink.getTableName() + "." + sink.getOperation().name().toLowerCase();
    }

    private static EntryPoint syntheticEntry(String key) {
        int dot = key.lastIndexOf('.');
        String className = dot > 0 ? key.substring(0, dot) : key;
        String methodName = dot > 0 ? key.substring(dot + 1) : key;
        return new EntryPoint(methodName, className, "UNKNOWN", "unknown");
    }

    private static void collectDbLeafPaths(CallChainNode node, List<CallChainNode> acc,
                                           List<List<CallChainNode>> out) {
        acc.add(node);
        if (node.isDbLeaf()) {
            out.add(new ArrayList<>(acc));
        }
        for (CallChainNode child : node.getChildren()) {
            collectDbLeafPaths(child, acc, out);
        }
        acc.remove(acc.size() - 1);
    }
}
