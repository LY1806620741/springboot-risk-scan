import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil

class ConcurrencyRiskDetector(
    private val project: Project,
    private val moduleName: String,
    private val scope: GlobalSearchScope,
    private val entryPoints: List<EntryPoint>,
    private val dbCalls: List<DbCall>,
    private val distributedLocks: List<DistributedLock>,
    private val optimisticLocks: List<OptimisticLockInfo>,
    private val callGraphBuilder: CallGraphBuilder
) {

    fun detectRisks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        risks.addAll(analyzeStaticState())
        risks.addAll(analyzeSingletonThreadSafety())
        risks.addAll(analyzeRaceConditions())
        risks.addAll(analyzeTransactionRisks())
        risks.addAll(analyzeLockLeaks())
        risks.addAll(analyzeCasLockScope())
        risks.addAll(analyzeLockOrder())
        risks.addAll(analyzeNativeRedisLocks())
        risks.addAll(analyzeMissingOptimisticLocks())
        risks.addAll(analyzeMissingSynchronization())

        return risks
    }

    private fun analyzeStaticState(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            psiClass.fields.forEach { field ->
                if (field.hasModifierProperty(PsiModifier.STATIC) && !field.hasModifierProperty(PsiModifier.FINAL)) {
                    val typeText = field.type.presentableText
                    if (isMutableCollectionType(typeText) || isMutableType(typeText)) {
                        risks.add(
                            ConcurrencyRisk(
                                title = "Static mutable field: ${field.name}",
                                level = RiskLevel.HIGH,
                                category = RiskCategory.STATIC_STATE,
                                description = "Static field '${field.name}' of type '$typeText' is mutable and not final. " +
                                    "Static fields are shared across all instances and threads, concurrent modification can cause race conditions.",
                                suggestion = "Consider making the field final, or using thread-safe collections like ConcurrentHashMap, " +
                                    "CopyOnWriteArrayList, or AtomicReference. If mutable state is necessary, add proper synchronization.",
                                location = "${psiClass.qualifiedName}.${field.name}",
                                moduleName = moduleName,
                                className = psiClass.qualifiedName,
                                methodName = null
                            )
                        )
                    }
                }
            }
        }

        return risks
    }

    private fun analyzeSingletonThreadSafety(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            val isSpringBean = psiClass.annotations.any {
                val qn = it.qualifiedName
                qn != null && (qn.contains("Service") || qn.contains("Component") || qn.contains("Controller") || qn.contains("Repository") || qn.contains("Configuration"))
            }

            if (isSpringBean) {
                val mutableFields = psiClass.fields.filter { field ->
                    !field.hasModifierProperty(PsiModifier.STATIC) &&
                    !field.hasModifierProperty(PsiModifier.FINAL) &&
                    isMutableCollectionType(field.type.presentableText)
                }

                if (mutableFields.isNotEmpty()) {
                    mutableFields.forEach { field ->
                        risks.add(
                            ConcurrencyRisk(
                                title = "Singleton Bean mutable field: ${field.name}",
                                level = RiskLevel.HIGH,
                                category = RiskCategory.SINGLETON_THREAD_SAFETY,
                                description = "Spring Bean '${psiClass.name}' contains mutable instance field '${field.name}' " +
                                    "of type '${field.type.presentableText}'. Spring Beans are singletons by default, " +
                                    "concurrent access to mutable instance state can cause race conditions.",
                                suggestion = "Consider using thread-safe collections (ConcurrentHashMap, CopyOnWriteArrayList), " +
                                    "or use ThreadLocal for per-thread state. If state must be shared, add proper synchronization.",
                                location = "${psiClass.qualifiedName}.${field.name}",
                                moduleName = moduleName,
                                className = psiClass.qualifiedName,
                                methodName = null
                            )
                        )
                    }
                }
            }
        }

        return risks
    }

    private fun analyzeRaceConditions(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        entryPoints.forEach { entryPoint ->
            val method = entryPoint.psiMethod ?: return@forEach
            val callChainDbCalls = collectDbCallsFromEntry(method)

            val writeCalls = callChainDbCalls.filter { it.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE") }

            if (writeCalls.size >= 2) {
                val hasTransaction = methodHasTransaction(method)
                if (!hasTransaction) {
                    val tables = writeCalls.joinToString(", ") { it.tableName }
                    risks.add(
                        ConcurrencyRisk(
                            title = "Race condition: multiple DB writes without transaction",
                            level = RiskLevel.HIGH,
                            category = RiskCategory.RACE_CONDITION,
                            description = "Entry point '${entryPoint.methodName}' performs ${writeCalls.size} DB write operations " +
                                "on tables: $tables without a transaction. Concurrent requests can leave data in inconsistent state.",
                            suggestion = "Wrap multiple DB operations in a transaction using @Transactional annotation, " +
                                "or use programmatic transaction management.",
                            location = "${entryPoint.className}.${entryPoint.methodName}",
                            moduleName = moduleName,
                            className = entryPoint.className,
                            methodName = entryPoint.methodName
                        )
                    )
                }
            }
        }

        return risks
    }

    private fun analyzeTransactionRisks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        entryPoints.forEach { entryPoint ->
            val method = entryPoint.psiMethod ?: return@forEach
            val callChainDbCalls = collectDbCallsFromEntry(method)

            val writeCalls = callChainDbCalls.filter { it.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE") }

            if (writeCalls.size >= 3) {
                val hasTransaction = methodHasTransaction(method)
                if (hasTransaction) {
                    val txAnnotation = getTransactionAnnotation(method)
                    val hasIsolation = txAnnotation?.findAttributeValue("isolation") != null

                    if (!hasIsolation) {
                        risks.add(
                            ConcurrencyRisk(
                                title = "Transaction without explicit isolation level",
                                level = RiskLevel.MEDIUM,
                                category = RiskCategory.TRANSACTION,
                                description = "Method '${entryPoint.methodName}' has a long transaction with ${writeCalls.size} writes " +
                                    "but no explicit isolation level. Default isolation may not be sufficient for data consistency.",
                                suggestion = "Consider explicitly setting the isolation level via @Transactional(isolation = ...). " +
                                    "Choose an appropriate level based on your consistency requirements.",
                                location = "${entryPoint.className}.${entryPoint.methodName}",
                                moduleName = moduleName,
                                className = entryPoint.className,
                                methodName = entryPoint.methodName
                            )
                        )
                    }

                    risks.add(
                        ConcurrencyRisk(
                            title = "Long transaction risk: ${writeCalls.size} DB operations",
                            level = RiskLevel.MEDIUM,
                            category = RiskCategory.TRANSACTION,
                            description = "Method '${entryPoint.methodName}' contains ${writeCalls.size} DB write operations in a single transaction. " +
                                "Long transactions hold locks for extended periods, increasing deadlock risk and reducing concurrency.",
                            suggestion = "Consider breaking up the transaction if business logic allows, or using optimistic locking. " +
                                "Ensure transaction timeout is configured appropriately.",
                            location = "${entryPoint.className}.${entryPoint.methodName}",
                            moduleName = moduleName,
                            className = entryPoint.className,
                            methodName = entryPoint.methodName
                        )
                    )
                }
            }
        }

        return risks
    }

    private fun analyzeLockLeaks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        // CAS is atomic and does NOT follow the lock/unlock pattern - it never
        // leaks in the "forgot to unlock" sense, so skip it here (it gets its
        // own scope risk in analyzeCasLockScope).
        val lockOperations = distributedLocks.filter {
            it.operation in listOf("LOCK", "TRY_LOCK", "ACQUIRE", "SET_IF_ABSENT") && !it.isCas
        }

        lockOperations.forEach { lock ->
            if (!lock.inFinally && !lock.hasUnlock) {
                risks.add(
                    ConcurrencyRisk(
                        title = "Potential lock leak: ${lock.lockType} lock not released in finally",
                        level = RiskLevel.HIGH,
                        category = RiskCategory.DISTRIBUTED_LOCK,
                        description = "${lock.lockType} lock '${lock.lockKey}' acquired in '${lock.methodName}' " +
                            "is not guaranteed to be released. No unlock call found or not in finally block.",
                        suggestion = "Always release distributed locks in a finally block to prevent lock leaks. " +
                            "Use try-finally pattern: lock.lock(); try { ... } finally { lock.unlock(); }",
                        location = "${lock.className}.${lock.methodName}",
                        moduleName = moduleName,
                        className = lock.className,
                        methodName = lock.methodName
                    )
                )
            }
        }

        return risks
    }

    /**
     * CAS (AtomicReference.compareAndSet etc.) only serializes threads within a
     * single JVM - it does NOT protect against concurrent writes from other
     * processes / pods. Flag any CAS used for what looks like cross-thread /
     * shared-state coordination.
     */
    private fun analyzeCasLockScope(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        distributedLocks.filter { it.isCas }.forEach { lock ->
            risks.add(
                ConcurrencyRisk(
                    title = "CAS lock used for what looks like cross-thread / shared state coordination",
                    level = RiskLevel.MEDIUM,
                    category = RiskCategory.CAS_LOCK,
                    description = "Method '${lock.methodName}' uses a CAS operation (${lock.operation}) as a " +
                        "coordination primitive. CAS only serializes threads within a single JVM - it does NOT " +
                        "protect against concurrent writes from other processes / pods.",
                    suggestion = "If this guard protects a DB write or other cross-process resource, replace the " +
                        "CAS with a distributed lock (Redisson) or an optimistic lock (DB @Version). Keep CAS only " +
                        "for pure in-memory state within one JVM.",
                    location = "${lock.className}.${lock.methodName}",
                    moduleName = moduleName,
                    className = lock.className,
                    methodName = lock.methodName
                )
            )
        }

        return risks
    }

    private fun analyzeLockOrder(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            psiClass.methods.forEach { method ->
                val locksInMethod = getLockOrderInMethod(method)
                if (locksInMethod.size >= 2) {
                    risks.add(
                        ConcurrencyRisk(
                            title = "Multiple locks acquired: potential deadlock risk",
                            level = RiskLevel.MEDIUM,
                            category = RiskCategory.LOCK_ORDER,
                            description = "Method '${method.name}' acquires ${locksInMethod.size} locks " +
                                "(${locksInMethod.joinToString(" -> ") { it.key ?: it.lockType }}). " +
                                "If other code acquires the same locks in different order, deadlock can occur.",
                            suggestion = "Establish a consistent global lock ordering. Always acquire locks in the same order everywhere. " +
                                "Consider using tryLock with timeout to recover from potential deadlocks.",
                            location = "${psiClass.qualifiedName}.${method.name}",
                            moduleName = moduleName,
                            className = psiClass.qualifiedName,
                            methodName = method.name
                        )
                    )
                }
            }
        }

        return risks
    }

    private fun analyzeNativeRedisLocks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        distributedLocks.filter { it.lockType == "RedisTemplate" }.forEach { lock ->
            risks.add(
                ConcurrencyRisk(
                    title = "Native Redis lock (setIfAbsent): use Redisson instead",
                    level = RiskLevel.MEDIUM,
                    category = RiskCategory.DISTRIBUTED_LOCK,
                    description = "Method '${lock.methodName}' uses setIfAbsent for distributed locking. " +
                        "Native Redis locks have pitfalls: no automatic renewal, no reentrant support, harder to handle correctly.",
                    suggestion = "Consider using Redisson's RLock which provides: automatic watch dog renewal, " +
                        "reentrant locking, fair locking, and better API.",
                    location = "${lock.className}.${lock.methodName}",
                    moduleName = moduleName,
                    className = lock.className,
                    methodName = lock.methodName
                )
            )
        }

        return risks
    }

    private fun analyzeMissingOptimisticLocks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val writeCalls = dbCalls.filter { it.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE") }

        writeCalls.forEach { dbCall ->
            if (dbCall.tableName != "unknown") {
                val hasOptLock = optimisticLocks.any {
                    it.tableName.equals(dbCall.tableName, ignoreCase = true)
                }

                if (!hasOptLock && dbCall.operation == "UPDATE") {
                    risks.add(
                        ConcurrencyRisk(
                            title = "Missing optimistic lock on table: ${dbCall.tableName}",
                            level = RiskLevel.HIGH,
                            category = RiskCategory.OPTIMISTIC_LOCK,
                            description = "Update operation on table '${dbCall.tableName}' in '${dbCall.methodName}' " +
                                "lacks optimistic lock (version check). Concurrent updates can overwrite each other silently.",
                            suggestion = "Add a version column to the table and use optimistic locking. " +
                                "For MyBatis: use version = version + 1 WHERE version = ? pattern. " +
                                "For JPA: use @Version annotation on entity field.",
                            location = "${dbCall.className}.${dbCall.methodName}",
                            moduleName = moduleName,
                            className = dbCall.className,
                            methodName = dbCall.methodName,
                            relatedTable = dbCall.tableName
                        )
                    )
                }
            }
        }

        return risks
    }

    private fun analyzeMissingSynchronization(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            if (psiClass.hasModifierProperty(PsiModifier.ABSTRACT)) return@forEach

            val hasRunnable = psiClass.implementsListTypes.any { it.canonicalText == "java.lang.Runnable" }
            val hasCallable = psiClass.implementsListTypes.any { it.canonicalText.contains("Callable") }
            val extendsThread = psiClass.superClass?.qualifiedName == "java.lang.Thread"

            if (hasRunnable || hasCallable || extendsThread) {
                val mutableFields = psiClass.fields.filter { field ->
                    !field.hasModifierProperty(PsiModifier.STATIC) &&
                    !field.hasModifierProperty(PsiModifier.FINAL) &&
                    !field.hasModifierProperty(PsiModifier.VOLATILE) &&
                    isMutableType(field.type.presentableText)
                }

                val runMethod = psiClass.findMethodsByName("run", true).firstOrNull()
                    ?: psiClass.findMethodsByName("call", true).firstOrNull()

                if (mutableFields.isNotEmpty() && runMethod != null) {
                    val hasSynchronization = methodHasSynchronization(runMethod)
                    if (!hasSynchronization) {
                        risks.add(
                            ConcurrencyRisk(
                                title = "Thread class mutable state without synchronization",
                                level = RiskLevel.LOW,
                                category = RiskCategory.SYNCHRONIZATION,
                                description = "Class '${psiClass.name}' implements Runnable/Callable but run/call method " +
                                    "has no synchronization for mutable fields: ${mutableFields.joinToString { it.name }}.",
                                suggestion = "If this class will be used by multiple threads, add proper synchronization " +
                                    "or use concurrent data structures. If instances are thread-confined, document this clearly.",
                                location = psiClass.qualifiedName ?: psiClass.name ?: "",
                                moduleName = moduleName,
                                className = psiClass.qualifiedName,
                                methodName = runMethod.name
                            )
                        )
                    }
                }
            }
        }

        return risks
    }

    private fun collectDbCallsFromEntry(method: PsiMethod, depth: Int = 0): List<DbCall> {
        if (depth > 10) return emptyList()

        val dbCalls = mutableListOf<DbCall>()
        val body = method.body ?: return emptyList()

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)

        methodCalls.forEach { call ->
            val resolved = call.resolveMethod() ?: return@forEach

            if (resolved.containingClass?.isInterface == true &&
                (resolved.containingClass?.name?.endsWith("Mapper") == true ||
                 resolved.containingClass?.name?.endsWith("Repository") == true)) {
                val tableName = inferTableNameFromClass(resolved.containingClass!!.name ?: "")
                val operation = detectOperationByName(resolved.name)
                dbCalls.add(
                    DbCall(
                        tableName = tableName,
                        operation = operation,
                        methodName = method.name,
                        className = method.containingClass?.qualifiedName ?: "",
                        moduleName = moduleName,
                        framework = "Inferred"
                    )
                )
            } else {
                dbCalls.addAll(collectDbCallsFromEntry(resolved, depth + 1))
            }
        }

        return dbCalls
    }

    private fun methodHasTransaction(method: PsiMethod): Boolean {
        if (method.hasAnnotation("org.springframework.transaction.annotation.Transactional")) return true
        if (method.hasAnnotation("jakarta.transaction.Transactional")) return true
        if (method.hasAnnotation("javax.transaction.Transactional")) return true
        return false
    }

    private fun getTransactionAnnotation(method: PsiMethod): PsiAnnotation? {
        return method.getAnnotation("org.springframework.transaction.annotation.Transactional")
            ?: method.getAnnotation("jakarta.transaction.Transactional")
            ?: method.getAnnotation("javax.transaction.Transactional")
    }

    private fun getLockOrderInMethod(method: PsiMethod): List<DistributedLock> {
        val locks = mutableListOf<DistributedLock>()
        val body = method.body ?: return emptyList()

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)

        methodCalls.forEach { call ->
            val name = call.methodExpression.referenceName
            if (name in listOf("lock", "tryLock", "getLock", "getFairLock")) {
                val qualifier = call.methodExpression.qualifierExpression
                val type = qualifier?.type?.presentableText ?: ""
                if (type.contains("RLock") || type.contains("Redisson")) {
                    locks.add(
                        DistributedLock(
                            lockType = "Redisson",
                            operation = name ?: "",
                            lockKey = qualifier?.text,
                            methodName = method.name,
                            className = method.containingClass?.qualifiedName ?: "",
                            moduleName = moduleName
                        )
                    )
                }
            }
        }

        return locks
    }

    private fun methodHasSynchronization(method: PsiMethod): Boolean {
        if (method.hasModifierProperty(PsiModifier.SYNCHRONIZED)) return true

        val body = method.body ?: return false
        val syncBlocks = PsiTreeUtil.findChildrenOfType(body, PsiSynchronizedStatement::class.java)
        if (syncBlocks.isNotEmpty()) return true

        return false
    }

    private fun isMutableCollectionType(typeName: String): Boolean {
        return typeName.contains("HashMap") ||
            typeName.contains("ArrayList") ||
            typeName.contains("LinkedList") ||
            typeName.contains("HashSet") ||
            typeName.contains("TreeMap") ||
            typeName.contains("TreeSet") ||
            typeName == "Map" || typeName == "List" || typeName == "Set" ||
            typeName.contains("MutableMap") || typeName.contains("MutableList") || typeName.contains("MutableSet")
    }

    private fun isMutableType(typeName: String): Boolean {
        if (isMutableCollectionType(typeName)) return true
        if (typeName == "int" || typeName == "long" || typeName == "boolean" ||
            typeName == "double" || typeName == "float" || typeName == "short" || typeName == "byte") return true
        if (typeName == "Integer" || typeName == "Long" || typeName == "Boolean" ||
            typeName == "Double" || typeName == "Float" || typeName == "StringBuilder" ||
            typeName == "StringBuffer") return true
        return false
    }

    private fun detectOperationByName(methodName: String): String {
        val lowerName = methodName.lowercase()
        return when {
            lowerName.startsWith("select") || lowerName.startsWith("find") || lowerName.startsWith("get") || lowerName.startsWith("query") || lowerName.startsWith("list") -> "SELECT"
            lowerName.startsWith("insert") || lowerName.startsWith("save") || lowerName.startsWith("add") || lowerName.startsWith("create") -> "INSERT"
            lowerName.startsWith("update") || lowerName.startsWith("modify") || lowerName.startsWith("set") -> "UPDATE"
            lowerName.startsWith("delete") || lowerName.startsWith("remove") -> "DELETE"
            else -> "UNKNOWN"
        }
    }

    private fun inferTableNameFromClass(className: String): String {
        val entityName = className.removeSuffix("Mapper").removeSuffix("Dao").removeSuffix("Repository")
        return camelToSnake(entityName)
    }

    private fun camelToSnake(camel: String): String {
        return camel.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase()
    }
}
