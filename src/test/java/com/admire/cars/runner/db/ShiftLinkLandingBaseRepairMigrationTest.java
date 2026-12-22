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
 * 校验历史 SHIFT_LINK 里与 full_url 对不上的 landing_page_url 被重算,
 * 健康行(landing 是 full_url 子串, 含 query 参数落地页)保持不动, 且被修复的行写入审计表。
 */
class ShiftLinkLandingBaseRepairMigrationTest {

    private static final String CHANGELOG = "db/changelog/db.changelog-090-shift-link-landing-base-repair.xml";

    @Test
    void repairsMismatchedLandingBaseOnly() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:h2:mem:landbase_repair;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE SHIFT_LINK (ID BIGINT PRIMARY KEY, "
                        + "FULL_URL VARCHAR(1024) NOT NULL, LANDING_PAGE_URL VARCHAR(1024), "
                        + "ADS_NAME VARCHAR(32), ADS_OWNER VARCHAR(32))");
                // bad: brand URL has trailing slash but full_url does not (Rakuten case)
                statement.execute("INSERT INTO SHIFT_LINK VALUES (1, "
                        + "'https://www.waterdropfilter.com?utm_source=RAd&ranMID=1', "
                        + "'https://www.waterdropfilter.com/', 'WaterdropFilter', 'owner1')");
                // good: landing base is an exact prefix of full_url (Impact case with slash)
                statement.execute("INSERT INTO SHIFT_LINK VALUES (2, "
                        + "'https://www.eufymake.com/?irclickid=abc&irgwc=1', "
                        + "'https://www.eufymake.com/', 'EufyMake', 'owner1')");
                // bad: no query, stored with trailing slash mismatch
                statement.execute("INSERT INTO SHIFT_LINK VALUES (3, "
                        + "'https://www.noslash.com', 'https://www.noslash.com/', 'NoSlash', 'owner2')");
                // bad: null landing
                statement.execute("INSERT INTO SHIFT_LINK VALUES (4, "
                        + "'https://www.nullbase.com/?x=1', NULL, 'NullBase', 'owner2')");
                // good: landing lives inside a query param (not a prefix) — must NOT be rewritten
                statement.execute("INSERT INTO SHIFT_LINK VALUES (5, "
                        + "'https://example.com/shift?url=https://example.com/landing', "
                        + "'https://example.com/landing', 'QueryLanding', 'owner3')");
            }

            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            Scope.child(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor(), () ->
                    new CommandScope(UpdateCommandStep.COMMAND_NAME)
                            .addArgumentValue(DbUrlConnectionArgumentsCommandStep.DATABASE_ARG, database)
                            .addArgumentValue(UpdateCommandStep.CHANGELOG_FILE_ARG, CHANGELOG)
                            .execute());

            Map<Long, String> landing = new HashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet resultSet = statement.executeQuery("SELECT ID, LANDING_PAGE_URL FROM SHIFT_LINK")) {
                while (resultSet.next()) {
                    landing.put(resultSet.getLong(1), resultSet.getString(2));
                }
            }
            assertEquals("https://www.waterdropfilter.com", landing.get(1L));
            assertEquals("https://www.eufymake.com/", landing.get(2L));
            assertEquals("https://www.noslash.com", landing.get(3L));
            assertEquals("https://www.nullbase.com/", landing.get(4L));
            assertEquals("https://example.com/landing", landing.get(5L));

            // 审计表只记录被修复的坏行(1/3/4), 健康行(2/5)不记; 旧值/新值/offer 名都在
            Map<Long, String[]> audit = new HashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet resultSet = statement.executeQuery(
                         "SELECT SHIFT_LINK_ID, ADS_NAME, ADS_OWNER, OLD_LANDING, NEW_LANDING, REPAIR_TYPE "
                                 + "FROM SHIFT_LINK_LANDING_REPAIR_LOG")) {
                while (resultSet.next()) {
                    audit.put(resultSet.getLong(1), new String[]{
                            resultSet.getString(2), resultSet.getString(3), resultSet.getString(4),
                            resultSet.getString(5), resultSet.getString(6)});
                }
            }
            assertEquals(3, audit.size());
            assertEquals("WaterdropFilter", audit.get(1L)[0]);
            assertEquals("https://www.waterdropfilter.com/", audit.get(1L)[2]);
            assertEquals("https://www.waterdropfilter.com", audit.get(1L)[3]);
            assertEquals("MIGRATION", audit.get(1L)[4]);
            assertEquals("NullBase", audit.get(4L)[0]);
            assertEquals(null, audit.get(4L)[2]);
            assertEquals("https://www.nullbase.com/", audit.get(4L)[3]);
            assertEquals(false, audit.containsKey(2L));
            assertEquals(false, audit.containsKey(5L));
        }
    }
}
