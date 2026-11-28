package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
interface EntryDraftDao {
    @Upsert
    suspend fun upsertDraft(draft: EntryDraftEntity)

    @Insert
    suspend fun insertDraftItems(items: List<EntryDraftItemEntity>)

    @Query("DELETE FROM entry_draft_items WHERE draft_id = :draftId")
    suspend fun deleteDraftItemsForDraft(draftId: String)

    @Transaction
    @Query("SELECT * FROM entry_drafts WHERE id = :draftId")
    suspend fun getDraftWithItems(draftId: String): EntryDraftWithItems?

    @Query("DELETE FROM entry_drafts WHERE id = :draftId")
    suspend fun deleteDraft(draftId: String)

    @Query("DELETE FROM entry_drafts WHERE updated_at <= :cutoffMillis")
    suspend fun deleteDraftsUpdatedBefore(cutoffMillis: Long): Int
}
