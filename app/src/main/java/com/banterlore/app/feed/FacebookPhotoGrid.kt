package com.banterlore.app.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

/**
 * Facebook-style photo post collage grid.
 * Displays multi-photo posts using responsive rectangular tiles
 * with an overlay "+N" more badge when there are 5 or more photos.
 */
@Composable
fun FacebookPhotoGrid(
    photos: List<String>,
    modifier: Modifier = Modifier,
    cornerRadius: androidx.compose.ui.unit.Dp = 14.dp,
    onPhotoClick: (index: Int) -> Unit
) {
    if (photos.isEmpty()) return

    val gap = 3.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (cornerRadius > 0.dp) Modifier.clip(RoundedCornerShape(cornerRadius)) else Modifier)
            .background(Color(0xFF0F0F11))
            .testTag("facebook_photo_grid")
    ) {
        when (photos.size) {
            1 -> {
                // Single prominent photo
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp)
                        .clickable { onPhotoClick(0) }
                ) {
                    AsyncImage(
                        model = photos[0],
                        contentDescription = "Post photo 1",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
            }

            2 -> {
                // Two equal side-by-side rectangular photos
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable { onPhotoClick(0) }
                    ) {
                        AsyncImage(
                            model = photos[0],
                            contentDescription = "Post photo 1",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable { onPhotoClick(1) }
                    ) {
                        AsyncImage(
                            model = photos[1],
                            contentDescription = "Post photo 2",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                }
            }

            3 -> {
                // Facebook 3-photo: 1 large hero on top, 2 side-by-side below
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(gap)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clickable { onPhotoClick(0) }
                    ) {
                        AsyncImage(
                            model = photos[0],
                            contentDescription = "Post hero photo",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        horizontalArrangement = Arrangement.spacedBy(gap)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { onPhotoClick(1) }
                        ) {
                            AsyncImage(
                                model = photos[1],
                                contentDescription = "Post photo 2",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { onPhotoClick(2) }
                        ) {
                            AsyncImage(
                                model = photos[2],
                                contentDescription = "Post photo 3",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                }
            }

            4 -> {
                // Facebook 4-photo: 1 hero photo on top, 3 smaller thumbnails below
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(gap)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(210.dp)
                            .clickable { onPhotoClick(0) }
                    ) {
                        AsyncImage(
                            model = photos[0],
                            contentDescription = "Post hero photo",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(115.dp),
                        horizontalArrangement = Arrangement.spacedBy(gap)
                    ) {
                        for (i in 1..3) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clickable { onPhotoClick(i) }
                            ) {
                                AsyncImage(
                                    model = photos[i],
                                    contentDescription = "Post photo ${i + 1}",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            }
                        }
                    }
                }
            }

            else -> {
                // 5 or more photos: 1 hero photo on top + 3 thumbnails below, with +N more button on 3rd thumbnail
                val extraCount = photos.size - 3
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(gap)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(210.dp)
                            .clickable { onPhotoClick(0) }
                    ) {
                        AsyncImage(
                            model = photos[0],
                            contentDescription = "Post hero photo",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(115.dp),
                        horizontalArrangement = Arrangement.spacedBy(gap)
                    ) {
                        // Thumbnail 1
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { onPhotoClick(1) }
                        ) {
                            AsyncImage(
                                model = photos[1],
                                contentDescription = "Post photo 2",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }

                        // Thumbnail 2
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { onPhotoClick(2) }
                        ) {
                            AsyncImage(
                                model = photos[2],
                                contentDescription = "Post photo 3",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }

                        // Thumbnail 3 with "+N" More Button overlay
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { onPhotoClick(3) }
                                .testTag("facebook_grid_more_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            AsyncImage(
                                model = photos[3],
                                contentDescription = "Post photo 4",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                            // Semi-transparent overlay with +N count
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.62f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "+$extraCount",
                                    color = Color.White,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.5.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
