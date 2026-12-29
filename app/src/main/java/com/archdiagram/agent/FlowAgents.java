package com.archdiagram.agent;

import com.archdiagram.agent.FlowMatcher.FlowMatch;
import com.archdiagram.agent.StepDescriber.StepDescription;
import com.archdiagram.agent.StepDescriber.StepDescriptions;
import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.agent.UncertaintyChecker.Verdict;
import com.archdiagram.linker.EvidenceValidator;
import com.archdiagram.model.Evidence;
import com.archdiagram.secrets.SecretMasker;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** LLM w "Znajdz flow": pilnuje, zeby odpowiedzi nie wyszly poza to, co znalazl parser, i zapamietuje je na dysku. */
public final class FlowAgents {

    private static final int MAX_DESCRIPTION = 100;
    private static final int MIN_PROOF = 5;

    private final String modelName;
    private final Path repoDir;
    private static final String MATCHER_MODE = "reasoning";

    private final Map<String, Path> modules;
    private final FlowMatcher matcher;
    private final StepDescriber describer;
    private final Function<Path, UncertaintyChecker> checkers;
    private final AgentCache cache;
    private final boolean useCache;

    public FlowAgents(String modelName, ChatModel chatModel, ChatModel reasoningModel, AgentCache cache, boolean useCache, Path repoDir,
                      Map<String, Path> modules) {
        this(modelName, AiServices.create(FlowMatcher.class, reasoningModel), AiServices.create(StepDescriber.class, chatModel),
            moduleDir -> AiServices.builder(UncertaintyChecker.class).chatModel(reasoningModel)
                .tools(new CodeReaderTools(moduleDir)).build(),
            cache, useCache, repoDir, modules);
    }

    FlowAgents(String modelName, FlowMatcher matcher, StepDescriber describer,
               Function<Path, UncertaintyChecker> checkers, AgentCache cache, boolean useCache, Path repoDir,
               Map<String, Path> modules) {
        this.modelName = modelName;
        this.matcher = matcher;
        this.describer = describer;
        this.checkers = checkers;
        this.repoDir = repoDir;
        this.modules = modules;
        this.cache = cache;
        this.useCache = useCache;
    }

    public List<Integer> match(String question, List<String> starts) {
        String list = IntStream.range(0, starts.size()).mapToObj(i -> (i + 1) + ". " + starts.get(i))
            .collect(Collectors.joining("\n"));
        FlowMatch answer = cached(FlowMatcher.class, FlowMatch.class, () -> matcher.match(question, list), question, list, MATCHER_MODE);
        return orEmpty(answer.candidates()).stream()
            .filter(c -> c != null && c.fits() && c.number() >= 1 && c.number() <= starts.size())
            .map(c -> c.number() - 1).distinct().toList();
    }

    public Map<String, String> describe(String start, String stepsJson, Set<String> ids) {
        StepDescriptions answer = cached(StepDescriber.class, StepDescriptions.class,
            () -> describer.describe(start, stepsJson), start, stepsJson);
        Map<String, String> result = new LinkedHashMap<>();
        for (StepDescription step : orEmpty(answer.steps())) {
            String text = step == null || step.id() == null || step.text() == null ? "" : step.text().replaceAll("\\s+", " ").strip();
            if (!text.isEmpty() && text.length() <= MAX_DESCRIPTION && ids.contains(step.id())) {
                result.putIfAbsent(step.id(), text);
            }
        }
        return result;
    }

    public CheckAnswer check(String serviceId, String start, String entry, String label, List<Evidence> known) {
        Path moduleDir = modules.get(serviceId);
        if (moduleDir == null) {
            throw new IllegalStateException("brak kodu serwisu " + serviceId);
        }
        EvidenceRerooter rerooter = EvidenceRerooter.forToolRoot(repoDir, moduleDir);
        String call = label + known.stream().map(e -> " | " + rerooter.toolPath(e.file()) + ":" + e.line() + ": "
            + SecretMasker.maskLine(e.file(), e.snippet())).collect(Collectors.joining());
        CheckAnswer answer = cached(AgentCache.key(UncertaintyChecker.class, moduleDir, modelName, serviceId, start, entry, call),
            CheckAnswer.class, () -> checkers.apply(moduleDir).check(serviceId, start, entry, call));

        String reason = answer.reason() == null ? "" : answer.reason().replaceAll("\\s+", " ").strip();
        if (answer.verdict() == null || answer.verdict() == Verdict.UNDECIDABLE) {
            return answer.with(Verdict.UNDECIDABLE, reason, List.of());
        }
        List<Evidence> proofs = orEmpty(answer.evidence()).stream().filter(Objects::nonNull).map(rerooter::reroot)
            .filter(e -> isProof(e, moduleDir, known)).distinct().toList();
        return proofs.isEmpty()
            ? answer.with(Verdict.UNDECIDABLE, "agent nie podał dowodu, który da się sprawdzić" + (reason.isEmpty() ? "" : "; napisał: " + reason), List.of())
            : answer.with(answer.verdict(), reason, proofs);
    }

    private boolean isProof(Evidence e, Path moduleDir, List<Evidence> known) {
        return e.file() != null && e.snippet() != null && e.snippet().strip().length() >= MIN_PROOF
            && repoDir.resolve(e.file()).toAbsolutePath().normalize().startsWith(moduleDir.toAbsolutePath().normalize())
            && known.stream().noneMatch(k -> k.file().equals(e.file()) && k.line() == e.line())
            && new EvidenceValidator(repoDir).isValid(e);
    }

    private <T> T cached(Class<?> agent, Class<T> type, Supplier<T> call, String... inputs) {
        return cached(AgentCache.key(agent, modelName, inputs), type, call);
    }

    private <T> T cached(String key, Class<T> type, Supplier<T> call) {
        return cache.getOrAsk(key, type, useCache, call);
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
