package com.archdiagram.agent;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;

import java.nio.file.Path;

/** Uruchamia {@link OwnerAgent} z narzedziami ograniczonymi do katalogu jego serwisu. */
public final class OwnerAgentRunner {

    private final String serviceId;
    private final OwnerAgent agent;
    private final EvidenceRerooter rerooter;

    public OwnerAgentRunner(String serviceId, ChatModel chatModel, Path repoDir, Path moduleDir) {
        this.serviceId = serviceId;
        this.agent = AiServices.builder(OwnerAgent.class)
            .chatModel(chatModel)
            .tools(new CodeReaderTools(moduleDir))
            .build();
        this.rerooter = EvidenceRerooter.forToolRoot(repoDir, moduleDir);
    }

    public OwnerAgentRunner(String serviceId, OwnerAgent agent) {
        this.serviceId = serviceId;
        this.agent = agent;
        this.rerooter = EvidenceRerooter.NONE;
    }

    public String serviceId() {
        return serviceId;
    }

    public OwnerFindings enrich(String knownFactsJson, String elementNames) {
        return rerooter.reroot(agent.enrich(serviceId, knownFactsJson, elementNames));
    }

    public PublishGapAnswer answerPublishGap(String question) {
        return rerooter.reroot(agent.answerPublishGap(serviceId, question));
    }
}
