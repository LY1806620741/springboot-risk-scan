import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.util.PsiTreeUtil

/**
 * Collects [WritePoint]s by joining call chains with distributed-lock and
 * transaction detection. For each DB write reached from an entry point, it
 * records whether the path is protected by a lock / transaction.
 *
 * Pure orchestration over already-collected PSI data.
 */
class WritePointCollector(
    private val project: Project,
    private val distributedLocks: List<DistributedLock>,
    private val entryPoints: List<EntryPoint>,
    private val callChains: List<CallChain>
) {

    fun collect(): List<WritePoint> {
        val epByKey = entryPoints.associateBy { it.key() }
        val writePoints = mutableListOf<WritePoint>()

        for (chain in callChains) {
            val ep = epByKey[chain.entryPoint]
                ?: entryPoints.firstOrNull { it.key() == chain.entryPoint }
                ?: continue
            val entryClass = ep.className
            val hasLockOnPath = hasLockInClass(entryClass, ep.moduleName)
            val inTx = hasTransaction(ep.psiMethod)

            for (dbCall in chain.dbCalls) {
                if (!dbCall.isWrite) continue
                if (dbCall.tableName.equals("unknown", ignoreCase = true)) continue
                writePoints.add(
                    WritePoint(
                        entryPointKey = chain.entryPoint,
                        entryPointType = ep.type,
                        moduleName = ep.moduleName,
                        dbCall = dbCall,
                        protectedByLock = hasLockOnPath,
                        inTransaction = inTx
                    )
                )
            }
        }

        return writePoints.distinctBy { it.entryPointKey + "->" + it.dbCall.tableName + "." + it.dbCall.operation }
    }

    private fun hasLockInClass(className: String, moduleName: String): Boolean {
        return distributedLocks.any { it.moduleName == moduleName && it.className == className && it.isDistributed }
    }

    private fun hasTransaction(method: PsiMethod?): Boolean {
        if (method == null) return false
        if (method.hasAnnotation("org.springframework.transaction.annotation.Transactional")) return true
        if (method.hasAnnotation("jakarta.transaction.Transactional")) return true
        if (method.hasAnnotation("javax.transaction.Transactional")) return true
        return false
    }
}
