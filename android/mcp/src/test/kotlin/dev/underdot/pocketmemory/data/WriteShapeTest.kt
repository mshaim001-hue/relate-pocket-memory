package dev.underdot.pocketmemory.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteShapeTest {
    @Test
    fun literalsAndExactTextDoNotChangeTheShape() {
        val left = shape("CREATE (:Post {name:'a', views:1})")
        val right = shape("CREATE (:Post {name:'totally different', views:999})")
        assertEquals(left.canonical(), right.canonical())
        assertFalse(left.canonical().contains("totally"))
        assertFalse(left.canonical().contains("999"))
        assertEquals(listOf("CREATE"), left.operations)
        assertEquals(listOf("Post"), left.labels)
        assertTrue(left.canRemember)
    }

    @Test
    fun labelsRelationshipTypesAndOperationsAreTheShape() {
        val published = shape("CREATE (:Post {title:'Hi'})-[:PUBLISHED_ON]->(:Channel {name:'@harnessfirst'})")
        val about = shape("CREATE (:Post {title:'Other'})-[:ABOUT]->(:Channel {name:'@harnessfirst'})")
        val merged = shape("MERGE (n:Post {id:1}) SET n.views = 2")
        val mergedAgain = shape("MERGE (n:Post {id:50}) SET n.views = 9")
        assertEquals(listOf("Channel", "Post"), published.labels)
        assertEquals(listOf("PUBLISHED_ON"), published.relationshipTypes)
        assertFalse(published.canonical() == about.canonical())
        assertEquals(merged.canonical(), mergedAgain.canonical())
        assertEquals(listOf("MERGE", "SET"), merged.operations)
    }

    @Test
    fun aWordInsideAStringIsNotAnOperation() {
        val shape = shape("CREATE (:Post {note:'please DELETE this'})")
        assertEquals(listOf("CREATE"), shape.operations)
        assertFalse(shape.deletes)
        assertTrue(shape.canRemember)
    }

    @Test
    fun deleteAndDetachDeleteCannotBeRemembered() {
        val delete = shape("MATCH (n:Post) DELETE n")
        val detach = shape("MATCH (n:SmokeTest) DETACH DELETE n")
        assertTrue(delete.deletes)
        assertFalse(delete.canRemember)
        assertEquals(listOf("DELETE"), delete.operations)
        assertEquals(listOf("Post"), delete.labels)
        assertTrue(detach.deletes)
        assertFalse(detach.canRemember)
        assertEquals(listOf("DETACH_DELETE"), detach.operations)
        assertFalse(delete.canonical() == detach.canonical())
    }

    @Test
    fun classifyReadHasNoApprovalShape() {
        val statement = "MATCH (n) RETURN n"
        assertEquals(StatementKind.READ, classifyCypher(statement))
        assertNull(approvalShape(statement, classifyCypher(statement)))
    }

    @Test
    fun aRuleMatchesTheAgentAndTheShapeOnly() {
        val shape = shape("CREATE (:SmokeTest {n:1})")
        val same = shape("CREATE (s:SmokeTest {n:2, extra:'no'})")
        assertEquals(shape.canonical(), same.canonical())
        assertTrue(ruleApplies("cursor", same, "cursor", shape.canonical(), revoked = false))
        assertFalse(ruleApplies("other", same, "cursor", shape.canonical(), revoked = false))
        assertFalse(ruleApplies("cursor", same, "cursor", shape.canonical(), revoked = true))
        assertFalse(ruleApplies("cursor", shape("CREATE (:Other {n:1})"), "cursor", shape.canonical(), revoked = false))
        val deletion = shape("MATCH (n:SmokeTest) DELETE n")
        assertFalse(ruleApplies("cursor", deletion, "cursor", deletion.canonical(), revoked = false))
    }

    private fun shape(statement: String): WriteShape {
        val kind = classifyCypher(statement)
        return approvalShape(statement, kind) ?: error("expected a write: $statement")
    }
}
