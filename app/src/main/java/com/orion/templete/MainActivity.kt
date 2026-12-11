package com.orion.templete

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.orion.templete.data.model.chat.ChatDeepLink
import com.orion.templete.domain.call.CallManager
import com.orion.templete.presentation.call.ReturnToCallBar
import com.orion.templete.util.GalleryLauncher
import com.orion.templete.presentation.common.Screens
import com.orion.templete.presentation.ui.theme.TempleteTheme
import com.orion.templete.util.ImageCropper
import com.orion.templete.util.DebugCrashCapture
import com.orion.templete.util.ReviewPrompt
import com.orion.templete.util.SecureStorage
import com.orion.templete.util.TrackEvents
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.O)
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    // The call in progress, if any: the root shows the "return to call" bar from its state
    @Inject
    lateinit var callManager: CallManager

    private var imageCropper = ImageCropper(this)
    private var galleryLauncher = GalleryLauncher(this, imageCropper)

    // True when this copy only handed a chat notification over to the copy that was already running
    private var forwardedChatDeepLink = false

    // Latest shared-artwork link (artistry://artwork/<id>); Navigation opens its detail page
    private val deepLinkArtwork = androidx.compose.runtime.mutableStateOf<String?>(null)

    // GuestGate sends guests here when they tap like/comment/follow/chat
    private val forceSignup = androidx.compose.runtime.mutableStateOf(false)


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Debug builds only: save the real stack trace when the app dies so we can see it next launch
        DebugCrashCapture.install(this)
        val storage = SecureStorage(this)
        val token = storage.getToken()
        val userId = storage.getUserId()
        val loggedIn = !token.isNullOrBlank() && !userId.isNullOrBlank()
        // The cached profile is only filled once Home loads it, so it must not decide whether the user is logged in.
        // Profile details left over from a different account are dropped; Home fetches the right ones.
        val cachedDetailsId = storage.getUserDetails()?.id
        if (loggedIn && cachedDetailsId != null && cachedDetailsId != userId) {
            storage.clearUserDetails()
        }
        installSplashScreen()

        // Android 13+: the daily artwork notification is dropped silently without this grant
        requestNotificationPermissionIfNeeded()

        // Shared-artwork link: artistry://artwork/<id> opens that artwork's detail page
        deepLinkArtwork.value = intent?.data
            ?.takeIf { it.scheme == "artistry" && it.host == "artwork" }
            ?.lastPathSegment
        forceSignup.value = intent?.getBooleanExtra("force_signup", false) == true
        ReviewPrompt.maybeRequestReview(this, storage)

        // A chat notification opens the conversation. Only a fresh launch reads it: after a rotation or process
        // death the back stack (possibly already on that chat) is restored instead.
        if (savedInstanceState == null && handleChatIntent(intent) && !isTaskRoot) {
            // The app was already open underneath (MainActivity uses the standard launch mode): let that copy,
            // which is now collecting ChatDeepLink.pendingPeer, open the chat instead of starting a second app.
            forwardedChatDeepLink = true
            finish()
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            return
        }

        setContent {
            // Guests browse art without an account; sign-up only appears when they
            // try to like, comment, follow or chat (GuestGate sets force_signup)
            val startDestination = when {
                loggedIn -> Screens.Home.route
                forceSignup.value -> Screens.Signup.route
                else -> {
                    storage.clearSharedPref()
                    Screens.Home.route
                }
            }
            Log.d("TAG", "onCreate: $userId $cachedDetailsId $startDestination")
            TempleteTheme {
                // Debug builds only: after a crash, show the saved stack trace once so it can be shared back
                val pendingCrash = androidx.compose.runtime.remember {
                    androidx.compose.runtime.mutableStateOf(DebugCrashCapture.pending(this@MainActivity))
                }
                pendingCrash.value?.let { report ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {
                            DebugCrashCapture.clear(this@MainActivity)
                            pendingCrash.value = null
                        },
                        title = { androidx.compose.material3.Text("Debug: last crash") },
                        text = {
                            Column(modifier = Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                                androidx.compose.material3.Text(report.take(4000))
                            }
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = {
                                DebugCrashCapture.share(this@MainActivity, report)
                            }) { androidx.compose.material3.Text("Share") }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(onClick = {
                                DebugCrashCapture.clear(this@MainActivity)
                                pendingCrash.value = null
                            }) { androidx.compose.material3.Text("Dismiss") }
                        }
                    )
                }
//                WindowCompat.setDecorFitsSystemWindows(window, false)
                Surface(modifier = Modifier.fillMaxSize()) {
                    // Android 15+ draws apps edge-to-edge; keep every screen clear of the status and navigation bars
                    Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
                        // "Tap to return to call" while a call goes on behind the app; no room taken otherwise
                        ReturnToCallBar(callManager = callManager)
                        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                            Navigation(startDestination , this@MainActivity, deepLinkArtwork.value)
                        }
                    }
                }
            }
        }
    }

    // A chat notification tapped while this activity is running (singleTop launch or CLEAR_TOP | SINGLE_TOP flags)
    private val notificationsRequestCode = 4101

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        ActivityCompat.requestPermissions(
            this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationsRequestCode
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleChatIntent(intent)
        // Shared-artwork link tapped while the app was already open
        intent.data
            ?.takeIf { it.scheme == "artistry" && it.host == "artwork" }
            ?.lastPathSegment
            ?.let { deepLinkArtwork.value = it }
        // GuestGate sends guests here when they tap like/comment/follow/chat
        if (intent.getBooleanExtra("force_signup", false)) {
            forceSignup.value = true
        }
    }

    // Publishes the peer of a tapped chat notification; Home opens the thread and clears it. Returns true if the
    // intent carried one for a logged-in user.
    private fun handleChatIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        // Reopened from Recents: the notification was already handled when it was tapped
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false
        val peer = intent.getStringExtra(ChatDeepLink.EXTRA_PEER)?.trim()
        if (peer.isNullOrEmpty()) return false
        intent.removeExtra(ChatDeepLink.EXTRA_PEER)
        val storage = SecureStorage(this)
        val me = storage.getUserId()
        // Logged out (e.g. an old notification after logout): ignore, it must not open a chat for the next account
        if (storage.getToken().isNullOrBlank() || me.isNullOrBlank() || peer == me) return false
        ChatDeepLink.pendingPeer.value = peer
        return true
    }

    fun getImageCropper(): ImageCropper = imageCropper
    fun getGalleryLauncher(): GalleryLauncher = galleryLauncher
    override fun onDestroy() {
        super.onDestroy()
        if (!forwardedChatDeepLink) {
            TrackEvents(this).trackAppClosed()
        }
    }
}
