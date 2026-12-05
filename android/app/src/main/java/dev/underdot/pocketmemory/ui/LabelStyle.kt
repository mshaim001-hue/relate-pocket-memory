package dev.underdot.pocketmemory.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

internal val LabelOrder = listOf(
    "Platform",
    "Channel",
    "Hackathon",
    "Post",
    "Agent",
    "Rule",
    "Change",
)

internal data class LabelLook(val icon: ImageVector, val accent: Color)

internal fun labelLook(label: String?): LabelLook = when (label) {
    "Platform" -> LabelLook(Icons.Filled.Place, Color(0xFF1F6F8A))
    "Channel" -> LabelLook(Icons.AutoMirrored.Filled.Send, Color(0xFF6E4EA8))
    "Hackathon" -> LabelLook(Icons.Filled.Star, Color(0xFFC46A45))
    "Post" -> LabelLook(Icons.Filled.Create, Color(0xFF0F6E56))
    "Agent" -> LabelLook(Icons.Filled.Person, Color(0xFF3E7A5A))
    "Rule" -> LabelLook(Icons.Filled.Info, Color(0xFFA67C00))
    "Change" -> LabelLook(Icons.Filled.CheckCircle, Color(0xFFC45C4A))
    else -> LabelLook(Icons.AutoMirrored.Filled.List, Color(0xFF6B6560))
}

internal fun List<String>.inLabelOrder(): List<String> {
    val rank = LabelOrder.withIndex().associate { it.value to it.index }
    return distinct().sortedWith(compareBy({ rank[it] ?: 100 }, { it }))
}
