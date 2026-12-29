package com.archdiagram.analysis;

import com.archdiagram.agent.ServiceExperts;
import com.archdiagram.change.ChangeService;
import com.archdiagram.chat.ChangeConversation;
import com.archdiagram.chat.ChatListener;
import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.FlowTracer;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.structurizr.Workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

public record AnalysisResult(ArchitectureModel model, Path repoDir, Workspace workspace,
    Map<String, Evidence> composeEvidence, List<FlowStart> starts, FlowTracer tracer, FlowService flows, ChangeService changes,
    Supplier<ServiceExperts> experts, Function<ChatListener, ChangeConversation> conversations,
    List<Path> files) {
}
