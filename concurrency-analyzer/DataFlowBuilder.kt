/**
 * Builds entry-point -> DB-write data flows from call chains + write points,
 * and annotates each flow with its conflict peers (other entry points writing
 * the same table).
 *
 * This is the live-plugin counterpart of risk-scan-core's DataFlowBuilder.
 */
class DataFlowBuilder(
    private val entryPoints: List<EntryPoint>,
    private val callChains: List<CallChain>,
    private val writePoints: List<WritePoint>
) {

    fun build(): List<DataFlow> {
        val epByKey = entryPoints.associateBy { it.key() }
        // tables written per entry point -> conflict-peer lookup
        val writersByTable = HashMap<String, MutableList<String>>()
        for (wp in writePoints) {
            val t = wp.table.lowercase()
            if (t.isEmpty() || t == "unknown") continue
            writersByTable.getOrPut(t) { mutableListOf() }.add(wp.entryPointKey)
        }

        val flows = mutableListOf<DataFlow>()

        // tree-style flows from call chains (preferred)
        for (chain in callChains) {
            val ep = epByKey[chain.entryPoint]
                ?: entryPoints.firstOrNull { it.key() == chain.entryPoint }
                ?: continue
            for (dbCall in chain.dbCalls) {
                if (!dbCall.isWrite) continue
                val path = listOf(chain.entryPoint, "${dbCall.className}.${dbCall.methodName}")
                val peers = conflictPeers(ep.key(), dbCall.tableName, writersByTable)
                flows.add(DataFlow(ep, path, dbCall, peers))
            }
        }

        // flat fallback: any write point whose entry point has no tree-style flow yet
        val covered = flows.map { it.entryPoint.key() to it.sink }.toMutableSet()
        for (wp in writePoints) {
            val key = wp.entryPointKey
            val ep = epByKey[key] ?: continue
            val pair = key to wp.dbCall
            if (pair in covered) continue
            val path = listOf(key, "${wp.dbCall.className}.${wp.dbCall.methodName}")
            val peers = conflictPeers(key, wp.dbCall.tableName, writersByTable)
            flows.add(DataFlow(ep, path, wp.dbCall, peers))
            covered.add(pair)
        }

        return flows
    }

    private fun conflictPeers(selfKey: String, table: String, writersByTable: Map<String, List<String>>): List<String> {
        val t = table.lowercase()
        if (t.isEmpty() || t == "unknown") return emptyList()
        val writers = writersByTable[t] ?: return emptyList()
        return writers.filter { it != selfKey }.distinct()
    }
}
