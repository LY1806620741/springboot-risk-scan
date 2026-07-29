package com.riskscan.core.report;

import com.riskscan.core.model.AnalysisResult;
import com.riskscan.core.model.CallChain;
import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.ConflictPoint;
import com.riskscan.core.model.DataFlow;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.EntryPoint;
import com.riskscan.core.model.ModuleInfo;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.RiskCategory;
import com.riskscan.core.model.RiskLevel;
import com.riskscan.core.model.TableStats;
import com.riskscan.core.model.WritePoint;

import java.util.Comparator;
import java.util.Date;
import java.util.List;

/**
 * Multi-format report generation: Markdown, JSON, standalone HTML.
 * Pure string building, no PSI - fully unit-testable.
 */
public final class Reporters {

    private Reporters() {}

    private static final Comparator<ConcurrencyRisk> RISK_ORDER =
            Comparator.comparingInt((ConcurrencyRisk r) -> -r.getLevel().ordinal())
                    .thenComparing(r -> r.getCategory().name())
                    .thenComparing(r -> r.getTitle());

    // ============================ Markdown ============================

    public static String markdown(AnalysisResult r) {
        StringBuilder s = new StringBuilder();
        s.append("# Concurrency Analysis Report\n\n");
        s.append("Generated: ").append(new Date()).append("\n\n");
        s.append("## Summary\n\n");
        s.append("- Modules: ").append(r.getModules().size()).append("\n");
        s.append("- Entry Points: ").append(r.getEntryPoints().size()).append("\n");
        s.append("- DB Calls: ").append(r.getDbCalls().size()).append("\n");
        s.append("- Distributed/CAS Locks: ").append(r.getDistributedLocks().size()).append("\n");
        s.append("- Optimistic Locks: ").append(r.getOptimisticLocks().size()).append("\n");
        s.append("- Write Points: ").append(r.getWritePoints().size()).append("\n");
        s.append("- Conflict Points: ").append(r.getConflictPoints().size()).append("\n");
        s.append("- Data Flows: ").append(r.getDataFlows().size()).append("\n");
        s.append("- Risks: ").append(r.getRisks().size()).append("\n\n");
        s.append("### Risk Levels\n\n");
        s.append("- 🔴 HIGH: ").append(r.highRiskCount()).append("\n");
        s.append("- 🟡 MEDIUM: ").append(r.mediumRiskCount()).append("\n");
        s.append("- 🟢 LOW: ").append(r.lowRiskCount()).append("\n\n");

        s.append("## Conflict Points\n\n");
        if (r.getConflictPoints().isEmpty()) {
            s.append("_No cross-branch conflicts detected._\n\n");
        } else {
            for (ConflictPoint cp : r.getConflictPoints()) {
                s.append("### ").append(cp.isCoordinated() ? "🟢" : "🔴")
                        .append(" ").append(cp.getTargetKind()).append(": `").append(cp.getTarget()).append("`")
                        .append(" (").append(cp.branchCount()).append(" branches)\n\n");
                s.append("_").append(cp.getReason()).append("_\n\n");
                for (WritePoint w : cp.getWriters()) {
                    s.append("- `").append(w.getEntryPointKey()).append("` -> `")
                            .append(w.getDbCall().getClassName()).append(".").append(w.getDbCall().getMethodName())
                            .append("` [").append(w.getDbCall().getOperation()).append("]")
                            .append(w.isProtectedByLock() ? " 🔒" : " ⚠ no-lock")
                            .append(w.isInTransaction() ? " 🧱 tx" : "").append("\n");
                }
                s.append("\n");
            }
        }

        s.append("## All Risks\n\n");
        List<ConcurrencyRisk> sorted = new java.util.ArrayList<>(r.getRisks());
        sorted.sort(RISK_ORDER);
        for (ConcurrencyRisk risk : sorted) {
            String icon = icon(risk.getLevel());
            s.append("### ").append(icon).append(" [").append(risk.getCategory()).append("] ")
                    .append(risk.getTitle()).append("\n\n");
            s.append("- **Location**: ").append(risk.getLocation()).append("\n");
            s.append("- **Module**: ").append(risk.getModuleName()).append("\n\n");
            s.append("**Description**: ").append(risk.getDescription()).append("\n\n");
            s.append("**Suggestion**: ").append(risk.getSuggestion()).append("\n\n---\n\n");
        }

        s.append("## Table Access Statistics\n\n");
        s.append("| Table | Reads | Writes | Modules | Write-Modules | Opt Lock | Dist Lock |\n");
        s.append("|-------|-------|--------|---------|---------------|----------|-----------|\n");
        for (TableStats t : r.getTableStats()) {
            s.append("| ").append(t.getTableName())
                    .append(" | ").append(t.getReadCount())
                    .append(" | ").append(t.getWriteCount())
                    .append(" | ").append(t.getModules().size())
                    .append(" | ").append(String.join(", ", t.getWriteModules()))
                    .append(" | ").append(t.hasOptimisticLock() ? "Yes" : "No")
                    .append(" | ").append(t.hasDistributedLock() ? "Yes" : "No")
                    .append(" |\n");
        }

        s.append("\n## Distributed / CAS Locks\n\n");
        s.append("| Type | Operation | Key | Method | Module | tryLock | Timeout | Finally | Unlock |\n");
        s.append("|------|-----------|-----|--------|--------|---------|---------|---------|--------|\n");
        for (DistributedLock l : r.getDistributedLocks()) {
            s.append("| ").append(l.getLockType())
                    .append(" | ").append(l.getOperation())
                    .append(" | ").append(safe(l.getLockKey()))
                    .append(" | ").append(l.getMethodName())
                    .append(" | ").append(l.getModuleName())
                    .append(" | ").append(l.hasTryLock() ? "Yes" : "No")
                    .append(" | ").append(l.hasTimeout() ? "Yes" : "No")
                    .append(" | ").append(l.isInFinally() ? "Yes" : "No")
                    .append(" | ").append(l.hasUnlock() ? "Yes" : "No")
                    .append(" |\n");
        }

        s.append("\n## Data Flows\n\n");
        for (DataFlow df : r.getDataFlows()) {
            s.append("- **").append(df.getEntryPoint().key()).append("** -> `")
                    .append(df.getSink().getTableName()).append(".").append(df.getSink().getOperation())
                    .append("` (").append(df.getDataItem()).append(")");
            if (df.hasConflict()) {
                s.append(" ⚠ **conflict with**: ").append(String.join(", ", df.getConflictPeers()));
            }
            s.append("\n  - path: `").append(String.join("` -> `", df.getPath())).append("`\n");
        }
        return s.toString();
    }

    // ============================ JSON ============================

    public static String json(AnalysisResult r) {
        StringBuilder s = new StringBuilder();
        s.append("{\n");
        s.append("  \"generatedAt\": \"").append(new Date()).append("\",\n");
        s.append("  \"summary\": {\n");
        s.append("    \"modules\": ").append(r.getModules().size()).append(",\n");
        s.append("    \"entryPoints\": ").append(r.getEntryPoints().size()).append(",\n");
        s.append("    \"dbCalls\": ").append(r.getDbCalls().size()).append(",\n");
        s.append("    \"distributedLocks\": ").append(r.getDistributedLocks().size()).append(",\n");
        s.append("    \"optimisticLocks\": ").append(r.getOptimisticLocks().size()).append(",\n");
        s.append("    \"writePoints\": ").append(r.getWritePoints().size()).append(",\n");
        s.append("    \"conflictPoints\": ").append(r.getConflictPoints().size()).append(",\n");
        s.append("    \"dataFlows\": ").append(r.getDataFlows().size()).append(",\n");
        s.append("    \"risks\": ").append(r.getRisks().size()).append(",\n");
        s.append("    \"highRisks\": ").append(r.highRiskCount()).append(",\n");
        s.append("    \"mediumRisks\": ").append(r.mediumRiskCount()).append(",\n");
        s.append("    \"lowRisks\": ").append(r.lowRiskCount()).append("\n");
        s.append("  },\n");

        s.append("  \"conflicts\": [");
        for (int i = 0; i < r.getConflictPoints().size(); i++) {
            ConflictPoint cp = r.getConflictPoints().get(i);
            if (i > 0) s.append(",");
            s.append("\n    {\"target\":\"").append(esc(cp.getTarget())).append("\",")
                    .append("\"kind\":\"").append(cp.getTargetKind()).append("\",")
                    .append("\"branches\":").append(cp.branchCount()).append(",")
                    .append("\"coordinated\":").append(cp.isCoordinated()).append(",")
                    .append("\"reason\":\"").append(esc(cp.getReason())).append("\"}");
        }
        s.append("],\n");

        s.append("  \"risks\": [");
        List<ConcurrencyRisk> sorted = new java.util.ArrayList<>(r.getRisks());
        sorted.sort(RISK_ORDER);
        for (int i = 0; i < sorted.size(); i++) {
            ConcurrencyRisk rk = sorted.get(i);
            if (i > 0) s.append(",");
            s.append("\n    {\"level\":\"").append(rk.getLevel()).append("\",")
                    .append("\"category\":\"").append(rk.getCategory()).append("\",")
                    .append("\"title\":\"").append(esc(rk.getTitle())).append("\",")
                    .append("\"location\":\"").append(esc(rk.getLocation())).append("\",")
                    .append("\"module\":\"").append(esc(rk.getModuleName())).append("\",")
                    .append("\"table\":\"").append(esc(safe(rk.getRelatedTable()))).append("\"}");
        }
        s.append("\n  ]\n");
        s.append("}\n");
        return s.toString();
    }

    // ============================ HTML ============================

    public static String html(AnalysisResult r) {
        StringBuilder s = new StringBuilder();
        s.append("<!DOCTYPE html><html><head><meta charset='utf-8'>");
        s.append("<title>Concurrency Analysis Report</title>");
        s.append("<style>");
        s.append("body{font-family:-apple-system,Segoe UI,Roboto,sans-serif;margin:24px;color:#222;}");
        s.append("h1,h2,h3{color:#1a1a2e;}");
        s.append("table{border-collapse:collapse;width:100%;margin:8px 0 20px;}");
        s.append("th,td{border:1px solid #ddd;padding:6px 10px;text-align:left;font-size:13px;}");
        s.append("th{background:#f5f6fa;}");
        s.append(".high{color:#c0392b;font-weight:bold;}");
        s.append(".med{color:#d68910;font-weight:bold;}");
        s.append(".low{color:#27ae60;font-weight:bold;}");
        s.append(".ok{color:#27ae60;}.bad{color:#c0392b;font-weight:bold;}");
        s.append(".card{border:1px solid #e0e0e0;border-radius:8px;padding:12px 16px;margin:10px 0;background:#fff;}");
        s.append(".tag{display:inline-block;padding:2px 8px;border-radius:10px;font-size:11px;background:#eef;}"
                + ".tag.lock{background:#e8f5e9;color:#2e7d32;}"
                + ".tag.nolock{background:#fbe9e7;color:#c62828;}"
                + ".tag.tx{background:#e3f2fd;color:#1565c0;}");
        s.append("code{background:#f4f4f4;padding:1px 4px;border-radius:3px;font-size:12px;}");
        s.append("</style></head><body>");
        s.append("<h1>Concurrency Analysis Report</h1>");
        s.append("<p>Generated: ").append(new Date()).append("</p>");

        s.append("<h2>Summary</h2><div class='card'>");
        s.append("<b>Modules:</b> ").append(r.getModules().size()).append(" &nbsp; ");
        s.append("<b>Entry Points:</b> ").append(r.getEntryPoints().size()).append(" &nbsp; ");
        s.append("<b>DB Calls:</b> ").append(r.getDbCalls().size()).append(" &nbsp; ");
        s.append("<b>Write Points:</b> ").append(r.getWritePoints().size()).append(" &nbsp; ");
        s.append("<b>Conflicts:</b> ").append(r.getConflictPoints().size()).append(" &nbsp; ");
        s.append("<b>Data Flows:</b> ").append(r.getDataFlows().size()).append("<br>");
        s.append("<span class='high'>HIGH: ").append(r.highRiskCount()).append("</span> &nbsp; ");
        s.append("<span class='med'>MEDIUM: ").append(r.mediumRiskCount()).append("</span> &nbsp; ");
        s.append("<span class='low'>LOW: ").append(r.lowRiskCount()).append("</span>");
        s.append("</div>");

        s.append("<h2>Conflict Points</h2>");
        if (r.getConflictPoints().isEmpty()) {
            s.append("<div class='card'><span class='ok'>✓ No cross-branch conflicts detected.</span></div>");
        } else {
            for (ConflictPoint cp : r.getConflictPoints()) {
                s.append("<div class='card'>");
                s.append("<h3>").append(cp.isCoordinated() ? "<span class='ok'>✓</span>" : "<span class='bad'>⚠</span>")
                        .append(" ").append(cp.getTargetKind()).append(": <code>")
                        .append(esc(cp.getTarget())).append("</code> (")
                        .append(cp.branchCount()).append(" branches)</h3>");
                s.append("<p><i>").append(esc(cp.getReason())).append("</i></p><ul>");
                for (WritePoint w : cp.getWriters()) {
                    s.append("<li><code>").append(esc(w.getEntryPointKey())).append("</code> -> <code>")
                            .append(esc(w.getDbCall().getClassName())).append(".").append(esc(w.getDbCall().getMethodName()))
                            .append("</code> [").append(w.getDbCall().getOperation()).append("] ");
                    s.append(w.isProtectedByLock() ? "<span class='tag lock'>locked</span>"
                            : "<span class='tag nolock'>no-lock</span>");
                    if (w.isInTransaction()) s.append(" <span class='tag tx'>tx</span>");
                    s.append("</li>");
                }
                s.append("</ul></div>");
            }
        }

        s.append("<h2>Risks</h2>");
        List<ConcurrencyRisk> sorted = new java.util.ArrayList<>(r.getRisks());
        sorted.sort(RISK_ORDER);
        s.append("<table><tr><th>Level</th><th>Category</th><th>Title</th><th>Location</th><th>Table</th></tr>");
        for (ConcurrencyRisk rk : sorted) {
            String cls = rk.getLevel() == RiskLevel.HIGH ? "high"
                    : rk.getLevel() == RiskLevel.MEDIUM ? "med" : "low";
            s.append("<tr><td class='").append(cls).append("'>").append(rk.getLevel())
                    .append("</td><td>").append(rk.getCategory())
                    .append("</td><td>").append(esc(rk.getTitle()))
                    .append("</td><td><code>").append(esc(rk.getLocation()))
                    .append("</code></td><td>").append(safe(rk.getRelatedTable())).append("</td></tr>");
        }
        s.append("</table>");

        s.append("<h2>Table Statistics</h2>");
        s.append("<table><tr><th>Table</th><th>Reads</th><th>Writes</th><th>Modules</th>"
                + "<th>Opt Lock</th><th>Dist Lock</th></tr>");
        for (TableStats t : r.getTableStats()) {
            s.append("<tr><td><code>").append(t.getTableName()).append("</code></td><td>")
                    .append(t.getReadCount()).append("</td><td>").append(t.getWriteCount())
                    .append("</td><td>").append(t.getModules().size()).append("</td><td>")
                    .append(t.hasOptimisticLock() ? "✓" : "—").append("</td><td>")
                    .append(t.hasDistributedLock() ? "✓" : "—").append("</td></tr>");
        }
        s.append("</table>");

        s.append("<h2>Data Flows</h2><table><tr><th>Entry Point</th><th>Sink</th>"
                + "<th>Data Item</th><th>Conflict Peers</th></tr>");
        for (DataFlow df : r.getDataFlows()) {
            s.append("<tr><td><code>").append(esc(df.getEntryPoint().key())).append("</code></td><td><code>")
                    .append(esc(df.getSink().getTableName())).append(".").append(df.getSink().getOperation())
                    .append("</code></td><td>").append(esc(df.getDataItem())).append("</td><td>");
            if (df.hasConflict()) {
                for (String p : df.getConflictPeers()) {
                    s.append("<code>").append(esc(p)).append("</code> ");
                }
            } else {
                s.append("<span class='ok'>—</span>");
            }
            s.append("</td></tr>");
        }
        s.append("</table>");

        s.append("</body></html>");
        return s.toString();
    }

    // ============================ helpers ============================

    private static String icon(RiskLevel level) {
        switch (level) {
            case HIGH: return "🔴";
            case MEDIUM: return "🟡";
            case LOW: return "🟢";
            default: return "⚪";
        }
    }

    private static String safe(String s) {
        return s == null ? "-" : s;
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
