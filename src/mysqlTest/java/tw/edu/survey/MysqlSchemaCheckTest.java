package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.metamodel.EntityType;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MysqlSchemaCheckTest {
    private static final String SCHEMA = "dynamic_survey";

    @Autowired
    private DataSource dataSource;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void connectsToTheProjectMysqlDatabase() throws SQLException {
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement()) {
            assertThat(connection.isValid(5)).isTrue();
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("MySQL");
            try (var rows = statement.executeQuery("SELECT DATABASE()")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo(SCHEMA);
            }
            try (var rows = statement.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(2)).isNotBlank();
            }
        }
    }

    @Test
    void matchesAllEntityColumnsAndPrimaryKeys() throws SQLException {
        var entities = entityManagerFactory.getMetamodel().getEntities();
        assertThat(entities).hasSize(10);
        int columnsChecked = 0;
        try (var connection = dataSource.getConnection()) {
            for (var entity : entities) {
                var table = entity.getJavaType().getAnnotation(Table.class).name();
                var mapped = readJpaFields(entity);
                var database = readDatabaseColumns(connection, table);
                assertThat(database.keySet()).as("%s columns", table)
                        .containsExactlyInAnyOrderElementsOf(mapped.keySet());
                for (var entry : mapped.entrySet()) {
                    var fieldName = entry.getKey();
                    var mapping = entry.getValue().getAnnotation(Column.class);
                    var physical = database.get(fieldName);
                    assertThat(physical.nullable()).as("%s.%s nullability", table, fieldName)
                            .isEqualTo(mapping.nullable());
                    if (Set.of("varchar", "char", "binary").contains(physical.type())) {
                        assertThat(physical.length()).as("%s.%s length", table, fieldName)
                                .isEqualTo(mapping.length());
                    }
                }
                Set<String> primaryKeys = new LinkedHashSet<>();
                mapped.forEach((name, field) -> {
                    if (field.isAnnotationPresent(Id.class)
                            || field.getDeclaringClass().isAnnotationPresent(jakarta.persistence.Embeddable.class)) {
                        primaryKeys.add(name);
                    }
                });
                assertThat(readPrimaryKeys(connection, table)).as("%s primary key", table)
                        .containsExactlyInAnyOrderElementsOf(primaryKeys);
                columnsChecked += mapped.size();
            }
            assertThat(columnsChecked).isEqualTo(81);
        }
    }

    @Test
    void verifiesTheDedicatedQuizPurgeReceiptSchema() throws SQLException {
        String table = "quiz_purge_receipt";
        try (var connection = dataSource.getConnection()) {
            var columns = readDatabaseColumns(connection, table);
            assertThat(columns.keySet()).containsExactlyInAnyOrder("quiz_id", "purged_at", "trigger_source");
            assertThat(columns.values()).allMatch(column -> !column.nullable());
            assertThat(columns.get("quiz_id").type()).isEqualTo("bigint");
            assertThat(columns.get("purged_at").type()).isEqualTo("datetime");
            assertThat(columns.get("trigger_source").type()).isEqualTo("varchar");
            assertThat(columns.get("trigger_source").length()).isEqualTo(16);
            assertThat(readPrimaryKeys(connection, table)).containsExactly("quiz_id");

            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                assertThatThrownBy(() -> statement.executeUpdate("""
                        INSERT INTO quiz_purge_receipt (quiz_id, purged_at, trigger_source)
                        VALUES (-9223372036854775808, UTC_TIMESTAMP(3), 'UNEXPECTED')
                        """))
                        .isInstanceOfSatisfying(SQLException.class,
                                failure -> assertThat(failure.getErrorCode()).isEqualTo(3819));
            } finally {
                connection.rollback();
            }
        }
    }

    private static Map<String, Field> readJpaFields(EntityType<?> entity) {
        Map<String, Field> fields = new LinkedHashMap<>();
        entity.getAttributes().forEach(attribute -> {
            var field = (Field) attribute.getJavaMember();
            if (field.isAnnotationPresent(EmbeddedId.class)) {
                for (Field idPart : field.getType().getDeclaredFields()) {
                    if (idPart.isAnnotationPresent(Column.class)) {
                        fields.put(idPart.getAnnotation(Column.class).name(), idPart);
                    }
                }
            } else {
                fields.put(field.getAnnotation(Column.class).name(), field);
            }
        });
        return fields;
    }

    private static Map<String, DatabaseColumn> readDatabaseColumns(Connection connection, String table)
            throws SQLException {
        String query = """
                SELECT COLUMN_NAME, IS_NULLABLE, DATA_TYPE, CHARACTER_MAXIMUM_LENGTH
                FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
                """;
        Map<String, DatabaseColumn> columns = new LinkedHashMap<>();
        try (var statement = connection.prepareStatement(query)) {
            statement.setString(1, SCHEMA);
            statement.setString(2, table);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    columns.put(rows.getString("COLUMN_NAME"), new DatabaseColumn(
                            rows.getString("DATA_TYPE"),
                            "YES".equals(rows.getString("IS_NULLABLE")),
                            rows.getInt("CHARACTER_MAXIMUM_LENGTH")));
                }
            }
        }
        return columns;
    }

    private static Set<String> readPrimaryKeys(Connection connection, String table) throws SQLException {
        Set<String> keys = new LinkedHashSet<>();
        try (var rows = connection.getMetaData().getPrimaryKeys(SCHEMA, null, table)) {
            while (rows.next()) {
                keys.add(rows.getString("COLUMN_NAME"));
            }
        }
        return keys;
    }

    private record DatabaseColumn(String type, boolean nullable, int length) {
    }
}
