package ru.platezhi2.app.data.db

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import android.content.Context

@Database(
    entities = [CardEntity::class, PaymentEntity::class],
    version = 5,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun cardDao(): CardDao

    abstract fun paymentDao(): PaymentDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        /**
         * Переход 4 → 5: устойчивые идентификаторы, время изменения и «надгробья»
         * удалений — всё, что нужно слиянию между устройствами.
         *
         * Раньше здесь стоял `fallbackToDestructiveMigration`, и обновление
         * приложения стирало все платежи. Теперь данные переносятся: существующие
         * карточки и оплаты получают номер, а временем изменения берётся их
         * время создания, чтобы они не выглядели «изменёнными только что».
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cards ADD COLUMN uid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cards ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "UPDATE cards SET uid = lower(hex(randomblob(16))) WHERE uid = ''"
                )

                db.execSQL("ALTER TABLE payments ADD COLUMN uid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE payments ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE payments ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "UPDATE payments SET uid = lower(hex(randomblob(16))) WHERE uid = ''"
                )
                db.execSQL("UPDATE payments SET updatedAt = createdAt WHERE updatedAt = 0")

                db.execSQL("CREATE INDEX IF NOT EXISTS index_cards_uid ON cards(uid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_payments_uid ON payments(uid)")
            }
        }

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "platezhi2.db"
                )
                    .addMigrations(MIGRATION_4_5)
                    // Базы версий 1–3 уже стирались прежним приложением: переносить
                    // из них нечего. Для версии 4 работает своя миграция выше.
                    .fallbackToDestructiveMigrationFrom(1, 2, 3)
                    .build()
                    .also { instance = it }
            }
    }
}
