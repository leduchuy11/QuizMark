package com.example.quizmark

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.quizmark.data.repository.isAccountDisabledError
import com.example.quizmark.ui.auth.AccountDisabledDialog
import com.example.quizmark.ui.auth.ForgotPasswordScreen
import com.example.quizmark.ui.auth.LoginScreen
import com.example.quizmark.ui.auth.RegisterScreen
import com.example.quizmark.ui.main.MainScreen
import com.example.quizmark.ui.theme.QuizMarkTheme
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestore
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

private data class LockedAccountState(val reason: String? = null)

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject
    lateinit var auth: FirebaseAuth

    @Inject
    lateinit var firestore: FirebaseFirestore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            QuizMarkTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()

                    val currentUser = auth.currentUser
                    val startDest = if (currentUser != null && currentUser.isEmailVerified) {
                        "main"
                    } else {
                        "login"
                    }

                    NavHost(navController = navController, startDestination = startDest) {

                        composable("login") {
                            LoginScreen(
                                onNavigateToRegister = { navController.navigate("register") },
                                onNavigateToForgotPassword = { navController.navigate("forgot_password") },
                                onLoginSuccess = {
                                    navController.navigate("main") {
                                        popUpTo("login") { inclusive = true }
                                    }
                                }
                            )
                        }

                        composable("register") {
                            RegisterScreen(
                                onNavigateToLogin = { navController.popBackStack() },
                                onRegisterSuccess = { navController.popBackStack() }
                            )
                        }

                        composable("forgot_password") {
                            ForgotPasswordScreen(
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable("main") {
                            AccountLockGuard(
                                auth = auth,
                                firestore = firestore,
                                onForceLogoutToLogin = {
                                    auth.signOut()
                                    navController.navigate("login") {
                                        popUpTo("main") { inclusive = true }
                                    }
                                }
                            ) {
                                MainScreen(
                                    onNavigateToLogin = {
                                        navController.navigate("login") {
                                            popUpTo("main") { inclusive = true }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountLockGuard(
    auth: FirebaseAuth,
    firestore: FirebaseFirestore,
    onForceLogoutToLogin: () -> Unit,
    content: @Composable () -> Unit
) {
    val currentUser = auth.currentUser
    val uid = currentUser?.uid
    var lockedState by remember(uid) { mutableStateOf<LockedAccountState?>(null) }

    // 1. Lắng nghe real-time cờ disabled trên Firestore users/{uid} (< 1 giây khi Admin bấm Khóa)
    DisposableEffect(uid) {
        if (uid.isNullOrBlank()) {
            onDispose { }
        } else {
            val registration = firestore
                .collection("users")
                .document(uid)
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot != null && snapshot.getBoolean("disabled") == true) {
                        val reason = snapshot.getString("disabledReason")?.trim()?.takeIf { it.isNotEmpty() }
                        lockedState = LockedAccountState(reason = reason)
                    }
                }
            onDispose { registration.remove() }
        }
    }

    // 2. Xác thực lại trạng thái Firebase Auth lúc vào màn chính (bắt cả trường hợp khóa trực tiếp trên Firebase Console)
    LaunchedEffect(uid) {
        if (currentUser != null) {
            try {
                currentUser.reload().await()
                currentUser.getIdToken(true).await()
            } catch (e: Exception) {
                val isRevokedOrDisabled = isAccountDisabledError(e) ||
                    (e is FirebaseAuthException && (
                        e.errorCode == "ERROR_USER_DISABLED" ||
                            e.errorCode == "ERROR_USER_TOKEN_EXPIRED" ||
                            e.errorCode == "ERROR_USER_NOT_FOUND"
                        ))
                if (isRevokedOrDisabled && lockedState == null) {
                    lockedState = LockedAccountState(reason = null)
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()

        val activeLock = lockedState
        if (activeLock != null) {
            // Lớp phủ chặn toàn bộ thao tác chạm vào màn hình bên dưới
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { /* Chặn tương tác */ }
            )
            AccountDisabledDialog(
                isBlockingSession = true,
                reason = activeLock.reason,
                onConfirm = {
                    lockedState = null
                    onForceLogoutToLogin()
                }
            )
        }
    }
}
