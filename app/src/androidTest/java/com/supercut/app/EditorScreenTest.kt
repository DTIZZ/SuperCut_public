package com.supercut.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.supercut.app.edl.EdlState
import com.supercut.app.media.DirectoryPlaylist
import com.supercut.app.media.DirectoryVideoEntry
import com.supercut.app.media.VideoMetadata
import com.supercut.app.ui.EditorScreen
import com.supercut.app.ui.EditorUiState
import com.supercut.app.ui.theme.SuperCutTheme
import org.junit.Rule
import org.junit.Test

class EditorScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun previousAndNextButtons_reflectDirectoryPlaylistBounds() {
        val entries = listOf(
            DirectoryVideoEntry("content://v/1", "first.mp4"),
            DirectoryVideoEntry("content://v/2", "second.mp4"),
            DirectoryVideoEntry("content://v/3", "third.mp4")
        )
        val state = EditorUiState(
            video = VideoMetadata(
                uriString = "content://v/2",
                displayName = "second.mp4",
                durationUs = 5_000_000L,
                width = 1920,
                height = 1080,
                rotationDegrees = 0,
                mimeType = "video/mp4",
                hasVideoTrack = true,
                hasAudioTrack = true,
                frameRate = 30f,
                isHdr = false
            ),
            edl = EdlState(5_000_000L),
            directoryPlaylist = DirectoryPlaylist(entries, currentIndex = 1)
        )

        composeRule.setContent {
            SuperCutTheme {
                EditorScreen(
                    uiState = state,
                    player = null,
                    onEvent = {},
                    onPickVideo = {},
                    onPickFolder = {},
                    onPickExportDestination = {}
                )
            }
        }

        composeRule.onNodeWithText("second.mp4").assertExists()
        composeRule.onNodeWithText("2 / 3").assertExists()
        composeRule.onNodeWithContentDescription("Previous video").assertIsEnabled()
        composeRule.onNodeWithContentDescription("Next video").assertIsEnabled()
    }

    @Test
    fun singleVideoPlaylist_disablesPreviousAndNextButtons() {
        val state = EditorUiState(
            directoryPlaylist = DirectoryPlaylist.single("content://v/1", "only.mp4")
        )

        composeRule.setContent {
            SuperCutTheme {
                EditorScreen(
                    uiState = state,
                    player = null,
                    onEvent = {},
                    onPickVideo = {},
                    onPickFolder = {},
                    onPickExportDestination = {}
                )
            }
        }

        composeRule.onNodeWithContentDescription("Previous video").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Next video").assertIsNotEnabled()
    }
}
