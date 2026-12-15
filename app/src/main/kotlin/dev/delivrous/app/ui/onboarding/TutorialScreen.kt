package dev.delivrous.app.ui.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import dev.delivrous.app.R
import dev.delivrous.app.data.SelfUpdate
import dev.delivrous.app.ui.components.LinkButton
import dev.delivrous.app.ui.components.PrimaryButton
import dev.delivrous.app.ui.components.SecondaryButton
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.problemText
import dev.delivrous.app.ui.theme.Tokens
import kotlinx.coroutines.launch

/**
 * design/screens/Tutorial.dc.html: four steps, skippable from each, that end
 * with a real app followed. Only what is new about Delivrous; the rest is
 * taught where it happens, by tips.
 */
@Composable
fun TutorialScreen(followSelf: suspend () -> SelfUpdate.Result, onPasteLink: () -> Unit, onFinish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    var alertsOn by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    var self by remember { mutableStateOf<SelfUpdate.Result?>(null) }
    var following by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val askAlerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        alertsOn = granted
        step = 3
    }
    val c = Tokens.colors
    BackHandler(enabled = step > 0) { step-- }
    Column(Modifier.fillMaxSize().background(c.hero)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp)) {
                if (step > 0) {
                    IconButton(onClick = { step-- }) { Icon(LineIcons.Back, contentDescription = stringResource(R.string.back), tint = c.onHero) }
                }
            }
            val stepLabel = stringResource(R.string.tutorial_step, step + 1, 4)
            Row(
                Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = stepLabel },
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                for (i in 0..3) {
                    Box(Modifier.height(8.dp).width(if (i == step) 24.dp else 8.dp).background(if (i == step) c.spark else c.onHeroMuted, RoundedCornerShape(4.dp)))
                }
            }
            LinkButton(stringResource(R.string.tutorial_skip), onFinish, color = c.onHero)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(140.dp).background(c.onHero.copy(alpha = 0.08f), CircleShape).clearAndSetSemantics { },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    when (step) {
                        0 -> LineIcons.Sources
                        1 -> LineIcons.Shield
                        2 -> LineIcons.Updates
                        else -> LineIcons.Add
                    },
                    contentDescription = null,
                    tint = c.spark,
                    modifier = Modifier.size(64.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            val (title, body) = when (step) {
                0 -> R.string.tutorial_1_title to R.string.tutorial_1_body
                1 -> R.string.tutorial_2_title to R.string.tutorial_2_body
                2 -> R.string.tutorial_3_title to R.string.tutorial_3_body
                else -> R.string.tutorial_4_title to R.string.tutorial_4_body
            }
            Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = c.onHero)
            Text(stringResource(body), style = MaterialTheme.typography.bodyLarge, color = c.onHeroMuted)
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                if (step == 2 && alertsOn) Text(stringResource(R.string.tutorial_alerts_on), color = c.spark, style = MaterialTheme.typography.titleSmall)
                if (step == 3) {
                    when (val r = self) {
                        SelfUpdate.Result.Following -> Text(stringResource(R.string.tutorial_self_following), color = c.spark, style = MaterialTheme.typography.titleSmall)
                        SelfUpdate.Result.NotAReleaseBuild -> Text(stringResource(R.string.tutorial_self_not_release), color = c.onHero, style = MaterialTheme.typography.bodyMedium)
                        is SelfUpdate.Result.Failed -> Text(problemText(r.problem), color = c.onHero, style = MaterialTheme.typography.bodyMedium)
                        null -> if (following) Text(stringResource(R.string.add_source_checking), color = c.onHeroMuted)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (step) {
                0, 1 -> PrimaryButton(stringResource(if (step == 0) R.string.tutorial_start else R.string.tutorial_next), { step++ }, Modifier.fillMaxWidth())
                2 -> {
                    if (alertsOn) {
                        PrimaryButton(stringResource(R.string.tutorial_next), { step = 3 }, Modifier.fillMaxWidth())
                    } else {
                        PrimaryButton(
                            stringResource(R.string.tutorial_turn_on_alerts),
                            {
                                if (Build.VERSION.SDK_INT >= 33) askAlerts.launch(Manifest.permission.POST_NOTIFICATIONS) else step = 3
                            },
                            Modifier.fillMaxWidth(),
                        )
                        LinkButton(stringResource(R.string.tutorial_not_now), { step = 3 }, Modifier.fillMaxWidth(), color = c.onHero)
                    }
                }
                else -> {
                    if (self == SelfUpdate.Result.Following) {
                        PrimaryButton(stringResource(R.string.tutorial_continue), onFinish, Modifier.fillMaxWidth())
                    } else {
                        PrimaryButton(
                            stringResource(R.string.tutorial_follow_self),
                            {
                                following = true
                                scope.launch {
                                    self = followSelf()
                                    following = false
                                }
                            },
                            Modifier.fillMaxWidth(),
                            enabled = !following,
                        )
                    }
                    SecondaryButton(stringResource(R.string.tutorial_paste_link), onPasteLink, Modifier.fillMaxWidth(), color = c.onHero)
                }
            }
        }
    }
}
