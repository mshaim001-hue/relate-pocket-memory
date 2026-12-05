package dev.underdot.pocketmemory.data

/**
 * First-launch demo: the content operation the app is about.
 * Channels are the Telegram accounts. Platforms include TikTok and YouTube.
 * Called only when the store has no content nodes yet.
 */
object DemoGraph {
    data class NodeSpec(
        val key: String,
        val label: String,
        val name: String,
        val properties: Map<String, String> = emptyMap(),
    )

    data class RelSpec(val type: String, val from: String, val to: String)

    val nodes: List<NodeSpec> = listOf(
        NodeSpec("telegram", "Platform", "Telegram", mapOf("status" to "active")),
        NodeSpec("tiktok", "Platform", "TikTok", mapOf("status" to "active")),
        NodeSpec("youtube", "Platform", "YouTube", mapOf("status" to "active")),
        NodeSpec("en", "Channel", "@harnessfirst", mapOf("language" to "en", "subscribers" to "1")),
        NodeSpec("ru", "Channel", "@harnessfirst_ru", mapOf("language" to "ru", "subscribers" to "4")),
        NodeSpec("note", "Post", "Hackathon note", mapOf("views" to "2", "format" to "text")),
        NodeSpec("short", "Post", "GGUF short", mapOf("views" to "40", "format" to "short")),
        NodeSpec("hack", "Hackathon", "Relate", mapOf("status" to "open")),
    )

    val relationships: List<RelSpec> = listOf(
        RelSpec("ON_PLATFORM", "en", "telegram"),
        RelSpec("ON_PLATFORM", "ru", "telegram"),
        RelSpec("PUBLISHED_ON", "note", "en"),
        RelSpec("PUBLISHED_ON", "short", "youtube"),
        RelSpec("ABOUT", "note", "hack"),
        RelSpec("PLANNED_ON", "hack", "tiktok"),
        RelSpec("PLANNED_ON", "hack", "youtube"),
    )
}

fun seedDemoIfEmpty(store: GraphStore) {
    if (store.snapshot().nodes.any(Provenance::isContent)) return
    val ids = linkedMapOf<String, String>()
    for (spec in DemoGraph.nodes) {
        val saved = store.upsertNode(
            GraphNode(
                id = "",
                labels = listOf(spec.label),
                properties = mapOf("name" to spec.name) + spec.properties,
            ),
        )
        check(saved.id.isNotBlank()) { "demo node ${spec.name} was not stored" }
        ids[spec.key] = saved.id
    }
    for (rel in DemoGraph.relationships) {
        val saved = store.upsertRelationship(
            GraphRelationship(
                id = "",
                type = rel.type,
                fromId = ids.getValue(rel.from),
                toId = ids.getValue(rel.to),
            ),
        )
        check(saved.id.isNotBlank()) { "demo relationship ${rel.type} was not stored" }
    }
}
