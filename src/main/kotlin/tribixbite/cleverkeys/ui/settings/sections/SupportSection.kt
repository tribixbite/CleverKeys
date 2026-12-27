package tribixbite.cleverkeys.ui.settings.sections

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.ui.settings.openExternalUrl
import tribixbite.cleverkeys.ui.settings.searchTarget

/**
 * Where the "Support CleverKeys" card sends people. Plain browser links ([openExternalUrl]): no
 * payment SDK, no WebView, and the app keeps its no-INTERNET-permission promise.
 *
 * GitHub Sponsors is left out until the maintainer's Sponsors profile exists (2026-12-05:
 * `hasSponsorsListing` is false, so the link would open an empty page; GH #199).
 */
internal object SupportLinks {
    /** One-time tip. */
    const val KO_FI = "https://ko-fi.com/tribixbite"

    /** Recurring donations (also the F-Droid metadata's `Liberapay:` account). */
    const val LIBERAPAY = "https://liberapay.com/tribixbite"
}

/**
 * The "Support CleverKeys" card, below Help & FAQ: always shown (not collapsible), a tip link and
 * a recurring-donation link, and a line saying every feature stays free either way.
 */
@Composable
internal fun SettingsActivity.SupportSection() {
    var expanded by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(searchTarget("support_cleverkeys")),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
            ) {
                Icon(
                    imageVector = Icons.Filled.FavoriteBorder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.settings_support_title),
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            androidx.compose.animation.AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.settings_support_body),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SupportLinkRow(
                        icon = SupportIcon.Drawable(R.drawable.ic_support_tip),
                        titleRes = R.string.settings_support_tip_title,
                        descRes = R.string.settings_support_tip_desc,
                        url = SupportLinks.KO_FI,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    SupportLinkRow(
                        icon = SupportIcon.Vector(Icons.Filled.Favorite),
                        titleRes = R.string.settings_support_recurring_title,
                        descRes = R.string.settings_support_recurring_desc,
                        url = SupportLinks.LIBERAPAY,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_support_footer),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

/** A row's leading icon: a core Material vector, or a bundled drawable (the coffee cup). */
private sealed interface SupportIcon {
    data class Vector(val image: ImageVector) : SupportIcon
    data class Drawable(@DrawableRes val res: Int) : SupportIcon
}

/** One tappable link row: icon, title, "Service · kind" line, chevron. Opens [url] in a browser. */
@Composable
private fun SettingsActivity.SupportLinkRow(
    icon: SupportIcon,
    @StringRes titleRes: Int,
    @StringRes descRes: Int,
    url: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { openExternalUrl(url) }
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        val tint = MaterialTheme.colorScheme.primary
        when (icon) {
            // Decorative: the row's title is its label (the row is merged into one button).
            is SupportIcon.Vector -> Icon(icon.image, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
            is SupportIcon.Drawable -> Icon(painterResource(icon.res), contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(titleRes),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 16.sp
            )
            Text(
                text = stringResource(descRes),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
