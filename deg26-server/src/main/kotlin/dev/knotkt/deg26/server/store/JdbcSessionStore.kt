package dev.knotkt.deg26.server.store

import dev.knotkt.auth.SessionStore
import dev.knotkt.auth.StoredSessionRecord
import dev.knotkt.contracts.AuthChannel
import java.sql.Connection

/**
 * JDBC-backed [SessionStore] compatible with both PostgreSQL and H2 (`MODE=PostgreSQL`).
 * Ensures issued Bearer session tokens survive `deg26-server` process restarts.
 */
class JdbcSessionStore(
    private val connectionProvider: () -> Connection,
) : SessionStore {

    init {
        migrate()
    }

    private fun migrate() {
        connectionProvider().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS knot_auth_accounts (
                        user_id VARCHAR(128) PRIMARY KEY,
                        display_name VARCHAR(128) NOT NULL,
                        avatar_label VARCHAR(32) NOT NULL
                    )
                    """.trimIndent(),
                )
                stmt.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS knot_auth_account_aliases (
                        identifier_key VARCHAR(256) PRIMARY KEY,
                        user_id VARCHAR(128) NOT NULL
                    )
                    """.trimIndent(),
                )
                stmt.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS knot_auth_sessions (
                        token_hash VARCHAR(128) PRIMARY KEY,
                        user_id VARCHAR(128) NOT NULL,
                        display_name VARCHAR(128) NOT NULL,
                        avatar_label VARCHAR(32) NOT NULL,
                        channel VARCHAR(32) NOT NULL,
                        is_built_in BOOLEAN NOT NULL,
                        issued_at BIGINT NOT NULL,
                        revoked BOOLEAN NOT NULL DEFAULT FALSE
                    )
                    """.trimIndent(),
                )
            }
        }
    }

    override fun saveAccount(
        userId: String,
        identifierKey: String,
        displayName: String,
        avatarLabel: String,
    ) {
        connectionProvider().use { conn ->
            val prevAuto = conn.autoCommit
            conn.autoCommit = false
            try {
                upsertAccountProfile(conn, userId, displayName, avatarLabel)
                upsertAlias(conn, identifierKey, userId)
                conn.commit()
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                conn.autoCommit = prevAuto
            }
        }
    }

    override fun findUserIdByIdentifier(identifierKey: String): String? {
        connectionProvider().use { conn ->
            conn.prepareStatement(
                "SELECT user_id FROM knot_auth_account_aliases WHERE identifier_key = ?",
            ).use { ps ->
                ps.setString(1, identifierKey)
                ps.executeQuery().use { rs ->
                    return if (rs.next()) rs.getString("user_id") else null
                }
            }
        }
    }

    override fun findAccountProfile(userId: String): Pair<String, String>? {
        connectionProvider().use { conn ->
            conn.prepareStatement(
                "SELECT display_name, avatar_label FROM knot_auth_accounts WHERE user_id = ?",
            ).use { ps ->
                ps.setString(1, userId)
                ps.executeQuery().use { rs ->
                    return if (rs.next()) {
                        rs.getString("display_name") to rs.getString("avatar_label")
                    } else {
                        null
                    }
                }
            }
        }
    }

    override fun saveSession(record: StoredSessionRecord) {
        connectionProvider().use { conn ->
            conn.prepareStatement(
                """
                UPDATE knot_auth_sessions
                SET user_id = ?, display_name = ?, avatar_label = ?, channel = ?, is_built_in = ?, issued_at = ?, revoked = ?
                WHERE token_hash = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, record.userId)
                ps.setString(2, record.displayName)
                ps.setString(3, record.avatarLabel)
                ps.setString(4, record.channel.name)
                ps.setBoolean(5, record.isBuiltIn)
                ps.setLong(6, record.issuedAtEpochMillis)
                ps.setBoolean(7, record.revoked)
                ps.setString(8, record.tokenHash)
                if (ps.executeUpdate() > 0) return
            }
            conn.prepareStatement(
                """
                INSERT INTO knot_auth_sessions (token_hash, user_id, display_name, avatar_label, channel, is_built_in, issued_at, revoked)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, record.tokenHash)
                ps.setString(2, record.userId)
                ps.setString(3, record.displayName)
                ps.setString(4, record.avatarLabel)
                ps.setString(5, record.channel.name)
                ps.setBoolean(6, record.isBuiltIn)
                ps.setLong(7, record.issuedAtEpochMillis)
                ps.setBoolean(8, record.revoked)
                ps.executeUpdate()
            }
        }
    }

    override fun findActiveSession(tokenHash: String): StoredSessionRecord? {
        connectionProvider().use { conn ->
            conn.prepareStatement(
                """
                SELECT token_hash, user_id, display_name, avatar_label, channel, is_built_in, issued_at, revoked
                FROM knot_auth_sessions
                WHERE token_hash = ? AND revoked = FALSE
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, tokenHash)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    val channel = runCatching {
                        AuthChannel.valueOf(rs.getString("channel"))
                    }.getOrDefault(AuthChannel.BUILT_IN)
                    return StoredSessionRecord(
                        tokenHash = rs.getString("token_hash"),
                        userId = rs.getString("user_id"),
                        displayName = rs.getString("display_name"),
                        avatarLabel = rs.getString("avatar_label"),
                        channel = channel,
                        isBuiltIn = rs.getBoolean("is_built_in"),
                        issuedAtEpochMillis = rs.getLong("issued_at"),
                        revoked = rs.getBoolean("revoked"),
                    )
                }
            }
        }
    }

    override fun revokeSession(tokenHash: String) {
        connectionProvider().use { conn ->
            conn.prepareStatement(
                "UPDATE knot_auth_sessions SET revoked = TRUE WHERE token_hash = ?",
            ).use { ps ->
                ps.setString(1, tokenHash)
                ps.executeUpdate()
            }
        }
    }

    private fun upsertAccountProfile(
        conn: Connection,
        userId: String,
        displayName: String,
        avatarLabel: String,
    ) {
        conn.prepareStatement(
            "UPDATE knot_auth_accounts SET display_name = ?, avatar_label = ? WHERE user_id = ?",
        ).use { ps ->
            ps.setString(1, displayName)
            ps.setString(2, avatarLabel)
            ps.setString(3, userId)
            if (ps.executeUpdate() > 0) return
        }
        conn.prepareStatement(
            "INSERT INTO knot_auth_accounts (user_id, display_name, avatar_label) VALUES (?, ?, ?)",
        ).use { ps ->
            ps.setString(1, userId)
            ps.setString(2, displayName)
            ps.setString(3, avatarLabel)
            ps.executeUpdate()
        }
    }

    private fun upsertAlias(
        conn: Connection,
        identifierKey: String,
        userId: String,
    ) {
        conn.prepareStatement(
            "UPDATE knot_auth_account_aliases SET user_id = ? WHERE identifier_key = ?",
        ).use { ps ->
            ps.setString(1, userId)
            ps.setString(2, identifierKey)
            if (ps.executeUpdate() > 0) return
        }
        conn.prepareStatement(
            "INSERT INTO knot_auth_account_aliases (identifier_key, user_id) VALUES (?, ?)",
        ).use { ps ->
            ps.setString(1, identifierKey)
            ps.setString(2, userId)
            ps.executeUpdate()
        }
    }
}
