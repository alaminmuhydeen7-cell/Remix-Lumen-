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

private const val MAX_PLANNER_TITLE_LEN = 120
private const val MAX_PLANNER_NOTES_LEN = 500
private const val MAX_PLANNER_DATE_LEN = 40
private const val MAX_PLANNER_TIME_LEN = 20

data class PlannerDraft(
    val kind: PlannerKind,
    val title: String,
    val notes: String = "",
    val dateLabel: String = "",
    val timeLabel: String = "",
    val priority: PlannerPriority = PlannerPriority.MEDIUM,
    val progress: Long = 0L,
)

class PlannerRepository(private val db: FirebaseFirestore) {

    private val auth = Firebase.auth

    private fun requireAuthorizedUser(expectedUserId: String): String {
        val currentUid = auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google to access your planner.")
        check(currentUid == expectedUserId) { "Active account changed. Please retry." }
        return currentUid
    }

    private fun plannerCol(userId: String) =
        db.collection("users").document(userId).collection("plannerItems")

    fun observePlannerItems(userId: String): Flow<List<PlannerItem>> = flow {
        val path = "users/$userId/plannerItems"
        emitAll(
            plannerCol(userId)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        PlannerItem::class.java,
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

    suspend fun addItem(userId: String, draft: PlannerDraft): Result<String> {
        val docRef = plannerCol(userId).document()
        return try {
            val uid = requireAuthorizedUser(userId)
            val safeTitle = draft.title.trim().take(MAX_PLANNER_TITLE_LEN)
            require(safeTitle.isNotEmpty()) { "Title cannot be blank." }
            val payload = mapOf(
                "userId" to uid,
                "kind" to draft.kind.name,
                "title" to safeTitle,
                "notes" to draft.notes.trim().take(MAX_PLANNER_NOTES_LEN),
                "dateLabel" to draft.dateLabel.trim().take(MAX_PLANNER_DATE_LEN),
                "timeLabel" to draft.timeLabel.trim().take(MAX_PLANNER_TIME_LEN),
                "priority" to draft.priority.name,
                "completed" to false,
                "progress" to draft.progress.coerceIn(0L, 100L),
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

    suspend fun addItemsBatch(userId: String, drafts: List<PlannerDraft>): Result<Int> {
        val col = plannerCol(userId)
        return try {
            val uid = requireAuthorizedUser(userId)
            val valid = drafts.filter { it.title.isNotBlank() }.take(15)
            if (valid.isEmpty()) return Result.success(0)
            val batch = db.batch()
            valid.forEach { draft ->
                val docRef = col.document()
                batch.set(
                    docRef,
                    mapOf(
                        "userId" to uid,
                        "kind" to draft.kind.name,
                        "title" to draft.title.trim().take(MAX_PLANNER_TITLE_LEN),
                        "notes" to draft.notes.trim().take(MAX_PLANNER_NOTES_LEN),
                        "dateLabel" to draft.dateLabel.trim().take(MAX_PLANNER_DATE_LEN),
                        "timeLabel" to draft.timeLabel.trim().take(MAX_PLANNER_TIME_LEN),
                        "priority" to draft.priority.name,
                        "completed" to false,
                        "progress" to draft.progress.coerceIn(0L, 100L),
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                )
            }
            batch.commit().await()
            Result.success(valid.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, col.path)
            Result.failure(e)
        }
    }

    suspend fun toggleCompleted(userId: String, item: PlannerItem): Result<Unit> {
        val docRef = plannerCol(userId).document(item.id)
        return try {
            requireAuthorizedUser(userId)
            val nextDone = !item.completed
            val nextProgress = if (nextDone) 100L else if (item.progress == 100L) 0L else item.progress
            docRef.update(
                mapOf(
                    "completed" to nextDone,
                    "progress" to nextProgress,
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

    suspend fun updateProgress(userId: String, itemId: String, progress: Long): Result<Unit> {
        val docRef = plannerCol(userId).document(itemId)
        return try {
            requireAuthorizedUser(userId)
            val clamped = progress.coerceIn(0L, 100L)
            docRef.update(
                mapOf(
                    "progress" to clamped,
                    "completed" to (clamped >= 100L),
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

    suspend fun deleteItem(userId: String, itemId: String): Result<Unit> {
        val docRef = plannerCol(userId).document(itemId)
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
}
