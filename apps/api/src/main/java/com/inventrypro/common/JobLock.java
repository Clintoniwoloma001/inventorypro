package com.inventrypro.common;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** PostgreSQL session advisory lock, so that a scheduled job runs on one API instance at a time. */
@Component
@RequiredArgsConstructor
@Slf4j
public class JobLock {
    private final DataSource dataSource;

    public void run(String name, Runnable job) {
        try (Connection c = dataSource.getConnection()) {
            if (!call(c, "SELECT pg_try_advisory_lock(hashtext(current_database() || ':' || ?))", name)) return;
            try {
                job.run();
            } catch (RuntimeException e) {
                log.error("Job {} failed", name, e);
            } finally {
                call(c, "SELECT pg_advisory_unlock(hashtext(current_database() || ':' || ?))", name);
            }
        } catch (SQLException e) {
            log.error("Job {} could not obtain its lock", name, e);
        }
    }

    private static boolean call(Connection c, String sql, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }
}
