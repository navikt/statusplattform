package nav.statusplattform.core.repositories;

import nav.statusplattform.core.entities.OtpVerificationEntity;
import nav.statusplattform.core.exceptionHandling.ExceptionUtil;
import org.fluentjdbc.DbContext;
import org.fluentjdbc.DbContextTable;
import org.fluentjdbc.DatabaseRow;

import java.sql.SQLException;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

public class OtpRepository {

    private final DbContextTable otpTable;
    private final DbContextTable rateLimitTable;
    private final DbContext dbContext;

    public OtpRepository(DbContext dbContext) {
        this.dbContext = dbContext;
        otpTable = dbContext.table("otp_verification");
        rateLimitTable = dbContext.table("otp_rate_limit");
    }

    public UUID save(OtpVerificationEntity entity) {
        return otpTable.newSaveBuilderWithUUID("id", entity.getId())
                .setField("email", entity.getEmail())
                .setField("otp_code", entity.getOtpCode())
                .setField("expires_at", entity.getExpiresAt())
                .setField("verified", entity.isVerified())
                .setField("attempts", entity.getAttempts())
                .execute()
                .getId();
    }

    public Optional<OtpVerificationEntity> findOtpForVerification(String email) {
        return otpTable.where("email", email)
                .where("verified", false)
                .whereExpression("expires_at > ?", ZonedDateTime.now())
                .whereExpression("attempts < ?", 3)
                .orderBy("created_at DESC")
                .limit(1)
                .singleObject(OtpRepository::toOtp);
    }

    public boolean markVerified(UUID id) {
        return otpTable.where("id", id)
                .where("verified", false)
                .whereExpression("expires_at > ?", ZonedDateTime.now())
                .update()
                .setField("verified", true)
                .execute() == 1;
    }

    public boolean recordAttempt(UUID id, int previousAttempts) {
        return otpTable.where("id", id)
                .where("attempts", previousAttempts)
                .where("verified", false)
                .whereExpression("expires_at > ?", ZonedDateTime.now())
                .whereExpression("attempts < ?", 3)
                .update()
                .setField("attempts", previousAttempts + 1)
                .execute() == 1;
    }

    public int countRecentSends(String email, ZonedDateTime since) {
        return otpTable.where("email", email)
                .whereExpression("created_at > ?", since)
                .getCount();
    }

    public boolean consumeVerificationToken(String email, UUID token) {
        if (token == null) {
            return false;
        }
        return otpTable.where("id", token)
                .where("email", email)
                .where("verified", true)
                .whereExpression("expires_at > ?", ZonedDateTime.now())
                .executeDelete() == 1;
    }

    public void cleanupExpired() {
        otpTable.whereExpression("expires_at < ?", ZonedDateTime.now())
                .executeDelete();
    }

    public void cleanupOldRateLimits() {
        rateLimitTable.whereExpression("window_start < ?", ZonedDateTime.now().minusHours(24))
                .executeDelete();
    }

    public boolean reserveOtpSend(String email) {
        ZonedDateTime now = ZonedDateTime.now();
        ZonedDateTime cutoff = now.minusMinutes(15);
        dbContext.statement(
                "INSERT INTO otp_rate_limit (email, send_count, window_start) VALUES (?, 0, ?) ON CONFLICT DO NOTHING",
                List.of(email, now)).executeUpdate(dbContext.getThreadConnection());
        return dbContext.statement("""
                UPDATE otp_rate_limit
                SET send_count = CASE WHEN window_start <= ? THEN 1 ELSE send_count + 1 END,
                    window_start = CASE WHEN window_start <= ? THEN ? ELSE window_start END
                WHERE email = ? AND (window_start <= ? OR send_count < 5)
                """, List.of(cutoff, cutoff, now, email, cutoff))
                .executeUpdate(dbContext.getThreadConnection()) == 1;
    }

    static OtpVerificationEntity toOtp(DatabaseRow row) {
        try {
            return new OtpVerificationEntity()
                    .setId(row.getUUID("id"))
                    .setEmail(row.getString("email"))
                    .setOtpCode(row.getString("otp_code"))
                    .setExpiresAt(row.getZonedDateTime("expires_at"))
                    .setVerified(row.getBoolean("verified"))
                    .setAttempts(row.getInt("attempts"))
                    .setCreatedAt(row.getZonedDateTime("created_at"));
        } catch (SQLException e) {
            throw ExceptionUtil.soften(e);
        }
    }
}
