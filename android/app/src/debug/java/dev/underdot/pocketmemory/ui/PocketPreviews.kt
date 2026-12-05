package dev.underdot.pocketmemory.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import dev.underdot.pocketmemory.ui.theme.PocketTheme

@Preview(name = "Graph", widthDp = 360, fontScale = 1.3f, showBackground = true)
@Composable
private fun GraphPreview() {
    PocketTheme {
        GraphScreen(demoUiState(), onSearch = {}, onLabel = {}, onOpen = {}, onQuery = {}, onConnect = {})
    }
}

@Preview(name = "Graph dark", widthDp = 360, fontScale = 1.3f, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun GraphDarkPreview() {
    PocketTheme {
        GraphScreen(demoUiState(), onSearch = {}, onLabel = {}, onOpen = {}, onQuery = {}, onConnect = {})
    }
}

@Preview(name = "Detail", widthDp = 360, fontScale = 1.3f, showBackground = true)
@Composable
private fun DetailPreview() {
    PocketTheme { DetailScreen(demoUiState(DemoIds.CHANNEL), onBack = {}, onOpen = {}) }
}

@Preview(name = "Approvals", widthDp = 360, fontScale = 1.3f, showBackground = true)
@Composable
private fun ApprovalsPreview() {
    PocketTheme { ApprovalsScreen(demoUiState(), onAllow = {}, onAlways = {}, onReject = {}) }
}

@Preview(name = "Rules", widthDp = 360, fontScale = 1.3f, showBackground = true)
@Composable
private fun RulesPreview() {
    PocketTheme { RulesScreen(demoUiState(), onRevoke = {}) }
}

@Preview(name = "Settings", widthDp = 360, fontScale = 1.3f, showBackground = true)
@Composable
private fun SettingsPreview() {
    PocketTheme {
        SettingsScreen(demoUiState(), onUrl = {}, onToken = {}, onConnect = {}, onDisconnect = {}, onUpload = {}, onToggleMcp = {})
    }
}
