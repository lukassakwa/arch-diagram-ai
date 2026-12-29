package com.archdiagram.secrets;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SecretMaskerTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "application.properties | spring.datasource.password=hunter2 x | spring.datasource.password=***",
        "docker-compose.yml | POSTGRES_PASSWORD: hunter2 | POSTGRES_PASSWORD: ***",
        "docker-compose.yml | - API_KEY=hunter2 | - API_KEY=***",
        "application.properties | url=jdbc:postgresql://app:hunter2@db/orders | url=jdbc:postgresql://app:***@db/orders",
        "init.sql | CREATE USER app WITH PASSWORD 'hunter2'; | CREATE USER app WITH PASSWORD '***';",
        "settings.xml | <password>hunter2</password> | <password>***</password>",
        "beans.xml | <property name=\"password\" value=\"hunter2\"/> | <property name=\"password\" value=\"***\"/>",
        "run.sh | app --password hunter2 --port 80 | app --password *** --port 80",
        "Config.java | String dbPassword = \"hunter2\"; | String dbPassword = \"***\";",
        "Config.java | ds.setPassword(\"hunter2\"); | ds.setPassword(\"***\");",
        "Config.java | props.put(\"db.password\", \"hunter2\"); | props.put(\"db.password\", \"***\");",
    })
    void masksSecretValues(String file, String line, String expected) {
        assertEquals(expected, SecretMasker.maskLine(file, line));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "spring.datasource.url=jdbc:postgresql://postgres/dborder",
        "spring.datasource.password=${DB_PASSWORD}",
        "ProxyPass /order http://order:8080",
        "KAFKA_ZOOKEEPER_CONNECT: zookeeper:2181",
    })
    void leavesArchitectureFactsUntouched(String line) {
        assertEquals(line, SecretMasker.maskLine("application.properties", line));
    }

    @Test
    void masksPrivateKeyBodyAndKeepsLineNumbers() {
        List<String> masked = SecretMasker.maskLines("id.pem",
            List.of("-----BEGIN RSA PRIVATE KEY-----", "MIIabc", "-----END RSA PRIVATE KEY-----", "port=80"));

        assertEquals(List.of("-----BEGIN RSA PRIVATE KEY-----", "***", "-----END RSA PRIVATE KEY-----", "port=80"), masked);
    }

    @Test
    void masksValuesOfSensitiveVariablesInParserFacts() throws Exception {
        String masked = SecretMasker.maskJson(new ObjectMapper().readTree("""
            {"environment":[{"key":"DB_PASSWORD","value":"hunter2","evidence":{"snippet":"DB_PASSWORD: hunter2","line":3}},
                            {"key":"DB_HOST","value":"postgres"}]}""")).toString();

        assertFalse(masked.contains("hunter2"), masked);
        assertEquals(true, masked.contains("\"postgres\"") && masked.contains("\"line\":3"), masked);
    }
}
