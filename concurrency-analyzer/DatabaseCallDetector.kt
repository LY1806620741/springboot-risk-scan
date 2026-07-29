import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil

class DatabaseCallDetector(
    private val project: Project,
    private val moduleName: String,
    private val scope: GlobalSearchScope
) {

    private val mapperAnnotations = listOf(
        "org.apache.ibatis.annotations.Mapper",
        "org.mapstruct.Mapper"
    )

    private val repositoryClasses = listOf(
        "org.springframework.data.jpa.repository.JpaRepository",
        "org.springframework.data.repository.CrudRepository",
        "org.springframework.data.repository.PagingAndSortingRepository",
        "org.springframework.data.repository.Repository"
    )

    private val jdbcClasses = listOf(
        "java.sql.Connection",
        "java.sql.Statement",
        "java.sql.PreparedStatement",
        "java.sql.ResultSet",
        "org.springframework.jdbc.core.JdbcTemplate",
        "org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate"
    )

    fun detectAllDbCalls(): List<DbCall> {
        val dbCalls = mutableListOf<DbCall>()

        dbCalls.addAll(detectMyBatisCalls())
        dbCalls.addAll(detectJpaCalls())
        dbCalls.addAll(detectJdbcCalls())

        return dbCalls
    }

    fun detectDbCallsInMethod(method: PsiMethod): List<DbCall> {
        val dbCalls = mutableListOf<DbCall>()

        val methodBody = method.body ?: return emptyList()

        val methodCalls = PsiTreeUtil.findChildrenOfType(methodBody, PsiMethodCallExpression::class.java)

        methodCalls.forEach { call ->
            dbCalls.addAll(analyzeMethodCall(call, method))
        }

        return dbCalls
    }

    private fun detectMyBatisCalls(): List<DbCall> {
        val dbCalls = mutableListOf<DbCall>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            if (!psiClass.isInterface) return@forEach

            val isMapper = psiClass.annotations.any {
                it.qualifiedName in mapperAnnotations
            }

            if (isMapper || psiClass.name?.endsWith("Mapper") == true) {
                psiClass.methods.forEach { method ->
                    val dbCall = analyzeMyBatisMapperMethod(method, psiClass)
                    if (dbCall != null) {
                        dbCalls.add(dbCall)
                    }
                }
            }
        }

        return dbCalls
    }

    private fun analyzeMyBatisMapperMethod(method: PsiMethod, mapperClass: PsiClass): DbCall? {
        val methodName = method.name
        val className = mapperClass.qualifiedName ?: mapperClass.name ?: ""

        var sql: String? = null
        var operation = detectOperationByName(methodName)

        val selectAnnotation = method.getAnnotation("org.apache.ibatis.annotations.Select")
        val insertAnnotation = method.getAnnotation("org.apache.ibatis.annotations.Insert")
        val updateAnnotation = method.getAnnotation("org.apache.ibatis.annotations.Update")
        val deleteAnnotation = method.getAnnotation("org.apache.ibatis.annotations.Delete")

        when {
            selectAnnotation != null -> {
                operation = "SELECT"
                sql = extractSqlFromAnnotation(selectAnnotation)
            }
            insertAnnotation != null -> {
                operation = "INSERT"
                sql = extractSqlFromAnnotation(insertAnnotation)
            }
            updateAnnotation != null -> {
                operation = "UPDATE"
                sql = extractSqlFromAnnotation(updateAnnotation)
            }
            deleteAnnotation != null -> {
                operation = "DELETE"
                sql = extractSqlFromAnnotation(deleteAnnotation)
            }
        }

        val tableName = inferTableNameFromMapper(mapperClass.name ?: "", methodName, sql)

        return DbCall(
            tableName = tableName,
            operation = operation,
            methodName = methodName,
            className = className,
            moduleName = moduleName,
            framework = "MyBatis",
            sql = sql
        )
    }

    private fun extractSqlFromAnnotation(annotation: PsiAnnotation): String? {
        val value = annotation.findAttributeValue("value") ?: return null
        return value.text
    }

    private fun detectJpaCalls(): List<DbCall> {
        val dbCalls = mutableListOf<DbCall>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            if (!psiClass.isInterface) return@forEach

            val isJpaRepository = psiClass.extendsListTypes.any { type ->
                repositoryClasses.any { repo ->
                    type.canonicalText.startsWith(repo)
                }
            } || psiClass.implementsListTypes.any { type ->
                repositoryClasses.any { repo ->
                    type.canonicalText.startsWith(repo)
                }
            }

            if (isJpaRepository) {
                psiClass.methods.forEach { method ->
                    val dbCall = analyzeJpaRepositoryMethod(method, psiClass)
                    if (dbCall != null) {
                        dbCalls.add(dbCall)
                    }
                }
            }
        }

        return dbCalls
    }

    private fun analyzeJpaRepositoryMethod(method: PsiMethod, repoClass: PsiClass): DbCall? {
        val methodName = method.name
        val className = repoClass.qualifiedName ?: repoClass.name ?: ""
        val operation = detectOperationByName(methodName)

        val entityName = repoClass.name?.removeSuffix("Repository") ?: ""
        val tableName = camelToSnake(entityName)

        return DbCall(
            tableName = tableName,
            operation = operation,
            methodName = methodName,
            className = className,
            moduleName = moduleName,
            framework = "JPA"
        )
    }

    private fun detectJdbcCalls(): List<DbCall> {
        val dbCalls = mutableListOf<DbCall>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            psiClass.methods.forEach { method ->
                dbCalls.addAll(detectJdbcInMethod(method, psiClass))
            }
        }

        return dbCalls
    }

    private fun detectJdbcInMethod(method: PsiMethod, psiClass: PsiClass): List<DbCall> {
        val dbCalls = mutableListOf<DbCall>()
        val methodBody = method.body ?: return emptyList()

        val methodCalls = PsiTreeUtil.findChildrenOfType(methodBody, PsiMethodCallExpression::class.java)

        methodCalls.forEach { call ->
            val methodName = call.methodExpression.referenceName ?: return@forEach

            if (methodName in listOf("executeQuery", "executeUpdate", "execute", "query", "queryForObject", "update", "batchUpdate")) {
                val qualifier = call.methodExpression.qualifierExpression
                var framework = "JDBC"

                if (qualifier?.text?.contains("JdbcTemplate") == true || qualifier?.text?.contains("jdbcTemplate") == true) {
                    framework = "Spring JDBC"
                }

                val operation = when (methodName) {
                    "executeQuery", "query", "queryForObject" -> "SELECT"
                    "executeUpdate", "update" -> "UPDATE/INSERT/DELETE"
                    else -> "OTHER"
                }

                dbCalls.add(
                    DbCall(
                        tableName = "unknown",
                        operation = operation,
                        methodName = method.name,
                        className = psiClass.qualifiedName ?: psiClass.name ?: "",
                        moduleName = moduleName,
                        framework = framework
                    )
                )
            }
        }

        return dbCalls
    }

    private fun analyzeMethodCall(call: PsiMethodCallExpression, containingMethod: PsiMethod): List<DbCall> {
        val methodName = call.methodExpression.referenceName ?: return emptyList()
        val qualifier = call.methodExpression.qualifierExpression ?: return emptyList()

        val qualifierType = (qualifier as? PsiReferenceExpression)?.resolve() as? PsiClass
            ?: (qualifier.type as? PsiClassType)?.resolve()

        if (qualifierType == null) return emptyList()

        if (qualifierType.isInterface && (qualifierType.annotations.any { it.qualifiedName in mapperAnnotations } || qualifierType.name?.endsWith("Mapper") == true)) {
            val tableName = inferTableNameFromMapper(qualifierType.name ?: "", methodName, null)
            val operation = detectOperationByName(methodName)
            return listOf(
                DbCall(
                    tableName = tableName,
                    operation = operation,
                    methodName = containingMethod.name,
                    className = containingMethod.containingClass?.qualifiedName ?: "",
                    moduleName = moduleName,
                    framework = "MyBatis"
                )
            )
        }

        if (qualifierType.name?.endsWith("Repository") == true) {
            val entityName = qualifierType.name?.removeSuffix("Repository") ?: ""
            val tableName = camelToSnake(entityName)
            val operation = detectOperationByName(methodName)
            return listOf(
                DbCall(
                    tableName = tableName,
                    operation = operation,
                    methodName = containingMethod.name,
                    className = containingMethod.containingClass?.qualifiedName ?: "",
                    moduleName = moduleName,
                    framework = "JPA"
                )
            )
        }

        if (methodName in listOf("executeQuery", "executeUpdate", "query", "queryForObject", "update")) {
            val operation = when (methodName) {
                "executeQuery", "query", "queryForObject" -> "SELECT"
                "executeUpdate", "update" -> "UPDATE/INSERT/DELETE"
                else -> "OTHER"
            }
            return listOf(
                DbCall(
                    tableName = "unknown",
                    operation = operation,
                    methodName = containingMethod.name,
                    className = containingMethod.containingClass?.qualifiedName ?: "",
                    moduleName = moduleName,
                    framework = "JDBC"
                )
            )
        }

        return emptyList()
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

    private fun inferTableNameFromMapper(mapperName: String, methodName: String, sql: String?): String {
        if (sql != null) {
            val tableMatch = Regex("(?i)(?:from|update|into|table)\\s+`?(\\w+)`?", RegexOption.IGNORE_CASE).find(sql)
            if (tableMatch != null) {
                return tableMatch.groupValues[1]
            }
        }

        val entityName = mapperName.removeSuffix("Mapper").removeSuffix("Dao")
        return camelToSnake(entityName)
    }

    private fun camelToSnake(camel: String): String {
        return camel.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase()
    }

    fun isDbCallMethod(method: PsiMethod): Boolean {
        val clazz = method.containingClass ?: return false

        if (clazz.isInterface) {
            if (clazz.annotations.any { it.qualifiedName in mapperAnnotations }) return true
            if (clazz.name?.endsWith("Mapper") == true) return true
            if (clazz.name?.endsWith("Repository") == true) return true
        }

        return false
    }
}
