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
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import javax.swing.*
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

    val summary = buildString {
        append("Analysis Complete\n\n")
        append("Modules: ${result.modules.size}\n")
        append("Entry Points: ${result.entryPoints.size}\n")
        append("DB Calls: ${result.dbCalls.size}\n")
        append("Locks: ${result.distributedLocks.size}\n")
        append("Risks: ${result.risks.size}\n\n")
        append("High: ${result.risks.count { it.level == RiskLevel.HIGH }}\n")
        append("Medium: ${result.risks.count { it.level == RiskLevel.MEDIUM }}\n")
        append("Low: ${result.risks.count { it.level == RiskLevel.LOW }}")
    }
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

fun createResultPanel(result: AnalysisResult, project: Project): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val tabbedPane = JTabbedPane()

    tabbedPane.addTab("Risks", createRisksPanel(result))
    tabbedPane.addTab("Cross-Project", createCrossProjectPanel(result))
    tabbedPane.addTab("Tables", createTablesPanel(result))
    tabbedPane.addTab("Locks", createLocksPanel(result))
    tabbedPane.addTab("Call Chains", createCallChainsPanel(result))
    tabbedPane.addTab("Entry Points", createEntryPointsPanel(result))
    tabbedPane.addTab("Modules", createModulesPanel(result))

    panel.add(tabbedPane)

    val buttonPanel = JPanel()
    val exportButton = JButton("Export Report")
    exportButton.addActionListener {
        exportReport(result, project)
    }
    buttonPanel.add(exportButton)
    panel.add(buttonPanel)

    return panel
}

fun createRisksPanel(result: AnalysisResult): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val sortedRisks = result.risks.sortedByDescending { it.level.ordinal }
    val listModel = DefaultListModel<String>()
    sortedRisks.forEach { risk ->
        val icon = when (risk.level) {
            RiskLevel.HIGH -> "🔴"
            RiskLevel.MEDIUM -> "🟡"
            RiskLevel.LOW -> "🟢"
        }
        listModel.addElement("$icon [${risk.category}] ${risk.title} - ${risk.location}")
    }

    val list = JList(listModel)
    list.selectionMode = ListSelectionModel.SINGLE_SELECTION
    val scrollPane = JScrollPane(list)

    val detailArea = JTextArea(10, 50)
    detailArea.isEditable = false
    detailArea.lineWrap = true

    list.addListSelectionListener {
        val selectedIndex = list.selectedIndex
        if (selectedIndex >= 0 && selectedIndex < sortedRisks.size) {
            val risk = sortedRisks[selectedIndex]
            detailArea.text = buildString {
                append("Title: ${risk.title}\n")
                append("Level: ${risk.level}\n")
                append("Category: ${risk.category}\n")
                append("Location: ${risk.location}\n")
                append("Module: ${risk.moduleName}\n\n")
                append("Description:\n${risk.description}\n\n")
                append("Suggestion:\n${risk.suggestion}")
            }
        }
    }

    panel.add(JLabel("Risks (${result.risks.size} total)"))
    panel.add(scrollPane)
    panel.add(JLabel("Details:"))
    panel.add(JScrollPane(detailArea))

    return panel
}

fun createCrossProjectPanel(result: AnalysisResult): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val crossRisks = result.risks.filter { it.category == RiskCategory.CROSS_PROJECT || it.category == RiskCategory.DISTRIBUTED_LOCK }
    val listModel = DefaultListModel<String>()
    crossRisks.forEach { risk ->
        val icon = when (risk.level) {
            RiskLevel.HIGH -> "🔴"
            RiskLevel.MEDIUM -> "🟡"
            RiskLevel.LOW -> "🟢"
        }
        listModel.addElement("$icon [${risk.category}] ${risk.title}")
    }

    val list = JList(listModel)
    val scrollPane = JScrollPane(list)

    panel.add(JLabel("Cross-Project Risks (${crossRisks.size})"))
    panel.add(scrollPane)

    return panel
}

fun createTablesPanel(result: AnalysisResult): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val columnNames = arrayOf("Table Name", "Reads", "Writes", "Modules", "Optimistic Lock", "Distributed Lock")
    val data = result.tableStats.map {
        arrayOf(
            it.tableName,
            it.readCount,
            it.writeCount,
            it.modules.joinToString(", "),
            if (it.hasOptimisticLock) "Yes" else "No",
            if (it.hasDistributedLock) "Yes" else "No"
        )
    }.toTypedArray()

    val table = JTable(data, columnNames)
    val scrollPane = JScrollPane(table)

    panel.add(JLabel("Table Access Statistics (${result.tableStats.size} tables)"))
    panel.add(scrollPane)

    return panel
}

fun createLocksPanel(result: AnalysisResult): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val columnNames = arrayOf("Type", "Operation", "Lock Key", "Method", "Module", "tryLock", "Timeout", "Finally")
    val data = result.distributedLocks.map {
        arrayOf(
            it.lockType,
            it.operation,
            it.lockKey ?: "-",
            it.methodName,
            it.moduleName,
            if (it.hasTryLock) "Yes" else "No",
            if (it.hasTimeout) "Yes" else "No",
            if (it.inFinally) "Yes" else "No"
        )
    }.toTypedArray()

    val table = JTable(data, columnNames)
    val scrollPane = JScrollPane(table)

    panel.add(JLabel("Distributed Locks (${result.distributedLocks.size})"))
    panel.add(scrollPane)

    return panel
}

fun createCallChainsPanel(result: AnalysisResult): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val root = DefaultMutableTreeNode("Call Chains")
    result.callChains.forEach { chain ->
        val chainNode = DefaultMutableTreeNode(chain.entryPoint)
        chain.dbCalls.forEach { dbCall ->
            val dbNode = DefaultMutableTreeNode("DB: ${dbCall.tableName} (${dbCall.operation})")
            chainNode.add(dbNode)
        }
        root.add(chainNode)
    }

    val tree = Tree(DefaultTreeModel(root))
    val scrollPane = JScrollPane(tree)

    panel.add(JLabel("DB Call Chains"))
    panel.add(scrollPane)

    return panel
}

fun createEntryPointsPanel(result: AnalysisResult): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val columnNames = arrayOf("Method", "Type", "Module", "Class")
    val data = result.entryPoints.map {
        arrayOf(it.methodName, it.type, it.moduleName, it.className)
    }.toTypedArray()

    val table = JTable(data, columnNames)
    val scrollPane = JScrollPane(table)

    panel.add(JLabel("Entry Points (${result.entryPoints.size})"))
    panel.add(scrollPane)

    return panel
}

fun createModulesPanel(result: AnalysisResult): JPanel {
    val panel = JPanel()
    panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)

    val columnNames = arrayOf("Module Name", "Path", "Entry Points", "DB Calls", "Risks")
    val data = result.modules.map {
        arrayOf(it.name, it.path, it.entryPointCount, it.dbCallCount, it.riskCount)
    }.toTypedArray()

    val table = JTable(data, columnNames)
    val scrollPane = JScrollPane(table)

    panel.add(JLabel("Modules (${result.modules.size})"))
    panel.add(scrollPane)

    return panel
}

fun exportReport(result: AnalysisResult, project: Project) {
    val report = buildString {
        append("# Concurrency Analysis Report\n\n")
        append("Generated: ${java.util.Date()}\n\n")
        append("## Summary\n\n")
        append("- Modules: ${result.modules.size}\n")
        append("- Entry Points: ${result.entryPoints.size}\n")
        append("- DB Calls: ${result.dbCalls.size}\n")
        append("- Locks: ${result.distributedLocks.size}\n")
        append("- Risks: ${result.risks.size}\n\n")

        append("## Risk Levels\n\n")
        append("- 🔴 HIGH: ${result.risks.count { it.level == RiskLevel.HIGH }}\n")
        append("- 🟡 MEDIUM: ${result.risks.count { it.level == RiskLevel.MEDIUM }}\n")
        append("- 🟢 LOW: ${result.risks.count { it.level == RiskLevel.LOW }}\n\n")

        append("## All Risks\n\n")
        result.risks.sortedByDescending { it.level.ordinal }.forEach { risk ->
            val icon = when (risk.level) {
                RiskLevel.HIGH -> "🔴"
                RiskLevel.MEDIUM -> "🟡"
                RiskLevel.LOW -> "🟢"
            }
            append("### $icon [${risk.category}] ${risk.title}\n\n")
            append("- **Location**: ${risk.location}\n")
            append("- **Module**: ${risk.moduleName}\n\n")
            append("**Description**: ${risk.description}\n\n")
            append("**Suggestion**: ${risk.suggestion}\n\n")
            append("---\n\n")
        }

        append("## Table Access Statistics\n\n")
        append("| Table | Reads | Writes | Modules | Optimistic Lock | Distributed Lock |\n")
        append("|-------|-------|--------|---------|-----------------|------------------|\n")
        result.tableStats.forEach {
            append("| ${it.tableName} | ${it.readCount} | ${it.writeCount} | ${it.modules.joinToString(", ")} | ${if (it.hasOptimisticLock) "Yes" else "No"} | ${if (it.hasDistributedLock) "Yes" else "No"} |\n")
        }

        append("\n## Distributed Locks\n\n")
        append("| Type | Operation | Key | Method | Module | tryLock | Timeout | Finally |\n")
        append("|------|-----------|-----|--------|--------|---------|---------|--------|\n")
        result.distributedLocks.forEach {
            append("| ${it.lockType} | ${it.operation} | ${it.lockKey ?: "-"} | ${it.methodName} | ${it.moduleName} | ${if (it.hasTryLock) "Yes" else "No"} | ${if (it.hasTimeout) "Yes" else "No"} | ${if (it.inFinally) "Yes" else "No"} |\n")
        }
    }

    val fileChooser = JFileChooser()
    fileChooser.dialogTitle = "Export Report"
    fileChooser.selectedFile = java.io.File("concurrency-analysis-report.md")
    if (fileChooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
        try {
            fileChooser.selectedFile.writeText(report)
            Messages.showInfoMessage(project, "Report exported to ${fileChooser.selectedFile.absolutePath}", "Export Success")
        } catch (ex: Exception) {
            Messages.showErrorDialog(project, "Export failed: ${ex.message}", "Export Failed")
        }
    }
}

fun registerActions() {
    val actionManager = ActionManager.getInstance()
    val actionId = "ConcurrencyAnalyzer.AnalyzeAction"
    if (actionManager.getAction(actionId) == null) {
        actionManager.registerAction(actionId, AnalyzeAction())
    }
}

registerActions()
show("Concurrency Analyzer Loaded")
