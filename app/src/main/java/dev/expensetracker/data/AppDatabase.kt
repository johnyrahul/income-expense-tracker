package dev.expensetracker.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [Account::class, Txn::class, MerchantRule::class, AccountAlias::class, DeletedSource::class, Budget::class, SourceMatch::class, ReadEmail::class, CardStatement::class, AiCheck::class], version = 14, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun txnDao(): TxnDao
    abstract fun merchantRuleDao(): MerchantRuleDao
    abstract fun budgetDao(): BudgetDao
    abstract fun statementDao(): StatementDao
    abstract fun aiCheckDao(): AiCheckDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "expense-tracker.db")
                // v1 was the skeleton placeholder table; nothing real to keep.
                .fallbackToDestructiveMigrationFrom(1)
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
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

        /**
         * v5 remembers which categories the user chose (never re-guessed) and which messages'
         * transactions they deleted (never re-imported). Keeps all existing data; manual entries
         * and imported backups count as the user's choice.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `userSet` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `transactions` SET `userSet` = 1 WHERE `source` IN ('MANUAL', 'IMPORT')")
                db.execSQL("CREATE TABLE IF NOT EXISTS `deleted_sources` (`sourceKey` TEXT NOT NULL, PRIMARY KEY(`sourceKey`))")
            }
        }

        /** v6 adds monthly budgets per category. Keeps all existing data. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `budgets` (`month` TEXT NOT NULL, `category` TEXT NOT NULL, " +
                        "`amountPaise` INTEGER NOT NULL, PRIMARY KEY(`month`, `category`))",
                )
            }
        }

        /** v7 records messages that matched a payment already seen from another source. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `source_matches` (`sourceKey` TEXT NOT NULL, `txnId` INTEGER NOT NULL, " +
                        "`source` TEXT NOT NULL, PRIMARY KEY(`sourceKey`))",
                )
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `read_emails` (`sourceKey` TEXT NOT NULL, `readAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`sourceKey`))",
                )
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `source_matches` ADD COLUMN `text` TEXT NOT NULL DEFAULT ''")
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `merchantSet` INTEGER NOT NULL DEFAULT 0")
            }
        }
        /** v12 adds a per-account default category for spends (e.g. a fuel card's spends are Fuel). */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `defaultCategory` TEXT")
            }
        }
        /** v13 keeps the text of each email read, so parser fixes re-read it without downloading it. */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `read_emails` ADD COLUMN `subject` TEXT")
                db.execSQL("ALTER TABLE `read_emails` ADD COLUMN `sender` TEXT")
                db.execSQL("ALTER TABLE `read_emails` ADD COLUMN `receivedAt` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `read_emails` ADD COLUMN `body` TEXT")
            }
        }
        /** v14 adds what the on-device AI suggested for a transaction. */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ai_checks` (`txnId` INTEGER NOT NULL, `verdict` TEXT NOT NULL, " +
                        "`reason` TEXT NOT NULL, `category` TEXT, `held` INTEGER NOT NULL DEFAULT 0, " +
                        "`settled` INTEGER NOT NULL DEFAULT 0, `checkedAt` INTEGER NOT NULL, PRIMARY KEY(`txnId`), " +
                        "FOREIGN KEY(`txnId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
            }
        }
        /** v11 adds credit card statements (bills), read from statement emails. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `card_statements` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`sourceKey` TEXT NOT NULL, `accountId` INTEGER, `bank` TEXT NOT NULL, `last4` TEXT NOT NULL, " +
                        "`statementDate` INTEGER NOT NULL, `dueDate` INTEGER, `totalDuePaise` INTEGER, `rawText` TEXT NOT NULL, " +
                        "`userPaid` INTEGER NOT NULL DEFAULT 0, `userTotalPaise` INTEGER, " +
                        "`notifiedBefore` INTEGER NOT NULL DEFAULT 0, `notifiedDue` INTEGER NOT NULL DEFAULT 0)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_card_statements_sourceKey` ON `card_statements` (`sourceKey`)")
            }
        }
    }
}
