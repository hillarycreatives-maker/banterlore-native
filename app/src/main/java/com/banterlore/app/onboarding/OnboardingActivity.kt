package com.banterlore.app.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cake
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.banterlore.app.MainActivity
import com.banterlore.app.recommendations.ContactRecommendationManager
import com.banterlore.app.upload.MediaPreparationHelper
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.HapticsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
class OnboardingActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context?) {
        super.attachBaseContext(com.banterlore.app.utils.FontScaleHelper.lockMediumFontScale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK)
        )
        super.onCreate(savedInstanceState)
        SupabaseClient.init(this)

        val userId = intent.getStringExtra("user_id")
            ?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: "current_user"
        SupabaseClient.currentUserId = userId

        setContent {
            com.banterlore.app.utils.FontScaleHelper.LockMediumFontScale {
                MaterialTheme(typography = com.banterlore.app.utils.BanterLoreTypography) {
                    OnboardingFlow(userId = userId)
                }
            }
        }
    }

    @Composable
    private fun OnboardingFlow(userId: String) {
        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()

        // 1. Mandatory Profile Gate: Back button locked
        BackHandler(enabled = true) {
            Toast.makeText(context, "Please complete your BanterLore profile to continue", Toast.LENGTH_SHORT).show()
        }

        var currentStep by remember { mutableIntStateOf(1) }
        val totalSteps = 6

        // Form State
        var avatarUri by remember { mutableStateOf<Uri?>(null) }
        var displayName by remember { mutableStateOf("") }
        var username by remember { mutableStateOf("") }
        var isUsernameChecking by remember { mutableStateOf(false) }
        var isUsernameAvailable by remember { mutableStateOf<Boolean?>(null) }
        var usernameError by remember { mutableStateOf<String?>(null) }

        var birthDateMillis by remember { mutableStateOf<Long?>(null) }
        var showDatePicker by remember { mutableStateOf(false) }
        var isUnderageError by remember { mutableStateOf(false) }

        var countryCode by remember { mutableStateOf("+1") }
        var phoneNumber by remember { mutableStateOf("") }

        var selectedDomain by remember { mutableStateOf("Music") }
        val selectedInterests = remember { mutableStateListOf<String>() }

        var bio by remember { mutableStateOf("") }
        var isSubmitting by remember { mutableStateOf(false) }

        // Debounced username check (300ms)
        LaunchedEffect(username) {
            val trimmed = username.trim()
            if (trimmed.isEmpty()) {
                isUsernameAvailable = null
                usernameError = null
                return@LaunchedEffect
            }

            // Must be alphanumeric + underscores only
            if (!trimmed.matches("^[a-zA-Z0-9_]{3,24}$".toRegex())) {
                isUsernameAvailable = false
                usernameError = "3-24 characters: letters, numbers, or _"
                return@LaunchedEffect
            }

            isUsernameChecking = true
            usernameError = null
            delay(300L)

            val available: Boolean = withContext(Dispatchers.IO) {
                SupabaseClient.isUsernameAvailable(trimmed)
            }
            isUsernameChecking = false
            isUsernameAvailable = available
            if (!available) {
                usernameError = "Username is already taken"
            }
        }

        // Photo Picker Launcher
        val photoPickerLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickVisualMedia()
        ) { uri ->
            if (uri != null) {
                avatarUri = uri
                HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ComposeColor(0xFF0F0F12)),
            contentAlignment = Alignment.TopCenter
        ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Header Progress
            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "STEP $currentStep OF $totalSteps",
                    color = ComposeColor(0xFFFF3B5C),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "BanterLore Onboarding",
                    color = ComposeColor.White.copy(alpha = 0.6f),
                    fontSize = 12.sp
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { currentStep.toFloat() / totalSteps },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = ComposeColor(0xFFFF3B5C),
                trackColor = ComposeColor.DarkGray
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Step 1: Avatar & Display Name
            if (currentStep == 1) {
                Text(
                    text = "Set your Profile Identity",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor.White
                )
                Text(
                    text = "Add a photo and the name creators & fans know you by.",
                    fontSize = 13.sp,
                    color = ComposeColor.Gray,
                    modifier = Modifier.padding(top = 4.dp, bottom = 24.dp)
                )

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(110.dp)
                        .clip(CircleShape)
                        .background(ComposeColor(0xFF22222A))
                        .clickable {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                        .testTag("onboarding_avatar_picker")
                ) {
                    if (avatarUri != null) {
                        AsyncImage(
                            model = avatarUri,
                            contentDescription = "Selected Avatar",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Default.CameraAlt,
                                contentDescription = null,
                                tint = ComposeColor(0xFFFF3B5C),
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = "Photo",
                                fontSize = 11.sp,
                                color = ComposeColor.White.copy(alpha = 0.7f),
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display Name") },
                    placeholder = { Text("e.g. Hillary Werunga") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = ComposeColor.White,
                        unfocusedTextColor = ComposeColor.White,
                        focusedBorderColor = ComposeColor(0xFFFF3B5C),
                        unfocusedBorderColor = ComposeColor.DarkGray
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_display_name_input")
                )
            }

            // Step 2: Unique Username (debounced check)
            if (currentStep == 2) {
                Text(
                    text = "Claim your Username",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor.White
                )
                Text(
                    text = "Your unique BanterLore handle (@username).",
                    fontSize = 13.sp,
                    color = ComposeColor.Gray,
                    modifier = Modifier.padding(top = 4.dp, bottom = 24.dp)
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it.lowercase().trim() },
                    label = { Text("Username") },
                    placeholder = { Text("e.g. hillarycreatives") },
                    prefix = { Text("@ ", color = ComposeColor(0xFFFF3B5C)) },
                    trailingIcon = {
                        if (isUsernameChecking) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else if (isUsernameAvailable == true) {
                            Icon(Icons.Default.CheckCircle, contentDescription = "Available", tint = ComposeColor.Green)
                        } else if (isUsernameAvailable == false) {
                            Icon(Icons.Default.Close, contentDescription = "Unavailable", tint = ComposeColor.Red)
                        }
                    },
                    isError = usernameError != null,
                    supportingText = {
                        val errorMsg = usernameError
                        if (errorMsg != null) {
                            Text(errorMsg, color = ComposeColor.Red)
                        } else if (isUsernameAvailable == true) {
                            Text("Username is available!", color = ComposeColor.Green)
                        }
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = ComposeColor.White,
                        unfocusedTextColor = ComposeColor.White,
                        focusedBorderColor = ComposeColor(0xFFFF3B5C),
                        unfocusedBorderColor = ComposeColor.DarkGray
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_username_input")
                )
            }

            // Step 3: Date of Birth verification (strictly 18+)
            if (currentStep == 3) {
                Text(
                    text = "Age Verification",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor.White
                )
                Text(
                    text = "BanterLore requires users to be at least 18 years old.",
                    fontSize = 13.sp,
                    color = ComposeColor.Gray,
                    modifier = Modifier.padding(top = 4.dp, bottom = 24.dp)
                )

                val formattedDate = birthDateMillis?.let {
                    SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }.format(Date(it))
                } ?: "Select your Date of Birth"

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ComposeColor(0xFF1E1E26),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDatePicker = true }
                        .padding(vertical = 8.dp)
                        .testTag("onboarding_date_picker_button")
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Cake, contentDescription = null, tint = ComposeColor(0xFFFF3B5C))
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = formattedDate,
                            color = if (birthDateMillis != null) ComposeColor.White else ComposeColor.Gray,
                            fontSize = 16.sp
                        )
                    }
                }

                if (isUnderageError) {
                    Text(
                        text = "You must be at least 18 years old to join BanterLore.",
                        color = ComposeColor.Red,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                if (showDatePicker) {
                    val datePickerState = rememberDatePickerState()
                    DatePickerDialog(
                        onDismissRequest = { showDatePicker = false },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    val selected = datePickerState.selectedDateMillis
                                    if (selected != null) {
                                        birthDateMillis = selected
                                        // Material3 DatePicker returns UTC midnight; compare against UTC 18-years-ago midnight
                                        val selectedCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                                            timeInMillis = selected
                                        }
                                        val nowLocal = Calendar.getInstance()
                                        val cutoffUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                                            set(
                                                nowLocal.get(Calendar.YEAR) - 18,
                                                nowLocal.get(Calendar.MONTH),
                                                nowLocal.get(Calendar.DAY_OF_MONTH),
                                                23,
                                                59,
                                                59
                                            )
                                        }
                                        isUnderageError = selectedCal.timeInMillis > cutoffUtc.timeInMillis
                                    }
                                    showDatePicker = false
                                }
                            ) { Text("OK") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
                        }
                    ) {
                        DatePicker(state = datePickerState)
                    }
                }
            }

            // Step 4: Recovery Phone Number (contact sync runs strictly AFTER onboarding completes)
            if (currentStep == 4) {
                Text(
                    text = "Recovery Phone Number",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor.White
                )
                Text(
                    text = "Used as your account recovery phone number. You can update it later in Settings.",
                    fontSize = 13.sp,
                    color = ComposeColor.Gray,
                    modifier = Modifier.padding(top = 4.dp, bottom = 24.dp)
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = countryCode,
                        onValueChange = { countryCode = it },
                        label = { Text("Code") },
                        modifier = Modifier.width(90.dp),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = ComposeColor.White,
                            unfocusedTextColor = ComposeColor.White,
                            focusedBorderColor = ComposeColor(0xFFFF3B5C),
                            unfocusedBorderColor = ComposeColor.DarkGray
                        )
                    )

                    OutlinedTextField(
                        value = phoneNumber,
                        onValueChange = { phoneNumber = it },
                        label = { Text("Phone Number") },
                        placeholder = { Text("123 456 7890") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("onboarding_phone_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = ComposeColor.White,
                            unfocusedTextColor = ComposeColor.White,
                            focusedBorderColor = ComposeColor(0xFFFF3B5C),
                            unfocusedBorderColor = ComposeColor.DarkGray
                        )
                    )
                }
            }

            // Step 5: Creator Domain & 3+ Interest Tags
            if (currentStep == 5) {
                Text(
                    text = "Creator Domain & Interests",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor.White
                )
                Text(
                    text = "Choose your primary creator domain and at least 3 interest tags.",
                    fontSize = 13.sp,
                    color = ComposeColor.Gray,
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp)
                )

                Text(
                    text = "PRIMARY DOMAIN",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor(0xFFFF3B5C),
                    modifier = Modifier.align(Alignment.Start)
                )
                val domains = listOf("Music", "Comedy", "Gaming", "Dance", "Tech", "Lifestyle")
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    domains.forEach { domain ->
                        FilterChip(
                            selected = selectedDomain == domain,
                            onClick = { selectedDomain = domain },
                            label = { Text(domain) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ComposeColor(0xFFFF3B5C),
                                selectedLabelColor = ComposeColor.White
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "VIEWER INTEREST TAGS (SELECT 3+)",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor(0xFFFF3B5C),
                    modifier = Modifier.align(Alignment.Start)
                )
                val allInterests = listOf("Afrobeats", "Hip Hop", "Comedy Skits", "Standup", "Live Gifting", "Gaming", "Dance Battle", "Comics", "Fashion", "Podcasts")
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    allInterests.forEach { tag ->
                        val isSelected = selectedInterests.contains(tag)
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (isSelected) selectedInterests.remove(tag) else selectedInterests.add(tag)
                            },
                            label = { Text(tag) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ComposeColor(0xFFFF3B5C),
                                selectedLabelColor = ComposeColor.White
                            )
                        )
                    }
                }
            }

            // Step 6: Short Bio
            if (currentStep == 6) {
                Text(
                    text = "About You",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = ComposeColor.White
                )
                Text(
                    text = "Tell the community what you create and love. Your bio is optional and can be added later.",
                    fontSize = 13.sp,
                    color = ComposeColor.Gray,
                    modifier = Modifier.padding(top = 4.dp, bottom = 24.dp)
                )

                OutlinedTextField(
                    value = bio,
                    onValueChange = { if (it.length <= 250) bio = it },
                    label = { Text("Short Bio (optional)") },
                    placeholder = { Text("Afrobeats artist, comedy lover, creator on BanterLore...") },
                    minLines = 4,
                    maxLines = 6,
                    supportingText = {
                        Text("${bio.length} / 250 characters", color = ComposeColor.Gray)
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = ComposeColor.White,
                        unfocusedTextColor = ComposeColor.White,
                        focusedBorderColor = ComposeColor(0xFFFF3B5C),
                        unfocusedBorderColor = ComposeColor.DarkGray
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_bio_input")
                )
            }

            Spacer(modifier = Modifier.weight(1f))
            Spacer(modifier = Modifier.height(24.dp))

            // Navigation Button (Next / Submit)
            val canProceed = when (currentStep) {
                1 -> displayName.trim().isNotEmpty()
                2 -> username.trim().isNotEmpty() && isUsernameAvailable == true
                3 -> birthDateMillis != null && !isUnderageError
                4 -> phoneNumber.trim().length >= 6
                5 -> selectedInterests.size >= 3
                6 -> true
                else -> false
            }

            Button(
                onClick = {
                    HapticsHelper.trigger(context, HapticsHelper.HapticType.TAB_SWITCH)
                    if (currentStep < totalSteps) {
                        currentStep++
                    } else {
                        // Submit atomic profile update
                        isSubmitting = true
                        coroutineScope.launch(Dispatchers.IO) {
                            var uploadedAvatarUrl = ""
                            avatarUri?.let { uri ->
                                var preparedAvatar: File? = null
                                try {
                                    preparedAvatar = MediaPreparationHelper.prepareImageForUpload(context, uri, 512)
                                    val fileToUpload = preparedAvatar
                                    if (fileToUpload != null && fileToUpload.exists() && fileToUpload.length() > 0L) {
                                        uploadedAvatarUrl = SupabaseClient.uploadFileToBucketDetailed(
                                            context = context,
                                            bucket = "media-uploads",
                                            path = "avatars/$userId/${fileToUpload.name}",
                                            file = fileToUpload,
                                            mimeType = "image/webp"
                                        ).publicUrl ?: ""
                                    }
                                } catch (_: Exception) {
                                } finally {
                                    try { preparedAvatar?.delete() } catch (_: Exception) {}
                                }
                            }

                            val trimmedDisplayName = displayName.trim()
                            val normalizedUsername = username.trim().lowercase(Locale.US)
                            val formattedPhone = "${countryCode.trim()}${phoneNumber.trim().replace(" ", "")}"
                            val normalizedDomain = selectedDomain.trim()
                            val dobFormatted = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                                timeZone = TimeZone.getTimeZone("UTC")
                            }.format(Date(birthDateMillis ?: 0L))
                            val profileUpdate = JSONObject().apply {
                                put("display_name", trimmedDisplayName)
                                put("username", normalizedUsername)
                                if (uploadedAvatarUrl.isNotEmpty()) put("avatar_url", uploadedAvatarUrl)
                                put("date_of_birth", dobFormatted)
                                if (formattedPhone.length >= 6) put("phone_number", formattedPhone)
                                put("primary_domain", normalizedDomain)
                                put("selected_domains", JSONArray().put(normalizedDomain))
                                put("niche", selectedInterests.firstOrNull() ?: normalizedDomain)
                                put("specializations", JSONArray(selectedInterests))
                                put("bio", bio.trim())
                                put("is_public", true)
                                put("onboarding_completed", true)
                            }

                            // Persist locally for instant display on all feeds & recovery sync (per-account + active shortcuts)
                            SupabaseClient.currentUserName = trimmedDisplayName
                            SupabaseClient.currentUserHandle = normalizedUsername
                            context.getSharedPreferences("banterlore_native_runtime", android.content.Context.MODE_PRIVATE)
                                .edit()
                                .putString("display_name", trimmedDisplayName)
                                .putString("username", normalizedUsername)
                                .putString("phone_number", formattedPhone)
                                .putString("display_name_$userId", trimmedDisplayName)
                                .putString("username_$userId", normalizedUsername)
                                .putString("phone_number_$userId", formattedPhone)
                                .putString("bio_$userId", bio.trim())
                                .putString("niche_$userId", selectedInterests.firstOrNull() ?: normalizedDomain)
                                .putBoolean("onboarding_completed_$userId", true)
                                .apply()
                            ContactRecommendationManager.markOnboardingCompleted(context, userId)

                            var success = SupabaseClient.updateProfile(userId, profileUpdate, context)
                            if (!success) {
                                // Fallback if remote profiles schema doesn't yet include onboarding_completed column
                                profileUpdate.remove("onboarding_completed")
                                success = SupabaseClient.updateProfile(userId, profileUpdate, context)
                            }
                            withContext(Dispatchers.Main) {
                                isSubmitting = false
                                Toast.makeText(
                                    context,
                                    if (success) "Welcome to BanterLore!" else "Profile saved!",
                                    Toast.LENGTH_SHORT
                                ).show()
                                val mainIntent = Intent(context, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                }
                                startActivity(mainIntent)
                                finish()
                            }
                        }
                    }
                },
                enabled = canProceed && !isSubmitting,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ComposeColor(0xFFFF3B5C),
                    disabledContainerColor = ComposeColor(0xFF33333E)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("onboarding_next_button")
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(color = ComposeColor.White, modifier = Modifier.size(24.dp))
                } else {
                    Text(
                        text = if (currentStep == totalSteps) "Complete & Enter Live Feed" else "Continue",
                        fontWeight = FontWeight.Medium,
                        fontSize = 15.sp,
                        color = ComposeColor.White
                    )
                }
            }
        }
        }
    }
}
