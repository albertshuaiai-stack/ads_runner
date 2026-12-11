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
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 校验历史任务按已有上报回填"已在 Google Ads 投放过" / verify old tasks are backfilled from the stored reports
 */
class NormalGoogleAdsLaunchedMigrationTest {

    private static final String CHANGELOG = "db/changelog/db.changelog-084-normal-google-ads-launched.xml";

    @Test
    void backfillsLaunchedFromReportHistory() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:h2:mem:launched_migration;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE ADS_NORMAL_INFO (ID BIGINT PRIMARY KEY, ADS_OWNER VARCHAR(32), "
                        + "CAMPAIN_NAME VARCHAR(32), LAST_REPORT_CLICKS BIGINT, LAST_REPORT_COST DECIMAL(18,4))");
                statement.execute("CREATE TABLE ADS_CAMPAIGN_COST (ADS_OWNER VARCHAR(64), CAMPAIGN_NAME VARCHAR(128), "
                        + "LIFETIME_COST DECIMAL(18,4))");
                statement.execute("CREATE TABLE ADS_DAILY_STAT (ADS_OWNER VARCHAR(64), CAMPAIGN_NAME VARCHAR(128), "
                        + "IMPRESSIONS BIGINT, CLICKS BIGINT, COST DECIMAL(18,4))");
                statement.execute("CREATE TABLE ADS_CAMPAIGN_SNAPSHOT (ADS_OWNER VARCHAR(64), CAMPAIGN_NAME VARCHAR(128), "
                        + "FIRST_SPEND_DATE DATE)");
                statement.execute("INSERT INTO ADS_NORMAL_INFO VALUES (1, 'o', 'clicks', 3, NULL)");
                statement.execute("INSERT INTO ADS_NORMAL_INFO VALUES (2, 'o', 'cost', 0, 1.5)");
                statement.execute("INSERT INTO ADS_NORMAL_INFO VALUES (3, 'o', 'ledger', NULL, NULL)");
                statement.execute("INSERT INTO ADS_NORMAL_INFO VALUES (4, 'o', 'daily', NULL, NULL)");
                statement.execute("INSERT INTO ADS_NORMAL_INFO VALUES (5, 'o', 'snapshot', NULL, NULL)");
                statement.execute("INSERT INTO ADS_NORMAL_INFO VALUES (6, 'o', 'never', 0, 0)");
                statement.execute("INSERT INTO ADS_NORMAL_INFO VALUES (7, 'other', 'ledger', NULL, NULL)");
                statement.execute("INSERT INTO ADS_CAMPAIGN_COST VALUES ('o', 'ledger', 12.3)");
                statement.execute("INSERT INTO ADS_CAMPAIGN_COST VALUES ('o', 'never', 0)");
                statement.execute("INSERT INTO ADS_DAILY_STAT VALUES ('o', 'daily', 40, 0, 0)");
                statement.execute("INSERT INTO ADS_DAILY_STAT VALUES ('o', 'never', 0, 0, 0)");
                statement.execute("INSERT INTO ADS_CAMPAIGN_SNAPSHOT VALUES ('o', 'snapshot', DATE '2026-11-02')");
                statement.execute("INSERT INTO ADS_CAMPAIGN_SNAPSHOT VALUES ('o', 'never', NULL)");
            }

            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            Scope.child(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor(), () ->
                    new CommandScope(UpdateCommandStep.COMMAND_NAME)
                            .addArgumentValue(DbUrlConnectionArgumentsCommandStep.DATABASE_ARG, database)
                            .addArgumentValue(UpdateCommandStep.CHANGELOG_FILE_ARG, CHANGELOG)
                            .execute());

            Map<Long, Boolean> launched = new HashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet resultSet = statement.executeQuery("SELECT ID, GOOGLE_ADS_LAUNCHED FROM ADS_NORMAL_INFO")) {
                while (resultSet.next()) {
                    launched.put(resultSet.getLong(1), resultSet.getBoolean(2));
                }
            }

            assertEquals(Map.of(1L, true, 2L, true, 3L, true, 4L, true, 5L, true, 6L, false, 7L, false), launched);
        }
    }
}
