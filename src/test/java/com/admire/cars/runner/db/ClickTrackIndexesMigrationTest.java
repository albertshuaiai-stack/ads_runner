package com.admire.cars.runner.db;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.command.core.UpdateCommandStep;
import liquibase.command.core.helpers.DbUrlConnectionArgumentsCommandStep;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 校验 ACTIVATED_AT 回填和 owner 组合索引 / verify the ACTIVATED_AT backfill and the owner composite indexes
 */
class ClickTrackIndexesMigrationTest {

    private static final String CHANGELOG = "db/changelog/db.changelog-085-click-track-indexes.xml";

    @Test
    void backfillsActivatedAtFromClickBaseAndCreatesIndexes() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:h2:mem:click_track_indexes;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE SHIFT_LINK (ID BIGINT PRIMARY KEY, CLICK_BASE BIGINT, CREATE_DATE TIMESTAMP)");
                statement.execute("CREATE TABLE ADS_CLICK_TRACK (ID BIGINT PRIMARY KEY, ADS_OWNER VARCHAR(32), "
                        + "NORMAL_ADS_ID BIGINT, SHIFT_LINK_ID BIGINT, CLICK_COUNT BIGINT, ACTIVATED_AT TIMESTAMP)");
                statement.execute("INSERT INTO SHIFT_LINK VALUES (10, 5, TIMESTAMP '2026-12-01 08:00:00')");
                statement.execute("INSERT INTO SHIFT_LINK VALUES (11, NULL, TIMESTAMP '2026-12-01 09:00:00')");
                statement.execute("INSERT INTO SHIFT_LINK VALUES (12, 7, TIMESTAMP '2026-12-01 10:00:00')");
                // 1: 启用过但没记时间 -> 回填; 2: 没启用 -> 不动; 3: 已有时间 -> 不覆盖; 4: 链已被清理 -> 不动
                statement.execute("INSERT INTO ADS_CLICK_TRACK VALUES (1, 'o', 1, 10, 0, NULL)");
                statement.execute("INSERT INTO ADS_CLICK_TRACK VALUES (2, 'o', 1, 11, 0, NULL)");
                statement.execute("INSERT INTO ADS_CLICK_TRACK VALUES (3, 'o', 1, 12, 0, TIMESTAMP '2026-12-02 00:00:00')");
                statement.execute("INSERT INTO ADS_CLICK_TRACK VALUES (4, 'o', 1, 99, 0, NULL)");
            }

            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            Scope.child(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor(), () ->
                    new CommandScope(UpdateCommandStep.COMMAND_NAME)
                            .addArgumentValue(DbUrlConnectionArgumentsCommandStep.DATABASE_ARG, database)
                            .addArgumentValue(UpdateCommandStep.CHANGELOG_FILE_ARG, CHANGELOG)
                            .execute());

            Map<Long, Timestamp> activated = new HashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet resultSet = statement.executeQuery("SELECT ID, ACTIVATED_AT FROM ADS_CLICK_TRACK")) {
                while (resultSet.next()) {
                    activated.put(resultSet.getLong(1), resultSet.getTimestamp(2));
                }
            }
            assertEquals(Timestamp.valueOf("2026-12-01 08:00:00"), activated.get(1L));
            assertEquals(null, activated.get(2L));
            assertEquals(Timestamp.valueOf("2026-12-02 00:00:00"), activated.get(3L));
            assertEquals(null, activated.get(4L));

            Set<String> indexes = new HashSet<>();
            try (ResultSet resultSet = connection.getMetaData().getIndexInfo(null, null, "ADS_CLICK_TRACK", false, false)) {
                while (resultSet.next()) {
                    indexes.add(resultSet.getString("INDEX_NAME"));
                }
            }
            assertTrue(indexes.containsAll(Set.of("IDX_ADS_CLICK_TRACK_OWNER_ID", "IDX_ADS_CLICK_TRACK_OWNER_TASK",
                    "IDX_ADS_CLICK_TRACK_OWNER_ACTIVATED")), indexes.toString());
        }
    }
}
