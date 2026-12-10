package com.banterlore.app.camera

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.banterlore.app.upload.Mp4FastStart
import com.banterlore.app.utils.HapticsHelper
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private val WhiteSurface = Color(0xFFFFFFFF)
private val LightCanvas = Color(0xFFF5F6F8)
private val LightChipBg = Color(0xFFF0F2F5)
private val HairlineBorder = Color(0xFFE4E6EB)
private val InkPrimary = Color(0xFF050505)
private val InkSecondary = Color(0xFF65676B)
private val BanterRed = Color(0xFFE11D48)

data class MediaGridItem(
    val id: Long,
    val uri: Uri,
    val isVideo: Boolean,
    val durationMs: Long,
    val bucketId: String,
    val bucketName: String,
    val displayName: String,
    val mimeType: String?
)

data class MediaAlbum(
    val id: String,
    val name: String,
    val count: Int,
    val coverItem: MediaGridItem?
)

private object MediaThumbCache {
    private val cache = object : LruCache<String, Bitmap>(96) {}

    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bmp: Bitmap) {
        cache.put(key, bmp)
    }
}

class MediaPickerActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(com.banterlore.app.utils.FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.WHITE, AndroidColor.WHITE),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.WHITE, AndroidColor.WHITE)
        )

        val videosOnly = intent?.getBooleanExtra("videos_only", false) ?: false
        val pickerTarget = intent?.getStringExtra("picker_target") ?: "upload"
        val initialTabArg = intent?.getStringExtra("initial_tab") ?: "video"
        val initialTabIndex = if (!videosOnly && (initialTabArg.equals("photo", ignoreCase = true) ||
            initialTabArg.equals("photos", ignoreCase = true))
        ) 1 else 0
        val appendPhotos = if (videosOnly) false else (intent?.getBooleanExtra("append_photos", false) ?: false)

        setContent {
            com.banterlore.app.utils.FontScaleHelper.LockMediumFontScale {
                MaterialTheme(
                    colorScheme = lightColorScheme(
                        primary = BanterRed,
                        onPrimary = Color.White,
                        background = WhiteSurface,
                        onBackground = InkPrimary,
                        surface = WhiteSurface,
                        onSurface = InkPrimary,
                        surfaceVariant = LightChipBg,
                        onSurfaceVariant = InkSecondary,
                        outline = HairlineBorder
                    )
                ) {
                    MediaPickerScreen(
                        initialTabIndex = initialTabIndex,
                        appendPhotos = appendPhotos,
                        videosOnly = videosOnly,
                        onClose = {
                            setResult(RESULT_CANCELED)
                            finish()
                        },
                        onConfirmUris = { mediaType, paths ->
                            val resultIntent = Intent().apply {
                                putExtra("media_type", mediaType)
                                putExtra("source", "picker")
                                putExtra("append_photos", appendPhotos)
                                putExtra("picker_target", pickerTarget)
                                putStringArrayListExtra("file_paths", ArrayList(paths))
                            }
                            setResult(RESULT_OK, resultIntent)
                            finish()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun MediaPickerScreen(
    initialTabIndex: Int,
    appendPhotos: Boolean,
    isEmbeddedInStudio: Boolean = false,
    videosOnly: Boolean = false,
    onClose: () -> Unit,
    onConfirmUris: (mediaType: String, stagedPaths: List<String>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val effectiveInitialTab = if (videosOnly) 0 else initialTabIndex
    val pagerState = rememberPagerState(initialPage = effectiveInitialTab, pageCount = { if (videosOnly) 1 else 2 })
    var hasFullAccess by remember { mutableStateOf(hasFullMediaPermission(context, videosOnly)) }
    var hasPartialAccess by remember { mutableStateOf(hasVisualMediaAccess(context, videosOnly)) }
    var permissionRequestedOnce by remember { mutableStateOf(false) }

    var videos by remember { mutableStateOf<List<MediaGridItem>>(emptyList()) }
    var photos by remember { mutableStateOf<List<MediaGridItem>>(emptyList()) }
    var isLoadingMedia by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    var selectedBucketId by remember { mutableStateOf("ALL") }
    var showAlbumSheet by remember { mutableStateOf(false) }

    var selectedVideo by remember { mutableStateOf<MediaGridItem?>(null) }
    val selectedPhotos = remember { mutableStateListOf<MediaGridItem>() }
    var isStaging by remember { mutableStateOf(false) }
    var stagingError by remember { mutableStateOf<String?>(null) }
    var showPreviewOverlay by remember { mutableStateOf(false) }
    var previewPhotoIndex by remember { mutableIntStateOf(0) }

    val requiredPermissions = remember(videosOnly) { buildMediaPermissionArray(videosOnly) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        hasFullAccess = hasFullMediaPermission(context, videosOnly)
        hasPartialAccess = hasVisualMediaAccess(context, videosOnly)
        reloadNonce++
    }

    val systemVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isStaging = true
                stagingError = null
                val paths = stagePickedUrisToCache(context, listOf(uri), isVideo = true)
                isStaging = false
                if (paths.isNotEmpty()) {
                    onConfirmUris("video", paths)
                } else {
                    stagingError = "Could not load selected video."
                }
            }
        }
    }

    val systemPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                isStaging = true
                stagingError = null
                val paths = stagePickedUrisToCache(context, uris, isVideo = false)
                isStaging = false
                if (paths.isNotEmpty()) {
                    onConfirmUris("photo", paths)
                } else {
                    stagingError = "Could not load selected photos."
                }
            }
        }
    }

    var photoPermRequestedOnce by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        hasFullAccess = hasFullMediaPermission(context, videosOnly)
        hasPartialAccess = hasVisualMediaAccess(context, videosOnly)
        if (!hasFullAccess && !permissionRequestedOnce) {
            permissionRequestedOnce = true
            permissionLauncher.launch(requiredPermissions)
        }
    }

    LaunchedEffect(hasFullAccess, hasPartialAccess, reloadNonce, videosOnly) {
        if (!hasFullAccess && !hasPartialAccess) return@LaunchedEffect
        isLoadingMedia = true
        val loaded = withContext(Dispatchers.IO) {
            val loadedVideos = queryMediaStore(context, isVideo = true)
            val loadedPhotos = if (videosOnly) emptyList() else queryMediaStore(context, isVideo = false)
            loadedVideos to loadedPhotos
        }
        videos = loaded.first
        photos = loaded.second
        isLoadingMedia = false
    }

    BackHandler(enabled = showPreviewOverlay) {
        if (!isStaging) showPreviewOverlay = false
    }

    BackHandler(enabled = showAlbumSheet && !showPreviewOverlay) {
        showAlbumSheet = false
    }

    BackHandler(enabled = !showAlbumSheet && !showPreviewOverlay) {
        onClose()
    }

    val currentTabIsPhotos = !videosOnly && pagerState.currentPage == 1
    val activeRawList = if (currentTabIsPhotos) photos else videos

    val albums = remember(activeRawList, currentTabIsPhotos) {
        buildAlbumsList(activeRawList, if (currentTabIsPhotos) "All Photos" else "All Videos")
    }

    val selectedAlbumName = remember(albums, selectedBucketId, currentTabIsPhotos) {
        albums.firstOrNull { it.id == selectedBucketId }?.name
            ?: if (currentTabIsPhotos) "All Photos" else "All Videos"
    }

    val filteredVideos = remember(videos, selectedBucketId) {
        if (selectedBucketId == "ALL") videos else videos.filter { it.bucketId == selectedBucketId }
    }
    val filteredPhotos = remember(photos, selectedBucketId) {
        if (selectedBucketId == "ALL") photos else photos.filter { it.bucketId == selectedBucketId }
    }

    LaunchedEffect(pagerState.currentPage) {
        if (selectedBucketId != "ALL") {
            val listForPage = if (pagerState.currentPage == 1) photos else videos
            if (listForPage.none { it.bucketId == selectedBucketId }) {
                selectedBucketId = "ALL"
            }
        }
        if (pagerState.currentPage == 1 && !videosOnly) {
            val hasImgPerm = hasPhotoPermission(context)
            if (!hasImgPerm && !photoPermRequestedOnce) {
                photoPermRequestedOnce = true
                permissionLauncher.launch(requiredPermissions)
            } else if (hasImgPerm && photos.isEmpty() && !isLoadingMedia) {
                reloadNonce++
            }
        }
    }

    val selectionCount = if (currentTabIsPhotos) selectedPhotos.size else if (selectedVideo != null) 1 else 0

    val confirmSelection: () -> Unit = {
        if (!isStaging) {
            if (currentTabIsPhotos) {
                val chosen = selectedPhotos.toList()
                if (chosen.isNotEmpty()) {
                    scope.launch {
                        isStaging = true
                        stagingError = null
                        val paths = stagePickedUrisToCache(
                            context,
                            chosen.map { it.uri },
                            isVideo = false
                        )
                        isStaging = false
                        if (paths.isNotEmpty()) {
                            showPreviewOverlay = false
                            onConfirmUris("photo", paths)
                        } else {
                            stagingError = "Unable to import selected photos."
                        }
                    }
                }
            } else {
                val chosenVideo = selectedVideo
                if (chosenVideo != null) {
                    scope.launch {
                        isStaging = true
                        stagingError = null
                        val paths = stagePickedUrisToCache(
                            context,
                            listOf(chosenVideo.uri),
                            isVideo = true
                        )
                        isStaging = false
                        if (paths.isNotEmpty()) {
                            showPreviewOverlay = false
                            onConfirmUris("video", paths)
                        } else {
                            stagingError = "Unable to import selected video."
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(WhiteSurface)
            .let { if (isEmbeddedInStudio) it else it.statusBarsPadding() }
    ) {
        // Top Header: Close (X), Albums Dropdown, Optional Partial-Access Add More
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("media_picker_close")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close media picker",
                    tint = InkPrimary
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(LightChipBg)
                    .clickable { showAlbumSheet = true }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .testTag("media_picker_album_dropdown"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = selectedAlbumName,
                    color = InkPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (showAlbumSheet) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = "Select album",
                    tint = InkPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }

            if (Build.VERSION.SDK_INT >= 34 && hasPartialAccess && !hasFullAccess) {
                Surface(
                    onClick = { permissionLauncher.launch(requiredPermissions) },
                    shape = CircleShape,
                    color = LightChipBg,
                    modifier = Modifier
                        .height(36.dp)
                        .testTag("media_picker_manage_access")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Allow more media",
                            tint = BanterRed,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "More",
                            color = InkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.size(48.dp))
            }
        }

        // Separated Videos | Photos Tab Strip (CapCut style, White background)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(WhiteSurface)
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            PickerTabButton(
                label = "Videos",
                selected = videosOnly || pagerState.currentPage == 0,
                modifier = Modifier
                    .weight(1f)
                    .testTag("media_picker_tab_videos"),
                onClick = {
                    scope.launch { pagerState.animateScrollToPage(0) }
                }
            )
            if (!videosOnly) {
                PickerTabButton(
                    label = "Photos",
                    selected = pagerState.currentPage == 1,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("media_picker_tab_photos"),
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(1) }
                    }
                )
            }
        }
        HorizontalDivider(color = HairlineBorder, thickness = 1.dp)

        // Main Content Area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(WhiteSurface)
        ) {
            if (!hasFullAccess && !hasPartialAccess) {
                PermissionDeniedEmptyState(
                    isPhotoTab = currentTabIsPhotos,
                    videosOnly = videosOnly,
                    onRequestPermission = { permissionLauncher.launch(requiredPermissions) },
                    onUseSystemPicker = {
                        if (currentTabIsPhotos) {
                            systemPhotoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        } else {
                            systemVideoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        }
                    }
                )
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    val isPhotoPage = page == 1
                    val list = if (isPhotoPage) filteredPhotos else filteredVideos

                    if (isLoadingMedia && list.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = BanterRed, strokeWidth = 3.dp)
                        }
                    } else if (list.isEmpty()) {
                        val missingTabPermission = if (isPhotoPage) !hasPhotoPermission(context) else !hasVideoPermission(context)
                        EmptyMediaTabView(
                            isPhotoTab = isPhotoPage,
                            needsPermission = missingTabPermission || (Build.VERSION.SDK_INT >= 34 && !hasFullAccess),
                            onRequestPermission = { permissionLauncher.launch(requiredPermissions) },
                            onUseSystemPicker = {
                                if (isPhotoPage) {
                                    systemPhotoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                } else {
                                    systemVideoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                    )
                                }
                            }
                        )
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 112.dp),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(
                                items = list,
                                key = { item -> "${if (item.isVideo) "v" else "p"}_${item.id}" }
                            ) { item ->
                                val photoOrderIndex = if (isPhotoPage) {
                                    selectedPhotos.indexOfFirst { it.id == item.id }
                                } else -1
                                val isSelected = if (isPhotoPage) {
                                    photoOrderIndex >= 0
                                } else {
                                    selectedVideo?.id == item.id
                                }

                                MediaGridTile(
                                    item = item,
                                    isSelected = isSelected,
                                    selectionOrder = if (photoOrderIndex >= 0) photoOrderIndex + 1 else null,
                                    onClick = {
                                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                                        if (isPhotoPage) {
                                            if (photoOrderIndex >= 0) {
                                                selectedPhotos.removeAt(photoOrderIndex)
                                            } else {
                                                selectedPhotos.add(item)
                                            }
                                        } else {
                                            selectedVideo = if (selectedVideo?.id == item.id) null else item
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (isStaging) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(WhiteSurface.copy(alpha = 0.88f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = BanterRed, strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = if (currentTabIsPhotos) "Preparing photos..." else "Preparing video...",
                            color = InkPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Bottom White Bar with Selection Preview + Red Add CTA
        Surface(
            color = WhiteSurface,
            shadowElevation = if (isEmbeddedInStudio) 2.dp else 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { if (isEmbeddedInStudio) it else it.navigationBarsPadding() }
            ) {
                HorizontalDivider(color = HairlineBorder, thickness = 1.dp)

                if (stagingError != null) {
                    Text(
                        text = stagingError ?: "",
                        color = BanterRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }

                if (currentTabIsPhotos && selectedPhotos.isNotEmpty()) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(selectedPhotos, key = { it.id }) { pItem ->
                            SelectedMiniThumb(
                                item = pItem,
                                onPreview = {
                                    val idx = selectedPhotos.indexOfFirst { it.id == pItem.id }
                                    previewPhotoIndex = if (idx >= 0) idx else 0
                                    showPreviewOverlay = true
                                },
                                onRemove = { selectedPhotos.removeAll { it.id == pItem.id } }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                currentTabIsPhotos && selectedPhotos.isNotEmpty() ->
                                    "${selectedPhotos.size} photo${if (selectedPhotos.size == 1) "" else "s"} selected"
                                !currentTabIsPhotos && selectedVideo != null ->
                                    selectedVideo?.displayName ?: "1 video selected"
                                currentTabIsPhotos ->
                                    if (appendPhotos) "Tap photos to add" else "Select 1 or more photos"
                                else -> "Select a video to continue"
                            },
                            color = InkPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (currentTabIsPhotos) "Goes to photo review" else "Goes straight to publish",
                            color = InkSecondary,
                            fontSize = 11.sp
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    if (selectionCount > 0) {
                        OutlinedButton(
                            onClick = {
                                previewPhotoIndex = 0
                                showPreviewOverlay = true
                            },
                            enabled = !isStaging,
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("media_picker_preview_button")
                        ) {
                            Text(
                                text = "Preview",
                                color = InkPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))
                    }

                    Button(
                        onClick = confirmSelection,
                        enabled = selectionCount > 0 && !isStaging,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BanterRed,
                            contentColor = Color.White,
                            disabledContainerColor = LightChipBg,
                            disabledContentColor = InkSecondary
                        ),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("media_picker_add_button")
                    ) {
                        Text(
                            text = if (selectionCount > 0) "Add ($selectionCount)" else "Add",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    if (showAlbumSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAlbumSheet = false },
            sheetState = sheetState,
            containerColor = WhiteSurface,
            contentColor = InkPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 8.dp)
            ) {
                Text(
                    text = "Select Album",
                    color = InkPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
                HorizontalDivider(color = HairlineBorder)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                ) {
                    items(albums, key = { it.id }) { album ->
                        AlbumSheetRow(
                            album = album,
                            selected = album.id == selectedBucketId,
                            onClick = {
                                selectedBucketId = album.id
                                showAlbumSheet = false
                            }
                        )
                    }
                }
            }
        }
    }

    if (showPreviewOverlay) {
        MediaPickerPreviewOverlay(
            isPhotoMode = currentTabIsPhotos,
            selectedVideo = selectedVideo,
            selectedPhotos = selectedPhotos.toList(),
            initialPhotoIndex = previewPhotoIndex,
            isStaging = isStaging,
            onRemovePhoto = { itemToRemove ->
                selectedPhotos.removeAll { it.id == itemToRemove.id }
                if (selectedPhotos.isEmpty()) {
                    showPreviewOverlay = false
                }
            },
            onDismiss = { showPreviewOverlay = false },
            onConfirmAdd = confirmSelection
        )
    }
}

@Composable
private fun PickerTabButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .height(48.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = if (selected) InkPrimary else InkSecondary,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                .background(if (selected) BanterRed else Color.Transparent)
        )
    }
}

@Composable
private fun MediaGridTile(
    item: MediaGridItem,
    isSelected: Boolean,
    selectionOrder: Int?,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val thumbKey = "${if (item.isVideo) "v" else "p"}_${item.id}"
    val bitmap by produceState<Bitmap?>(initialValue = MediaThumbCache.get(thumbKey), key1 = thumbKey) {
        if (value != null) return@produceState
        val loaded = withContext(Dispatchers.IO) {
            loadGridThumbnail(context, item)
        }
        if (loaded != null) {
            MediaThumbCache.put(thumbKey, loaded)
            value = loaded
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(LightCanvas)
            .clickable(onClick = onClick)
            .then(
                if (isSelected) Modifier.border(2.5.dp, BanterRed)
                else Modifier
            )
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightChipBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (item.isVideo) Icons.Default.VideoLibrary else Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = InkSecondary.copy(alpha = 0.4f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = isSelected,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BanterRed.copy(alpha = 0.14f))
            )
        }

        // Top-right selection circle
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(if (isSelected) BanterRed else Color.Black.copy(alpha = 0.38f))
                .border(1.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                if (selectionOrder != null) {
                    Text(
                        text = selectionOrder.toString(),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Selected",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        // Bottom-right duration badge for videos
        if (item.isVideo) {
            Surface(
                color = Color.Black.copy(alpha = 0.68f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(11.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = formatPickerDuration(item.durationMs),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectedMiniThumb(
    item: MediaGridItem,
    onPreview: () -> Unit,
    onRemove: () -> Unit
) {
    val context = LocalContext.current
    val thumbKey = "${if (item.isVideo) "v" else "p"}_${item.id}"
    val bitmap by produceState<Bitmap?>(initialValue = MediaThumbCache.get(thumbKey), key1 = thumbKey) {
        if (value != null) return@produceState
        val loaded = withContext(Dispatchers.IO) { loadGridThumbnail(context, item) }
        if (loaded != null) {
            MediaThumbCache.put(thumbKey, loaded)
            value = loaded
        }
    }

    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(LightChipBg)
            .border(1.dp, HairlineBorder, RoundedCornerShape(8.dp))
            .clickable(onClick = onPreview)
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(2.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.72f))
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Remove photo",
                tint = Color.White,
                modifier = Modifier.size(11.dp)
            )
        }
    }
}

@Composable
private fun AlbumSheetRow(
    album: MediaAlbum,
    selected: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val cover = album.coverItem
    val bitmap by produceState<Bitmap?>(
        initialValue = cover?.let { MediaThumbCache.get("${if (it.isVideo) "v" else "p"}_${it.id}") },
        key1 = cover?.id
    ) {
        if (cover == null || value != null) return@produceState
        val loaded = withContext(Dispatchers.IO) { loadGridThumbnail(context, cover) }
        if (loaded != null) {
            MediaThumbCache.put("${if (cover.isVideo) "v" else "p"}_${cover.id}", loaded)
            value = loaded
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (selected) LightChipBg else WhiteSurface)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(LightChipBg),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = album.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = InkSecondary
                )
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.name,
                color = InkPrimary,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${album.count} item${if (album.count == 1) "" else "s"}",
                color = InkSecondary,
                fontSize = 12.sp
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Active album",
                tint = BanterRed
            )
        }
    }
}

@Composable
private fun PermissionDeniedEmptyState(
    isPhotoTab: Boolean,
    videosOnly: Boolean = false,
    onRequestPermission: () -> Unit,
    onUseSystemPicker: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(LightChipBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPhotoTab) Icons.Default.PhotoLibrary else Icons.Default.VideoLibrary,
                contentDescription = null,
                tint = BanterRed,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Allow Gallery Access",
            color = InkPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (videosOnly) {
                "Grant access to browse your Videos inside BanterLore, or pick directly using the system picker."
            } else {
                "Grant access to browse your Videos and Photos inside BanterLore, or pick directly using the system picker."
            },
            color = InkSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = onRequestPermission,
            colors = ButtonDefaults.buttonColors(containerColor = BanterRed, contentColor = Color.White),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("Allow Access", fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
            onClick = onUseSystemPicker,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(
                text = if (isPhotoTab) "Browse Photos via System Picker" else "Browse Videos via System Picker",
                color = InkPrimary,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun EmptyMediaTabView(
    isPhotoTab: Boolean,
    needsPermission: Boolean = false,
    onRequestPermission: () -> Unit = {},
    onUseSystemPicker: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = if (isPhotoTab) Icons.Default.PhotoLibrary else Icons.Default.VideoLibrary,
            contentDescription = null,
            tint = InkSecondary,
            modifier = Modifier.size(44.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = when {
                isPhotoTab && needsPermission -> "Allow photo access to view your gallery"
                !isPhotoTab && needsPermission -> "Allow video access to view your gallery"
                isPhotoTab -> "No photos found in this album"
                else -> "No videos found in this album"
            },
            color = InkPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(14.dp))
        if (needsPermission) {
            Button(
                onClick = onRequestPermission,
                colors = ButtonDefaults.buttonColors(containerColor = BanterRed, contentColor = Color.White),
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier
                    .height(44.dp)
                    .testTag(if (isPhotoTab) "allow_photos_permission_btn" else "allow_videos_permission_btn")
            ) {
                Text(
                    text = if (isPhotoTab) "Allow Photos Access" else "Allow Videos Access",
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
        OutlinedButton(
            onClick = onUseSystemPicker,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier
                .height(44.dp)
                .testTag(if (isPhotoTab) "browse_photos_picker_btn" else "browse_videos_picker_btn")
        ) {
            Text(
                text = if (isPhotoTab) "Select Photos from Device" else "Browse System Picker",
                color = InkPrimary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

private fun buildMediaPermissionArray(videosOnly: Boolean = false): Array<String> {
    return when {
        Build.VERSION.SDK_INT >= 34 && videosOnly -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 && videosOnly -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

private fun hasPhotoPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= 33) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
}

private fun hasVideoPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= 33) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
}

private fun hasFullMediaPermission(context: Context, videosOnly: Boolean = false): Boolean {
    return if (videosOnly) {
        hasVideoPermission(context)
    } else {
        hasPhotoPermission(context) && hasVideoPermission(context)
    }
}

private fun hasVisualMediaAccess(context: Context, videosOnly: Boolean = false): Boolean {
    if (hasFullMediaPermission(context, videosOnly)) return true
    if (Build.VERSION.SDK_INT >= 34) {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
    }
    return if (Build.VERSION.SDK_INT >= 33) {
        if (videosOnly) hasVideoPermission(context)
        else hasPhotoPermission(context) || hasVideoPermission(context)
    } else false
}

private fun queryMediaStore(context: Context, isVideo: Boolean): List<MediaGridItem> {
    val result = mutableListOf<MediaGridItem>()
    val contentUri = if (isVideo) {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    } else {
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }

    val projection = if (isVideo) {
        arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME
        )
    } else {
        arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        )
    }

    val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
    var cursor: Cursor? = null
    try {
        cursor = context.contentResolver.query(contentUri, projection, null, null, sortOrder)
        if (cursor != null) {
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val durCol = if (isVideo) cursor.getColumnIndex(MediaStore.Video.Media.DURATION) else -1
            val bucketIdCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
            val bucketNameCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext() && result.size < 800) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(contentUri, id)
                val name = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
                val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                val duration = if (durCol >= 0) cursor.getLong(durCol) else 0L
                val bucketId = (if (bucketIdCol >= 0) cursor.getString(bucketIdCol) else null) ?: "OTHER"
                val bucketName = (if (bucketNameCol >= 0) cursor.getString(bucketNameCol) else null)
                    ?.takeIf { it.isNotBlank() } ?: "Other"
                result.add(
                    MediaGridItem(
                        id = id,
                        uri = uri,
                        isVideo = isVideo,
                        durationMs = duration,
                        bucketId = bucketId,
                        bucketName = bucketName,
                        displayName = name,
                        mimeType = mime
                    )
                )
            }
        }
    } catch (e: Exception) {
        Log.w("BanterLorePicker", "MediaStore query failed: ${e.message}")
    } finally {
        try {
            cursor?.close()
        } catch (_: Exception) {}
    }
    return result
}

private fun buildAlbumsList(items: List<MediaGridItem>, allLabel: String): List<MediaAlbum> {
    val grouped = LinkedHashMap<String, MutableList<MediaGridItem>>()
    for (item in items) {
        grouped.getOrPut(item.bucketId) { mutableListOf() }.add(item)
    }
    val albums = mutableListOf<MediaAlbum>()
    albums.add(MediaAlbum(id = "ALL", name = allLabel, count = items.size, coverItem = items.firstOrNull()))
    grouped.entries
        .sortedByDescending { it.value.size }
        .forEach { (bucketId, list) ->
            val first = list.first()
            albums.add(MediaAlbum(id = bucketId, name = first.bucketName, count = list.size, coverItem = first))
        }
    return albums
}

private fun loadGridThumbnail(context: Context, item: MediaGridItem): Bitmap? {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.loadThumbnail(item.uri, Size(320, 320), null)
        } else {
            @Suppress("DEPRECATION")
            if (item.isVideo) {
                MediaStore.Video.Thumbnails.getThumbnail(
                    context.contentResolver,
                    item.id,
                    MediaStore.Video.Thumbnails.MINI_KIND,
                    null
                )
            } else {
                MediaStore.Images.Thumbnails.getThumbnail(
                    context.contentResolver,
                    item.id,
                    MediaStore.Images.Thumbnails.MINI_KIND,
                    null
                )
            }
        }
    } catch (_: Exception) {
        null
    }
}

private suspend fun stagePickedUrisToCache(
    context: Context,
    uris: List<Uri>,
    isVideo: Boolean
): List<String> = withContext(Dispatchers.IO) {
    val capturesDir = File(context.cacheDir, "native_captures")
    if (!capturesDir.exists()) capturesDir.mkdirs()

    val ts = System.currentTimeMillis()
    val semaphore = Semaphore(if (isVideo) 2 else 4)
    coroutineScope {
        uris.mapIndexed { idx, uri ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    try {
                        val mime = context.contentResolver.getType(uri)
                        val guessedExt = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
                        val ext = when {
                            !guessedExt.isNullOrBlank() -> ".$guessedExt"
                            isVideo -> ".mp4"
                            else -> ".jpg"
                        }
                        val dest = File(capturesDir, "bl_pick_${ts}_$idx$ext")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(dest).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                }
                                output.flush()
                            }
                        }
                        if (dest.exists() && dest.length() > 0L) {
                            var finalStaged = dest
                            // Ensure gallery-picked MP4 videos get FastStart moov-at-front optimization
                            // so they stream and start instantaneously like HLS / camera recordings.
                            if (isVideo && ext.equals(".mp4", ignoreCase = true)) {
                                val fastTmp = File(capturesDir, "${dest.name}.faststart.tmp")
                                try {
                                    if (Mp4FastStart.optimize(dest, fastTmp) && fastTmp.exists() && fastTmp.length() > 0L) {
                                        if (!fastTmp.renameTo(dest)) {
                                            fastTmp.copyTo(dest, overwrite = true)
                                            fastTmp.delete()
                                        }
                                    } else {
                                        fastTmp.delete()
                                    }
                                } catch (_: Exception) {
                                    try { fastTmp.delete() } catch (_: Exception) {}
                                }
                            } else if (!isVideo && !ext.equals(".gif", ignoreCase = true) && (!ext.equals(".webp", ignoreCase = true) || dest.length() > 250_000L)) {
                                // Downscale & compress camera-roll photos to genuine 1280px WebP in parallel
                                // right at pick time so previewing, uploading, and feed rendering are instant.
                                try {
                                    val optWebp = com.banterlore.app.upload.MediaPreparationHelper.prepareImageFileForUpload(context, dest, 1280)
                                    if (optWebp != null && optWebp.exists() && optWebp.length() > 0L && (optWebp.length() < dest.length() || !ext.equals(".webp", ignoreCase = true))) {
                                        val webpDest = File(capturesDir, "bl_pick_${ts}_$idx.webp")
                                        optWebp.copyTo(webpDest, overwrite = true)
                                        optWebp.delete()
                                        dest.delete()
                                        finalStaged = webpDest
                                    } else {
                                        optWebp?.delete()
                                    }
                                } catch (_: Exception) {}
                            }
                            finalStaged.canonicalPath
                        } else {
                            null
                        }
                    } catch (e: Exception) {
                        Log.w("BanterLorePicker", "Failed staging URI $uri: ${e.message}")
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }
}

private fun formatPickerDuration(durationMs: Long): String {
    val totalSecs = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSecs / 60L
    val secs = totalSecs % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
