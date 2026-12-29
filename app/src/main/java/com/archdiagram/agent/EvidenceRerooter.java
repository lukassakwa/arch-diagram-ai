package com.archdiagram.agent;

import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;

import java.nio.file.Path;

/** Zamienia sciezki w dowodach agenta na wzgledne wobec katalogu repozytorium. */
final class EvidenceRerooter {

    static final EvidenceRerooter NONE = new EvidenceRerooter("");

    private final String prefix;

    private EvidenceRerooter(String prefix) {
        this.prefix = prefix;
    }

    static EvidenceRerooter forToolRoot(Path repoDir, Path toolRoot) {
        String relative = repoDir.toAbsolutePath().normalize()
            .relativize(toolRoot.toAbsolutePath().normalize())
            .toString().replace('\\', '/');
        return new EvidenceRerooter(relative.isEmpty() ? "" : relative + "/");
    }

    Evidence reroot(Evidence e) {
        if (e == null || prefix.isEmpty() || e.file() == null) {
            return e;
        }
        String file = e.file().replace('\\', '/');
        if (file.startsWith(prefix)) {
            return file.equals(e.file()) ? e : new Evidence(file, e.line(), e.snippet());
        }
        return new Evidence(prefix + file, e.line(), e.snippet());
    }

    String toolPath(String repoPath) {
        return repoPath.startsWith(prefix) ? repoPath.substring(prefix.length()) : repoPath;
    }

    private HttpCall reroot(HttpCall c) {
        return new HttpCall(c.targetHost(), c.method(), c.path(), reroot(c.evidence()));
    }

    OwnerFindings reroot(OwnerFindings f) {
        return new OwnerFindings(f.responsibility(),
            f.calls().stream().map(this::reroot).toList(),
            f.unresolved());
    }

    PublishGapAnswer reroot(PublishGapAnswer a) {
        return new PublishGapAnswer(a.resolved(), a.payloadType(), reroot(a.evidence()));
    }
}
