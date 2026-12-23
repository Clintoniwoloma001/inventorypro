package com.inventrypro.support;

import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * The PostgreSQL the tests run against: a container by default. Where Docker is not available, set TEST_DB_SERVER (host:port),
 * TEST_DB_USER and TEST_DB_PASSWORD to a disposable PostgreSQL 17 server; every test process then creates a database of its own.
 * Never point it at a server that holds real data.
 */
final class TestDatabase {
    record Connect(String url, String user, String password) {}

    private TestDatabase() {}

    static Connect start() {
        String server = System.getenv("TEST_DB_SERVER");
        if (server == null || server.isBlank()) {
            PostgreSQLContainer c = new PostgreSQLContainer("postgres:17-alpine").withReuse(false);
            c.start();
            return new Connect(c.getJdbcUrl(), c.getUsername(), c.getPassword());
        }
        if (!server.startsWith("127.0.0.1:") && !server.startsWith("localhost:")) {
            throw new IllegalStateException("TEST_DB_SERVER must be on this machine, so tests can never reach a shared database.");
        }
        String user = System.getenv().getOrDefault("TEST_DB_USER", "postgres");
        String password = System.getenv().getOrDefault("TEST_DB_PASSWORD", "");
        String name = "it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        try (Connection c = DriverManager.getConnection("jdbc:postgresql://" + server + "/postgres", user, password); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create a test database on " + server, e);
        }
        return new Connect("jdbc:postgresql://" + server + "/" + name, user, password);
    }
}
