package masoon.publicui.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import masoon.publicui.designsystem.L
import masoon.publicui.designsystem.MasoonDsLocale
import masoon.publicui.designsystem.MasoonSpacing
import masoon.publicui.designsystem.MasoonTheme
import masoon.publicui.designsystem.MasoonTypeStyle
import masoon.publicui.designsystem.ProvideMasoonLocale
import masoon.publicui.designsystem.toTextStyle
import masoon.publicui.planner.PlannerWeeklyCallbacks
import masoon.publicui.planner.WeeklyBoardScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { WeeklyBoardDemo() }
    }
}

@Composable
private fun WeeklyBoardDemo() {
    var showArabic by rememberSaveable { mutableStateOf(true) }
    var weekOffset by rememberSaveable { mutableIntStateOf(0) }
    val locale = if (showArabic) MasoonDsLocale.ARABIC else MasoonDsLocale.ENGLISH
    ProvideMasoonLocale(locale) {
        MasoonTheme {
            Scaffold(
                topBar = {
                    Row(
                        modifier = Modifier
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                            )
                            .padding(horizontal = MasoonSpacing.lg),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            L("خطة تجريبية. لا يُحفظ التقدّم.", "Sample plan. Progress is not saved."),
                            style = MasoonTypeStyle.Subheadline.toTextStyle(),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { showArabic = !showArabic }) {
                            Text(L("English", "العربية"))
                        }
                    }
                },
            ) { padding ->
                WeeklyBoardScreen(
                    state = sampleWeek(weekOffset, showArabic),
                    callbacks = PlannerWeeklyCallbacks(
                        onWeekShift = { weekOffset += it },
                        onJumpToCurrentWeek = { weekOffset = 0 },
                    ),
                    modifier = Modifier.padding(padding),
                )
            }
        }
    }
}
