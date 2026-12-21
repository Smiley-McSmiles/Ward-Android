package org.ward.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [AccountEntity::class, ContactEntity::class, ChatEntity::class, MessageEntity::class,
    DeviceEntity::class, ReceiptEntity::class, RequestEntity::class, PgpKeyEntity::class,
    MatrixRoomEntity::class, MatrixSpaceChildEntity::class, MatrixDeviceEntity::class,
    MatrixReactionEventEntity::class, MatrixReadReceiptEntity::class, MatrixPollVoteEntity::class], version = 9, exportSchema = true)
abstract class WardDatabase : RoomDatabase() {
    abstract fun dao(): WardDao
    companion object {
        @Volatile private var instance: WardDatabase? = null
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `pgp_keys` (
                    `accountId` INTEGER NOT NULL, `jid` TEXT NOT NULL, `fingerprint` TEXT NOT NULL,
                    `armored` TEXT NOT NULL, `name` TEXT NOT NULL, `trust` TEXT NOT NULL,
                    `announced` INTEGER NOT NULL, `firstSeen` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `jid`, `fingerprint`))""")
                // Older development builds may have missed the "open" column.
                var hasOpen = false
                db.query("PRAGMA table_info(chats)").use { c ->
                    val name = c.getColumnIndex("name")
                    while (c.moveToNext()) if (name >= 0 && c.getString(name) == "open") hasOpen = true
                }
                if (!hasOpen) db.execSQL("ALTER TABLE chats ADD COLUMN open INTEGER NOT NULL DEFAULT 1")
            }
        }
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE chats SET encryption = 'omemo' WHERE encryption = 'omemo2'")
            }
        }
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chats ADD COLUMN clearedAt INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `devices_new` (
                    `accountId` INTEGER NOT NULL, `jid` TEXT NOT NULL, `deviceId` INTEGER NOT NULL,
                    `fingerprint` TEXT NOT NULL, `label` TEXT NOT NULL, `trust` TEXT NOT NULL,
                    `active` INTEGER NOT NULL, `own` INTEGER NOT NULL, `thisDevice` INTEGER NOT NULL,
                    `versions` TEXT NOT NULL, `firstSeen` INTEGER NOT NULL, `lastUsed` INTEGER NOT NULL,
                    `kind` TEXT NOT NULL, `protocol` TEXT NOT NULL,
                    PRIMARY KEY(`accountId`, `jid`, `deviceId`, `protocol`))""")
                db.execSQL("""INSERT OR REPLACE INTO devices_new
                    (accountId, jid, deviceId, fingerprint, label, trust, active, own, thisDevice,
                     versions, firstSeen, lastUsed, kind, protocol)
                    SELECT accountId, jid, deviceId, fingerprint, label, trust, active, own, thisDevice,
                     versions, firstSeen, lastUsed, kind, 'omemo' FROM devices""")
                db.execSQL("DROP TABLE devices")
                db.execSQL("ALTER TABLE devices_new RENAME TO devices")
            }
        }
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM contacts WHERE accountId NOT IN (SELECT id FROM accounts)")
                db.execSQL("DELETE FROM chats WHERE accountId NOT IN (SELECT id FROM accounts)")
                db.execSQL("DELETE FROM messages WHERE chatId NOT IN (SELECT id FROM chats)")
                db.execSQL("DELETE FROM devices WHERE accountId NOT IN (SELECT id FROM accounts)")
                db.execSQL("DELETE FROM receipts WHERE messageId NOT IN (SELECT id FROM messages)")
                db.execSQL("DELETE FROM requests WHERE accountId NOT IN (SELECT id FROM accounts)")
                db.execSQL("DELETE FROM pgp_keys WHERE accountId NOT IN (SELECT id FROM accounts)")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `contacts_new` (
                    `accountId` INTEGER NOT NULL, `jid` TEXT NOT NULL, `rosterName` TEXT NOT NULL,
                    `nickname` TEXT NOT NULL, `groups` TEXT NOT NULL, `subscription` TEXT NOT NULL,
                    `ask` TEXT NOT NULL, `inRoster` INTEGER NOT NULL, `blocked` INTEGER NOT NULL,
                    `presence` TEXT NOT NULL, `status` TEXT NOT NULL, `avatar` TEXT NOT NULL,
                    `lastSeen` INTEGER NOT NULL, `isGateway` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `jid`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("INSERT INTO contacts_new SELECT * FROM contacts")
                db.execSQL("DROP TABLE contacts")
                db.execSQL("ALTER TABLE contacts_new RENAME TO contacts")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `chats_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `accountId` INTEGER NOT NULL,
                    `jid` TEXT NOT NULL, `type` TEXT NOT NULL, `name` TEXT NOT NULL, `pinned` INTEGER NOT NULL,
                    `mutedUntil` INTEGER NOT NULL, `archived` INTEGER NOT NULL, `isRequest` INTEGER NOT NULL,
                    `draft` TEXT NOT NULL, `unread` INTEGER NOT NULL, `mentions` INTEGER NOT NULL,
                    `lastActivity` INTEGER NOT NULL, `lastReadId` INTEGER NOT NULL, `clearedAt` INTEGER NOT NULL,
                    `preview` TEXT NOT NULL, `previewSender` TEXT NOT NULL, `encryption` TEXT NOT NULL,
                    `notify` TEXT NOT NULL, `subject` TEXT NOT NULL, `memberCount` INTEGER NOT NULL,
                    `joined` INTEGER NOT NULL, `open` INTEGER NOT NULL, `joinError` TEXT NOT NULL, `ourNick` TEXT NOT NULL,
                    `ourRole` TEXT NOT NULL, `ourAffiliation` TEXT NOT NULL, `avatar` TEXT NOT NULL,
                    `optionsJson` TEXT NOT NULL,
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("""INSERT INTO chats_new
                    (id, accountId, jid, type, name, pinned, mutedUntil, archived, isRequest, draft, unread,
                     mentions, lastActivity, lastReadId, clearedAt, preview, previewSender, encryption, notify,
                     subject, memberCount, joined, open, joinError, ourNick, ourRole, ourAffiliation, avatar, optionsJson)
                    SELECT id, accountId, jid, type, name, pinned, mutedUntil, archived, isRequest, draft, unread,
                     mentions, lastActivity, lastReadId, clearedAt, preview, previewSender, encryption, notify,
                     subject, memberCount, joined, open, joinError, ourNick, ourRole, ourAffiliation, avatar, optionsJson
                    FROM chats""")
                db.execSQL("DROP TABLE chats")
                db.execSQL("ALTER TABLE chats_new RENAME TO chats")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_chats_accountId_jid` ON `chats` (`accountId`, `jid`)")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `messages_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `chatId` INTEGER NOT NULL,
                    `stanzaId` TEXT, `originId` TEXT NOT NULL, `msgId` TEXT NOT NULL,
                    `sender` TEXT NOT NULL, `senderJid` TEXT NOT NULL, `senderName` TEXT NOT NULL,
                    `occupantId` TEXT NOT NULL, `direction` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL,
                    `body` TEXT NOT NULL, `isMarkdown` INTEGER NOT NULL, `kind` TEXT NOT NULL,
                    `encryption` TEXT NOT NULL, `senderDevice` INTEGER NOT NULL, `trust` TEXT NOT NULL,
                    `edited` INTEGER NOT NULL, `retracted` INTEGER NOT NULL, `replyTo` TEXT NOT NULL,
                    `replyPreview` TEXT NOT NULL, `replyAuthor` TEXT NOT NULL, `status` INTEGER NOT NULL,
                    `error` TEXT NOT NULL, `mentionsMe` INTEGER NOT NULL, `reactionsJson` TEXT NOT NULL,
                    `attachmentsJson` TEXT NOT NULL, `rawJson` TEXT NOT NULL,
                    FOREIGN KEY(`chatId`) REFERENCES `chats`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("""INSERT INTO messages_new
                    (id, chatId, stanzaId, originId, msgId, sender, senderJid, senderName, occupantId,
                     direction, timestamp, body, isMarkdown, kind, encryption, senderDevice, trust,
                     edited, retracted, replyTo, replyPreview, replyAuthor, status, error, mentionsMe,
                     reactionsJson, attachmentsJson, rawJson)
                    SELECT id, chatId, NULLIF(stanzaId, ''), originId, msgId, sender, senderJid, senderName, occupantId,
                     direction, timestamp, body, isMarkdown, kind, encryption, senderDevice, trust,
                     edited, retracted, replyTo, replyPreview, replyAuthor, status, error, mentionsMe,
                     reactionsJson, attachmentsJson, rawJson FROM messages""")
                db.execSQL("DROP TABLE messages")
                db.execSQL("ALTER TABLE messages_new RENAME TO messages")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_messages_chatId_stanzaId` ON `messages` (`chatId`, `stanzaId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_chatId` ON `messages` (`chatId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_timestamp` ON `messages` (`timestamp`)")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `devices_new` (
                    `accountId` INTEGER NOT NULL, `jid` TEXT NOT NULL, `deviceId` INTEGER NOT NULL,
                    `fingerprint` TEXT NOT NULL, `label` TEXT NOT NULL, `trust` TEXT NOT NULL,
                    `active` INTEGER NOT NULL, `own` INTEGER NOT NULL, `thisDevice` INTEGER NOT NULL,
                    `versions` TEXT NOT NULL, `firstSeen` INTEGER NOT NULL, `lastUsed` INTEGER NOT NULL,
                    `kind` TEXT NOT NULL, `protocol` TEXT NOT NULL,
                    PRIMARY KEY(`accountId`, `jid`, `deviceId`, `protocol`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("INSERT INTO devices_new SELECT * FROM devices")
                db.execSQL("DROP TABLE devices")
                db.execSQL("ALTER TABLE devices_new RENAME TO devices")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `receipts_new` (
                    `messageId` INTEGER NOT NULL, `recipient` TEXT NOT NULL, `deliveredAt` INTEGER NOT NULL,
                    `displayedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`messageId`, `recipient`),
                    FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("INSERT INTO receipts_new SELECT * FROM receipts")
                db.execSQL("DROP TABLE receipts")
                db.execSQL("ALTER TABLE receipts_new RENAME TO receipts")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `requests_new` (
                    `accountId` INTEGER NOT NULL, `jid` TEXT NOT NULL, `kind` TEXT NOT NULL,
                    `text` TEXT NOT NULL, `chatId` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `jid`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("INSERT INTO requests_new SELECT * FROM requests")
                db.execSQL("DROP TABLE requests")
                db.execSQL("ALTER TABLE requests_new RENAME TO requests")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `pgp_keys_new` (
                    `accountId` INTEGER NOT NULL, `jid` TEXT NOT NULL, `fingerprint` TEXT NOT NULL,
                    `armored` TEXT NOT NULL, `name` TEXT NOT NULL, `trust` TEXT NOT NULL,
                    `announced` INTEGER NOT NULL, `firstSeen` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `jid`, `fingerprint`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("INSERT INTO pgp_keys_new SELECT * FROM pgp_keys")
                db.execSQL("DROP TABLE pgp_keys")
                db.execSQL("ALTER TABLE pgp_keys_new RENAME TO pgp_keys")
            }
        }
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN protocol TEXT NOT NULL DEFAULT 'xmpp'")
                db.execSQL("ALTER TABLE accounts ADD COLUMN homeserverUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN matrixDeviceId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN syncToken TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE messages ADD COLUMN threadRootId TEXT NOT NULL DEFAULT ''")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `matrix_rooms` (
                    `accountId` INTEGER NOT NULL, `roomId` TEXT NOT NULL, `canonicalAlias` TEXT NOT NULL,
                    `roomVersion` TEXT NOT NULL, `roomType` TEXT NOT NULL, `isDirect` INTEGER NOT NULL,
                    `prevBatch` TEXT NOT NULL, `encrypted` INTEGER NOT NULL, `encryptionAlgo` TEXT NOT NULL,
                    `rotationMs` INTEGER NOT NULL, `rotationMsgs` INTEGER NOT NULL, `joinRule` TEXT NOT NULL,
                    `historyVisibility` TEXT NOT NULL, `powerLevelsJson` TEXT NOT NULL, `tombstoneRoomId` TEXT NOT NULL,
                    PRIMARY KEY(`accountId`, `roomId`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `matrix_space_children` (
                    `accountId` INTEGER NOT NULL, `spaceId` TEXT NOT NULL, `childRoomId` TEXT NOT NULL,
                    `orderKey` TEXT NOT NULL, `suggested` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `spaceId`, `childRoomId`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `matrix_devices` (
                    `accountId` INTEGER NOT NULL, `userId` TEXT NOT NULL, `deviceId` TEXT NOT NULL,
                    `displayName` TEXT NOT NULL, `curve25519Key` TEXT NOT NULL, `ed25519Key` TEXT NOT NULL,
                    `trust` TEXT NOT NULL, `algorithmsJson` TEXT NOT NULL, `signaturesJson` TEXT NOT NULL,
                    `deleted` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `userId`, `deviceId`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            }
        }
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN matrixRefreshToken TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN tokenExpiresAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE matrix_rooms ADD COLUMN tombstoneBody TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE matrix_rooms ADD COLUMN pinnedEventIdsJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE matrix_rooms ADD COLUMN tagsJson TEXT NOT NULL DEFAULT '{}'")
                db.execSQL("ALTER TABLE matrix_rooms ADD COLUMN markedUnread INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE matrix_rooms ADD COLUMN guestAccess TEXT NOT NULL DEFAULT 'forbidden'")
                db.execSQL("ALTER TABLE matrix_rooms ADD COLUMN altAliasesJson TEXT NOT NULL DEFAULT '[]'")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `matrix_reaction_events` (
                    `accountId` INTEGER NOT NULL, `roomId` TEXT NOT NULL, `targetEventId` TEXT NOT NULL,
                    `emoji` TEXT NOT NULL, `reactionEventId` TEXT NOT NULL,
                    PRIMARY KEY(`accountId`, `roomId`, `targetEventId`, `emoji`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `matrix_read_receipts` (
                    `accountId` INTEGER NOT NULL, `roomId` TEXT NOT NULL, `eventId` TEXT NOT NULL,
                    `userId` TEXT NOT NULL, `receiptType` TEXT NOT NULL, `threadId` TEXT NOT NULL,
                    `ts` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `roomId`, `userId`, `receiptType`, `threadId`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")

                db.execSQL("""CREATE TABLE IF NOT EXISTS `matrix_poll_votes` (
                    `accountId` INTEGER NOT NULL, `roomId` TEXT NOT NULL, `pollEventId` TEXT NOT NULL,
                    `voterUserId` TEXT NOT NULL, `answerIdsJson` TEXT NOT NULL, `ts` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`, `roomId`, `pollEventId`, `voterUserId`),
                    FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            }
        }
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_chatId_timestamp_id` ON `messages` (`chatId`, `timestamp`, `id`)")
                // Repair Matrix chats whose lastActivity was previously initialized to sync wall-clock time.
                db.execSQL("""UPDATE chats SET lastActivity = COALESCE(
                    (SELECT MAX(timestamp) FROM messages WHERE messages.chatId = chats.id),
                    0
                ) WHERE accountId IN (SELECT id FROM accounts WHERE protocol = 'matrix')""")
            }
        }
        /**
         * The complete migration chain. Migration tests use this same list so a migration
         * cannot be added to the app but forgotten by the tests (or vice versa).
         */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)

        fun get(context: Context): WardDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, WardDatabase::class.java, "ward.db")
                .addMigrations(*MIGRATIONS)
                // Never fall back to a destructive migration: wiping the database changes account
                // ids and device rows, and can make the app look like it lost its OMEMO identity
                // on an update. Any schema change must ship an explicit migration instead.
                .build().also { instance = it }
        }
    }
}
