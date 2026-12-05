package dev.underdot.pocketmemory.data

/**
 * Conservative stand-in for Relate's `Connection.classify`.
 * Anything that is not clearly a read is treated as not-READ, so the
 * read tool fails closed. The Relate-backed store uses the real classifier.
 */
fun classifyCypher(statement: String): StatementKind {
    val stripped = statement
        .replace(Regex("/\\*.*?\\*/", setOf(RegexOption.DOT_MATCHES_ALL)), " ")
        .lineSequence()
        .map { line -> line.substringBefore("//") }
        .joinToString(" ")
    val tokens = Regex("[A-Za-z_]+").findAll(stripped).map { it.value.uppercase() }.toList()
    if (tokens.isEmpty()) return StatementKind.UNKNOWN

    val writeWords = setOf("CREATE", "MERGE", "DELETE", "DETACH", "SET", "REMOVE", "DROP", "ALTER")
    val readWords = setOf("MATCH", "RETURN", "WITH", "UNWIND", "OPTIONAL")
    val hasWrite = tokens.any { it in writeWords }
    val hasSchema = tokens.any { it == "CONSTRAINT" || it == "INDEX" }
    val hasRead = tokens.any { it in readWords }
    return when {
        hasSchema -> StatementKind.SCHEMA
        hasWrite && hasRead -> StatementKind.READ_WRITE
        hasWrite -> StatementKind.WRITE
        hasRead -> StatementKind.READ
        else -> StatementKind.UNKNOWN
    }
}
