package com.wallpaperhub.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Only rules which actually determine the materialized traversal belong here. */
@Entity(tableName = "plan_rules")
data class PlanRules(
    @PrimaryKey val id: Int = 1,
    val mode: String,
    val reversed: Boolean,
    val weighted: Boolean,
    val weight: Int,
)

@Entity(tableName = "mixes")
data class MixEntity(
    @PrimaryKey val id: String,
    val name: String,
    val savedAt: Long,
    val token: String,
)

/**
 * A mix is a saved membership, not a second playlist or a copy of media. A removed media ID
 * intentionally survives as a tombstone. A later import at the same URI must not inherit it.
 */
@Entity(
    tableName = "mix_members", primaryKeys = ["mixId", "mediaId"],
    foreignKeys = [ForeignKey(entity = MixEntity::class, parentColumns = ["id"],
        childColumns = ["mixId"], onDelete = ForeignKey.CASCADE)],
)
data class MixMember(val mixId: String, val mediaId: String)

data class MixSummary(
    val id: String, val name: String, val token: String, val total: Int,
)

@Dao
interface MixDao {
    @Query("SELECT * FROM plan_rules WHERE id = 1")
    suspend fun rules(): PlanRules?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRules(value: PlanRules)

    @Query("""SELECT id, name, token, (SELECT COUNT(*) FROM mix_members WHERE mixId=mixes.id) AS total
        FROM mixes ORDER BY (id='previous') DESC, savedAt DESC, id""")
    fun observe(): Flow<List<MixSummary>>

    @Query("SELECT * FROM mixes WHERE id = :id")
    suspend fun find(id: String): MixEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM mixes WHERE name = :name COLLATE NOCASE)")
    suspend fun hasName(name: String): Boolean

    @Insert
    suspend fun insert(mix: MixEntity)

    @Insert
    suspend fun insertMembers(members: List<MixMember>)

    @Query("SELECT mediaId FROM mix_members WHERE mixId=:id ORDER BY mediaId")
    suspend fun ids(id: String): List<String>

    @Query("DELETE FROM mixes WHERE id=:id AND token=:token")
    suspend fun forget(id: String, token: String): Int
}
