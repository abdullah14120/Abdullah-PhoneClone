package com.abdullah.phoneclone.core.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TransferSessionEntity::class,
        CompletedTransferItemEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class PhoneCloneDatabase : RoomDatabase() {

    abstract fun transferDao(): TransferDao

    companion object {
        @Volatile
        private var INSTANCE: PhoneCloneDatabase? = null

        fun getInstance(context: Context): PhoneCloneDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PhoneCloneDatabase::class.java,
                    "phone_clone.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
