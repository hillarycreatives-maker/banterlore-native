package com.banterlore.app.chat

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.widget.ImageView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import java.io.File
import kotlin.math.abs

// region Shared Chat Visual Primitives

@Composable
fun ChatUserAvatar(
    displayName: String,
    avatarUrl: String?,
    size: Dp = 48.dp,
    showOnlineDot: Boolean = false,
    isOnline: Boolean = false,
    isLive: Boolean = false,
    ringColor: Color? = null,
    modifier: Modifier = Modifier
) {
    val initials = remember(displayName) {
        val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.isNotEmpty() -> parts[0].take(2).uppercase()
            else -> "BL"
        }
    }
    val (bgColor, fgColor) = remember(displayName) {
        when (abs(displayName.hashCode()) % 3) {
            0 -> ChatPalette.AvatarMint to ChatPalette.AvatarMintText
            1 -> ChatPalette.AvatarSky to ChatPalette.AvatarSkyText
            else -> ChatPalette.AvatarRose to ChatPalette.AvatarRoseText
        }
    }
    Box(modifier = modifier.size(size)) {
        val innerModifier = Modifier
            .fillMaxSize()
            .then(
                if (ringColor != null) {
                    Modifier
                        .border(2.5.dp, ringColor, CircleShape)
                        .padding(3.dp)
                } else Modifier
            )
            .clip(CircleShape)
            .background(bgColor)

        Box(modifier = innerModifier, contentAlignment = Alignment.Center) {
            if (!avatarUrl.isNullOrBlank()) {
                AsyncImage(
                    model = avatarUrl,
                    contentDescription = "$displayName avatar",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = initials,
                    fontSize = (size.value * 0.34f).sp,
                    fontWeight = FontWeight.Medium,
                    color = fgColor,
                    maxLines = 1
                )
            }
        }
        if (isLive) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = 2.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(ChatPalette.Crimson)
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text("LIVE", fontSize = 8.sp, fontWeight = FontWeight.Medium, color = Color.White)
            }
        } else if (showOnlineDot && isOnline) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size((size.value * 0.27f).dp.coerceIn(10.dp, 14.dp))
                    .clip(CircleShape)
                    .background(Color.White)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(ChatPalette.EmeraldBright)
            )
        }
    }
}

@Composable
fun VerifiedBlueBadge(size: Dp = 15.dp) {
    Icon(
        imageVector = Icons.Filled.Verified,
        contentDescription = "Verified account",
        tint = ChatPalette.VerifiedBlue,
        modifier = Modifier.size(size)
    )
}

@Composable
fun EmeraldReadTick(isRead: Boolean, modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Filled.DoneAll,
        contentDescription = if (isRead) "Read" else "Sent",
        tint = if (isRead) ChatPalette.EmeraldBright else ChatPalette.TextMuted,
        modifier = modifier.size(16.dp)
    )
}

/**
 * Hardware-accelerated animated WebP/GIF renderer using ImageDecoder on API 28+
 * with Coil fallback on older Android versions. Loads bundled assets instantaneously.
 */
@Composable
fun AnimatedAssetImage(
    item: CuratedMediaItem,
    modifier: Modifier = Modifier,
    contentScale: ImageView.ScaleType = ImageView.ScaleType.CENTER_CROP
) {
    val context = LocalContext.current
    val assetPath = remember(item) {
        if (item.isGif) "web/media/live-gifs/${item.code}.webp"
        else "web/media/live-emojis/${item.code}.webp"
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        AndroidView(
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = contentScale
                    adjustViewBounds = false
                }
            },
            update = { view ->
                if (view.tag != assetPath) {
                    view.tag = assetPath
                    try {
                        val src = ImageDecoder.createSource(context.assets, assetPath)
                        val drawable = ImageDecoder.decodeDrawable(src)
                        view.setImageDrawable(drawable)
                        if (drawable is AnimatedImageDrawable) {
                            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            drawable.start()
                        }
                    } catch (_: Exception) {
                        view.setImageDrawable(null)
                    }
                }
            },
            modifier = modifier
        )
    } else {
        AsyncImage(
            model = item.assetUrl,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    }
}

@Composable
fun AnimatedMediaUrlImage(
    url: String,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val localAssetPath = remember(url) {
        when {
            url.startsWith("file:///android_asset/") -> url.removePrefix("file:///android_asset/")
            url.startsWith("/media/") -> "web$url"
            url.startsWith("https://banterlore.app/media/") -> "web" + url.removePrefix("https://banterlore.app")
            else -> null
        }
    }
    if (localAssetPath != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        AndroidView(
            factory = { ctx -> ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
            update = { view ->
                if (view.tag != localAssetPath) {
                    view.tag = localAssetPath
                    try {
                        val src = ImageDecoder.createSource(context.assets, localAssetPath)
                        val drawable = ImageDecoder.decodeDrawable(src)
                        view.setImageDrawable(drawable)
                        if (drawable is AnimatedImageDrawable) {
                            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            drawable.start()
                        }
                    } catch (_: Exception) {}
                }
            },
            modifier = modifier
        )
    } else {
        AsyncImage(
            model = url,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    }
}

// endregion

// region Curated GIFs, Animated Stickers & Standard Emoji Catalog

object ChatMediaCatalog {
    val quickReactions = listOf("❤️", "😂", "👍", "😮", "😢", "🔥")

    val standardEmojis = listOf(
        "😀", "😁", "😂", "🤣", "😊", "😍", "🥰", "😘", "😎", "🥳", "🤩", "🤯",
        "😭", "😡", "😱", "🤔", "🤭", "🙄", "😏", "🥺", "😴", "🤑", "🥹", "🫠",
        "🫡", "🫣", "🤪", "😜", "🤫", "😬", "😌", "😔", "😳", "😢", "😫", "🤗",
        "👍", "👎", "👏", "🙌", "🤝", "🙏", "✌️", "🤞", "🫶", "💪", "🔥", "✨",
        "💯", "🎉", "🎊", "🏆", "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "💔",
        "🎵", "🎶", "🎤", "🎧", "📸", "🎬", "☕", "🍕", "🚀", "🌍", "⭐", "💎"
    )

    val animatedStickers: List<CuratedMediaItem> = listOf(
        CuratedMediaItem("emo-1f600", "1f600", "Grinning", "😀", "happy smile laugh"),
        CuratedMediaItem("emo-1f601", "1f601", "Beaming", "😁", "happy grin"),
        CuratedMediaItem("emo-1f602", "1f602", "Tears of Joy", "😂", "lol haha funny"),
        CuratedMediaItem("emo-1f923", "1f923", "ROFL", "🤣", "lmao funny laugh"),
        CuratedMediaItem("emo-1f604", "1f604", "Happy Smile", "😄", "joy cheerful"),
        CuratedMediaItem("emo-1f605", "1f605", "Sweat Smile", "😅", "phew nervous"),
        CuratedMediaItem("emo-1f607", "1f607", "Halo Angel", "😇", "blessed innocent"),
        CuratedMediaItem("emo-1f609", "1f609", "Wink", "😉", "flirt playful"),
        CuratedMediaItem("emo-1f60a", "1f60a", "Blush Smile", "😊", "cute warm"),
        CuratedMediaItem("emo-1f60d", "1f60d", "Heart Eyes", "😍", "love crush"),
        CuratedMediaItem("emo-1f970", "1f970", "In Love", "🥰", "hearts affection"),
        CuratedMediaItem("emo-1f618", "1f618", "Blow Kiss", "😘", "kiss love"),
        CuratedMediaItem("emo-1f60e", "1f60e", "Cool Shades", "😎", "cool swag"),
        CuratedMediaItem("emo-1f973", "1f973", "Party", "🥳", "celebrate congrats"),
        CuratedMediaItem("emo-1f929", "1f929", "Star Struck", "🤩", "wow amazed"),
        CuratedMediaItem("emo-1f92f", "1f92f", "Mind Blown", "🤯", "shocked wow"),
        CuratedMediaItem("emo-1f62d", "1f62d", "Loud Cry", "😭", "sad sob"),
        CuratedMediaItem("emo-1f621", "1f621", "Angry", "😡", "mad furious"),
        CuratedMediaItem("emo-1f631", "1f631", "Scream", "😱", "omg shocked"),
        CuratedMediaItem("emo-1f914", "1f914", "Thinking", "🤔", "hmm wonder"),
        CuratedMediaItem("emo-1f92d", "1f92d", "Giggle", "🤭", "oops shy"),
        CuratedMediaItem("emo-1f644", "1f644", "Eye Roll", "🙄", "whatever"),
        CuratedMediaItem("emo-1f60f", "1f60f", "Smirk", "😏", "sly smooth"),
        CuratedMediaItem("emo-1f97a", "1f97a", "Pleading", "🥺", "please cute"),
        CuratedMediaItem("emo-1f634", "1f634", "Sleeping", "😴", "zzz tired"),
        CuratedMediaItem("emo-1f911", "1f911", "Money Face", "🤑", "cash rich"),
        CuratedMediaItem("emo-1f979", "1f979", "Holding Tears", "🥹", "proud touched"),
        CuratedMediaItem("emo-1fae0", "1fae0", "Melting", "🫠", "melt shy"),
        CuratedMediaItem("emo-1fae1", "1fae1", "Salute", "🫡", "respect yes"),
        CuratedMediaItem("emo-1f92a", "1f92a", "Zany", "🤪", "silly goofy"),
        CuratedMediaItem("emo-1f61c", "1f61c", "Wink Tongue", "😜", "playful tease"),
        CuratedMediaItem("emo-1f92b", "1f92b", "Shushing", "🤫", "secret quiet"),
        CuratedMediaItem("emo-1f62c", "1f62c", "Grimace", "😬", "awkward yikes"),
        CuratedMediaItem("emo-1f60c", "1f60c", "Relieved", "😌", "calm peace"),
        CuratedMediaItem("emo-1f633", "1f633", "Flushed", "😳", "blush embarrassed"),
        CuratedMediaItem("emo-1f622", "1f622", "Cry Tear", "😢", "sad tear")
    )

    val liveGifs: List<CuratedMediaItem> = listOf(
        CuratedMediaItem("gif-l0MYt5jPR6QX5pnqM", "l0MYt5jPR6QX5pnqM", "Applause Clap", "", "clap bravo hype", isGif = true),
        CuratedMediaItem("gif-111ebonMs90YLu", "111ebonMs90YLu", "Thumbs Up", "", "yes agree approve", isGif = true),
        CuratedMediaItem("gif-26u4cqiYI30juCOGY", "26u4cqiYI30juCOGY", "Mind Blown", "", "wow shocked boom", isGif = true),
        CuratedMediaItem("gif-l3q2K5jinAlChoCLS", "l3q2K5jinAlChoCLS", "Blinking Guy", "", "what confused", isGif = true),
        CuratedMediaItem("gif-3o7abB06u9bNzA8lu8", "3o7abB06u9bNzA8lu8", "Happy Dance", "", "celebrate party", isGif = true),
        CuratedMediaItem("gif-Is1O1TWV0LEJi", "Is1O1TWV0LEJi", "OMG Excited", "", "scream hyped", isGif = true),
        CuratedMediaItem("gif-artj92V8o75VPL7AeQ", "artj92V8o75VPL7AeQ", "Celebration", "", "win cheer party", isGif = true),
        CuratedMediaItem("gif-3o6Zt6KHxJTbXCnSvu", "3o6Zt6KHxJTbXCnSvu", "Thank You", "", "thanks appreciate", isGif = true),
        CuratedMediaItem("gif-l0HlvtIPzPdt2usKs", "l0HlvtIPzPdt2usKs", "Side Eye", "", "sus awkward", isGif = true),
        CuratedMediaItem("gif-5GoVLqeAOo6PK", "5GoVLqeAOo6PK", "So Excited", "", "excited hype", isGif = true),
        CuratedMediaItem("gif-13CoXDiaCcCoyk", "13CoXDiaCcCoyk", "Vibe Cat", "", "cat dance music", isGif = true),
        CuratedMediaItem("gif-3oEjI6SIIHBdRxXI40", "3oEjI6SIIHBdRxXI40", "Laughing Hard", "", "lol haha comedy", isGif = true),
        CuratedMediaItem("gif-26ufdipQqU2lhNA4g", "26ufdipQqU2lhNA4g", "Sparkle Magic", "", "magic shine", isGif = true),
        CuratedMediaItem("gif-kyLYXonQYYfwYDIeZl", "kyLYXonQYYfwYDIeZl", "Happy Jump", "", "yay happy", isGif = true),
        CuratedMediaItem("gif-3o7TKSjRrfIPjeiVyM", "3o7TKSjRrfIPjeiVyM", "Popcorn", "", "drama tea watch", isGif = true),
        CuratedMediaItem("gif-xT5LMHxhOfscxPfIfm", "xT5LMHxhOfscxPfIfm", "Facepalm", "", "smh fail", isGif = true),
        CuratedMediaItem("gif-3o7btPCcdNniyf0ArS", "3o7btPCcdNniyf0ArS", "Calculating", "", "math thinking", isGif = true),
        CuratedMediaItem("gif-l4pTfx2qLszoacZRS", "l4pTfx2qLszoacZRS", "Sending Love", "", "heart hug love", isGif = true),
        CuratedMediaItem("gif-3oz8xIsloV7zOmt81G", "3oz8xIsloV7zOmt81G", "Yes Boss", "", "nod agree", isGif = true),
        CuratedMediaItem("gif-26gsspf385M2m", "26gsspf385M2m", "LOL", "", "funny haha", isGif = true),
        CuratedMediaItem("gif-l0Exk8EUzSLsrErEQ", "l0Exk8EUzSLsrErEQ", "No Way", "", "no shocked", isGif = true),
        CuratedMediaItem("gif-26tOZ42Mg6pbTUPHW", "26tOZ42Mg6pbTUPHW", "Fireworks", "", "boom party", isGif = true),
        CuratedMediaItem("gif-3oEdv6sy3ulljPMGdy", "3oEdv6sy3ulljPMGdy", "Fist Bump", "", "bro agree", isGif = true),
        CuratedMediaItem("gif-3oriO0OEd9QIDdllqo", "3oriO0OEd9QIDdllqo", "Cute Cat", "", "aww adorable", isGif = true),
        CuratedMediaItem("gif-VbnUQpnihPSIgIXuZv", "VbnUQpnihPSIgIXuZv", "Typing Cat", "", "work fast", isGif = true),
        CuratedMediaItem("gif-C9x8gX02SnMIoAClXa", "C9x8gX02SnMIoAClXa", "Shocked Look", "", "surprise omg", isGif = true),
        CuratedMediaItem("gif-VIPdgcooFJHtC", "VIPdgcooFJHtC", "Good Vibes", "", "chill dance", isGif = true),
        CuratedMediaItem("gif-l3vRlT2k2L35Cnn5C", "l3vRlT2k2L35Cnn5C", "Grooving", "", "dance beat", isGif = true),
        CuratedMediaItem("gif-3ohzdIuqJoo8QdKlnW", "3ohzdIuqJoo8QdKlnW", "Wait What", "", "confused", isGif = true),
        CuratedMediaItem("gif-xUPGcguWZHRC2HyBRS", "xUPGcguWZHRC2HyBRS", "Nailed It", "", "win swag", isGif = true),
        CuratedMediaItem("gif-g9582DNuQppxC", "g9582DNuQppxC", "Cheers", "", "toast congrats", isGif = true),
        CuratedMediaItem("gif-l0MYC0LajbaPoEADu", "l0MYC0LajbaPoEADu", "You Got It", "", "wink cool", isGif = true),
        CuratedMediaItem("gif-3o7abKhOpu0NwenH3O", "3o7abKhOpu0NwenH3O", "High Five", "", "team win", isGif = true),
        CuratedMediaItem("gif-QMkPpxPDYY0fu", "QMkPpxPDYY0fu", "Cheers Respect", "", "toast leo", isGif = true),
        CuratedMediaItem("gif-tIeCLkB8geYtW", "tIeCLkB8geYtW", "Nice Thumbs Up", "", "ok nice", isGif = true),
        CuratedMediaItem("gif-MNmyTin5qt5LSXirxd", "MNmyTin5qt5LSXirxd", "Yes Pump", "", "lets go win", isGif = true),
        CuratedMediaItem("gif-9wLKh6ms5t9qE", "9wLKh6ms5t9qE", "Shrug", "", "idk whatever", isGif = true),
        CuratedMediaItem("gif-l378bu6ZYmzS6nBrW", "l378bu6ZYmzS6nBrW", "Dramatic Laugh", "", "funny lol", isGif = true)
    )
}

// endregion

// region Emoji / GIF / Sticker Drawer

@Composable
fun EmojiGifStickerDrawer(
    localStore: ChatLocalStore,
    onInsertEmoji: (String) -> Unit,
    onSelectGif: (CuratedMediaItem) -> Unit,
    onSelectSticker: (CuratedMediaItem) -> Unit,
    onClose: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Emojis, 1 = GIFs, 2 = Stickers
    var query by remember { mutableStateOf("") }
    var favIds by remember { mutableStateOf(localStore.getFavoriteMediaIds()) }
    var showFavsOnly by remember { mutableStateOf(false) }

    val filteredGifs = remember(query, showFavsOnly, favIds) {
        ChatMediaCatalog.liveGifs.filter { g ->
            (!showFavsOnly || g.id in favIds) &&
                (query.isBlank() || g.name.contains(query, true) || g.tags.contains(query, true))
        }
    }
    val filteredStickers = remember(query, showFavsOnly, favIds) {
        ChatMediaCatalog.animatedStickers.filter { s ->
            (!showFavsOnly || s.id in favIds) &&
                (query.isBlank() || s.name.contains(query, true) || s.tags.contains(query, true))
        }
    }

    Surface(
        color = Color.White,
        shadowElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(290.dp)
            .border(width = 0.6.dp, color = ChatPalette.Divider)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top tab bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf("Emojis", "GIFs", "Stickers").forEachIndexed { idx, label ->
                    val active = selectedTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { selectedTab = idx }
                            .testTag("picker_tab_${label.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Medium else FontWeight.Medium,
                                color = if (active) ChatPalette.Emerald else ChatPalette.TextSecondary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .width(42.dp)
                                    .height(2.5.dp)
                                    .background(if (active) ChatPalette.Emerald else Color.Transparent, CircleShape)
                            )
                        }
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.testTag("picker_close_button")) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Close picker", tint = ChatPalette.TextSecondary)
                }
            }

            if (selectedTab != 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(ChatPalette.SurfaceVariant)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = null, tint = ChatPalette.TextMuted, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = ChatPalette.TextPrimary, fontSize = 13.sp),
                            cursorBrush = SolidColor(ChatPalette.Emerald),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (query.isEmpty()) Text(if (selectedTab == 1) "Search GIFs..." else "Search stickers...", fontSize = 13.sp, color = ChatPalette.TextMuted)
                                inner()
                            }
                        )
                    }
                    Surface(
                        color = if (showFavsOnly) ChatPalette.EmeraldSoft else ChatPalette.SurfaceVariant,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(0.6.dp, if (showFavsOnly) ChatPalette.Emerald else ChatPalette.Divider),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { showFavsOnly = !showFavsOnly }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (showFavsOnly) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                contentDescription = "Favorites",
                                tint = if (showFavsOnly) ChatPalette.Emerald else ChatPalette.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            when (selectedTab) {
                0 -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(8),
                        contentPadding = PaddingValues(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(ChatMediaCatalog.standardEmojis) { em ->
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onInsertEmoji(em) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(em, fontSize = 24.sp)
                            }
                        }
                    }
                }
                1 -> {
                    if (filteredGifs.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("No GIFs match", color = ChatPalette.TextMuted, fontSize = 13.sp)
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            contentPadding = PaddingValues(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(filteredGifs, key = { it.id }) { gif ->
                                val isFav = gif.id in favIds
                                Box(
                                    modifier = Modifier
                                        .aspectRatio(1.2f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(ChatPalette.SurfaceVariant)
                                        .border(0.6.dp, ChatPalette.Divider, RoundedCornerShape(10.dp))
                                        .clickable { onSelectGif(gif) }
                                ) {
                                    AnimatedAssetImage(gif, modifier = Modifier.fillMaxSize())
                                    IconButton(
                                        onClick = {
                                            localStore.toggleFavoriteMedia(gif.id)
                                            favIds = localStore.getFavoriteMediaIds()
                                        },
                                        modifier = Modifier.align(Alignment.TopEnd)
                                    ) {
                                        Icon(
                                            if (isFav) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                            contentDescription = "Favorite GIF",
                                            tint = if (isFav) Color(0xFFF59E0B) else Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(4.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color.Black.copy(alpha = 0.65f))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text("GIF", fontSize = 9.sp, fontWeight = FontWeight.Medium, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    if (filteredStickers.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("No stickers match", color = ChatPalette.TextMuted, fontSize = 13.sp)
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(5),
                            contentPadding = PaddingValues(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(filteredStickers, key = { it.id }) { st ->
                                val isFav = st.id in favIds
                                Box(
                                    modifier = Modifier
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(ChatPalette.SurfaceMuted)
                                        .clickable { onSelectSticker(st) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    AnimatedAssetImage(
                                        item = st,
                                        modifier = Modifier.size(48.dp),
                                        contentScale = ImageView.ScaleType.FIT_CENTER
                                    )
                                    if (isFav) {
                                        Icon(
                                            Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = Color(0xFFF59E0B),
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(2.dp)
                                                .size(12.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// endregion

// region Voice Note Recording & Playback

class VoiceNoteRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var startedAtMs: Long = 0L

    fun start(): File? {
        stopAndDelete()
        return try {
            val outFile = File.createTempFile("bl_voice_", ".m4a", context.cacheDir)
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(64_000)
            mr.setAudioSamplingRate(22_050)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            currentFile = outFile
            startedAtMs = System.currentTimeMillis()
            outFile
        } catch (_: Exception) {
            stopAndDelete()
            null
        }
    }

    fun elapsedSeconds(): Int =
        if (startedAtMs <= 0L) 0 else ((System.currentTimeMillis() - startedAtMs) / 1000L).toInt()

    fun stopAndKeep(): File? {
        val f = currentFile
        val elapsed = elapsedSeconds()
        try {
            recorder?.stop()
        } catch (_: Exception) {
            f?.delete()
            release()
            return null
        }
        release()
        return if (f != null && f.exists() && f.length() > 512L && elapsed >= 1) f else {
            f?.delete()
            null
        }
    }

    fun stopAndDelete() {
        try { recorder?.stop() } catch (_: Exception) {}
        release()
        try { currentFile?.delete() } catch (_: Exception) {}
        currentFile = null
    }

    private fun release() {
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        startedAtMs = 0L
    }
}

object VoiceNotePlayer {
    private var player: MediaPlayer? = null
    var activeUrl by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set

    fun toggle(url: String) {
        if (activeUrl == url && player != null) {
            val p = player!!
            if (p.isPlaying) {
                p.pause()
                isPlaying = false
            } else {
                p.start()
                isPlaying = true
            }
            return
        }
        stop()
        try {
            val mp = MediaPlayer().apply {
                setDataSource(url)
                setOnPreparedListener {
                    it.start()
                    this@VoiceNotePlayer.isPlaying = true
                }
                setOnCompletionListener {
                    this@VoiceNotePlayer.isPlaying = false
                    this@VoiceNotePlayer.progress = 0f
                    this@VoiceNotePlayer.activeUrl = null
                    stop()
                }
                setOnErrorListener { _, _, _ ->
                    stop()
                    true
                }
                prepareAsync()
            }
            player = mp
            activeUrl = url
            progress = 0f
        } catch (_: Exception) {
            stop()
        }
    }

    fun updateProgress() {
        val p = player ?: return
        if (isPlaying && p.duration > 0) {
            progress = (p.currentPosition.toFloat() / p.duration.toFloat()).coerceIn(0f, 1f)
        }
    }

    fun stop() {
        try {
            player?.stop()
            player?.release()
        } catch (_: Exception) {}
        player = null
        activeUrl = null
        isPlaying = false
        progress = 0f
    }
}

// endregion

// region Forward Message Modal Sheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForwardMessageSheet(
    targets: List<ChatPartner>,
    groups: List<GroupItem>,
    onForwardToUser: (ChatPartner) -> Unit,
    onForwardToGroup: (GroupItem) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val filteredUsers = remember(targets, search) {
        targets.filter { search.isBlank() || it.displayName.contains(search, true) || it.username.contains(search, true) }
    }
    val filteredGroups = remember(groups, search) {
        groups.filter { it.isMember && (search.isBlank() || it.name.contains(search, true)) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp)
        ) {
            Text("Forward to...", fontSize = 18.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(ChatPalette.SurfaceVariant)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = ChatPalette.TextMuted, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                BasicTextField(
                    value = search,
                    onValueChange = { search = it },
                    singleLine = true,
                    textStyle = TextStyle(color = ChatPalette.TextPrimary, fontSize = 14.sp),
                    cursorBrush = SolidColor(ChatPalette.Emerald),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (search.isEmpty()) Text("Search chats or groups...", color = ChatPalette.TextMuted, fontSize = 14.sp)
                        inner()
                    }
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                if (filteredGroups.isNotEmpty()) {
                    item {
                        Text("GROUPS", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextSecondary, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    items(filteredGroups, key = { "fg_${it.id}" }) { g ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onForwardToGroup(g) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ChatUserAvatar(g.name, g.avatarUrl, size = 40.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(g.name, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Filled.Send, contentDescription = "Forward", tint = ChatPalette.Emerald, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                if (filteredUsers.isNotEmpty()) {
                    item {
                        Text("CHATS & FRIENDS", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextSecondary, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    items(filteredUsers, key = { "fu_${it.userId}" }) { u ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onForwardToUser(u) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ChatUserAvatar(u.displayName, u.avatarUrl, size = 40.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(u.displayName, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (u.username.isNotBlank()) Text("@${u.username}", fontSize = 12.sp, color = ChatPalette.TextSecondary)
                            }
                            Icon(Icons.Filled.Send, contentDescription = "Forward", tint = ChatPalette.Emerald, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

// endregion
