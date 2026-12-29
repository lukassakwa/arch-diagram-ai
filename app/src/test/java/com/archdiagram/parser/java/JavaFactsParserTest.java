package com.archdiagram.parser.java;

import com.archdiagram.model.Endpoint;
import com.archdiagram.model.TopicUse;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Odczyt endpointow i topikow z kodu Java. */
class JavaFactsParserTest {

    private static final Path REPO_ROOT = Path.of("src/test/resources/fixtures/microservice-kafka");
    private static final Path MODULES = REPO_ROOT.resolve("microservice-kafka");

    private final JavaFactsParser parser = new JavaFactsParser();

    @Test
    void orderExposesPostAndPublishesToOrderTopic() {
        JavaFacts facts = parser.parse(REPO_ROOT, MODULES.resolve("microservice-kafka-order"));

        Endpoint post = facts.exposes().stream()
            .filter(e -> e.method().equals("POST") && e.path().equals("/"))
            .findFirst().orElseThrow();
        assertTrue(post.evidence().file().endsWith("microservice-kafka-order/src/main/java/com/ewolff/microservice/order/logic/OrderController.java"));
        assertEquals(66, post.evidence().line());

        assertEquals(1, facts.publishes().size());
        TopicUse publish = facts.publishes().get(0);
        assertEquals("order", publish.topic());
        assertEquals("Order", publish.payloadType());
        assertEquals(34, publish.evidence().line());
        assertTrue(publish.evidence().file().endsWith("OrderService.java"));

        assertTrue(facts.consumes().isEmpty());
    }

    @Test
    void shippingExposesGetAndConsumesOrderTopicAsShipment() {
        JavaFacts facts = parser.parse(REPO_ROOT, MODULES.resolve("microservice-kafka-shipping"));

        Endpoint get = facts.exposes().stream()
            .filter(e -> e.method().equals("GET") && e.path().equals("/"))
            .findFirst().orElseThrow();
        assertEquals(28, get.evidence().line());

        assertEquals(1, facts.consumes().size());
        TopicUse consume = facts.consumes().get(0);
        assertEquals("order", consume.topic());
        assertEquals("Shipment", consume.payloadType());
        assertEquals(24, consume.evidence().line());

        assertTrue(facts.publishes().isEmpty());
    }

    @Test
    void invoicingExposesGetAndConsumesOrderTopicAsInvoice() {
        JavaFacts facts = parser.parse(REPO_ROOT, MODULES.resolve("microservice-kafka-invoicing"));

        Endpoint get = facts.exposes().stream()
            .filter(e -> e.method().equals("GET") && e.path().equals("/"))
            .findFirst().orElseThrow();
        assertEquals(28, get.evidence().line());

        assertEquals(1, facts.consumes().size());
        TopicUse consume = facts.consumes().get(0);
        assertEquals("order", consume.topic());
        assertEquals("Invoice", consume.payloadType());
        assertEquals(24, consume.evidence().line());

        assertTrue(facts.publishes().isEmpty());
    }
}
