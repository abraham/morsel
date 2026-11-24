package fyi.morsel.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object MorselDatabaseMigrations {
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `items` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `uuid` TEXT NOT NULL,
                    `type` TEXT NOT NULL DEFAULT 'FOOD',
                    `description` TEXT NOT NULL,
                    `consumed_at` INTEGER NOT NULL,
                    `location_label` TEXT,
                    `location_address` TEXT,
                    `location_latitude` REAL,
                    `location_longitude` REAL,
                    `location_osm_type` TEXT,
                    `location_osm_id` INTEGER,
                    `location_source` TEXT,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_items_uuid` ON `items` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `idx_items_consumed_at` ON `items` (`consumed_at`)")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_items_type_consumed_at` ON `items` (`type`, `consumed_at`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `item_photos` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `item_id` INTEGER NOT NULL,
                    `file_name` TEXT NOT NULL,
                    `position` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    FOREIGN KEY(`item_id`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `idx_item_photos_item_id` ON `item_photos` (`item_id`)")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_item_photos_file_name` ON `item_photos` (`file_name`)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_item_photos_item_id_position` " +
                    "ON `item_photos` (`item_id`, `position`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `item_drafts` (
                    `id` TEXT NOT NULL,
                    `item_id` INTEGER,
                    `type` TEXT NOT NULL DEFAULT 'FOOD',
                    `description` TEXT NOT NULL,
                    `consumed_at` INTEGER NOT NULL,
                    `initial_consumed_at` INTEGER NOT NULL,
                    `location_label` TEXT,
                    `location_address` TEXT,
                    `location_latitude` REAL,
                    `location_longitude` REAL,
                    `location_osm_type` TEXT,
                    `location_osm_id` INTEGER,
                    `location_source` TEXT,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `idx_item_drafts_updated_at` ON `item_drafts` (`updated_at`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `saved_places` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `label` TEXT NOT NULL,
                    `address` TEXT,
                    `latitude` REAL,
                    `longitude` REAL,
                    `osm_type` TEXT,
                    `osm_id` INTEGER,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_saved_places_updated_at` ON `saved_places` (`updated_at`)"
            )

            db.execSQL(
                """
                INSERT INTO `items` (
                    `id`, `uuid`, `type`, `description`, `consumed_at`, `created_at`, `updated_at`
                )
                SELECT
                    `id`,
                    lower(
                        hex(randomblob(4)) || '-' ||
                        hex(randomblob(2)) || '-4' ||
                        substr(hex(randomblob(2)), 2) || '-' ||
                        substr('89ab', (random() & 3) + 1, 1) ||
                        substr(hex(randomblob(2)), 2) || '-' ||
                        hex(randomblob(6))
                    ),
                    'FOOD',
                    `description`,
                    `eaten_at`,
                    `created_at`,
                    `updated_at`
                FROM `meals`
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT INTO `item_photos` (`id`, `item_id`, `file_name`, `position`, `created_at`)
                SELECT `id`, `meal_id`, `file_name`, `position`, `created_at`
                FROM `meal_photos`
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT INTO `item_drafts` (
                    `id`, `item_id`, `type`, `description`, `consumed_at`, `initial_consumed_at`, `updated_at`
                )
                SELECT `id`, `meal_id`, 'FOOD', `description`, `eaten_at`, `initial_eaten_at`, `updated_at`
                FROM `meal_drafts`
                """.trimIndent()
            )

            db.execSQL("DROP TABLE `meal_photos`")
            db.execSQL("DROP TABLE `meal_drafts`")
            db.execSQL("DROP TABLE `meals`")
        }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `entries` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `uuid` TEXT NOT NULL,
                    `slot` TEXT,
                    `consumed_at` INTEGER NOT NULL,
                    `location_label` TEXT,
                    `location_address` TEXT,
                    `location_latitude` REAL,
                    `location_longitude` REAL,
                    `location_osm_type` TEXT,
                    `location_osm_id` INTEGER,
                    `location_source` TEXT,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_entries_uuid` ON `entries` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `idx_entries_consumed_at` ON `entries` (`consumed_at`)")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_entries_slot_consumed_at` " +
                    "ON `entries` (`slot`, `consumed_at`)"
            )

            db.execSQL(
                """
                INSERT INTO `entries` (
                    `id`, `uuid`, `slot`, `consumed_at`,
                    `location_label`, `location_address`, `location_latitude`, `location_longitude`,
                    `location_osm_type`, `location_osm_id`, `location_source`,
                    `created_at`, `updated_at`
                )
                SELECT
                    `id`,
                    lower(
                        hex(randomblob(4)) || '-' ||
                        hex(randomblob(2)) || '-4' ||
                        substr(hex(randomblob(2)), 2) || '-' ||
                        substr('89ab', (random() & 3) + 1, 1) ||
                        substr(hex(randomblob(2)), 2) || '-' ||
                        hex(randomblob(6))
                    ),
                    NULL,
                    `consumed_at`,
                    `location_label`, `location_address`, `location_latitude`, `location_longitude`,
                    `location_osm_type`, `location_osm_id`, `location_source`,
                    `created_at`, `updated_at`
                FROM `items`
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `items_v3` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `uuid` TEXT NOT NULL,
                    `entry_id` INTEGER NOT NULL,
                    `position` INTEGER NOT NULL,
                    `type` TEXT NOT NULL DEFAULT 'FOOD',
                    `origin` TEXT,
                    `description` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    FOREIGN KEY(`entry_id`) REFERENCES `entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO `items_v3` (
                    `id`, `uuid`, `entry_id`, `position`, `type`, `origin`, `description`, `created_at`, `updated_at`
                )
                SELECT `id`, `uuid`, `id`, 0, `type`, NULL, `description`, `created_at`, `updated_at`
                FROM `items`
                """.trimIndent()
            )

            // Stage item_photos without FKs while rebuilding items so PRAGMA foreign_keys = ON never cascades.
            db.execSQL(
                """
                CREATE TABLE `item_photos_backup` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `item_id` INTEGER NOT NULL,
                    `file_name` TEXT NOT NULL,
                    `position` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO `item_photos_backup` (`id`, `item_id`, `file_name`, `position`, `created_at`)
                SELECT `id`, `item_id`, `file_name`, `position`, `created_at`
                FROM `item_photos`
                """.trimIndent()
            )

            db.execSQL("DROP TABLE `item_photos`")
            db.execSQL("DROP TABLE `items`")
            db.execSQL("ALTER TABLE `items_v3` RENAME TO `items`")

            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_items_uuid` ON `items` (`uuid`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `idx_items_entry_id` ON `items` (`entry_id`)")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_items_entry_id_position` " +
                    "ON `items` (`entry_id`, `position`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_items_type_entry_id` ON `items` (`type`, `entry_id`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_items_origin_entry_id` ON `items` (`origin`, `entry_id`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `item_photos` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `item_id` INTEGER NOT NULL,
                    `file_name` TEXT NOT NULL,
                    `position` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    FOREIGN KEY(`item_id`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `idx_item_photos_item_id` ON `item_photos` (`item_id`)")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_item_photos_file_name` ON `item_photos` (`file_name`)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_item_photos_item_id_position` " +
                    "ON `item_photos` (`item_id`, `position`)"
            )
            db.execSQL(
                """
                INSERT INTO `item_photos` (`id`, `item_id`, `file_name`, `position`, `created_at`)
                SELECT `id`, `item_id`, `file_name`, `position`, `created_at`
                FROM `item_photos_backup`
                """.trimIndent()
            )
            db.execSQL("DROP TABLE `item_photos_backup`")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `entry_drafts` (
                    `id` TEXT NOT NULL,
                    `entry_id` INTEGER,
                    `slot` TEXT,
                    `consumed_at` INTEGER NOT NULL,
                    `initial_consumed_at` INTEGER NOT NULL,
                    `location_label` TEXT,
                    `location_address` TEXT,
                    `location_latitude` REAL,
                    `location_longitude` REAL,
                    `location_osm_type` TEXT,
                    `location_osm_id` INTEGER,
                    `location_source` TEXT,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_entry_drafts_updated_at` ON `entry_drafts` (`updated_at`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `entry_draft_items` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `draft_id` TEXT NOT NULL,
                    `item_id` INTEGER,
                    `position` INTEGER NOT NULL,
                    `type` TEXT NOT NULL DEFAULT 'FOOD',
                    `origin` TEXT,
                    `description` TEXT NOT NULL,
                    `photo_file_names` TEXT NOT NULL DEFAULT '',
                    FOREIGN KEY(`draft_id`) REFERENCES `entry_drafts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_entry_draft_items_draft_id` " +
                    "ON `entry_draft_items` (`draft_id`)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_entry_draft_items_draft_id_position` " +
                    "ON `entry_draft_items` (`draft_id`, `position`)"
            )

            db.execSQL(
                """
                INSERT INTO `entry_drafts` (
                    `id`, `entry_id`, `slot`, `consumed_at`, `initial_consumed_at`,
                    `location_label`, `location_address`, `location_latitude`, `location_longitude`,
                    `location_osm_type`, `location_osm_id`, `location_source`, `updated_at`
                )
                SELECT
                    `id`, `item_id`, NULL, `consumed_at`, `initial_consumed_at`,
                    `location_label`, `location_address`, `location_latitude`, `location_longitude`,
                    `location_osm_type`, `location_osm_id`, `location_source`, `updated_at`
                FROM `item_drafts`
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO `entry_draft_items` (
                    `draft_id`, `item_id`, `position`, `type`, `origin`, `description`, `photo_file_names`
                )
                SELECT `id`, `item_id`, 0, `type`, NULL, `description`, ''
                FROM `item_drafts`
                """.trimIndent()
            )
            db.execSQL("DROP TABLE `item_drafts`")
        }
    }

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `planned_entries` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `uuid` TEXT NOT NULL,
                    `batch_id` TEXT,
                    `planned_date` TEXT NOT NULL,
                    `slot` TEXT NOT NULL,
                    `planned_time` TEXT,
                    `status` TEXT NOT NULL DEFAULT 'PLANNED',
                    `logged_entry_id` INTEGER,
                    `logged_as_planned` INTEGER,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    FOREIGN KEY(`logged_entry_id`) REFERENCES `entries`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `idx_planned_entries_uuid` ON `planned_entries` (`uuid`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_planned_entries_date_status` " +
                    "ON `planned_entries` (`planned_date`, `status`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_planned_entries_batch_id` ON `planned_entries` (`batch_id`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_planned_entries_logged_entry_id` " +
                    "ON `planned_entries` (`logged_entry_id`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `planned_entry_items` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `planned_entry_id` INTEGER NOT NULL,
                    `position` INTEGER NOT NULL,
                    `type` TEXT NOT NULL DEFAULT 'FOOD',
                    `description` TEXT NOT NULL,
                    FOREIGN KEY(`planned_entry_id`) REFERENCES `planned_entries`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_planned_entry_items_entry_id` " +
                    "ON `planned_entry_items` (`planned_entry_id`)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_planned_entry_items_planned_entry_id_position` " +
                    "ON `planned_entry_items` (`planned_entry_id`, `position`)"
            )
        }
    }

    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `signal_events` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `event_type` TEXT NOT NULL,
                    `occurred_at` INTEGER NOT NULL,
                    `utc_offset_minutes` INTEGER NOT NULL,
                    `item_type` TEXT,
                    `entry_source` TEXT,
                    `slot_id` TEXT,
                    `duration_ms` INTEGER,
                    `count_value` INTEGER,
                    `bool_flag` INTEGER
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_signal_events_occurred_at` ON `signal_events` (`occurred_at`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_signal_events_type_occurred_at` " +
                    "ON `signal_events` (`event_type`, `occurred_at`)"
            )
        }
    }

    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `shopping_list_state` (
                    `id` INTEGER NOT NULL,
                    `source_plan_fingerprint` TEXT,
                    `source_meal_count` INTEGER NOT NULL DEFAULT 0,
                    `source_start_date` TEXT,
                    `source_end_date` TEXT,
                    `organizer_mode` TEXT NOT NULL DEFAULT 'DETERMINISTIC',
                    `generated_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `shopping_list_items` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `normalized_name` TEXT NOT NULL,
                    `category` TEXT NOT NULL DEFAULT 'OTHER',
                    `meal_count` INTEGER NOT NULL DEFAULT 1,
                    `is_checked` INTEGER NOT NULL DEFAULT 0,
                    `is_manual` INTEGER NOT NULL DEFAULT 0,
                    `position` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_shopping_list_items_checked_category_pos` " +
                    "ON `shopping_list_items` (`is_checked`, `category`, `position`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_shopping_list_items_normalized_name` " +
                    "ON `shopping_list_items` (`normalized_name`)"
            )
        }
    }

    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `goals` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `uuid` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `motivation_note` TEXT,
                    `category` TEXT NOT NULL,
                    `operator` TEXT NOT NULL,
                    `target_count` INTEGER NOT NULL,
                    `target_unit` TEXT NOT NULL,
                    `period` TEXT NOT NULL,
                    `origins_csv` TEXT,
                    `slot_id` TEXT,
                    `max_drift_minutes` INTEGER,
                    `cutoff_minute` INTEGER,
                    `max_window_minutes` INTEGER,
                    `keyword` TEXT,
                    `item_type_filter` TEXT,
                    `require_flag` INTEGER NOT NULL DEFAULT 0,
                    `start_date` TEXT NOT NULL,
                    `end_date` TEXT,
                    `status` TEXT NOT NULL DEFAULT 'ACTIVE',
                    `pinned_to_home` INTEGER NOT NULL DEFAULT 0,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_goals_uuid` ON `goals` (`uuid`)")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_goals_status_pinned` " +
                    "ON `goals` (`status`, `pinned_to_home`, `updated_at`)"
            )
        }
    }

    val MIGRATION_7_8: Migration = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `item_plate_overrides` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `item_id` INTEGER,
                    `planned_item_id` INTEGER,
                    `description_hash` TEXT NOT NULL,
                    `spans_json` TEXT NOT NULL,
                    `source` TEXT NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    FOREIGN KEY(`item_id`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`planned_item_id`) REFERENCES `planned_entry_items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `idx_item_plate_overrides_item_id` " +
                    "ON `item_plate_overrides` (`item_id`)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `idx_item_plate_overrides_planned_item_id` " +
                    "ON `item_plate_overrides` (`planned_item_id`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `phrase_plate_overrides` (
                    `normalized_phrase` TEXT NOT NULL,
                    `display_phrase` TEXT NOT NULL,
                    `categories_csv` TEXT NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`normalized_phrase`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_phrase_plate_overrides_updated_at` " +
                    "ON `phrase_plate_overrides` (`updated_at`)"
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_8
    )

    fun all(onMigrationStarted: () -> Unit = {}): Array<Migration> = ALL.map { delegate ->
        object : Migration(delegate.startVersion, delegate.endVersion) {
            override fun migrate(db: SupportSQLiteDatabase) {
                onMigrationStarted()
                delegate.migrate(db)
            }
        }
    }.toTypedArray()
}
