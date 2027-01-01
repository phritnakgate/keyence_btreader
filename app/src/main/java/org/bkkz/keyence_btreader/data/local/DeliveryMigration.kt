package org.bkkz.keyence_btreader.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val MIGRATION_1_2 =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN deliveryTransport TEXT")
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN deliveryState TEXT NOT NULL DEFAULT 'READY'")
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN retryCount INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN lastAttemptAt INTEGER")
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN nextRetryAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN lastError TEXT")
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN readerIdSnapshot TEXT")
            db.execSQL("ALTER TABLE BarcodeLog ADD COLUMN inFlightUntil INTEGER")
            // V1 has no attempt timestamp. Allow a full ACK window before retrying a sent row.
            db.execSQL(
                "UPDATE BarcodeLog SET deliveryState = 'AWAITING_ACK', nextRetryAt = ? WHERE status = 1",
                arrayOf<Any>(System.currentTimeMillis() + 30_000L),
            )
            db.execSQL("UPDATE BarcodeLog SET inFlightUntil = nextRetryAt WHERE status = 1")
            db.execSQL("UPDATE BarcodeLog SET deliveryState = 'DELIVERED' WHERE status = 2")
        }
    }
