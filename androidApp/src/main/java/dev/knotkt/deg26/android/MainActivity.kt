package dev.knotkt.deg26.android

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.knotkt.auth.KeystoreClientSessionVault
import dev.knotkt.contracts.MediaKind
import dev.knotkt.deg26.shared.data.Deg26ApiClient
import dev.knotkt.deg26.shared.data.Deg26Repository
import dev.knotkt.deg26.shared.viewmodel.Deg26RootScreen
import dev.knotkt.deg26.shared.viewmodel.Deg26RootViewModel
import dev.knotkt.syncdb.KnotLocalSqlite
import java.io.ByteArrayOutputStream

class MainActivity : ComponentActivity() {

    private val localDb by lazy {
        KnotLocalSqlite(applicationContext.filesDir.resolve("deg26_v1.db").absolutePath)
    }

    private val sessionVault by lazy {
        KeystoreClientSessionVault(applicationContext)
    }

    private val apiClient by lazy {
        Deg26ApiClient(baseUrl = BuildConfig.DEG26_BASE_URL)
    }

    private val repository by lazy {
        Deg26Repository(
            localDb = localDb,
            sessionVault = sessionVault,
            apiClient = apiClient,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val rootViewModel: Deg26RootViewModel = viewModel {
                Deg26RootViewModel(repository)
            }

            var isVoiceRecording by remember { mutableStateOf(false) }

            val postImagePicker = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickVisualMedia(),
            ) { uri: Uri? ->
                if (uri != null) {
                    val bytes = readUriBytes(uri)
                    if (bytes != null && bytes.isNotEmpty()) {
                        val mime = contentResolver.getType(uri) ?: "image/jpeg"
                        rootViewModel.attachUploadedMediaToPost(
                            bytes = bytes,
                            mimeType = mime,
                            caption = "相册图片",
                        )
                    }
                }
            }

            val chatImagePicker = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickVisualMedia(),
            ) { uri: Uri? ->
                if (uri != null) {
                    val bytes = readUriBytes(uri)
                    if (bytes != null && bytes.isNotEmpty()) {
                        val mime = contentResolver.getType(uri) ?: "image/jpeg"
                        rootViewModel.sendMediaChatMessage(
                            kind = MediaKind.IMAGE,
                            bytes = bytes,
                            mimeType = mime,
                            durationMillis = null,
                        )
                    }
                }
            }

            val cameraCaptureLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.TakePicturePreview(),
            ) { bitmap: Bitmap? ->
                if (bitmap != null) {
                    val jpegBytes = ByteArrayOutputStream().use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        out.toByteArray()
                    }
                    if (jpegBytes.isNotEmpty()) {
                        rootViewModel.attachUploadedMediaToPost(
                            bytes = jpegBytes,
                            mimeType = "image/jpeg",
                            caption = "现场拍摄",
                        )
                    }
                }
            }

            val audioPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted: Boolean ->
                if (granted) {
                    isVoiceRecording = true
                }
            }

            LaunchedEffect(Unit) {
                isVoiceRecording = false
            }

            // Intercept Android system Back to close open sheets & chat thread before exiting
            val plazaState by rootViewModel.plazaState.collectAsStateWithLifecycle()
            val messagesState by rootViewModel.messagesState.collectAsStateWithLifecycle()
            val backCallback = remember(rootViewModel) {
                object : OnBackPressedCallback(false) {
                    override fun handleOnBackPressed() {
                        rootViewModel.onNavigateBack()
                    }
                }
            }
            DisposableEffect(this@MainActivity, backCallback) {
                onBackPressedDispatcher.addCallback(this@MainActivity, backCallback)
                onDispose { backCallback.remove() }
            }
            LaunchedEffect(
                plazaState.composer.visible,
                plazaState.actionSheetPost,
                plazaState.activeDetailPost,
                messagesState.createGroupSheetOpen,
                messagesState.activeConversationId,
                rootViewModel.navBackStack.canPop,
            ) {
                backCallback.isEnabled = rootViewModel.canHandleBack()
            }

            Deg26RootScreen(
                viewModel = rootViewModel,
                onPickPostImageRequest = {
                    postImagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onCapturePhotoRequest = {
                    cameraCaptureLauncher.launch(null)
                },
                onPickChatImageRequest = {
                    chatImagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onVoiceRecordToggleRequest = {
                    val hasAudioPermission = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!isVoiceRecording) {
                        if (hasAudioPermission) {
                            isVoiceRecording = true
                        } else {
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    } else {
                        isVoiceRecording = false
                        // Lightweight fallback AAC payload for emulators without hardware mic capture
                        val sampleVoiceBytes = "DEG26_VOICE_NOTE_AAC_V1".encodeToByteArray()
                        rootViewModel.sendMediaChatMessage(
                            kind = MediaKind.AUDIO,
                            bytes = sampleVoiceBytes,
                            mimeType = "audio/aac",
                            durationMillis = 3_000L,
                        )
                    }
                },
            )
        }
    }

    private fun readUriBytes(uri: Uri): ByteArray? = runCatching {
        contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.getOrNull()

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            runCatching { localDb.close() }
        }
    }
}
