import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil

class DistributedLockDetector(
    private val project: Project,
    private val moduleName: String,
    private val scope: GlobalSearchScope
) {

    private val redissonClasses = listOf(
        "org.redisson.api.RedissonClient",
        "org.redisson.api.RLock",
        "org.redisson.api.RReadWriteLock"
    )

    private val redisTemplateClasses = listOf(
        "org.springframework.data.redis.core.RedisTemplate",
        "org.springframework.data.redis.core.StringRedisTemplate",
        "org.springframework.data.redis.core.ValueOperations"
    )

    fun detectAllLocks(entryPoints: List<EntryPoint>): List<DistributedLock> {
        val locks = mutableListOf<DistributedLock>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            psiClass.methods.forEach { method ->
                locks.addAll(detectLocksInMethod(method, psiClass))
            }
        }

        return locks
    }

    fun detectLocksInMethod(method: PsiMethod, psiClass: PsiClass): List<DistributedLock> {
        val locks = mutableListOf<DistributedLock>()
        val body = method.body ?: return emptyList()

        locks.addAll(detectRedissonLocks(method, psiClass, body))
        locks.addAll(detectRedisTemplateLocks(method, psiClass, body))
        locks.addAll(detectCasLocks(method, psiClass, body))

        return locks
    }

    /**
     * Detect JVM-level CAS coordination: AtomicReference.compareAndSet /
     * getAndSet, AtomicLong/AtomicInteger, and VarHandle. These are flagged
     * because they only serialize threads within a single JVM and do NOT
     * protect against concurrent writes from other processes / pods.
     */
    private fun detectCasLocks(method: PsiMethod, psiClass: PsiClass, body: PsiCodeBlock): List<DistributedLock> {
        val locks = mutableListOf<DistributedLock>()
        val casMethodNames = setOf("compareAndSet", "getAndSet", "getAndAdd", "getAndIncrement", "getAndDecrement")
        val casTypeFragments = listOf("AtomicReference", "AtomicLong", "AtomicInteger", "AtomicBoolean", "VarHandle", "LongAdder")

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)

        methodCalls.forEach { call ->
            val name = call.methodExpression.referenceName ?: return@forEach
            if (name !in casMethodNames) return@forEach

            val qualifier = call.methodExpression.qualifierExpression
            val typeText = qualifier?.type?.canonicalText ?: return@forEach
            if (casTypeFragments.none { typeText.contains(it) }) return@forEach

            val key = extractFirstArgument(call) ?: qualifier.text
            locks.add(
                DistributedLock(
                    lockType = "CAS",
                    operation = "CAS",
                    lockKey = key,
                    methodName = method.name,
                    className = psiClass.qualifiedName ?: psiClass.name ?: "",
                    moduleName = moduleName,
                    hasTryLock = true,
                    hasTimeout = false,
                    inFinally = isInFinallyBlock(call),
                    hasUnlock = false
                )
            )
        }

        return locks
    }

    private fun detectRedissonLocks(method: PsiMethod, psiClass: PsiClass, body: PsiCodeBlock): List<DistributedLock> {
        val locks = mutableListOf<DistributedLock>()

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)

        methodCalls.forEach { call ->
            val methodName = call.methodExpression.referenceName ?: return@forEach

            if (methodName in listOf("getLock", "getFairLock", "getReadWriteLock")) {
                val lockKey = extractFirstArgument(call)
                locks.add(
                    DistributedLock(
                        lockType = "Redisson",
                        operation = "ACQUIRE",
                        lockKey = lockKey,
                        methodName = method.name,
                        className = psiClass.qualifiedName ?: psiClass.name ?: "",
                        moduleName = moduleName,
                        hasTryLock = false,
                        hasTimeout = false,
                        inFinally = isInFinallyBlock(call),
                        hasUnlock = checkHasUnlock(method, body, lockKey)
                    )
                )
            }

            if (methodName == "lock") {
                val qualifier = call.methodExpression.qualifierExpression
                if (isRedissonLockType(qualifier)) {
                    val lockKey = extractLockKeyFromQualifier(qualifier)
                    locks.add(
                        DistributedLock(
                            lockType = "Redisson",
                            operation = "LOCK",
                            lockKey = lockKey,
                            methodName = method.name,
                            className = psiClass.qualifiedName ?: psiClass.name ?: "",
                            moduleName = moduleName,
                            hasTryLock = false,
                            hasTimeout = call.argumentList.expressions.isNotEmpty(),
                            inFinally = isInFinallyBlock(call),
                            hasUnlock = checkHasUnlock(method, body, lockKey)
                        )
                    )
                }
            }

            if (methodName == "tryLock") {
                val qualifier = call.methodExpression.qualifierExpression
                if (isRedissonLockType(qualifier)) {
                    val lockKey = extractLockKeyFromQualifier(qualifier)
                    locks.add(
                        DistributedLock(
                            lockType = "Redisson",
                            operation = "TRY_LOCK",
                            lockKey = lockKey,
                            methodName = method.name,
                            className = psiClass.qualifiedName ?: psiClass.name ?: "",
                            moduleName = moduleName,
                            hasTryLock = true,
                            hasTimeout = call.argumentList.expressions.size >= 2,
                            inFinally = isInFinallyBlock(call),
                            hasUnlock = checkHasUnlock(method, body, lockKey)
                        )
                    )
                }
            }

            if (methodName == "unlock") {
                val qualifier = call.methodExpression.qualifierExpression
                if (isRedissonLockType(qualifier)) {
                    val lockKey = extractLockKeyFromQualifier(qualifier)
                    locks.add(
                        DistributedLock(
                            lockType = "Redisson",
                            operation = "UNLOCK",
                            lockKey = lockKey,
                            methodName = method.name,
                            className = psiClass.qualifiedName ?: psiClass.name ?: "",
                            moduleName = moduleName,
                            hasTryLock = false,
                            hasTimeout = false,
                            inFinally = isInFinallyBlock(call),
                            hasUnlock = true
                        )
                    )
                }
            }
        }

        return locks
    }

    private fun detectRedisTemplateLocks(method: PsiMethod, psiClass: PsiClass, body: PsiCodeBlock): List<DistributedLock> {
        val locks = mutableListOf<DistributedLock>()

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)

        methodCalls.forEach { call ->
            val methodName = call.methodExpression.referenceName ?: return@forEach

            if (methodName == "setIfAbsent") {
                val qualifier = call.methodExpression.qualifierExpression
                if (isRedisValueType(qualifier)) {
                    val lockKey = extractFirstArgument(call)
                    locks.add(
                        DistributedLock(
                            lockType = "RedisTemplate",
                            operation = "SET_IF_ABSENT",
                            lockKey = lockKey,
                            methodName = method.name,
                            className = psiClass.qualifiedName ?: psiClass.name ?: "",
                            moduleName = moduleName,
                            hasTryLock = true,
                            hasTimeout = call.argumentList.expressions.size >= 3,
                            inFinally = isInFinallyBlock(call),
                            hasUnlock = checkRedisHasDelete(method, body, lockKey)
                        )
                    )
                }
            }
        }

        return locks
    }

    private fun isRedissonLockType(expression: PsiExpression?): Boolean {
        if (expression == null) return false

        val type = expression.type as? PsiClassType ?: return false
        val className = type.canonicalText
        return className.contains("RLock") || className.contains("RReadWriteLock") || className.contains("Redisson")
    }

    private fun isRedisValueType(expression: PsiExpression?): Boolean {
        if (expression == null) return false

        val type = expression.type as? PsiClassType ?: return false
        val className = type.canonicalText
        return className.contains("ValueOperations") || className.contains("RedisTemplate") || className.contains("opsForValue")
    }

    private fun extractFirstArgument(call: PsiMethodCallExpression): String? {
        val args = call.argumentList.expressions
        if (args.isEmpty()) return null
        return args[0].text
    }

    private fun extractLockKeyFromQualifier(qualifier: PsiExpression?): String? {
        if (qualifier == null) return null

        if (qualifier is PsiMethodCallExpression) {
            return extractFirstArgument(qualifier)
        }

        if (qualifier is PsiReferenceExpression) {
            return qualifier.referenceName
        }

        return null
    }

    private fun isInFinallyBlock(element: PsiElement): Boolean {
        var parent = element.parent
        while (parent != null && parent !is PsiMethod) {
            if (parent is PsiTryStatement) {
                val finallyBlock = parent.finallyBlock
                if (finallyBlock != null && isAncestor(finallyBlock, element)) {
                    return true
                }
            }
            parent = parent.parent
        }
        return false
    }

    private fun isAncestor(ancestor: PsiElement, element: PsiElement): Boolean {
        var current: PsiElement? = element
        while (current != null) {
            if (current == ancestor) return true
            current = current.parent
        }
        return false
    }

    private fun checkHasUnlock(method: PsiMethod, body: PsiCodeBlock, lockKey: String?): Boolean {
        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)
        return methodCalls.any { call ->
            call.methodExpression.referenceName == "unlock"
        }
    }

    private fun checkRedisHasDelete(method: PsiMethod, body: PsiCodeBlock, lockKey: String?): Boolean {
        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)
        return methodCalls.any { call ->
            val name = call.methodExpression.referenceName
            name == "delete" || name == "remove"
        }
    }

    fun methodHasDistributedLock(method: PsiMethod): Boolean {
        val body = method.body ?: return false
        val locks = detectLocksInMethod(method, method.containingClass ?: return false)
        return locks.isNotEmpty()
    }

    fun getLockMethodsInMethod(method: PsiMethod): List<DistributedLock> {
        return detectLocksInMethod(method, method.containingClass ?: return emptyList())
    }
}
