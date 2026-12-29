package com.archdiagram.agent;

import com.archdiagram.model.InfraContract;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;

/** Spina {@link InfraAgent} (proxy AiServices) z {@link CodeReaderTools} ograniczonymi do plikow infrastruktury. */
public final class InfraAgentRunner {

    private final InfraAgent agent;

    public InfraAgentRunner(ChatModel chatModel, ReadScope scope) {
        this.agent = AiServices.builder(InfraAgent.class)
            .chatModel(chatModel)
            .tools(new CodeReaderTools(scope))
            .build();
    }

    public InfraAgentRunner(InfraAgent agent) {
        this.agent = agent;
    }

    public InfraContract analyze(String composeJson, String infraContainerNames, String knownRoutes) {
        return agent.analyze(composeJson, infraContainerNames, knownRoutes);
    }
}
