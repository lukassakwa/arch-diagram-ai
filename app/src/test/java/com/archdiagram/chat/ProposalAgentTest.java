package com.archdiagram.chat;

import com.archdiagram.change.ChangeKind;
import com.archdiagram.chat.ProposalAgent.Draft;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Zapytanie, ktore naprawde wychodzi do modelu, i odczytanie jego odpowiedzi. */
class ProposalAgentTest {

    @Test
    void requestHasASchemaAndTheAnswerIsReadIntoADraft() {
        ChatRequest[] sent = new ChatRequest[1];
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                sent[0] = request;
                return ChatResponse.builder().aiMessage(AiMessage.from("""
                    {"title": "T", "elements": [{"kind": "ADDED", "id": "x", "role": "", "technology": "", "description": "d",
                    "reason": "r", "basis": ["U1"]}], "relations": [], "noChange": ""}""")).build();
            }

            @Override
            public Set<Capability> supportedCapabilities() {
                return Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
            }
        };
        Draft draft = AiServices.create(ProposalAgent.class, model).propose("SYS", "FAKTY", "UST", "REK", "POPR");

        assertEquals(ChangeKind.ADDED, draft.elements().getFirst().kind());
        String messages = sent[0].messages().toString();
        for (String part : new String[] {"SYS", "FAKTY", "UST", "REK", "POPR"}) {
            assertTrue(messages.contains(part), part);
        }
        assertFalse(messages.contains("{{"), messages);
        String schema = sent[0].responseFormat().jsonSchema().toString();
        assertTrue(schema.contains("newLabel") && schema.contains("REMOVED") && schema.contains("noChange"), schema);
    }
}
