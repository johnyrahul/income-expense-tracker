package dev.expensetracker.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [Account::class, Txn::class, MerchantRule::class, AccountAlias::class], version = 4, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun txnDao(): TxnDao
    abstract fun merchantRuleDao(): MerchantRuleDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "expense-tracker.db")
                // v1 was the skeleton placeholder table; nothing real to keep.
                .fallbackToDestructiveMigrationFrom(1)
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                .build()

        /** v3 adds account aliases (for merged accounts) and savings accounts. Keeps all existing data. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `account_aliases` (`bank` TEXT NOT NULL, `last4` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `accountId` INTEGER NOT NULL, PRIMARY KEY(`bank`, `last4`, `kind`))",
                )
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `isSavings` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4 adds account ownership (mine / not mine). Keeps all existing data. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `ownership` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `accounts` SET `ownership` = 1 WHERE `kind` = 'CASH'")
            }
        }
    }
}
