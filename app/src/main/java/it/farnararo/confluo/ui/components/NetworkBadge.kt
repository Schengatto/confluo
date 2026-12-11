package it.farnararo.confluo.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import it.farnararo.confluo.model.BridgeNetwork
import it.farnararo.confluo.ui.theme.ConfluoBackground
import it.farnararo.confluo.ui.theme.ConfluoTextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object AvatarBitmapCache {
    private const val MAX_CACHE_KB = 8 * 1024 // 8 MB max for decoded avatar bitmaps
    private const val MAX_ENTRY_KB = 1024 // Avoid letting a single huge bitmap evict the whole cache

    private fun sizeKb(bitmap: ImageBitmap): Int {
        val bytes = bitmap.width.toLong() * bitmap.height.toLong() * 4L
        return ((bytes + 1023L) / 1024L).toInt().coerceAtLeast(1)
    }

    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = sizeKb(value)
    }

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun put(key: String, bitmap: ImageBitmap) {
        if (sizeKb(bitmap) <= MAX_ENTRY_KB) {
            cache.put(key, bitmap)
        }
    }

    fun clear() {
        cache.evictAll()
    }
}

private fun decodeDownsampledBitmap(bytes: ByteArray, reqSizePx: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    val target = reqSizePx.coerceAtLeast(1)
    val maxDim = (target * 4).coerceAtLeast(512)
    while (
        (bounds.outWidth / (sampleSize * 2) >= target &&
            bounds.outHeight / (sampleSize * 2) >= target) ||
        maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > maxDim
    ) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
}

@Composable
fun UserAvatar(
    name: String,
    avatarUrl: String?,
    accentColor: Color,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier,
    onLoadAvatar: (suspend (String) -> ByteArray?)? = null,
) {
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val avatarBg = accentColor.copy(alpha = 0.22f)
    val cleanUrl = avatarUrl?.trim()?.takeIf { it.isNotEmpty() }
    val targetPx = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(64) }
    val cacheKey = cleanUrl?.let { "$it:$targetPx" }
    val cachedBitmap = remember(cacheKey) {
        cacheKey?.let { AvatarBitmapCache.get(it) }
    }
    val bitmap by produceState<ImageBitmap?>(initialValue = cachedBitmap, key1 = cleanUrl, key2 = targetPx) {
        if (cleanUrl == null || cacheKey == null) {
            value = null
            return@produceState
        }
        AvatarBitmapCache.get(cacheKey)?.let {
            value = it
            return@produceState
        }
        if (cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) {
            value = null
            return@produceState
        }
        val bytes = onLoadAvatar?.invoke(cleanUrl)
        if (bytes == null || bytes.isEmpty()) {
            value = null
            return@produceState
        }
        val decoded = withContext(Dispatchers.Default) {
            decodeDownsampledBitmap(bytes, targetPx)
        }
        if (decoded != null) {
            AvatarBitmapCache.put(cacheKey, decoded)
        }
        value = decoded
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(avatarBg)
            .border(1.dp, accentColor.copy(alpha = 0.45f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            color = ConfluoTextPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = (size.value * 0.4f).sp,
        )
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (cleanUrl != null && (cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://"))) {
            AsyncImage(
                model = cleanUrl,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun AvatarWithNetworkBadge(
    name: String,
    network: BridgeNetwork,
    avatarUrl: String? = null,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier,
    onLoadAvatar: (suspend (String) -> ByteArray?)? = null,
) {
    Box(modifier = modifier.size(size)) {
        UserAvatar(
            name = name,
            avatarUrl = avatarUrl,
            accentColor = network.badgeColor,
            size = size,
            onLoadAvatar = onLoadAvatar,
        )

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .clip(RoundedCornerShape(6.dp))
                .background(network.badgeColor)
                .border(1.5.dp, ConfluoBackground, RoundedCornerShape(6.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = network.shortLabel,
                color = Color.White,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 10.sp,
            )
        }
    }
}

@Composable
fun NetworkPill(
    network: BridgeNetwork,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(network.badgeColor.copy(alpha = 0.18f))
            .border(1.dp, network.badgeColor.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = network.displayName,
            color = network.badgeColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
