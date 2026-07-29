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
    CAS_LOCK,
    BRANCH_CONFLICT,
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
) {
    /** Stable identity key: className.methodName, used for cross-references. */
    fun key(): String = "$className.$methodName"
}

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
) {
    val isWrite: Boolean
        get() = operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE")
}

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
) {
    val isCas: Boolean get() = lockType == "CAS"
    val isDistributed: Boolean get() = lockType == "Redisson" || lockType == "RedisTemplate"
}

data class TableStats(
    val tableName: String,
    val readCount: Int = 0,
    val writeCount: Int = 0,
    val modules: Set<String> = emptySet(),
    val hasOptimisticLock: Boolean = false,
    val hasDistributedLock: Boolean = false,
    val writeModules: Set<String> = emptySet()
) {
    val isCrossProjectWrite: Boolean get() = writeModules.size >= 2
}

data class OptimisticLockInfo(
    val tableName: String,
    val lockType: String,
    val methodName: String,
    val className: String,
    val moduleName: String,
    val versionField: String? = null
)

/**
 * A first-class database WRITE point: a specific [DbCall] that mutates data,
 * together with the entry point that reaches it and whether the path is
 * protected by a lock / transaction.
 *
 * Write points are the anchor for branch-conflict detection: two write points
 * hitting the same table from different entry points without shared coordination
 * form a [ConflictPoint].
 */
data class WritePoint(
    val entryPointKey: String,
    val entryPointType: String,
    val moduleName: String,
    val dbCall: DbCall,
    val protectedByLock: Boolean,
    val inTransaction: Boolean
) {
    val table: String get() = dbCall.tableName
}

/** Kind of resource that multiple branches are contesting. */
enum class ConflictTargetKind {
    DB_TABLE
}

/**
 * A conflict between two or more logical branches (entry points) writing the
 * same DB table. `coordinated` is true only when every writer uses the same
 * kind of coordination mechanism (distributed lock / CAS / optimistic lock).
 */
data class ConflictPoint(
    val target: String,
    val targetKind: ConflictTargetKind,
    val writers: List<WritePoint>,
    val coordinated: Boolean,
    val reason: String
) {
    val branchCount: Int get() = writers.map { it.entryPointKey }.distinct().size
}

/**
 * One entry-point -> DB-write data flow, with the call path and any conflict
 * peers (other entry points writing the same table).
 */
data class DataFlow(
    val entryPoint: EntryPoint,
    val path: List<String>,
    val sink: DbCall,
    val conflictPeers: List<String>
) {
    val hasConflict: Boolean get() = conflictPeers.isNotEmpty()
}

data class AnalysisResult(
    val modules: List<ModuleInfo>,
    val entryPoints: List<EntryPoint>,
    val dbCalls: List<DbCall>,
    val distributedLocks: List<DistributedLock>,
    val optimisticLocks: List<OptimisticLockInfo>,
    val risks: List<ConcurrencyRisk>,
    val tableStats: List<TableStats>,
    val callChains: List<CallChain>,
    val writePoints: List<WritePoint> = emptyList(),
    val conflictPoints: List<ConflictPoint> = emptyList(),
    val dataFlows: List<DataFlow> = emptyList()
)
