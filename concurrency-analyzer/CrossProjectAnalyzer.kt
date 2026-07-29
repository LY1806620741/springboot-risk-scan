class CrossProjectAnalyzer(
    private val allDbCalls: List<DbCall>,
    private val allDistributedLocks: List<DistributedLock>,
    private val allOptimisticLocks: List<OptimisticLockInfo>,
    private val allEntryPoints: List<EntryPoint>
) {

    fun analyzeCrossProjectRisks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        risks.addAll(analyzeCrossProjectTableWrites())
        risks.addAll(analyzeMissingDistributedLocks())
        risks.addAll(analyzeCrossProjectOptimisticLocks())

        return risks
    }

    fun buildTableStats(): List<TableStats> {
        val tableMap = mutableMapOf<String, TableStats>()

        allDbCalls.forEach { dbCall ->
            val tableName = dbCall.tableName
            if (tableName == "unknown") return@forEach

            val existing = tableMap[tableName.lowercase()]
            val isWrite = dbCall.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE")

            tableMap[tableName.lowercase()] = TableStats(
                tableName = tableName,
                readCount = (existing?.readCount ?: 0) + if (!isWrite) 1 else 0,
                writeCount = (existing?.writeCount ?: 0) + if (isWrite) 1 else 0,
                modules = (existing?.modules ?: emptySet()) + dbCall.moduleName,
                hasOptimisticLock = (existing?.hasOptimisticLock ?: false) ||
                    allOptimisticLocks.any { it.tableName.equals(tableName, ignoreCase = true) },
                hasDistributedLock = (existing?.hasDistributedLock ?: false) ||
                    allDistributedLocks.any { lock ->
                        lock.isDistributed && lockKeyMentionsTable(lock.lockKey, tableName)
                    },
                writeModules = (existing?.writeModules ?: emptySet()) + if (isWrite) dbCall.moduleName else emptySet()
            )
        }

        return tableMap.values.toList().sortedByDescending { it.writeCount }
    }

    /** True if the lock key mentions the table (or its singular form). */
    private fun lockKeyMentionsTable(lockKey: String?, tableName: String): Boolean {
        if (lockKey == null || tableName.isEmpty()) return false
        val k = lockKey.lowercase()
        val t = tableName.lowercase()
        if (k.contains(t)) return true
        val singular = if (t.endsWith("s")) t.substring(0, t.length - 1) else t
        return singular.length >= 2 && k.contains(singular)
    }

    private fun analyzeCrossProjectTableWrites(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val tableWriteMap = mutableMapOf<String, MutableSet<String>>()

        allDbCalls.forEach { dbCall ->
            if (dbCall.tableName == "unknown") return@forEach
            val isWrite = dbCall.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE")
            if (isWrite) {
                val modules = tableWriteMap.getOrPut(dbCall.tableName.lowercase()) { mutableSetOf() }
                modules.add(dbCall.moduleName)
            }
        }

        tableWriteMap.forEach { (tableName, modules) ->
            if (modules.size >= 2) {
                val writeCalls = allDbCalls.filter {
                    it.tableName.equals(tableName, ignoreCase = true) &&
                    it.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE")
                }

                val locations = writeCalls.map { "${it.moduleName}: ${it.className}.${it.methodName}" }
                    .distinct()
                    .joinToString("\n  - ")

                risks.add(
                    ConcurrencyRisk(
                        title = "Cross-project concurrent write on table: $tableName",
                        level = RiskLevel.HIGH,
                        category = RiskCategory.CROSS_PROJECT,
                        description = "Table '$tableName' is written by ${modules.size} different modules: " +
                            "${modules.joinToString(", ")}.\n\n" +
                            "Write locations:\n  - $locations\n\n" +
                            "Multiple services/mods writing to the same table can cause " +
                            "data inconsistency, lost updates, and race conditions without proper distributed coordination.",
                        suggestion = "Consider:\n" +
                            "1. Using distributed locks (Redisson) for write operations on shared tables\n" +
                            "2. Adding optimistic locking with version column\n" +
                            "3. Consolidating writes to a single service and exposing it via API\n" +
                            "4. Using database-level constraints and transactions appropriately",
                        location = "Table: $tableName, Modules: ${modules.joinToString(", ")}",
                        moduleName = modules.joinToString(", "),
                        relatedTable = tableName
                    )
                )
            }
        }

        return risks
    }

    private fun analyzeMissingDistributedLocks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val tableWriteMap = mutableMapOf<String, MutableList<DbCall>>()

        allDbCalls.forEach { dbCall ->
            if (dbCall.tableName == "unknown") return@forEach
            val isWrite = dbCall.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE")
            if (isWrite) {
                tableWriteMap.getOrPut(dbCall.tableName.lowercase()) { mutableListOf() }.add(dbCall)
            }
        }

        tableWriteMap.forEach { (tableName, writeCalls) ->
            val modules = writeCalls.map { it.moduleName }.toSet()
            if (modules.size >= 2) {
                val callsWithoutLock = writeCalls.filter { dbCall ->
                    !hasDistributedLockForTable(dbCall, tableName)
                }

                if (callsWithoutLock.isNotEmpty()) {
                    val locations = callsWithoutLock.map {
                        "${it.moduleName}: ${it.className}.${it.methodName}"
                    }.distinct().joinToString("\n  - ")

                    risks.add(
                        ConcurrencyRisk(
                            title = "Missing distributed lock for cross-project table writes: $tableName",
                            level = RiskLevel.HIGH,
                            category = RiskCategory.CROSS_PROJECT,
                            description = "Cross-project writes on table '$tableName' detected without distributed lock protection.\n\n" +
                                "Affected methods:\n  - $locations\n\n" +
                                "When multiple services write to the same table concurrently, " +
                                "distributed locks are required to prevent race conditions and ensure data consistency.",
                            suggestion = "Add distributed locks before performing write operations on shared tables. " +
                                "Recommended: use Redisson RLock with tryLock and timeout, released in finally block.\n" +
                                "Pattern:\n" +
                                "  RLock lock = redisson.getLock(\"table:$tableName:op\");\n" +
                                "  try {\n" +
                                "    if (lock.tryLock(10, 60, TimeUnit.SECONDS)) {\n" +
                                "      // perform DB write\n" +
                                "    }\n" +
                                "  } finally {\n" +
                                "    if (lock.isHeldByCurrentThread()) lock.unlock();\n" +
                                "  }",
                            location = "Table: $tableName",
                            moduleName = modules.joinToString(", "),
                            relatedTable = tableName
                        )
                    )
                }
            }
        }

        return risks
    }

    private fun analyzeCrossProjectOptimisticLocks(): List<ConcurrencyRisk> {
        val risks = mutableListOf<ConcurrencyRisk>()

        val tableWriteMap = mutableMapOf<String, MutableSet<String>>()

        allDbCalls.forEach { dbCall ->
            if (dbCall.tableName == "unknown") return@forEach
            val isWrite = dbCall.operation in listOf("INSERT", "UPDATE", "DELETE", "UPDATE/INSERT/DELETE")
            if (isWrite) {
                val modules = tableWriteMap.getOrPut(dbCall.tableName.lowercase()) { mutableSetOf() }
                modules.add(dbCall.moduleName)
            }
        }

        tableWriteMap.forEach { (tableName, modules) ->
            if (modules.size >= 2) {
                val hasOptLock = allOptimisticLocks.any {
                    it.tableName.equals(tableName, ignoreCase = true)
                }

                if (!hasOptLock) {
                    risks.add(
                        ConcurrencyRisk(
                            title = "Missing optimistic lock on cross-project shared table: $tableName",
                            level = RiskLevel.HIGH,
                            category = RiskCategory.OPTIMISTIC_LOCK,
                            description = "Table '$tableName' is written by multiple modules (${modules.joinToString(", ")}) " +
                                "but has no optimistic lock (version column) detected.\n\n" +
                                "Without optimistic locking, concurrent updates from different services can silently overwrite each other, " +
                                "leading to lost updates and data inconsistency.",
                            suggestion = "Add a 'version' column to '$tableName' and use optimistic locking:\n" +
                                "- For MyBatis: UPDATE table SET ..., version = version + 1 WHERE id = ? AND version = ?\n" +
                                "- For JPA: Add @Version annotation to entity version field\n" +
                                "- For MyBatis-Plus: Add @Version annotation to entity field\n\n" +
                                "Combine with distributed locks for critical write paths.",
                            location = "Table: $tableName",
                            moduleName = modules.joinToString(", "),
                            relatedTable = tableName
                        )
                    )
                }
            }
        }

        return risks
    }

    private fun hasDistributedLockForTable(dbCall: DbCall, tableName: String): Boolean {
        return allDistributedLocks.any { lock ->
            lock.isDistributed &&
            lock.moduleName == dbCall.moduleName &&
            lock.className == dbCall.className &&
            (lockKeyMentionsTable(lock.lockKey, tableName) ||
             lock.methodName == dbCall.methodName)
        }
    }
}
