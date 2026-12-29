package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogCoverLoader
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogState
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCoverImage
import com.rubleuskia.foreignlanguagelearner.ui.premium.PREMIUM

/** The proportions all covers of the catalog have, so a cover is shown whole. */
private const val COVER_RATIO = 360f / 509f

/** Over any picture. */
private val premiumBadge = Color.Black.copy(alpha = 0.7f)

/** The cover of a book with its mark "Free" or "Premium" for a person to whom the difference matters. */
@Composable
internal fun CatalogCover(book: CatalogBook, catalog: CatalogState, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().aspectRatio(COVER_RATIO).clip(RoundedCornerShape(8.dp))) {
        CoverPicture(book, Modifier.matchParentSize())
        // The title stands at the top of every cover.
        if (catalog.marksAccess) {
            AccessBadge(free = !catalog.needsPremium(book), Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
    }
}

/**
 * The Wolne Lektury image; until it arrives, or without a connection, the bundled cover of a free book or a
 * placeholder. It asks again each time it comes on screen, so a request that scrolling cancelled is repeated.
 */
@Composable
private fun CoverPicture(book: CatalogBook, modifier: Modifier) {
    val loader = CatalogCoverLoader.of(LocalContext.current)
    val url = book.coverURL?.takeIf(CatalogCoverLoader::isCover)
    val bitmap by produceState(initialValue = url?.let(loader::cached), url) {
        if (value == null && url != null) value = loader.bitmap(url)
    }
    val decoded = bitmap
    val bundled = book.prepared?.metadata?.coverName
    when {
        decoded != null -> Image(
            decoded.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
        url == null || bundled != null -> BookCoverImage(modifier, bundledName = bundled ?: "cover-books")
        else -> Box(
            modifier.clearAndSetSemantics { }.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.MenuBook,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AccessBadge(free: Boolean, modifier: Modifier) {
    val content = if (free) MaterialTheme.colorScheme.onPrimary else Color.White
    Row(
        modifier.background(if (free) MaterialTheme.colorScheme.primary else premiumBadge, CircleShape)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag(if (free) "catalog.badge.free" else "catalog.badge.premium"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (free) Icons.Filled.CardGiftcard else Icons.Filled.Lock,
            contentDescription = null,
            tint = content,
            modifier = Modifier.padding(end = 4.dp).size(12.dp),
        )
        Text(
            if (free) stringResource(R.string.free) else PREMIUM,
            color = content,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}
