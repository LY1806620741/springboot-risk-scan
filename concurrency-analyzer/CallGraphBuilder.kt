import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil

class CallGraphBuilder(
    private val project: Project,
    private val moduleName: String,
    private val scope: GlobalSearchScope,
    private val dbDetector: DatabaseCallDetector
) {

    private val maxDepth = 15
    private val maxCallsPerMethod = 50
    private val visitedMethods = mutableSetOf<String>()

    fun buildCallChains(entryPoints: List<EntryPoint>): List<CallChain> {
        val callChains = mutableListOf<CallChain>()

        entryPoints.forEach { entryPoint ->
            val method = entryPoint.psiMethod ?: return@forEach
            visitedMethods.clear()

            val dbCalls = traverseMethod(method, 0)
            if (dbCalls.isNotEmpty()) {
                callChains.add(
                    CallChain(
                        entryPoint = "${entryPoint.className}.${entryPoint.methodName}",
                        dbCalls = dbCalls.distinctBy { "${it.tableName}.${it.operation}.${it.methodName}" }
                    )
                )
            }
        }

        return callChains
    }

    private fun traverseMethod(method: PsiMethod, depth: Int): List<DbCall> {
        if (depth > maxDepth) return emptyList()

        val methodKey = "${method.containingClass?.qualifiedName}.${method.name}"
        if (methodKey in visitedMethods) return emptyList()
        visitedMethods.add(methodKey)

        val dbCalls = mutableListOf<DbCall>()
        val body = method.body ?: return emptyList()

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)
            .take(maxCallsPerMethod)

        methodCalls.forEach { call ->
            val resolvedMethod = call.resolveMethod() ?: return@forEach

            dbCalls.addAll(dbDetector.detectDbCallsInMethod(method))

            if (!dbDetector.isDbCallMethod(resolvedMethod)) {
                dbCalls.addAll(traverseMethod(resolvedMethod, depth + 1))
            }
        }

        return dbCalls
    }

    fun getMethodCalls(method: PsiMethod): List<PsiMethod> {
        val calls = mutableListOf<PsiMethod>()
        val body = method.body ?: return emptyList()

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)
        methodCalls.forEach { call ->
            val resolved = call.resolveMethod()
            if (resolved != null) {
                calls.add(resolved)
            }
        }

        return calls.distinct()
    }

    fun getCalledMethodsInBody(body: PsiCodeBlock): List<PsiMethod> {
        val calls = mutableListOf<PsiMethod>()

        val methodCalls = PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java)
        methodCalls.forEach { call ->
            val resolved = call.resolveMethod()
            if (resolved != null) {
                calls.add(resolved)
            }
        }

        return calls.distinct()
    }

    fun findMethodByQualifiedName(qualifiedName: String): PsiMethod? {
        val parts = qualifiedName.split(".")
        if (parts.size < 2) return null

        val className = parts.dropLast(1).joinToString(".")
        val methodName = parts.last()

        val facade = JavaPsiFacade.getInstance(project)
        val psiClass = facade.findClass(className, scope) ?: return null

        return psiClass.findMethodsByName(methodName, true).firstOrNull()
    }

    fun getMethodCallExpressions(method: PsiMethod): List<PsiMethodCallExpression> {
        val body = method.body ?: return emptyList()
        return PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression::class.java).toList()
    }
}
