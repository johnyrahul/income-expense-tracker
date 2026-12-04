package dev.expensetracker.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [Account::class, Txn::class, MerchantRule::class], version = 2, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun txnDao(): TxnDao
    abstract fun merchantRuleDao(): MerchantRuleDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "expense-tracker.db")
                // v1 was the skeleton placeholder table; nothing real to keep.
                .fallbackToDestructiveMigrationFrom(1)
                .build()
    }
}
