import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiClass

enum class RiskLevel {
    HIGH,
    MEDIUM,
    LOW
}

enum class RiskCategory {
    CROSS_PROJECT,
    DISTRIBUTED_LOCK,
    OPTIMISTIC_LOCK,
    RACE_CONDITION,
    STATIC_STATE,
    SINGLETON_THREAD_SAFETY,
    TRANSACTION,
    LOCK_ORDER,
    SYNCHRONIZATION
}

data class ConcurrencyRisk(
    val title: String,
    val level: RiskLevel,
    val category: RiskCategory,
    val description: String,
    val suggestion: String,
    val location: String,
    val moduleName: String,
    val className: String? = null,
    val methodName: String? = null,
    val relatedTable: String? = null
)

data class ModuleInfo(
    val name: String,
    val path: String,
    val entryPointCount: Int = 0,
    val dbCallCount: Int = 0,
    val riskCount: Int = 0
)

data class EntryPoint(
    val methodName: String,
    val className: String,
    val type: String,
    val moduleName: String,
    val psiMethod: PsiMethod? = null
)

data class DbCall(
    val tableName: String,
    val operation: String,
    val methodName: String,
    val className: String,
    val moduleName: String,
    val framework: String,
    val sql: String? = null,
    val hasTransaction: Boolean = false,
    val hasOptimisticLock: Boolean = false,
    val hasDistributedLock: Boolean = false
)

data class CallChain(
    val entryPoint: String,
    val dbCalls: List<DbCall>
)

data class DistributedLock(
    val lockType: String,
    val operation: String,
    val lockKey: String?,
    val methodName: String,
    val className: String,
    val moduleName: String,
    val hasTryLock: Boolean = false,
    val hasTimeout: Boolean = false,
    val inFinally: Boolean = false,
    val hasUnlock: Boolean = false
)

data class TableStats(
    val tableName: String,
    val readCount: Int = 0,
    val writeCount: Int = 0,
    val modules: Set<String> = emptySet(),
    val hasOptimisticLock: Boolean = false,
    val hasDistributedLock: Boolean = false,
    val writeModules: Set<String> = emptySet()
)

data class OptimisticLockInfo(
    val tableName: String,
    val lockType: String,
    val methodName: String,
    val className: String,
    val moduleName: String,
    val versionField: String? = null
)

data class AnalysisResult(
    val modules: List<ModuleInfo>,
    val entryPoints: List<EntryPoint>,
    val dbCalls: List<DbCall>,
    val distributedLocks: List<DistributedLock>,
    val optimisticLocks: List<OptimisticLockInfo>,
    val risks: List<ConcurrencyRisk>,
    val tableStats: List<TableStats>,
    val callChains: List<CallChain>
)
