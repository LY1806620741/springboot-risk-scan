/**
 * Detects conflicts between logical branches (entry points) that write the same
 * DB table, and decides whether they are safely coordinated.
 *
 * Two writers on the same table are considered **coordinated** only if both are
 * protected by the same *kind* of coordination mechanism that actually serializes
 * them (distributed lock / CAS / optimistic lock / shared transaction). Different
 * mechanisms (e.g. one uses Redisson, the other uses nothing) -> conflict.
 *
 * This is the live-plugin counterpart of risk-scan-core's WriteConflictDetector.
 * It operates on the already-collected WritePoints + lock lists, so it is pure
 * logic over PSI-derived data.
 */
class WriteConflictDetector(
    private val writePoints: List<WritePoint>,
    private val distributedLocks: List<DistributedLock>,
    private val optimisticLocks: List<OptimisticLockInfo>
) {

    data class Result(
        val conflictPoints: List<ConflictPoint>,
        val risks: List<ConcurrencyRisk>
    )

    fun detect(): Result {
        // group write points by normalized table
        val byTable = LinkedHashMap<String, MutableList<WritePoint>>()
        for (wp in writePoints) {
            val table = wp.table
            if (table.isEmpty() || table.equals("unknown", ignoreCase = true)) continue
            byTable.getOrPut(table.lowercase()) { mutableListOf() }.add(wp)
        }

        val conflicts = mutableListOf<ConflictPoint>()
        val risks = mutableListOf<ConcurrencyRisk>()

        for ((table, writers) in byTable) {
            val branches = writers.map { it.entryPointKey }.toSet()
            if (branches.size < 2) continue // single branch writing this table

            val mechanismKinds = mutableSetOf<String>()
            var allProtected = true
            var anyUnprotected = false
            for (w in writers) {
                val kind = coordinationKind(w, table)
                if (kind == null) {
                    anyUnprotected = true
                    allProtected = false
                } else {
                    mechanismKinds.add(kind)
                }
            }
            val mixedMechanisms = mechanismKinds.size > 1
            val coordinated = allProtected && mechanismKinds.size == 1

            val reason = buildReason(mechanismKinds, anyUnprotected, mixedMechanisms)
            conflicts.add(
                ConflictPoint(
                    target = table,
                    targetKind = ConflictTargetKind.DB_TABLE,
                    writers = writers,
                    coordinated = coordinated,
                    reason = reason
                )
            )

            if (!coordinated) {
                risks.add(buildRisk(table, writers, mechanismKinds, anyUnprotected, mixedMechanisms))
            }
        }

        return Result(conflicts, risks)
    }

    private fun coordinationKind(wp: WritePoint, table: String): String? {
        // 1) distributed lock / CAS protecting this write point's call chain.
        //    Match by module + by the lock living along the entry-point -> write
        //    path (approximated by class / full-method equality).
        for (lock in distributedLocks) {
            if (lock.moduleName != wp.moduleName) continue
            if (!sameMethod(lock, wp)) continue
            if (lock.isDistributed) return "DISTRIBUTED_LOCK"
            if (lock.isCas) return "CAS"
        }
        // 2) optimistic lock on this table
        for (opt in optimisticLocks) {
            if (opt.tableName.equals(table, ignoreCase = true)) return "OPTIMISTIC_LOCK"
        }
        // 3) transaction wraps the write - weaker, VM-only coordination
        if (wp.inTransaction) return "TRANSACTION_ONLY"
        return null
    }

    private fun sameMethod(lock: DistributedLock, wp: WritePoint): Boolean {
        val lockClass = lock.className
        if (lockClass.isEmpty()) return false
        val entryKey = wp.entryPointKey
        // (a) lock class is the full entry-point key, or
        // (b) lock class equals the entry-point's declaring class, or
        // (c) lock class equals the DB call's class (mapper / repository).
        if (lockClass == entryKey) return true
        val dot = entryKey.lastIndexOf('.')
        if (dot > 0 && lockClass == entryKey.substring(0, dot)) return true
        if (lockClass == wp.dbCall.className) return true
        return false
    }

    private fun buildReason(kinds: Set<String>, anyUnprotected: Boolean, mixed: Boolean): String {
        return when {
            anyUnprotected && mixed ->
                "Some branches write without any coordination while others use $kinds - mixed protection leaves the unprotected branches racing."
            anyUnprotected ->
                "Some branches write without any coordination mechanism (no distributed lock / CAS / optimistic lock / transaction)."
            mixed ->
                "Branches use different coordination mechanisms ($kinds) that do not mutually serialize - they can still interleave."
            else -> "All branches coordinated."
        }
    }

    private fun buildRisk(
        table: String,
        writers: List<WritePoint>,
        kinds: Set<String>,
        anyUnprotected: Boolean,
        mixed: Boolean
    ): ConcurrencyRisk {
        val locations = writers.joinToString("\n  - ") { w ->
            val lockTag = if (w.protectedByLock) "(locked)" else "(NO LOCK)"
            val txTag = if (w.inTransaction) " (tx)" else ""
            "${w.moduleName}: ${w.entryPointKey} -> ${w.dbCall.className}.${w.dbCall.methodName} [${w.dbCall.operation}] $lockTag$txTag"
        }
        val level = if (anyUnprotected || mixed) RiskLevel.HIGH else RiskLevel.MEDIUM
        val branchCount = writers.map { it.entryPointKey }.distinct().size
        val modules = writers.map { it.moduleName }.distinct().sorted().joinToString(", ")

        return ConcurrencyRisk(
            title = "Branch conflict on table '$table': ${writers.size} write points from $branchCount branches",
            level = level,
            category = RiskCategory.BRANCH_CONFLICT,
            description = "Table '$table' is written from multiple logical branches (entry points) " +
                "without a single shared coordination mechanism.\n\nWrite points:\n  - $locations\n\n" +
                "Mechanisms in use: ${if (kinds.isEmpty()) "NONE" else kinds}",
            suggestion = "Pick ONE coordination mechanism and apply it to every branch that writes '$table':\n" +
                "  1. Redisson distributed lock keyed by the table+entity id (recommended for cross-process)\n" +
                "  2. CAS / AtomicReference for single-process hot paths\n" +
                "  3. @Version optimistic lock as a backstop (catches lost updates)\n" +
                "  4. If a single service owns the table, route all writes through it and drop the others.",
            location = "Table: $table",
            moduleName = modules,
            relatedTable = table
        )
    }
}
