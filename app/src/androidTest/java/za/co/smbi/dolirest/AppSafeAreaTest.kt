package za.co.smbi.dolirest

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppSafeAreaTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun safeDrawingInsetsAreAppliedOnce() {
        var topInset = 0
        var contentTop = -1f
        compose.runOnUiThread {
            compose.activity.setContent {
                topInset = WindowInsets.safeDrawing.getTop(LocalDensity.current)
                MaterialTheme {
                    AppSafeArea {
                        Box(
                            Modifier.fillMaxSize().safeDrawingPadding()
                                .onGloballyPositioned { contentTop = it.positionInWindow().y }
                        )
                    }
                }
            }
        }

        compose.runOnIdle {
            assertTrue("The status bar must have a visible inset", topInset > 0)
            assertEquals(topInset.toFloat(), contentTop, 1f)
        }
    }
}
