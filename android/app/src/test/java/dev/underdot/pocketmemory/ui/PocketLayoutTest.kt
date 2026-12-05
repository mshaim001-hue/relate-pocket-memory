package dev.underdot.pocketmemory.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.underdot.pocketmemory.ui.theme.PocketTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w360dp-h800dp", fontScale = 1.3f)
class PocketLayoutTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bottomBarLabelsStayOnOneLine() {
        rule.setContent {
            PocketTheme {
                Column(Modifier.padding(top = 24.dp)) {
                    PocketBottomBar(selected = null, pending = 2, onSelect = {})
                }
            }
        }
        oneLine("Graph")
        oneLine("Approvals")
        oneLine("Rules")
        oneLine("Settings")
        rule.onNodeWithContentDescription("Approvals, 2 pending", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Edit").assertDoesNotExist()
        rule.onNodeWithText("Search").assertDoesNotExist()
        shoot("nav")
    }

    @Test
    fun graphHidesPathAndIdsAndKeepsChipsInFrame() {
        rule.setContent {
            PocketTheme {
                GraphScreen(demoUiState(), onSearch = {}, onLabel = {}, onOpen = {}, onQuery = {}, onConnect = {})
            }
        }
        rule.onNodeWithText("Telegram").assertIsDisplayed()
        oneLine("Offline")
        oneLine("Connect")
        oneLine("pocket.rl", substring = true)
        rule.onNodeWithText("/data/user", substring = true).assertDoesNotExist()
        rule.onNodeWithText("rl-id", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Not connected", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("filters").assertWidthIsEqualTo(360.dp)
        rule.onNodeWithTag("chip-all").assertLeftPositionInRootIsEqualTo(16.dp)
        shoot("graph")
        rule.onNodeWithContentDescription("More").performClick()
        oneLine("Query")
    }

    @Test
    fun detailShowsTheLinkAndTheIdOnlyHere() {
        val state = demoUiState(selectedId = DemoIds.CHANNEL)
        rule.setContent {
            PocketTheme { DetailScreen(state, onBack = {}, onOpen = {}) }
        }
        rule.onNodeWithText("@harnessfirst — ON_PLATFORM → Telegram").assertIsDisplayed()
        oneLine(DemoIds.CHANNEL)
        rule.onNodeWithText("/data/user", substring = true).assertDoesNotExist()
        shoot("detail")
    }

    @Test
    fun approvalButtonsStayOnOneLine() {
        rule.setContent {
            PocketTheme { ApprovalsScreen(demoUiState(), onAllow = {}, onAlways = {}, onReject = {}) }
        }
        rule.onNodeWithText("editor").assertIsDisplayed()
        rule.onNodeWithText("Publish the note").assertIsDisplayed()
        rule.onNodeWithText("CREATE (:Post {name: 'Note'})", substring = true).assertIsDisplayed()
        oneLine("Allow")
        oneLine("Always allow")
        oneLine("for similar writes")
        oneLine("Reject")
        rule.onNodeWithText("Always allow similar").assertDoesNotExist()
        rule.onNodeWithText("ops:", substring = true).assertDoesNotExist()
        shoot("approvals")
    }

    @Test
    fun rulesUsePlainLanguage() {
        rule.setContent {
            PocketTheme { RulesScreen(demoUiState(), onRevoke = {}) }
        }
        rule.onNodeWithText("editor").assertIsDisplayed()
        oneLine("create, set · Post · PUBLISHED_ON")
        oneLine("Used 2 times")
        oneLine("Revoke")
        rule.onNodeWithText("ops:", substring = true).assertDoesNotExist()
        rule.onNodeWithText("2026", substring = true).assertDoesNotExist()
        shoot("rules")
    }

    @Test
    fun settingsKeepsExtrasInTheMenu() {
        rule.setContent {
            PocketTheme {
                SettingsScreen(
                    demoUiState(),
                    onUrl = {},
                    onToken = {},
                    onConnect = {},
                    onDisconnect = {},
                    onUpload = {},
                    onToggleMcp = {},
                )
            }
        }
        oneLine("Offline")
        oneLine("Connect")
        rule.onNodeWithText("/data/user", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Xiaomi", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Upload").assertDoesNotExist()
        shoot("settings")
        rule.onNodeWithContentDescription("More").performClick()
        oneLine("Upload")
        oneLine("Agent")
    }
}

private fun PocketLayoutTest.oneLine(text: String, substring: Boolean = false) {
    val node = rule.onNodeWithText(text, substring = substring, useUnmergedTree = true)
    node.assertIsDisplayed()
    val bounds = node.getUnclippedBoundsInRoot()
    val height = bounds.bottom - bounds.top
    assertTrue("'$text' wrapped, height=$height", height < 48.dp)
}

private fun PocketLayoutTest.shoot(name: String) {
    val saved = runCatching {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val width = view.width.coerceAtLeast(1)
        val height = view.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        val dir = File("/opt/cursor/artifacts/screens")
        dir.mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    if (saved.isFailure) {
        println("screenshot $name failed: ${saved.exceptionOrNull()}")
    }
}
