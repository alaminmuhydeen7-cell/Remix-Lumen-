package com.example.data

import com.example.core.OperationType
import com.example.core.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

private const val MAX_MEMORY_CONTENT_LEN = 300
private const val MAX_PREFERRED_LANG_LEN = 40
private const val MAX_CODING_STACK_LEN = 160
private const val MAX_RESPONSE_STYLE_LEN = 160
private const val PREFERENCES_DOC_ID = "profile"

class MemoryRepository(private val db: FirebaseFirestore) {

    private val auth = Firebase.auth

    private fun requireAuthorizedUser(expectedUserId: String): String {
        val currentUid = auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google to access your memories.")
        check(currentUid == expectedUserId) { "Active account changed. Please retry." }
        return currentUid
    }

    private fun memoriesCol(userId: String) =
        db.collection("users").document(userId).collection("memories")

    private fun preferencesDoc(userId: String) =
        db.collection("users").document(userId).collection("preferences").document(PREFERENCES_DOC_ID)

    fun observeMemories(userId: String): Flow<List<UserMemory>> = flow {
        val path = "users/$userId/memories"
        emitAll(
            memoriesCol(userId)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        UserMemory::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                },
        )
    }

    fun observePreferences(userId: String): Flow<UserPreferences> = flow {
        val path = "users/$userId/preferences/$PREFERENCES_DOC_ID"
        emitAll(
            preferencesDoc(userId)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserPreferences::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        ) ?: UserPreferences(userId = userId)
                    } else {
                        UserPreferences(userId = userId)
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                },
        )
    }

    suspend fun addMemory(
        userId: String,
        content: String,
        category: MemoryCategory,
        source: MemorySource,
    ): Result<String> {
        val docRef = memoriesCol(userId).document()
        return try {
            val uid = requireAuthorizedUser(userId)
            val safeContent = content.trim().take(MAX_MEMORY_CONTENT_LEN)
            require(safeContent.isNotEmpty()) { "Memory cannot be empty." }
            val payload = mapOf(
                "userId" to uid,
                "content" to safeContent,
                "category" to category.name,
                "source" to source.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun updateMemory(
        userId: String,
        memoryId: String,
        content: String,
        category: MemoryCategory,
    ): Result<Unit> {
        val docRef = memoriesCol(userId).document(memoryId)
        return try {
            requireAuthorizedUser(userId)
            val safeContent = content.trim().take(MAX_MEMORY_CONTENT_LEN)
            require(safeContent.isNotEmpty()) { "Memory cannot be empty." }
            docRef.update(
                mapOf(
                    "content" to safeContent,
                    "category" to category.name,
                    "source" to MemorySource.MANUAL.name,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteMemory(userId: String, memoryId: String): Result<Unit> {
        val docRef = memoriesCol(userId).document(memoryId)
        return try {
            requireAuthorizedUser(userId)
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun savePreferences(
        userId: String,
        preferences: UserPreferences,
    ): Result<Unit> {
        val docRef = preferencesDoc(userId)
        return try {
            val uid = requireAuthorizedUser(userId)
            val safeLanguage = preferences.preferredLanguage.trim()
                .ifEmpty { "English" }
                .take(MAX_PREFERRED_LANG_LEN)
            val safeStack = preferences.codingStack.trim().take(MAX_CODING_STACK_LEN)
            val safeStyle = preferences.responseStyle.trim().take(MAX_RESPONSE_STYLE_LEN)

            val existing = docRef.get().await()
            if (existing.exists()) {
                docRef.update(
                    mapOf(
                        "preferredLanguage" to safeLanguage,
                        "codingStack" to safeStack,
                        "responseStyle" to safeStyle,
                        "memoryEnabled" to preferences.memoryEnabled,
                        "autoSaveMemories" to preferences.autoSaveMemories,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "preferredLanguage" to safeLanguage,
                        "codingStack" to safeStack,
                        "responseStyle" to safeStyle,
                        "memoryEnabled" to preferences.memoryEnabled,
                        "autoSaveMemories" to preferences.autoSaveMemories,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }
}
