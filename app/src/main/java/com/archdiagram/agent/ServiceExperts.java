package com.archdiagram.agent;

import com.archdiagram.agent.ServiceExpert.ExpertAnswer;
import com.archdiagram.agent.ServiceExpert.Fact;
import com.archdiagram.linker.EvidenceValidator;
import com.archdiagram.model.Evidence;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** Pytania do wlascicieli. */
public final class ServiceExperts {

    public static final String INFRASTRUCTURE = "infrastruktura";

    private static final int MIN_PROOF = 5;

    public record OwnerAnswer(String owner, String question, List<Fact> facts, List<String> notInCode, List<String> unproven) {
    }

    private final String modelName;
    private final Function<ReadScope, ServiceExpert> experts;
    private final AgentCache cache;
    private final boolean useCache;
    private final Path repoDir;
    private final Map<String, ReadScope> scopes;

    public ServiceExperts(String modelName, ChatModel reasoningModel, AgentCache cache, boolean useCache, Path repoDir,
                          Map<String, Path> modules, ReadScope infrastructure) {
        this(modelName, scope -> AiServices.builder(ServiceExpert.class).chatModel(reasoningModel)
            .tools(new CodeReaderTools(scope)).build(), cache, useCache, repoDir, modules, infrastructure);
    }

    ServiceExperts(String modelName, Function<ReadScope, ServiceExpert> experts, AgentCache cache, boolean useCache,
                   Path repoDir, Map<String, Path> modules, ReadScope infrastructure) {
        this.modelName = modelName;
        this.experts = experts;
        this.cache = cache;
        this.useCache = useCache;
        this.repoDir = repoDir;
        this.scopes = new LinkedHashMap<>();
        modules.forEach((id, dir) -> scopes.put(id, ReadScope.of(dir)));
        scopes.putIfAbsent(INFRASTRUCTURE, infrastructure);
    }

    public Set<String> owners() {
        return scopes.keySet();
    }

    public OwnerAnswer ask(String owner, String question) {
        ReadScope scope = scopes.get(owner);
        if (scope == null) {
            throw new IllegalArgumentException("nie ma właściciela \"" + owner + "\"; są: " + String.join(", ", owners()));
        }
        String asked = question.strip();
        ExpertAnswer answer = cache.getOrAsk(AgentCache.key(ServiceExpert.class, scope, modelName, owner, asked),
            ExpertAnswer.class, useCache, () -> experts.apply(scope).answer(owner, asked));

        EvidenceRerooter rerooter = EvidenceRerooter.forToolRoot(repoDir, scope.root());
        List<Fact> facts = new ArrayList<>();
        List<String> unproven = new ArrayList<>();
        for (Fact fact : orEmpty(answer.facts())) {
            String text = fact == null ? "" : clean(fact.text());
            if (text.isEmpty()) {
                continue;
            }
            List<Evidence> proofs = orEmpty(fact.evidence()).stream().filter(Objects::nonNull).map(rerooter::reroot)
                .filter(e -> isProof(e, scope)).distinct().toList();
            if (proofs.isEmpty()) {
                unproven.add(text);
            } else {
                facts.add(new Fact(text, proofs));
            }
        }
        List<String> notInCode = new ArrayList<>(orEmpty(answer.notInCode()).stream().map(ServiceExperts::clean)
            .filter(t -> !t.isEmpty()).toList());
        if (facts.isEmpty() && notInCode.isEmpty()) {
            notInCode.add("Nie widać w kodzie odpowiedzi na to pytanie.");
        }
        return new OwnerAnswer(owner, asked, facts, notInCode, unproven);
    }

    private boolean isProof(Evidence e, ReadScope scope) {
        return e.file() != null && e.snippet() != null && e.snippet().strip().length() >= MIN_PROOF
            && scope.canRead(repoDir.resolve(e.file()).toAbsolutePath().normalize())
            && new EvidenceValidator(repoDir).isValid(e);
    }

    private static String clean(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
