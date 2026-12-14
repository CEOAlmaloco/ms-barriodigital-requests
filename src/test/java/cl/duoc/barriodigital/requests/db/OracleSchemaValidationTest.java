package cl.duoc.barriodigital.requests.db;

import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contra un Oracle con las migraciones Flyway aplicadas, Hibernate valida que las entidades calcen con el esquema
 * (ddl-auto=validate, igual que en produccion). Solo corre si ORACLE_IT_URL esta definido (CI); en local se omite.
 */
@EnabledIfEnvironmentVariable(named = "ORACLE_IT_URL", matches = ".+")
@SpringBootTest(classes = OracleSchemaValidationTest.Cfg.class, properties = {
        "spring.datasource.url=${ORACLE_IT_URL}",
        "spring.datasource.username=${ORACLE_IT_USER}",
        "spring.datasource.password=${ORACLE_IT_PASSWORD}",
        "spring.datasource.driver-class-name=oracle.jdbc.OracleDriver",
        "spring.datasource.hikari.connection-init-sql=ALTER SESSION SET CURRENT_SCHEMA=${ORACLE_IT_SCHEMA}",
        "spring.datasource.hikari.data-source-properties.oracle.net.tns_admin=.",
        "spring.jpa.database-platform=org.hibernate.dialect.OracleDialect",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.jdbc.time_zone=UTC",
        "spring.sql.init.mode=never"
})
class OracleSchemaValidationTest {

    @Configuration
    @AutoConfigurationPackage(basePackages = "cl.duoc.barriodigital.requests")
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
    static class Cfg {
    }

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Test
    void entidadesCalzanConElEsquemaMigrado() {
        assertThat(entityManagerFactory.isOpen()).isTrue();
    }
}