package dev.delivrous.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        SourceEntity::class,
        AppEntity::class,
        PinEntity::class,
        ReleaseEntity::class,
        AssetEntity::class,
        QueueEntity::class,
        EtagEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class DelivrousDatabase : RoomDatabase() {
    abstract fun sources(): SourceDao

    abstract fun apps(): AppDao

    abstract fun pins(): PinDao

    abstract fun releases(): ReleaseDao

    abstract fun queue(): QueueDao

    abstract fun etags(): EtagDao

    companion object {
        fun open(context: Context): DelivrousDatabase =
            Room.databaseBuilder(context, DelivrousDatabase::class.java, "delivrous.db").build()
    }
}
