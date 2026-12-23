package com.admire.cars.runner.config;

import liquibase.integration.spring.SpringLiquibase;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.liquibase.enabled", havingValue = "true")
public class BonusRiskSchema {
    // Boot 4 with liquibase-core alone does not run the configured master changelog.
    // Bootstrap only the JDBC risk tables, never replay unrelated historical migrations.
    @Bean
    InitializingBean bonusRiskTables(DataSource dataSource, ObjectProvider<SpringLiquibase> migrations) {
        return () -> {
            if (migrations.stream().findAny().isPresent()) return;
            var migration = new SpringLiquibase();
            migration.setDataSource(dataSource);
            migration.setChangeLog("classpath:db/changelog/db.changelog-bonus-risk.xml");
            migration.afterPropertiesSet();
        };
    }
}
