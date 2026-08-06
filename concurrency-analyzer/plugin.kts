import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.ui.RowFilter
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.*
import javax.swing.RowSorter.SortKey
import javax.swing.SortOrder
import javax.swing.table.DefaultTableModel
import javax.swing.table.TableModel
import javax.swing.table.TableRowSorter
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

val PLUGIN_ID = "concurrency-analyzer"
val TOOL_WINDOW_ID = "Concurrency Analyzer"

var currentResult: AnalysisResult? = null

class AnalyzeAction : AnAction("Analyze Concurrency Risks") {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        runAnalysis(project)
    }
}

fun runAnalysis(project: Project) {
    ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Analyzing Concurrency Risks", true) {
        var result: AnalysisResult? = null
        var error: String? = null

        override fun run(indicator: ProgressIndicator) {
            try {
                indicator.text = "Initializing analyzer..."
                val analyzer = ConcurrencyAnalyzer(project, indicator)
                result = analyzer.analyze()
            } catch (ex: Exception) {
                error = ex.message ?: ex.javaClass.name
            }
        }

        override fun onSuccess() {
            if (error != null) {
                Messages.showErrorDialog(project, "Analysis failed: $error", "Concurrency Analyzer")
                return
            }
            currentResult = result
            showResult(project, result!!)
        }
    })
}

fun showResult(project: Project, result: AnalysisResult) {
    val toolWindow = getOrCreateToolWindow(project)
    val panel = createResultPanel(result, project)
    val contentFactory = ContentFactory.getInstance()
    val content = contentFactory.createContent(panel, "", false)
    toolWindow.contentManager.removeAllContents(true)
    toolWindow.contentManager.addContent(content)
    toolWindow.show()

    val high = result.risks.count { it.level == RiskLevel.HIGH }
    val med = result.risks.count { it.level == RiskLevel.MEDIUM }
    val low = result.risks.count { it.level == RiskLevel.LOW }
    val summary = """
        Analysis Complete

        Modules:       ${result.modules.size}
        Entry Points:  ${result.entryPoints.size}
        DB Calls:      ${result.dbCalls.size}
        Write Points:  ${result.writePoints.size}
        Locks:         ${result.distributedLocks.size}
        Conflict Pts:  ${result.conflictPoints.size}
        Data Flows:    ${result.dataFlows.size}
        Risks:         ${result.risks.size}  (HIGH $high / MED $med / LOW $low)
    """.trimIndent()
    Messages.showInfoMessage(project, summary, "Concurrency Analyzer")
}

fun getOrCreateToolWindow(project: Project): ToolWindow {
    val manager = ToolWindowManager.getInstance(project)
    var toolWindow = manager.getToolWindow(TOOL_WINDOW_ID)
    if (toolWindow == null) {
        toolWindow = manager.registerToolWindow(TOOL_WINDOW_ID, false, ToolWindowAnchor.RIGHT)
    }
    return toolWindow
}

// ============================================================
// Result panel: summary header + filter + tabbed content + export
// ============================================================

fun createResultPanel(result: AnalysisResult, project: Project): JPanel {
    val panel = JPanel(BorderLayout())

    // ---- summary header ----
    val high = result.risks.count { it.level == RiskLevel.HIGH }
    val med = result.risks.count { it.level == RiskLevel.MEDIUM }
    val low = result.risks.count { it.level == RiskLevel.LOW }
    val summaryText = buildString {
        append("<html><b>Modules</b> ${result.modules.size}")
        append("  &nbsp;|&nbsp; <b>Entries</b> ${result.entryPoints.size}")
        append("  &nbsp;|&nbsp; <b>DB Calls</b> ${result.dbCalls.size}")
        append("  &nbsp;|&nbsp; <b>Write Points</b> ${result.writePoints.size}")
        append("  &nbsp;|&nbsp; <b>Locks</b> ${result.distributedLocks.size}")
        append("  &nbsp;|&nbsp; <b>Conflicts</b> ${result.conflictPoints.size}")
        append("  &nbsp;|&nbsp; <b>Data Flows</b> ${result.dataFlows.size}")
        append("  &nbsp;|&nbsp; <b>Risks</b> ${result.risks.size} ")
        append("<font color='#cc0000'>HIGH $high</font> / ")
        append("<font color='#cc8800'>MED $med</font> / ")
        append("<font color='#008800'>LOW $low</font>")
        append("</html>")
    }
    val summaryLabel = JLabel(summaryText)
    summaryLabel.border = JBUI.Borders.empty(8)

    // ---- global filter ----
    val filterField = JTextField()
    filterField.toolTipText = "Type to filter the active tab (matches any cell, case-insensitive). Empty = show all."
    val filterLabel = JLabel("Filter: ")

    // ---- tabs ----
    val tabbedPane = JTabbedPane()
    val filterablePanes = mutableListOf<Filterable>()

    fun <T : JComponent> addTab(title: String, pane: T, filterable: Filterable? = null): T {
        tabbedPane.addTab(title, pane)
        if (filterable != null) filterablePanes.add(filterable)
        return pane
    }

    val risksFilterable = FilterableList()
    addTab("Risks (${result.risks.size})", createRisksPanel(result, project, risksFilterable), risksFilterable)

    val wpFilterable = FilterableTable()
    addTab("Write Points (${result.writePoints.size})", createWritePointsPanel(result, project, wpFilterable), wpFilterable)

    val cpFilterable = FilterableTable()
    addTab("Conflict Points (${result.conflictPoints.size})", createConflictPointsPanel(result, project, cpFilterable), cpFilterable)

    val dfFilterable = FilterableTree()
    addTab("Data Flows (${result.dataFlows.size})", createDataFlowsPanel(result, project, dfFilterable), dfFilterable)

    val xpFilterable = FilterableList()
    addTab("Cross-Project", createCrossProjectPanel(result, xpFilterable), xpFilterable)

    val tblFilterable = FilterableTable()
    addTab("Tables (${result.tableStats.size})", createTablesPanel(result, tblFilterable), tblFilterable)

    val lkFilterable = FilterableTable()
    addTab("Locks (${result.distributedLocks.size})", createLocksPanel(result, project, lkFilterable), lkFilterable)

    val ccFilterable = FilterableTree()
    addTab("Call Chains", createCallChainsPanel(result, ccFilterable), ccFilterable)

    val epFilterable = FilterableTable()
    addTab("Entry Points (${result.entryPoints.size})", createEntryPointsPanel(result, project, epFilterable), epFilterable)

    addTab("Modules (${result.modules.size})", createModulesPanel(result))

    // wire global filter to the currently-active tab
    filterField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
        override fun insertUpdate(e: javax.swing.event.DocumentEvent?) { applyFilter() }
        override fun removeUpdate(e: javax.swing.event.DocumentEvent?) { applyFilter() }
        override fun changedUpdate(e: javax.swing.event.DocumentEvent?) { applyFilter() }
        fun applyFilter() {
            val text = filterField.text
            val idx = tabbedPane.selectedIndex
            if (idx in filterablePanes.indices) {
                filterablePanes[idx].applyFilter(text)
            }
        }
    })
    tabbedPane.addChangeListener {
        val idx = tabbedPane.selectedIndex
        if (idx in filterablePanes.indices) {
            filterablePanes[idx].applyFilter(filterField.text)
        }
    }

    // ---- top bar: summary + filter ----
    val topBar = JPanel(BorderLayout())
    topBar.add(summaryLabel, BorderLayout.WEST)
    val filterPanel = JPanel(BorderLayout())
    filterPanel.border = JBUI.Borders.empty(4)
    filterPanel.add(filterLabel, BorderLayout.WEST)
    filterPanel.add(filterField, BorderLayout.CENTER)
    topBar.add(filterPanel, BorderLayout.EAST)

    // ---- bottom bar: export ----
    val buttonPanel = JPanel()
    val reanalyzeBtn = JButton("Re-run Analysis")
    reanalyzeBtn.addActionListener { runAnalysis(project) }
    val exportMdBtn = JButton("Export Markdown")
    exportMdBtn.addActionListener { exportMarkdownReport(result, project) }
    val exportHtmlBtn = JButton("Export HTML")
    exportHtmlBtn.addActionListener { exportHtmlReport(result, project) }
    buttonPanel.add(reanalyzeBtn)
    buttonPanel.add(exportMdBtn)
    buttonPanel.add(exportHtmlBtn)

    panel.add(topBar, BorderLayout.NORTH)
    panel.add(tabbedPane, BorderLayout.CENTER)
    panel.add(buttonPanel, BorderLayout.SOUTH)
    return panel
}

// ============================================================
// Filterable abstractions: each tab implements applyFilter(text)
// ============================================================

interface Filterable {
    fun applyFilter(text: String)
}

class FilterableTable : Filterable {
    var sorter: TableRowSorter<out TableModel>? = null
    override fun applyFilter(text: String) {
        val s = sorter ?: return
        if (text.isBlank()) {
            s.rowFilter = null
        } else {
            s.rowFilter = RowFilter.regexFilter("(?i)" + Regex.escape(text))
        }
    }
}

class FilterableList : Filterable {
    var model: DefaultListModel<String>? = null
    var list: JList<String>? = null
    var allItems: List<Pair<String, String>> = emptyList() // (display, searchable)
    override fun applyFilter(text: String) {
        val m = model ?: return
        m.clear()
        val q = text.trim()
        if (q.isEmpty()) {
            allItems.forEach { m.addElement(it.first) }
        } else {
            allItems.forEach {
                if (it.second.contains(q, ignoreCase = true)) m.addElement(it.first)
            }
        }
    }
}

class FilterableTree : Filterable {
    var root: DefaultMutableTreeNode? = null
    var tree: Tree? = null
    var allNodes: List<DefaultMutableTreeNode> = emptyList()
    override fun applyFilter(text: String) {
        val r = root ?: return
        val t = tree ?: return
        val q = text.trim()
        if (q.isEmpty()) {
            // restore full tree
            t.model = DefaultTreeModel(r)
            return
        }
        // build a filtered copy keeping only nodes whose userObject matches
        val filtered = DefaultMutableTreeNode(r.userObject)
        fun walk(src: DefaultMutableTreeNode, dst: DefaultMutableTreeNode) {
            for (i in 0 until src.childCount) {
                val child = src.getChildAt(i) as DefaultMutableTreeNode
                val obj = child.userObject?.toString() ?: ""
                val childCopy = DefaultMutableTreeNode(child.userObject)
                if (obj.contains(q, ignoreCase = true)) {
                    dst.add(childCopy)
                } else {
                    val before = dst.childCount
                    walk(child, childCopy)
                    if (childCopy.childCount > 0 || obj.contains(q, ignoreCase = true)) {
                        dst.add(childCopy)
                    }
                }
            }
        }
        walk(r, filtered)
        t.model = DefaultTreeModel(filtered)
    }
}

// ============================================================
// Navigation helper: open className.methodName in the editor
// ============================================================

fun navigateTo(project: Project, className: String?, methodName: String?) {
    if (className.isNullOrBlank()) return
    ApplicationManager.getApplication().invokeLater {
        val scope = GlobalSearchScope.projectScope(project)
        val facade = JavaPsiFacade.getInstance(project)
        val psiClass = facade.findClass(className, scope)
        if (psiClass == null) {
            Messages.showInfoMessage(project, "Class '$className' not found in project scope.", "Navigation")
            return@invokeLater
        }
        var target: PsiMethod? = null
        if (!methodName.isNullOrBlank()) {
            target = psiClass.findMethodsByName(methodName, true).firstOrNull()
        }
        val element = target ?: psiClass
        val nav = element.navigationElement
        val descriptor = (nav as? com.intellij.psi.PsiFile)?.let { file ->
            com.intellij.openapi.fileEditor.OpenFileDescriptor(project, file.virtualFile)
        } ?: run {
            val file = nav.containingFile ?: return@invokeLater
            com.intellij.openapi.fileEditor.OpenFileDescriptor(project, file.virtualFile, nav.textOffset)
        }
        descriptor.navigate(true)
    }
}

// ============================================================
// Tab: Risks (filterable list + detail)
// ============================================================

fun createRisksPanel(result: AnalysisResult, project: Project, filterable: FilterableList): JPanel {
    val panel = JPanel(BorderLayout())
    val sortedRisks = result.risks.sortedByDescending { it.level.ordinal }

    filterable.allItems = sortedRisks.map { risk ->
        val icon = levelIcon(risk.level)
        val display = "$icon [${risk.category}] ${risk.title} - ${risk.location}"
        val searchable = "${risk.category} ${risk.title} ${risk.location} ${risk.moduleName} ${risk.relatedTable ?: ""} ${risk.level}"
        display to searchable
    }

    val listModel = DefaultListModel<String>()
    filterable.model = listModel
    filterable.allItems.forEach { listModel.addElement(it.first) }

    val list = JList(listModel)
    filterable.list = list
    list.selectionMode = ListSelectionModel.SINGLE_SELECTION
    list.cellRenderer = DefaultListCellRenderer()

    val detailArea = JTextArea(12, 60)
    detailArea.isEditable = false
    detailArea.lineWrap = true
    detailArea.wrapStyleWord = true

    list.addListSelectionListener {
        val idx = list.selectedIndex
        if (idx in sortedRisks.indices) {
            val risk = sortedRisks[idx]
            detailArea.text = buildString {
                append("Title:    ${risk.title}\n")
                append("Level:    ${risk.level}\n")
                append("Category: ${risk.category}\n")
                append("Location: ${risk.location}\n")
                append("Module:   ${risk.moduleName}\n")
                if (risk.relatedTable != null) append("Table:    ${risk.relatedTable}\n")
                append("\nDescription:\n${risk.description}\n\n")
                append("Suggestion:\n${risk.suggestion}")
            }
            detailArea.caretPosition = 0
        }
    }

    // double-click -> navigate
    list.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) {
            if (e.clickCount == 2 && list.selectedIndex in sortedRisks.indices) {
                val risk = sortedRisks[list.selectedIndex]
                navigateTo(project, risk.className, risk.methodName)
            }
        }
    })

    val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, JScrollPane(list), JScrollPane(detailArea))
    split.resizeWeight = 0.45
    panel.add(JLabel("Risks (${result.risks.size} total) - double-click to navigate").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(split, BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Write Points (filterable table, double-click to navigate)
// ============================================================

fun createWritePointsPanel(result: AnalysisResult, project: Project, filterable: FilterableTable): JPanel {
    val panel = JPanel(BorderLayout())
    val columnNames = arrayOf("Entry Point", "Type", "Module", "Table", "Op", "Sink", "Locked", "Tx")
    val data = result.writePoints.map { wp ->
        arrayOf<Any>(
            wp.entryPointKey, wp.entryPointType, wp.moduleName, wp.dbCall.tableName,
            wp.dbCall.operation, "${wp.dbCall.className}.${wp.dbCall.methodName}",
            if (wp.protectedByLock) "yes" else "NO", if (wp.inTransaction) "yes" else "no"
        )
    }.toTypedArray()

    val model = object : DefaultTableModel(data, columnNames) {
        override fun getColumnClass(c: Int): Class<*> = if (rowCount == 0) Any::class.java else getValueAt(0, c).javaClass
        override fun isCellEditable(r: Int, c: Int): Boolean = false
    }
    val table = JTable(model)
    val sorter = TableRowSorter(model)
    table.rowSorter = sorter
    filterable.sorter = sorter
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)

    table.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) {
            if (e.clickCount != 2) return
            val vRow = table.selectedRow
            if (vRow < 0) return
            val entryKey = table.getValueAt(vRow, 0).toString()
            val dot = entryKey.lastIndexOf('.')
            if (dot > 0) navigateTo(project, entryKey.substring(0, dot), entryKey.substring(dot + 1))
        }
    })

    val scroll = JScrollPane(table)
    panel.add(JLabel("Write Points (${result.writePoints.size}) - double-click to open entry point").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(scroll, BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Conflict Points (filterable table + detail)
// ============================================================

fun createConflictPointsPanel(result: AnalysisResult, project: Project, filterable: FilterableTable): JPanel {
    val panel = JPanel(BorderLayout())
    val columnNames = arrayOf("Table", "Branches", "Coordinated", "Reason")
    val data = result.conflictPoints.map { cp ->
        arrayOf<Any>(
            cp.target,
            cp.branchCount,
            if (cp.coordinated) "YES" else "NO",
            cp.reason
        )
    }.toTypedArray()

    val model = object : DefaultTableModel(data, columnNames) {
        override fun isCellEditable(r: Int, c: Int): Boolean = false
    }
    val table = JTable(model)
    val sorter = TableRowSorter(model)
    table.rowSorter = sorter
    filterable.sorter = sorter
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)

    // color the "Coordinated" column: green=YES, red=NO
    table.getColumnModel().getColumn(2).cellRenderer = DefaultTableCellRenderer().apply {
        // dynamic per-row coloring via custom renderer below
    }
    table.setDefaultRenderer(Any::class.java, object : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(t: JTable?, v: Any?, isSel: Boolean, hasFocus: Boolean, row: Int, col: Int): java.awt.Component {
            val c = super.getTableCellRendererComponent(t, v, isSel, hasFocus, row, col)
            if (col == 2 && !isSel) {
                c.foreground = if (v?.toString() == "YES") java.awt.Color(0, 128, 0) else java.awt.Color(204, 0, 0)
            } else if (!isSel) {
                c.foreground = java.awt.Color.BLACK
            }
            return c
        }
    })

    val detailArea = JTextArea(10, 60)
    detailArea.isEditable = false
    detailArea.lineWrap = true

    table.selectionModel.addListSelectionListener {
        val vRow = table.selectedRow
        if (vRow in result.conflictPoints.indices) {
            val cp = result.conflictPoints[table.convertRowIndexToModel(vRow)]
            detailArea.text = buildString {
                append("Table: ${cp.target}\n")
                append("Coordinated: ${if (cp.coordinated) "YES" else "NO"}\n")
                append("Branches: ${cp.branchCount}\n")
                append("Reason: ${cp.reason}\n\n")
                append("Writers:\n")
                cp.writers.forEach { w ->
                    append("  - [${w.moduleName}] ${w.entryPointKey} -> ${w.dbCall.className}.${w.dbCall.methodName} [${w.dbCall.operation}]")
                    append(if (w.protectedByLock) " (locked)" else " (NO LOCK)")
                    if (w.inTransaction) append(" (tx)")
                    append("\n")
                }
            }
            detailArea.caretPosition = 0
        }
    }

    val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, JScrollPane(table), JScrollPane(detailArea))
    split.resizeWeight = 0.5
    panel.add(JLabel("Conflict Points (${result.conflictPoints.size}) - red=uncoordinated, double-click a row for detail").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(split, BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Data Flows (filterable tree, conflict peers highlighted)
// ============================================================

fun createDataFlowsPanel(result: AnalysisResult, project: Project, filterable: FilterableTree): JPanel {
    val panel = JPanel(BorderLayout())
    val root = DefaultMutableTreeNode("Data Flows (${result.dataFlows.size})")

    // group by entry point for readability
    val byEntry = result.dataFlows.groupBy { it.entryPoint.key() }
    byEntry.forEach { (entryKey, flows) ->
        val entryNode = DefaultMutableTreeNode(entryKey)
        flows.forEach { flow ->
            val conflictTag = if (flow.hasConflict) "  [CONFLICT w/ ${flow.conflictPeers.joinToString(",")}]" else ""
            val sinkLabel = "-> ${flow.sink.tableName} [${flow.sink.operation}] ${flow.sink.className}.${flow.sink.methodName}$conflictTag"
            val flowNode = DefaultMutableTreeNode(sinkLabel)
            flow.path.forEachIndexed { i, p ->
                flowNode.add(DefaultMutableTreeNode("${i + 1}. $p"))
            }
            if (flow.hasConflict) {
                flowNode.add(DefaultMutableTreeNode("conflict peers: ${flow.conflictPeers.joinToString(", ")}"))
            }
            entryNode.add(flowNode)
        }
        root.add(entryNode)
    }

    filterable.root = root
    val tree = Tree(DefaultTreeModel(root))
    filterable.tree = tree
    tree.cellRenderer = object : DefaultTreeCellRenderer() {
        override fun getTreeCellRendererComponent(t: JTree?, v: Any?, sel: Boolean, exp: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean): java.awt.Component {
            super.getTreeCellRendererComponent(t, v, sel, exp, leaf, row, hasFocus)
            val s = v?.toString() ?: ""
            if (s.contains("[CONFLICT")) {
                setForeground(java.awt.Color(204, 0, 0))
            }
            return this
        }
    }

    panel.add(JLabel("Data Flows (${result.dataFlows.size}) - red = writes a table that another entry point also writes").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(JScrollPane(tree), BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Cross-Project
// ============================================================

fun createCrossProjectPanel(result: AnalysisResult, filterable: FilterableList): JPanel {
    val panel = JPanel(BorderLayout())
    val crossRisks = result.risks.filter {
        it.category == RiskCategory.CROSS_PROJECT || it.category == RiskCategory.DISTRIBUTED_LOCK
    }
    filterable.allItems = crossRisks.map { risk ->
        val icon = levelIcon(risk.level)
        val display = "$icon [${risk.category}] ${risk.title}"
        val searchable = "${risk.category} ${risk.title} ${risk.location} ${risk.moduleName} ${risk.relatedTable ?: ""}"
        display to searchable
    }
    val listModel = DefaultListModel<String>()
    filterable.model = listModel
    filterable.allItems.forEach { listModel.addElement(it.first) }
    val list = JList(listModel)
    filterable.list = list

    panel.add(JLabel("Cross-Project / Distributed-Lock Risks (${crossRisks.size})").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(JScrollPane(list), BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Tables
// ============================================================

fun createTablesPanel(result: AnalysisResult, filterable: FilterableTable): JPanel {
    val panel = JPanel(BorderLayout())
    val columnNames = arrayOf("Table", "Reads", "Writes", "Modules", "Write Modules", "Cross-Proj", "Opt Lock", "Dist Lock")
    val data = result.tableStats.map {
        arrayOf<Any>(
            it.tableName, it.readCount, it.writeCount,
            it.modules.joinToString(", "),
            it.writeModules.joinToString(", "),
            if (it.isCrossProjectWrite) "YES" else "no",
            if (it.hasOptimisticLock) "yes" else "no",
            if (it.hasDistributedLock) "yes" else "no"
        )
    }.toTypedArray()

    val model = object : DefaultTableModel(data, columnNames) {
        override fun getColumnClass(c: Int): Class<*> = when (c) {
            1, 2 -> Integer::class.java
            else -> String::class.java
        }
        override fun isCellEditable(r: Int, c: Int): Boolean = false
    }
    val table = JTable(model)
    val sorter = TableRowSorter(model)
    table.rowSorter = sorter
    filterable.sorter = sorter
    // default sort by writes desc
    sorter.sortKeys = listOf(SortKey(2, SortOrder.DESCENDING))

    panel.add(JLabel("Table Access Statistics (${result.tableStats.size})").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(JScrollPane(table), BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Locks (double-click to navigate)
// ============================================================

fun createLocksPanel(result: AnalysisResult, project: Project, filterable: FilterableTable): JPanel {
    val panel = JPanel(BorderLayout())
    val columnNames = arrayOf("Type", "Operation", "Lock Key", "Method", "Class", "Module", "tryLock", "Timeout", "Finally", "Unlock")
    val data = result.distributedLocks.map {
        arrayOf<Any>(
            it.lockType, it.operation, it.lockKey ?: "-",
            it.methodName, it.className, it.moduleName,
            if (it.hasTryLock) "yes" else "no",
            if (it.hasTimeout) "yes" else "no",
            if (it.inFinally) "yes" else "NO",
            if (it.hasUnlock) "yes" else "no"
        )
    }.toTypedArray()

    val model = object : DefaultTableModel(data, columnNames) {
        override fun isCellEditable(r: Int, c: Int): Boolean = false
    }
    val table = JTable(model)
    val sorter = TableRowSorter(model)
    table.rowSorter = sorter
    filterable.sorter = sorter

    table.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) {
            if (e.clickCount != 2) return
            val vRow = table.selectedRow
            if (vRow < 0) return
            val cls = table.getValueAt(vRow, 4).toString()
            val method = table.getValueAt(vRow, 3).toString()
            navigateTo(project, cls, method)
        }
    })

    panel.add(JLabel("Distributed Locks + CAS (${result.distributedLocks.size}) - double-click to navigate").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(JScrollPane(table), BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Call Chains (tree)
// ============================================================

fun createCallChainsPanel(result: AnalysisResult, filterable: FilterableTree): JPanel {
    val panel = JPanel(BorderLayout())
    val root = DefaultMutableTreeNode("Call Chains (${result.callChains.size})")
    result.callChains.forEach { chain ->
        val chainNode = DefaultMutableTreeNode(chain.entryPoint)
        chain.dbCalls.forEach { dbCall ->
            val writeTag = if (dbCall.isWrite) " [WRITE]" else ""
            chainNode.add(DefaultMutableTreeNode("DB: ${dbCall.tableName} (${dbCall.operation})$writeTag  <- ${dbCall.className}.${dbCall.methodName}"))
        }
        if (chainNode.childCount == 0) {
            chainNode.add(DefaultMutableTreeNode("(no DB calls)"))
        }
        root.add(chainNode)
    }

    filterable.root = root
    val tree = Tree(DefaultTreeModel(root))
    filterable.tree = tree
    tree.cellRenderer = object : DefaultTreeCellRenderer() {
        override fun getTreeCellRendererComponent(t: JTree?, v: Any?, sel: Boolean, exp: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean): java.awt.Component {
            super.getTreeCellRendererComponent(t, v, sel, exp, leaf, row, hasFocus)
            val s = v?.toString() ?: ""
            if (s.contains("[WRITE]")) setForeground(java.awt.Color(204, 0, 0))
            return this
        }
    }

    panel.add(JLabel("DB Call Chains - red = DB write").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(JScrollPane(tree), BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Entry Points (double-click to navigate)
// ============================================================

fun createEntryPointsPanel(result: AnalysisResult, project: Project, filterable: FilterableTable): JPanel {
    val panel = JPanel(BorderLayout())
    val columnNames = arrayOf("Class", "Method", "Type", "Module")
    val data = result.entryPoints.map {
        arrayOf<Any>(it.className, it.methodName, it.type, it.moduleName)
    }.toTypedArray()

    val model = object : DefaultTableModel(data, columnNames) {
        override fun isCellEditable(r: Int, c: Int): Boolean = false
    }
    val table = JTable(model)
    val sorter = TableRowSorter(model)
    table.rowSorter = sorter
    filterable.sorter = sorter

    table.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) {
            if (e.clickCount != 2) return
            val vRow = table.selectedRow
            if (vRow < 0) return
            val cls = table.getValueAt(vRow, 0).toString()
            val method = table.getValueAt(vRow, 1).toString()
            navigateTo(project, cls, method)
        }
    })

    panel.add(JLabel("Entry Points (${result.entryPoints.size}) - double-click to navigate").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(JScrollPane(table), BorderLayout.CENTER)
    return panel
}

// ============================================================
// Tab: Modules
// ============================================================

fun createModulesPanel(result: AnalysisResult): JPanel {
    val panel = JPanel(BorderLayout())
    val columnNames = arrayOf("Module", "Path", "Entry Points", "DB Calls", "Risks")
    val data = result.modules.map {
        arrayOf<Any>(it.name, it.path, it.entryPointCount, it.dbCallCount, it.riskCount)
    }.toTypedArray()

    val model = object : DefaultTableModel(data, columnNames) {
        override fun isCellEditable(r: Int, c: Int): Boolean = false
    }
    val table = JTable(model)
    val sorter = TableRowSorter(model)
    table.rowSorter = sorter
    sorter.sortKeys = listOf(SortKey(4, SortOrder.DESCENDING))

    panel.add(JLabel("Modules (${result.modules.size})").also {
        it.border = JBUI.Borders.empty(6)
    }, BorderLayout.NORTH)
    panel.add(JScrollPane(table), BorderLayout.CENTER)
    return panel
}

// ============================================================
// Export: Markdown + HTML
// ============================================================

fun exportMarkdownReport(result: AnalysisResult, project: Project) {
    val report = buildMarkdownReport(result)
    saveReportFile(project, report, "concurrency-analysis-report.md", "Markdown")
}

fun exportHtmlReport(result: AnalysisResult, project: Project) {
    val report = buildHtmlReport(result)
    saveReportFile(project, report, "concurrency-analysis-report.html", "HTML")
}

fun saveReportFile(project: Project, content: String, defaultName: String, format: String) {
    val fileChooser = JFileChooser()
    fileChooser.dialogTitle = "Export $format Report"
    fileChooser.selectedFile = File(defaultName)
    if (fileChooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
        try {
            fileChooser.selectedFile.writeText(content)
            Messages.showInfoMessage(project, "Report exported to ${fileChooser.selectedFile.absolutePath}", "Export Success")
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, "Export failed: ${ex.message}", "Export Failed")
        }
    }
}

fun buildMarkdownReport(result: AnalysisResult): String {
    return buildString {
        append("# Concurrency Analysis Report\n\n")
        append("Generated: ${java.util.Date()}\n\n")
        append("## Summary\n\n")
        append("- Modules: ${result.modules.size}\n")
        append("- Entry Points: ${result.entryPoints.size}\n")
        append("- DB Calls: ${result.dbCalls.size}\n")
        append("- Write Points: ${result.writePoints.size}\n")
        append("- Conflict Points: ${result.conflictPoints.size}\n")
        append("- Data Flows: ${result.dataFlows.size}\n")
        append("- Locks: ${result.distributedLocks.size}\n")
        append("- Risks: ${result.risks.size}\n\n")
        append("## Risk Levels\n\n")
        append("- HIGH: ${result.risks.count { it.level == RiskLevel.HIGH }}\n")
        append("- MEDIUM: ${result.risks.count { it.level == RiskLevel.MEDIUM }}\n")
        append("- LOW: ${result.risks.count { it.level == RiskLevel.LOW }}\n\n")

        append("## Conflict Points\n\n")
        if (result.conflictPoints.isEmpty()) {
            append("_No conflict points detected._\n\n")
        } else {
            append("| Table | Branches | Coordinated | Reason |\n")
            append("|-------|----------|-------------|--------|\n")
            result.conflictPoints.forEach {
                append("| ${it.target} | ${it.branchCount} | ${if (it.coordinated) "YES" else "NO"} | ${it.reason.replace("|", "/")} |\n")
            }
            append("\n")
        }

        append("## Write Points\n\n")
        if (result.writePoints.isEmpty()) {
            append("_No write points detected._\n\n")
        } else {
            append("| Entry Point | Module | Table | Op | Sink | Locked | Tx |\n")
            append("|-------------|--------|-------|-----|------|--------|----|\n")
            result.writePoints.forEach {
                append("| ${it.entryPointKey} | ${it.moduleName} | ${it.dbCall.tableName} | ${it.dbCall.operation} | ${it.dbCall.className}.${it.dbCall.methodName} | ${if (it.protectedByLock) "yes" else "NO"} | ${if (it.inTransaction) "yes" else "no"} |\n")
            }
            append("\n")
        }

        append("## All Risks\n\n")
        result.risks.sortedByDescending { it.level.ordinal }.forEach { risk ->
            append("### ${levelIcon(risk.level)} [${risk.category}] ${risk.title}\n\n")
            append("- **Location**: ${risk.location}\n")
            append("- **Module**: ${risk.moduleName}\n")
            if (risk.relatedTable != null) append("- **Table**: ${risk.relatedTable}\n")
            append("\n**Description**: ${risk.description}\n\n")
            append("**Suggestion**: ${risk.suggestion}\n\n---\n\n")
        }

        append("## Table Access Statistics\n\n")
        append("| Table | Reads | Writes | Modules | Cross-Proj | Opt Lock | Dist Lock |\n")
        append("|-------|-------|--------|---------|------------|----------|-----------|\n")
        result.tableStats.forEach {
            append("| ${it.tableName} | ${it.readCount} | ${it.writeCount} | ${it.modules.joinToString(", ")} | ${if (it.isCrossProjectWrite) "YES" else "no"} | ${if (it.hasOptimisticLock) "yes" else "no"} | ${if (it.hasDistributedLock) "yes" else "no"} |\n")
        }

        append("\n## Distributed Locks + CAS\n\n")
        append("| Type | Operation | Key | Method | Module | tryLock | Timeout | Finally | Unlock |\n")
        append("|------|-----------|-----|--------|--------|---------|---------|---------|--------|\n")
        result.distributedLocks.forEach {
            append("| ${it.lockType} | ${it.operation} | ${it.lockKey ?: "-"} | ${it.methodName} | ${it.moduleName} | ${if (it.hasTryLock) "yes" else "no"} | ${if (it.hasTimeout) "yes" else "no"} | ${if (it.inFinally) "yes" else "no"} | ${if (it.hasUnlock) "yes" else "no"} |\n")
        }
    }
}

fun buildHtmlReport(result: AnalysisResult): String {
    val high = result.risks.count { it.level == RiskLevel.HIGH }
    val med = result.risks.count { it.level == RiskLevel.MEDIUM }
    val low = result.risks.count { it.level == RiskLevel.LOW }
    return buildString {
        append("<!DOCTYPE html><html><head><meta charset='utf-8'>")
        append("<title>Concurrency Analysis Report</title>")
        append("<style>")
        append("body{font-family:-apple-system,Segoe UI,Roboto,sans-serif;margin:24px;color:#222;}")
        append("h1{border-bottom:2px solid #cc0000;padding-bottom:6px;}")
        append("h2{margin-top:32px;border-bottom:1px solid #ddd;padding-bottom:4px;}")
        append("table{border-collapse:collapse;width:100%;margin:8px 0;}")
        append("th,td{border:1px solid #ccc;padding:6px 10px;text-align:left;font-size:13px;}")
        append("th{background:#f4f4f4;}")
        append("tr:nth-child(even){background:#fafafa;}")
        append(".high{color:#cc0000;font-weight:bold;}")
        append(".med{color:#cc8800;font-weight:bold;}")
        append(".low{color:#008800;font-weight:bold;}")
        append(".bad{color:#cc0000;font-weight:bold;}")
        append(".good{color:#008800;font-weight:bold;}")
        append(".risk{border-left:4px solid #cc0000;padding:8px 12px;margin:8px 0;background:#fff5f5;}")
        append(".summary{display:flex;gap:20px;flex-wrap:wrap;margin:12px 0;}")
        append(".stat{background:#f4f4f4;padding:10px 16px;border-radius:4px;min-width:100px;}")
        append(".stat b{display:block;font-size:20px;}")
        append("</style></head><body>")

        append("<h1>Concurrency Analysis Report</h1>")
        append("<p>Generated: ${java.util.Date()}</p>")

        append("<div class='summary'>")
        append("<div class='stat'><b>${result.modules.size}</b>Modules</div>")
        append("<div class='stat'><b>${result.entryPoints.size}</b>Entry Points</div>")
        append("<div class='stat'><b>${result.dbCalls.size}</b>DB Calls</div>")
        append("<div class='stat'><b>${result.writePoints.size}</b>Write Points</div>")
        append("<div class='stat'><b>${result.conflictPoints.size}</b>Conflict Pts</div>")
        append("<div class='stat'><b>${result.dataFlows.size}</b>Data Flows</div>")
        append("<div class='stat'><b>${result.distributedLocks.size}</b>Locks</div>")
        append("<div class='stat'><b>${result.risks.size}</b>Risks</div>")
        append("</div>")
        append("<p><span class='high'>HIGH $high</span> &nbsp; <span class='med'>MED $med</span> &nbsp; <span class='low'>LOW $low</span></p>")

        // Conflict Points
        append("<h2>Conflict Points (${result.conflictPoints.size})</h2>")
        if (result.conflictPoints.isEmpty()) {
            append("<p><span class='good'>No conflict points detected.</span></p>")
        } else {
            append("<table><tr><th>Table</th><th>Branches</th><th>Coordinated</th><th>Writers</th><th>Reason</th></tr>")
            result.conflictPoints.forEach { cp ->
                val coordClass = if (cp.coordinated) "good" else "bad"
                val writers = cp.writers.joinToString("<br>") {
                    "  [${it.moduleName}] ${it.entryPointKey} -> ${it.dbCall.className}.${it.dbCall.methodName} [${it.dbCall.operation}] ${if (it.protectedByLock) "(locked)" else "(NO LOCK)"}"
                }
                append("<tr><td>${cp.target}</td><td>${cp.branchCount}</td><td class='$coordClass'>${if (cp.coordinated) "YES" else "NO"}</td><td>$writers</td><td>${cp.reason}</td></tr>")
            }
            append("</table>")
        }

        // Write Points
        append("<h2>Write Points (${result.writePoints.size})</h2>")
        if (result.writePoints.isEmpty()) {
            append("<p>No write points detected.</p>")
        } else {
            append("<table><tr><th>Entry Point</th><th>Module</th><th>Table</th><th>Op</th><th>Sink</th><th>Locked</th><th>Tx</th></tr>")
            result.writePoints.forEach {
                val lockClass = if (it.protectedByLock) "good" else "bad"
                append("<tr><td>${it.entryPointKey}</td><td>${it.moduleName}</td><td>${it.dbCall.tableName}</td><td>${it.dbCall.operation}</td><td>${it.dbCall.className}.${it.dbCall.methodName}</td><td class='$lockClass'>${if (it.protectedByLock) "yes" else "NO"}</td><td>${if (it.inTransaction) "yes" else "no"}</td></tr>")
            }
            append("</table>")
        }

        // Data Flows
        append("<h2>Data Flows (${result.dataFlows.size})</h2>")
        if (result.dataFlows.isEmpty()) {
            append("<p>No data flows detected.</p>")
        } else {
            append("<table><tr><th>Entry Point</th><th>Path</th><th>Sink</th><th>Conflict Peers</th></tr>")
            result.dataFlows.forEach { f ->
                val peerClass = if (f.hasConflict) "bad" else ""
                append("<tr><td>${f.entryPoint.key()}</td><td>${f.path.joinToString(" -> ")}</td><td>${f.sink.tableName} [${f.sink.operation}]</td><td class='$peerClass'>${f.conflictPeers.joinToString(", ")}</td></tr>")
            }
            append("</table>")
        }

        // Risks
        append("<h2>All Risks (${result.risks.size})</h2>")
        result.risks.sortedByDescending { it.level.ordinal }.forEach { risk ->
            val cls = when (risk.level) {
                RiskLevel.HIGH -> "high"
                RiskLevel.MEDIUM -> "med"
                RiskLevel.LOW -> "low"
            }
            append("<div class='risk'>")
            append("<h3><span class='$cls'>[${risk.category}]</span> ${risk.title}</h3>")
            append("<p><b>Location:</b> ${risk.location} &nbsp; <b>Module:</b> ${risk.moduleName}")
            if (risk.relatedTable != null) append(" &nbsp; <b>Table:</b> ${risk.relatedTable}")
            append("</p>")
            append("<p><b>Description:</b> ${risk.description.replace("\n", "<br>")}</p>")
            append("<p><b>Suggestion:</b> ${risk.suggestion.replace("\n", "<br>")}</p>")
            append("</div>")
        }

        // Tables
        append("<h2>Table Access Statistics (${result.tableStats.size})</h2>")
        append("<table><tr><th>Table</th><th>Reads</th><th>Writes</th><th>Modules</th><th>Write Modules</th><th>Cross-Proj</th><th>Opt Lock</th><th>Dist Lock</th></tr>")
        result.tableStats.forEach {
            val cpClass = if (it.isCrossProjectWrite) "bad" else ""
            append("<tr><td>${it.tableName}</td><td>${it.readCount}</td><td>${it.writeCount}</td><td>${it.modules.joinToString(", ")}</td><td>${it.writeModules.joinToString(", ")}</td><td class='$cpClass'>${if (it.isCrossProjectWrite) "YES" else "no"}</td><td>${if (it.hasOptimisticLock) "yes" else "no"}</td><td>${if (it.hasDistributedLock) "yes" else "no"}</td></tr>")
        }
        append("</table>")

        // Locks
        append("<h2>Distributed Locks + CAS (${result.distributedLocks.size})</h2>")
        append("<table><tr><th>Type</th><th>Operation</th><th>Key</th><th>Method</th><th>Module</th><th>tryLock</th><th>Timeout</th><th>Finally</th><th>Unlock</th></tr>")
        result.distributedLocks.forEach {
            append("<tr><td>${it.lockType}</td><td>${it.operation}</td><td>${it.lockKey ?: "-"}</td><td>${it.methodName}</td><td>${it.moduleName}</td><td>${if (it.hasTryLock) "yes" else "no"}</td><td>${if (it.hasTimeout) "yes" else "no"}</td><td>${if (it.inFinally) "yes" else "no"}</td><td>${if (it.hasUnlock) "yes" else "no"}</td></tr>")
        }
        append("</table>")

        append("</body></html>")
    }
}

fun levelIcon(level: RiskLevel): String = when (level) {
    RiskLevel.HIGH -> "[HIGH]"
    RiskLevel.MEDIUM -> "[MED]"
    RiskLevel.LOW -> "[LOW]"
}

// ============================================================
// Registration
// ============================================================

fun registerActions() {
    val actionManager = ActionManager.getInstance()
    val actionId = "ConcurrencyAnalyzer.AnalyzeAction"
    if (actionManager.getAction(actionId) == null) {
        actionManager.registerAction(actionId, AnalyzeAction())
    }
}

// ---- Top-level initialisation (runs when LivePlugin loads this script) ----
// registerActions() is safe in headless mode; ActionManager.getInstance()
// always returns a non-null instance even without a project.
try {
    registerActions()
} catch (_: Exception) {
    // headless mode or no project yet: registration may fail silently
}

// show() is a suspend function AND requires a UI environment.
// In CI (headless, no real display, no opened project) it would throw
// at runtime and abort LivePlugin's plugin loading loop, preventing the
// subsequent ci-test-runner plugin from being executed.
//
// Strategy: skip show() entirely when the graphics environment reports
// headless, or wrap it in invokeLater with a defensive try-catch so
// that any late UI failure remains silent.
val headlessEnv = try {
    java.awt.GraphicsEnvironment.isHeadless()
} catch (_: Exception) {
    true // cannot determine → assume headless to be safe
}
if (!headlessEnv) {
    try {
        ApplicationManager.getApplication().invokeLater {
            try {
                show("Concurrency Analyzer Loaded")
            } catch (_: Throwable) {
                // UI not available yet (no project, no frame): ignore
            }
        }
    } catch (_: Throwable) {
        // invokeLater itself can fail very early in startup; ignore
    }
}
