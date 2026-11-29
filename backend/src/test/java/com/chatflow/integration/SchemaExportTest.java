package com.chatflow.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Utility, not a regular test: writes the MySQL 8 DDL that Hibernate derives from the entities to
 * target/schema-mysql.sql. Used to keep database/schema.sql in sync with the JPA model.
 * Run with: mvnw test -Dtest=SchemaExportTest -DexportSchema=true
 */
@EnabledIfSystemProperty(named = "exportSchema", matches = "true")
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
        "spring.jpa.properties.jakarta.persistence.schema-generation.scripts.action=create",
        "spring.jpa.properties.jakarta.persistence.schema-generation.scripts.create-target=target/schema-mysql.sql",
        "spring.jpa.properties.hibernate.hbm2ddl.delimiter=;",
        "spring.jpa.properties.hibernate.format_sql=true"
})
@ActiveProfiles("test")
class SchemaExportTest {

    @Test
    void export() {
        // Context startup writes the script.
    }
}
