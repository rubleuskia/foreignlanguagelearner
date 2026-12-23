package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures

/**
 * A first-run tip (`OnboardingTip` on iOS): a lightbulb button with the tip's title that unfolds a card with the
 * explanation, "Got it" and "Skip tutorial" right under it. The card opens by itself when the tip first appears and
 * whenever "Reset tips" bumps the generation; the button folds it back, and the button stays until "Got it". The
 * card is part of the screen rather than a popup window, so it shares the host's scrolling and TalkBack order.
 * Nothing shows while [allowed] is false (the host's own conditions: a selection is open, the tour runs, …),
 * while the profile's tips are off or skipped, or in UI tests that did not ask for onboarding.
 */
@Composable
fun OnboardingTip(
    step: OnboardingStep,
    modifier: Modifier = Modifier,
    allowed: Boolean = true,
    controller: OnboardingController = hiltViewModel<OnboardingViewModel>(),
) {
    val settings by controller.state.collectAsStateWithLifecycle()
    val current = settings ?: return
    val visible = allowed && current.allowsTips && !current.isCompleted(step.key) && UiTestFixtures.allowsOnboarding
    if (!visible) return
    var presented by remember(step, current.generation) { mutableStateOf(true) }
    Column(modifier) {
        TextButton(onClick = { presented = !presented }, modifier = Modifier.testTag("onboarding.${step.rawValue}")) {
            Icon(Icons.Outlined.Lightbulb, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(step.title), style = MaterialTheme.typography.labelLarge)
        }
        AnimatedVisibility(presented) {
            TipCard(
                step = step,
                onGotIt = {
                    presented = false
                    controller.markCompleted(step.key)
                },
                onSkip = {
                    presented = false
                    controller.skip()
                },
            )
        }
    }
}

/** The card body; it scrolls when the font scale makes it taller than the screen, as the accessibility sizes on iOS. */
@Composable
private fun TipCard(step: OnboardingStep, onGotIt: () -> Unit, onSkip: () -> Unit) {
    Surface(
        modifier = Modifier
            .widthIn(max = TIP_MAX_WIDTH)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("onboarding.tip"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            Modifier
                .heightIn(max = TIP_MAX_HEIGHT)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        ) {
            Text(stringResource(step.title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(step.message),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
            Button(
                onClick = onGotIt,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("onboarding.got-it"),
            ) {
                Text(stringResource(R.string.got_it))
            }
            TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().testTag("onboarding.skip")) {
                Text(stringResource(R.string.skip_tutorial), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private val TIP_MAX_WIDTH = 380.dp
private val TIP_MAX_HEIGHT = 500.dp
