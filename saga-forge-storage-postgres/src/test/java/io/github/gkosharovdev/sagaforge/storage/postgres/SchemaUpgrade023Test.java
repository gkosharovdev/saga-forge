package io.github.gkosharovdev.sagaforge.storage.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@code schema-upgrade-023.sql} on a 0.7.x database (specs/023-message-operations data-model.md
 * "Storage: Postgres (V8)"): existing messages have no operator state, the upgraded tables match a
 * fresh {@code schema.sql} column for column, and a rerun changes nothing.
 */
@Tag("container")
class SchemaUpgrade023Test {

  private static final String UPGRADED = "pre023";
  private static final String FRESH = "fresh023";

  private static final String[] RELEASE_0_7 = {
    "schema-before-006.sql",
    "schema-upgrade-006.sql",
    "schema-upgrade-007.sql",
    "schema-upgrade-010.sql",
    "schema-upgrade-011.sql",
    "schema-upgrade-017.sql",
    "schema-upgrade-013.sql",
    "schema-upgrade-015.sql",
    "schema-upgrade-019.sql",
    "schema-upgrade-022.sql"
  };

  @Test
  @DisplayName("adds the operator columns to the message store; old messages have none")
  void upgradesA07Database() throws SQLException {
    try (Connection connection = PostgresTestSupport.newDataSource().getConnection();
        Statement statement = connection.createStatement()) {
      recreate(statement, FRESH);
      recreate(statement, UPGRADED);
      try {
        statement.execute("SET search_path TO " + FRESH);
        run(statement, "schema.sql");
        statement.execute("SET search_path TO " + UPGRADED);
        for (String script : RELEASE_0_7) {
          run(statement, script);
        }
        statement.execute(
            "INSERT INTO saga_message_store (message_id, kind, payload_type, payload,"
                + " recorded_at, status, attempts, next_attempt_at, consumed_at, set_aside_reason)"
                + " VALUES ('m-1', 'EVENT', 'com.example.Paid', '{}'::jsonb,"
                + " '2026-01-01T00:00:00Z', 'SET_ASIDE', 3, '2026-01-01T00:00:00Z', NULL,"
                + " 'MAX_ATTEMPTS')");

        run(statement, "schema-upgrade-023.sql");

        assertThat(
                single(
                    statement,
                    "SELECT coalesce(set_aside_at::text, 'none') || ' '"
                        + " || coalesce(sender_reaction, 'none') || ' '"
                        + " || coalesce(operator_action, 'none') FROM saga_message_store"))
            .isEqualTo("none none none");
        for (String table :
            List.of("saga_instance", "saga_lifecycle_history", "saga_message_store")) {
          assertThat(columns(statement, UPGRADED, table))
              .as(table)
              .containsExactlyInAnyOrderElementsOf(columns(statement, FRESH, table));
        }

        String afterFirstRun =
            single(statement, "SELECT to_jsonb(m)::text FROM saga_message_store m");
        run(statement, "schema-upgrade-023.sql");

        assertThat(single(statement, "SELECT to_jsonb(m)::text FROM saga_message_store m"))
            .isEqualTo(afterFirstRun);
      } finally {
        statement.execute("SET search_path TO public");
        statement.execute("DROP SCHEMA IF EXISTS " + UPGRADED + " CASCADE");
        statement.execute("DROP SCHEMA IF EXISTS " + FRESH + " CASCADE");
      }
    }
  }

  private static void recreate(Statement statement, String schema) throws SQLException {
    statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    statement.execute("CREATE SCHEMA " + schema);
  }

  private static List<String> columns(Statement statement, String schema, String table)
      throws SQLException {
    List<String> columns = new ArrayList<>();
    try (ResultSet rows =
        statement.executeQuery(
            "SELECT column_name || ' ' || data_type || ' ' || is_nullable || ' '"
                + " || coalesce(column_default, '-') FROM information_schema.columns"
                + " WHERE table_schema = '"
                + schema
                + "' AND table_name = '"
                + table
                + "'")) {
      while (rows.next()) {
        columns.add(rows.getString(1).replace(schema + ".", ""));
      }
    }
    return columns;
  }

  private static String single(Statement statement, String query) throws SQLException {
    try (ResultSet row = statement.executeQuery(query)) {
      assertThat(row.next()).as(query).isTrue();
      return row.getString(1);
    }
  }

  private static void run(Statement statement, String script) throws SQLException {
    for (String sql : PostgresTestSupport.statements(script)) {
      statement.execute(sql);
    }
  }
}
