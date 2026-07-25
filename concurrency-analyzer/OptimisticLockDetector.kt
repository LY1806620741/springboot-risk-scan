import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil

class OptimisticLockDetector(
    private val project: Project,
    private val moduleName: String,
    private val scope: GlobalSearchScope
) {

    fun detectAllOptimisticLocks(entryPoints: List<EntryPoint>): List<OptimisticLockInfo> {
        val locks = mutableListOf<OptimisticLockInfo>()

        locks.addAll(detectMyBatisVersionLocks())
        locks.addAll(detectJpaVersionLocks())
        locks.addAll(detectMyBatisPlusVersionLocks())

        return locks
    }

    private fun detectMyBatisVersionLocks(): List<OptimisticLockInfo> {
        val locks = mutableListOf<OptimisticLockInfo>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            if (!psiClass.isInterface) return@forEach
            if (!psiClass.name?.endsWith("Mapper")!! && !psiClass.annotations.any { it.qualifiedName == "org.apache.ibatis.annotations.Mapper" }) {
                return@forEach
            }

            psiClass.methods.forEach { method ->
                val sqlAnnotation = method.getAnnotation("org.apache.ibatis.annotations.Update")
                    ?: method.getAnnotation("org.apache.ibatis.annotations.Insert")

                if (sqlAnnotation != null) {
                    val sql = extractSqlFromAnnotation(sqlAnnotation)
                    if (sql != null && hasVersionIncrement(sql)) {
                        val tableName = inferTableNameFromSql(sql)
                            ?: inferTableNameFromMapper(psiClass.name ?: "")
                        locks.add(
                            OptimisticLockInfo(
                                tableName = tableName,
                                lockType = "MyBatis Version",
                                methodName = method.name,
                                className = psiClass.qualifiedName ?: psiClass.name ?: "",
                                moduleName = moduleName,
                                versionField = extractVersionField(sql)
                            )
                        )
                    }
                }
            }
        }

        return locks
    }

    private fun detectJpaVersionLocks(): List<OptimisticLockInfo> {
        val locks = mutableListOf<OptimisticLockInfo>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            if (psiClass.isInterface || psiClass.isAnnotationType) return@forEach

            val hasEntity = psiClass.annotations.any {
                it.qualifiedName == "jakarta.persistence.Entity" ||
                it.qualifiedName == "javax.persistence.Entity"
            }

            if (hasEntity) {
                val versionFields = psiClass.fields.filter { field ->
                    field.annotations.any {
                        it.qualifiedName == "jakarta.persistence.Version" ||
                        it.qualifiedName == "javax.persistence.Version"
                    }
                }

                if (versionFields.isNotEmpty()) {
                    val tableName = extractTableNameFromEntity(psiClass) ?: camelToSnake(psiClass.name ?: "")
                    versionFields.forEach { field ->
                        locks.add(
                            OptimisticLockInfo(
                                tableName = tableName,
                                lockType = "JPA @Version",
                                methodName = "",
                                className = psiClass.qualifiedName ?: psiClass.name ?: "",
                                moduleName = moduleName,
                                versionField = field.name
                            )
                        )
                    }
                }
            }
        }

        return locks
    }

    private fun detectMyBatisPlusVersionLocks(): List<OptimisticLockInfo> {
        val locks = mutableListOf<OptimisticLockInfo>()

        val facade = JavaPsiFacade.getInstance(project)
        val allClasses = facade.findClasses("*", scope)

        allClasses.forEach { psiClass ->
            if (psiClass.isInterface || psiClass.isAnnotationType) return@forEach

            val hasVersionField = psiClass.fields.any { field ->
                field.annotations.any {
                    it.qualifiedName == "com.baomidou.mybatisplus.annotation.Version"
                }
            }

            if (hasVersionField) {
                val tableName = extractTableNameFromMyBatisPlus(psiClass) ?: camelToSnake(psiClass.name ?: "")
                val versionField = psiClass.fields.firstOrNull { field ->
                    field.annotations.any {
                        it.qualifiedName == "com.baomidou.mybatisplus.annotation.Version"
                    }
                }?.name

                locks.add(
                    OptimisticLockInfo(
                        tableName = tableName,
                        lockType = "MyBatis-Plus @Version",
                        methodName = "",
                        className = psiClass.qualifiedName ?: psiClass.name ?: "",
                        moduleName = moduleName,
                        versionField = versionField
                    )
                )
            }
        }

        return locks
    }

    private fun hasVersionIncrement(sql: String): Boolean {
        val lowerSql = sql.lowercase()

        val pattern1 = Regex("version\\s*=\\s*version\\s*\\+\\s*1", RegexOption.IGNORE_CASE)
        val pattern2 = Regex("version\\s*=\\s*\\?\\s+where\\s+version\\s*=", RegexOption.IGNORE_CASE)
        val pattern3 = Regex("set\\s+.*version.*where\\s+.*version.*", RegexOption.IGNORE_CASE)

        return pattern1.containsMatchIn(lowerSql) || pattern2.containsMatchIn(lowerSql) || pattern3.containsMatchIn(lowerSql)
    }

    private fun extractSqlFromAnnotation(annotation: PsiAnnotation): String? {
        val value = annotation.findAttributeValue("value") ?: return null
        return value.text.replace("\"", "").trim()
    }

    private fun inferTableNameFromSql(sql: String): String? {
        val lowerSql = sql.lowercase()

        val updateMatch = Regex("update\\s+`?(\\w+)`?", RegexOption.IGNORE_CASE).find(lowerSql)
        if (updateMatch != null) return updateMatch.groupValues[1]

        val insertMatch = Regex("into\\s+`?(\\w+)`?", RegexOption.IGNORE_CASE).find(lowerSql)
        if (insertMatch != null) return insertMatch.groupValues[1]

        return null
    }

    private fun inferTableNameFromMapper(mapperName: String): String {
        val entityName = mapperName.removeSuffix("Mapper").removeSuffix("Dao")
        return camelToSnake(entityName)
    }

    private fun extractTableNameFromEntity(psiClass: PsiClass): String? {
        val tableAnnotation = psiClass.getAnnotation("jakarta.persistence.Table")
            ?: psiClass.getAnnotation("javax.persistence.Table")

        if (tableAnnotation != null) {
            val nameAttr = tableAnnotation.findAttributeValue("name")
            if (nameAttr != null) {
                return nameAttr.text.replace("\"", "").trim()
            }
        }

        return null
    }

    private fun extractTableNameFromMyBatisPlus(psiClass: PsiClass): String? {
        val tableAnnotation = psiClass.getAnnotation("com.baomidou.mybatisplus.annotation.TableName")

        if (tableAnnotation != null) {
            val valueAttr = tableAnnotation.findAttributeValue("value")
            if (valueAttr != null) {
                return valueAttr.text.replace("\"", "").trim()
            }
        }

        return null
    }

    private fun extractVersionField(sql: String): String? {
        val lowerSql = sql.lowercase()
        val match = Regex("(\\w*version\\w*)\\s*=\\s*\\1\\s*\\+\\s*1", RegexOption.IGNORE_CASE).find(lowerSql)
        if (match != null) return match.groupValues[1]

        val match2 = Regex("set\\s+(\\w*version\\w*)\\s*=", RegexOption.IGNORE_CASE).find(lowerSql)
        if (match2 != null) return match2.groupValues[1]

        return "version"
    }

    private fun camelToSnake(camel: String): String {
        return camel.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase()
    }

    fun methodHasOptimisticLock(method: PsiMethod): Boolean {
        val updateAnnotation = method.getAnnotation("org.apache.ibatis.annotations.Update")
        if (updateAnnotation != null) {
            val sql = extractSqlFromAnnotation(updateAnnotation)
            if (sql != null && hasVersionIncrement(sql)) {
                return true
            }
        }
        return false
    }

    fun tableHasOptimisticLock(tableName: String, optimisticLocks: List<OptimisticLockInfo>): Boolean {
        return optimisticLocks.any { it.tableName.equals(tableName, ignoreCase = true) }
    }
}
