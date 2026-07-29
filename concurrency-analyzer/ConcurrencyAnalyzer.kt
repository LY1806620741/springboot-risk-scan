import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.psi.search.GlobalSearchScope

class ConcurrencyAnalyzer(
    private val project: Project,
    private val indicator: ProgressIndicator
) {

    fun analyze(): AnalysisResult {
        indicator.text = "Discovering modules..."
        val modules = discoverModules()
        indicator.text2 = "Found ${modules.size} modules"

        val allEntryPoints = mutableListOf<EntryPoint>()
        val allDbCalls = mutableListOf<DbCall>()
        val allDistributedLocks = mutableListOf<DistributedLock>()
        val allOptimisticLocks = mutableListOf<OptimisticLockInfo>()
        val allRisks = mutableListOf<ConcurrencyRisk>()
        val allCallChains = mutableListOf<CallChain>()
        val moduleInfos = mutableListOf<ModuleInfo>()

        modules.forEachIndexed { index, module ->
            val moduleName = module.name
            indicator.text = "Analyzing module $moduleName (${index + 1}/${modules.size})"
            indicator.fraction = (index.toDouble() / modules.size.toDouble()) * 0.7

            val scope = GlobalSearchScope.moduleScope(module)
                .uniteWith(GlobalSearchScope.moduleWithDependenciesScope(module))

            val entryPointDetector = EntryPointDetector(project, moduleName, scope)
            val dbDetector = DatabaseCallDetector(project, moduleName, scope)
            val lockDetector = DistributedLockDetector(project, moduleName, scope)
            val optLockDetector = OptimisticLockDetector(project, moduleName, scope)
            val callGraphBuilder = CallGraphBuilder(project, moduleName, scope, dbDetector)

            indicator.text2 = "Finding entry points..."
            val entryPoints = entryPointDetector.detect()
            allEntryPoints.addAll(entryPoints)

            indicator.text2 = "Analyzing DB calls..."
            val dbCalls = dbDetector.detectAllDbCalls()
            allDbCalls.addAll(dbCalls)

            indicator.text2 = "Detecting distributed locks..."
            val distributedLocks = lockDetector.detectAllLocks(entryPoints)
            allDistributedLocks.addAll(distributedLocks)

            indicator.text2 = "Detecting optimistic locks..."
            val optimisticLocks = optLockDetector.detectAllOptimisticLocks(entryPoints)
            allOptimisticLocks.addAll(optimisticLocks)

            indicator.text2 = "Building call graphs..."
            val callChains = callGraphBuilder.buildCallChains(entryPoints)
            allCallChains.addAll(callChains)

            indicator.text2 = "Detecting risks..."
            val riskDetector = ConcurrencyRiskDetector(
                project, moduleName, scope,
                entryPoints, dbCalls, distributedLocks, optimisticLocks, callGraphBuilder
            )
            val risks = riskDetector.detectRisks()
            allRisks.addAll(risks)

            moduleInfos.add(
                ModuleInfo(
                    name = moduleName,
                    path = getModulePath(module),
                    entryPointCount = entryPoints.size,
                    dbCallCount = dbCalls.size,
                    riskCount = risks.size
                )
            )
        }

        indicator.text = "Analyzing cross-project risks..."
        indicator.fraction = 0.8

        val crossProjectAnalyzer = CrossProjectAnalyzer(
            allDbCalls, allDistributedLocks, allOptimisticLocks, allEntryPoints
        )
        val crossProjectRisks = crossProjectAnalyzer.analyzeCrossProjectRisks()
        allRisks.addAll(crossProjectRisks)

        indicator.text = "Collecting write points..."
        indicator.fraction = 0.85

        val writePoints = WritePointCollector(
            project, allDistributedLocks, allEntryPoints, allCallChains
        ).collect()

        indicator.text = "Detecting branch conflicts..."
        indicator.fraction = 0.9

        val conflictResult = WriteConflictDetector(
            writePoints, allDistributedLocks, allOptimisticLocks
        ).detect()
        allRisks.addAll(conflictResult.risks)

        indicator.text = "Building data flows..."
        indicator.fraction = 0.93

        val dataFlows = DataFlowBuilder(allEntryPoints, allCallChains, writePoints).build()

        indicator.text = "Building table statistics..."
        indicator.fraction = 0.97

        val tableStats = crossProjectAnalyzer.buildTableStats()

        indicator.text = "Analysis complete"
        indicator.fraction = 1.0

        return AnalysisResult(
            modules = moduleInfos,
            entryPoints = allEntryPoints,
            dbCalls = allDbCalls,
            distributedLocks = allDistributedLocks,
            optimisticLocks = allOptimisticLocks,
            risks = allRisks,
            tableStats = tableStats,
            callChains = allCallChains,
            writePoints = writePoints,
            conflictPoints = conflictResult.conflictPoints,
            dataFlows = dataFlows
        )
    }

    private fun discoverModules(): List<Module> {
        val moduleManager = ModuleManager.getInstance(project)
        val modules = moduleManager.modules.toList()

        if (modules.isEmpty()) {
            return emptyList()
        }

        return modules.filter { module ->
            val rootManager = ModuleRootManager.getInstance(module)
            rootManager.sourceRoots.isNotEmpty()
        }
    }

    private fun getModulePath(module: Module): String {
        return try {
            ModuleRootManager.getInstance(module).contentRoots.firstOrNull()?.path ?: ""
        } catch (e: Exception) {
            ""
        }
    }
}
