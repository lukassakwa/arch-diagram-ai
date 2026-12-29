package com.archdiagram.flow;

import com.archdiagram.parser.java.JavaStart;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Lista poczatkow przeplywow w calym systemie, ze sciezka widziana przez uzytkownika. */
public final class FlowStarts {

    private final EntryPaths entryPaths;

    public FlowStarts(EntryPaths entryPaths) {
        this.entryPaths = entryPaths;
    }

    public List<FlowStart> find(Map<String, List<JavaStart>> startsByService) {
        List<FlowStart> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        startsByService.forEach((service, starts) -> {
            for (JavaStart s : starts) {
                boolean http = s.kind() == StartKind.HTTP;
                String id = service + " " + switch (s.kind()) {
                    case HTTP -> s.method() + " " + s.path();
                    case TOPIC -> "topik " + s.path();
                    case STARTUP -> "start " + s.javaMethod();
                    case SCHEDULED -> "harmonogram " + s.javaMethod();
                };
                String unique = ids.contains(id) && s.javaMethod() != null ? id + " " + s.javaMethod() : id;
                for (int i = 2; !ids.add(unique); i++) {
                    unique = id + " #" + i;
                }
                result.add(new FlowStart(unique, service, s.kind(), s.method(), s.path(),
                    http ? externalPath(service, s.path()) : null, s.javaMethod(), s.evidence(), s.pattern()));
            }
        });
        return result;
    }

    private String externalPath(String service, String path) {
        List<EntryPaths.Hop> way = entryPaths.find(service, path);
        return way.isEmpty() ? null : way.getFirst().path();
    }
}
