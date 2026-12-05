package dev.underdot.pocketmemory.data

/**
 * Identity of a write, ignoring literal values.
 *
 * Relate's classify decides that the statement is not a read. A small
 * normalization then keeps the operation words, the node labels, and the
 * relationship types. Two statements match when those sets match. The exact
 * text is never the key.
 */
data class WriteShape(
    val operations: List<String>,
    val labels: List<String>,
    val relationshipTypes: List<String>,
    val schema: Boolean = false,
) {
    val deletes: Boolean
        get() = "DELETE" in operations || "DETACH_DELETE" in operations

    /** CREATE, MERGE, and SET may be remembered. DELETE never can. */
    val canRemember: Boolean
        get() = !schema && !deletes && operations.any { it == "CREATE" || it == "MERGE" || it == "SET" }

    fun canonical(): String {
        val head = if (schema) "schema|" else ""
        return head +
            "ops:${operations.joinToString(",")}|labels:${labels.joinToString(",")}|rels:${relationshipTypes.joinToString(",")}"
    }
}

/**
 * @return null when [kind] is a read. Otherwise the shape derived from the text.
 */
fun approvalShape(statement: String, kind: StatementKind): WriteShape? {
    if (kind == StatementKind.READ) return null
    val parsed = parseWriteShape(statement)
    return if (kind == StatementKind.SCHEMA) parsed.copy(schema = true) else parsed
}

fun ruleApplies(
    agent: String,
    shape: WriteShape,
    ruleAgent: String,
    ruleShape: String,
    revoked: Boolean,
): Boolean {
    if (revoked || !shape.canRemember) return false
    return agent == ruleAgent && shape.canonical() == ruleShape
}

fun parseWriteShape(statement: String): WriteShape {
    val stripped = stripCommentsAndStrings(statement)
    val noMaps = removeBraceMaps(stripped)
    val relationshipTypes = linkedSetOf<String>()
    val withoutRelationships = REL_PATTERN.replace(noMaps) { match ->
        labelsIn(match.groupValues[1]).forEach { relationshipTypes += it }
        " "
    }
    val labels = linkedSetOf<String>()
    NODE_PATTERN.findAll(withoutRelationships).forEach { match ->
        labelsIn(match.groupValues[1]).forEach { labels += it }
    }
    SET_LABEL.findAll(withoutRelationships).forEach { match ->
        labelsIn(match.groupValues[1]).forEach { labels += it }
    }
    val upper = withoutRelationships.uppercase()
    val operations = linkedSetOf<String>()
    if (DETACH_DELETE.containsMatchIn(upper)) operations += "DETACH_DELETE"
    val withoutDetach = DETACH_DELETE.replace(upper, " ")
    if (WORD_CREATE.containsMatchIn(withoutDetach)) operations += "CREATE"
    if (WORD_MERGE.containsMatchIn(withoutDetach)) operations += "MERGE"
    if (WORD_SET.containsMatchIn(withoutDetach)) operations += "SET"
    if (WORD_DELETE.containsMatchIn(withoutDetach)) operations += "DELETE"
    return WriteShape(
        operations = operations.sorted(),
        labels = labels.sorted(),
        relationshipTypes = relationshipTypes.sorted(),
    )
}

private val IDENT = "(?:`[^`]+`|[A-Za-z_][A-Za-z0-9_]*)"
private val LABEL_LIST = "((?:\\s*:\\s*$IDENT)+)"
private val REL_PATTERN = Regex("\\[\\s*(?:$IDENT)?\\s*$LABEL_LIST[^]]*]")
private val NODE_PATTERN = Regex("\\(\\s*(?:$IDENT)?\\s*$LABEL_LIST\\s*\\)")
private val SET_LABEL = Regex("\\bSET\\s+$IDENT\\s*$LABEL_LIST", RegexOption.IGNORE_CASE)
private val DETACH_DELETE = Regex("\\bDETACH\\s+DELETE\\b")
private val WORD_CREATE = Regex("\\bCREATE\\b")
private val WORD_MERGE = Regex("\\bMERGE\\b")
private val WORD_SET = Regex("\\bSET\\b")
private val WORD_DELETE = Regex("\\bDELETE\\b")

private fun labelsIn(raw: String): List<String> =
    raw.split(':')
        .map { it.trim().trim('`').trim() }
        .filter { it.isNotEmpty() }

private fun stripCommentsAndStrings(input: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < input.length) {
        if (input.startsWith("/*", i)) {
            val end = input.indexOf("*/", i + 2)
            i = if (end < 0) input.length else end + 2
            out.append(' ')
            continue
        }
        if (input.startsWith("//", i)) {
            val end = input.indexOf('\n', i)
            i = if (end < 0) input.length else end
            out.append(' ')
            continue
        }
        val quote = input[i]
        if (quote == '\'' || quote == '"') {
            i = skipQuoted(input, i, quote)
            out.append("''")
            continue
        }
        out.append(quote)
        i++
    }
    return out.toString()
}

private fun skipQuoted(input: String, start: Int, quote: Char): Int {
    var i = start + 1
    while (i < input.length) {
        val c = input[i]
        if (c == '\\' && i + 1 < input.length) {
            i += 2
            continue
        }
        if (c == quote) {
            if (i + 1 < input.length && input[i + 1] == quote) {
                i += 2
                continue
            }
            return i + 1
        }
        i++
    }
    return input.length
}

private fun removeBraceMaps(input: String): String {
    val out = StringBuilder()
    var depth = 0
    for (c in input) {
        if (c == '{') {
            depth++
            continue
        }
        if (c == '}' && depth > 0) {
            depth--
            continue
        }
        if (depth == 0) out.append(c)
    }
    return out.toString()
}
