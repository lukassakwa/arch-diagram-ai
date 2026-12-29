package com.archdiagram.parser.properties;

import com.archdiagram.model.DataStore;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Odczyt bazy danych z application.properties. */
class ApplicationPropertiesParserTest {

    private static final Path REPO_ROOT = Path.of("src/test/resources/fixtures/microservice-kafka");
    private static final Path MODULES = REPO_ROOT.resolve("microservice-kafka");

    private final ApplicationPropertiesParser parser = new ApplicationPropertiesParser();

    @Test
    void orderUsesDborderDatabase() {
        List<DataStore> stores = parser.parse(REPO_ROOT, MODULES.resolve("microservice-kafka-order"));

        assertEquals(1, stores.size());
        DataStore store = stores.get(0);
        assertEquals("postgresql", store.type());
        assertEquals("postgres", store.host());
        assertEquals("dborder", store.database());
        assertEquals(9, store.evidence().line());
    }

    @Test
    void shippingUsesDbshippingDatabase() {
        List<DataStore> stores = parser.parse(REPO_ROOT, MODULES.resolve("microservice-kafka-shipping"));

        assertEquals(1, stores.size());
        assertEquals("dbshipping", stores.get(0).database());
        assertEquals(11, stores.get(0).evidence().line());
    }

    @Test
    void invoicingUsesDbinvoicingDatabase() {
        List<DataStore> stores = parser.parse(REPO_ROOT, MODULES.resolve("microservice-kafka-invoicing"));

        assertEquals(1, stores.size());
        assertEquals("dbinvoicing", stores.get(0).database());
        assertEquals(11, stores.get(0).evidence().line());
    }
}
