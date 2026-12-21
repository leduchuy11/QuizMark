package com.example.quizmark.data.repository

import androidx.annotation.StringRes
import com.example.quizmark.R
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import javax.inject.Inject


// Lớp chứa các trạng thái của luồng đăng nhập
sealed class AuthState {
    object Idle : AuthState()
    object Loading : AuthState()
    object Success : AuthState()
    data class AccountDisabled(val reason: String? = null) : AuthState()
    data class Error(@param:StringRes val message: Int) : AuthState()
}

interface AuthRepository {
    suspend fun login(email: String, pass: String): AuthState
    suspend fun register(email: String, pass: String): AuthState
    suspend fun resetPassword(email: String): AuthState
    suspend fun loginWithGoogle(idToken: String): AuthState
}

internal fun isAccountDisabledError(error: Throwable): Boolean {
    if (error is FirebaseAuthInvalidUserException && error.errorCode == "ERROR_USER_DISABLED") {
        return true
    }
    if (error is FirebaseAuthException && error.errorCode == "ERROR_USER_DISABLED") {
        return true
    }
    val msg = error.message.orEmpty()
    return msg.contains("USER_DISABLED", ignoreCase = true) ||
        msg.contains("account has been disabled", ignoreCase = true)
}

class AuthRepositoryImpl @Inject constructor(
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore
) : AuthRepository {

    private suspend fun checkFirestoreLockReason(uid: String?): Pair<Boolean, String?> {
        if (uid.isNullOrBlank()) return false to null
        return try {
            val snap = firestore.collection("users").document(uid).get().await()
            val isDisabled = snap.getBoolean("disabled") == true
            val reason = snap.getString("disabledReason")?.trim()?.takeIf { it.isNotEmpty() }
            isDisabled to reason
        } catch (_: Exception) {
            false to null
        }
    }

    override suspend fun login(email: String, pass: String): AuthState {
        return try {
            val result = auth.signInWithEmailAndPassword(email, pass).await()
            val user = result.user
            val (isLocked, reason) = checkFirestoreLockReason(user?.uid)
            if (isLocked) {
                auth.signOut()
                return AuthState.AccountDisabled(reason)
            }
            // Kiểm tra xem email đã được bấm link xác thực chưa
            if (user?.isEmailVerified == true) {
                AuthState.Success
            } else {
                auth.signOut()
                AuthState.Error(R.string.email_not_verified)
            }
        } catch (e: Exception) {
            if (isAccountDisabledError(e)) {
                AuthState.AccountDisabled(null)
            } else {
                AuthState.Error(R.string.login_failed)
            }
        }
    }

    override suspend fun register(email: String, pass: String): AuthState {
        return try {
            val result = auth.createUserWithEmailAndPassword(email, pass).await()
            result.user?.sendEmailVerification()?.await()
            auth.signOut()
            AuthState.Success
        } catch (e: Exception) {
            AuthState.Error(R.string.register_failed)
        }
    }

    override suspend fun resetPassword(email: String): AuthState {
        return try {
            auth.sendPasswordResetEmail(email).await()
            AuthState.Success
        } catch (e: FirebaseAuthInvalidUserException) {
            AuthState.Error(R.string.email_not_found)
        } catch (e: Exception) {
            AuthState.Error(R.string.reset_password_failed)
        }
    }

    override suspend fun loginWithGoogle(idToken: String): AuthState {
        return try {
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            val result = auth.signInWithCredential(credential).await()
            val (isLocked, reason) = checkFirestoreLockReason(result.user?.uid)
            if (isLocked) {
                auth.signOut()
                return AuthState.AccountDisabled(reason)
            }
            AuthState.Success
        } catch (e: Exception) {
            if (isAccountDisabledError(e)) {
                AuthState.AccountDisabled(null)
            } else {
                AuthState.Error(R.string.login_failed)
            }
        }
    }
}