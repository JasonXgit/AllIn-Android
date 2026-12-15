/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.signal.appsettings.home.AppSettingsAction
import org.signal.appsettings.home.AppSettingsScreen
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.core.ui.compose.CollectActions
import org.signal.core.ui.compose.Dividers
import org.signal.core.ui.compose.Rows
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.banner.BannerManager
import org.thoughtcrime.securesms.banner.banners.DeprecatedBuildBanner
import org.thoughtcrime.securesms.banner.banners.UnauthorizedBanner
import org.thoughtcrime.securesms.components.settings.app.subscription.BadgeImageMedium
import org.thoughtcrime.securesms.fantasy.FantasySettingsActivity
import org.thoughtcrime.securesms.googlevoice.GoogleVoiceSettingsActivity
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.rememberRecipientField
import org.thoughtcrime.securesms.util.CommunicationActions

/**
 * Hosts [AppSettingsScreen] and carries out its [AppSettingsAction]s. The view model navigates by sending events to
 * [parentEventEmitter], so this works from whichever host owns the app settings back stack.
 */
@Composable
fun AppSettingsEntry(
  parentEventEmitter: (AppSettingsNavigationEvent) -> Unit,
  selectedRoute: AppSettingsRoute? = null
) {
  val viewModel: AppSettingsViewModel = viewModel { AppSettingsViewModel(parentEventEmitter) }
  val state by viewModel.state.collectAsStateWithLifecycle()
  val self by remember { AppSettingsRepository.observeSelf() }.collectAsStateWithLifecycle(initialValue = null)
  val context = LocalContext.current

  val bannerManager = remember {
    BannerManager(
      banners = listOf(
        DeprecatedBuildBanner(),
        UnauthorizedBanner(context)
      )
    )
  }

  val donateUrl = stringResource(R.string.donate_url)
  CollectActions(viewModel.actions) { action ->
    when (action) {
      AppSettingsAction.OpenDonateUrl -> CommunicationActions.openBrowserLink(context, donateUrl)
    }
  }

  AppSettingsScreen(
    state = state,
    onEvent = viewModel::onEvent,
    selectedRoute = selectedRoute,
    avatar = { self?.let { SelfAvatar(it) } },
    banner = { bannerManager.Banner() },
    allinRows = { allinSettingsRows() }
  )
}

/** AllIn: the rows for AllIn's own features, shown above Help. */
private fun LazyListScope.allinSettingsRows() {
  allinRow("Google Voice", R.drawable.symbol_phone_plus_24) { GoogleVoiceSettingsActivity.createIntent(it) }
  allinRow("Phone texts (SMS & RCS)", org.signal.core.ui.R.drawable.symbol_chat_24) { org.thoughtcrime.securesms.googlemessages.GoogleMessagesSettingsActivity.createIntent(it) }
  allinRow("Family (Find My Device)", R.drawable.symbol_location_circle_24) { org.thoughtcrime.securesms.allin.family.FamilySettingsActivity.createIntent(it) }
  allinRow("Deals", R.drawable.symbol_tag_24) { org.thoughtcrime.securesms.allin.deals.DealsSettingsActivity.createIntent(it) }
  allinRow("Media", R.drawable.symbol_video_24) { org.thoughtcrime.securesms.allin.media.MediaSettingsActivity.createIntent(it) }
  allinRow("Fantasy Football", R.drawable.ic_avatar_football, Modifier.size(24.dp)) { FantasySettingsActivity.createIntent(it) }
  item { Dividers.Default() }
}

private fun LazyListScope.allinRow(text: String, @DrawableRes icon: Int, iconModifier: Modifier = Modifier, intent: (Context) -> Intent) {
  item {
    val context = LocalContext.current
    Rows.TextRow(
      text = text,
      icon = painterResource(icon),
      iconModifier = iconModifier,
      onClick = { context.startActivity(intent(context)) }
    )
  }
}

@Composable
private fun SelfAvatar(self: Recipient) {
  Box {
    AvatarImage(
      recipient = self,
      modifier = Modifier.fillMaxSize()
    )

    val featuredBadge by rememberRecipientField(self) { featuredBadge }
    featuredBadge?.let { badge ->
      BadgeImageMedium(
        badge = badge,
        modifier = Modifier
          .size(24.dp)
          .align(Alignment.BottomEnd)
      )
    }
  }
}
