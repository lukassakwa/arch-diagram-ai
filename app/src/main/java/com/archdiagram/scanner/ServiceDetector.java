package com.archdiagram.scanner;

import com.archdiagram.parser.compose.ComposeFile;
import com.archdiagram.parser.compose.ComposeService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Wykrywa mikroserwisy bez LLM, laczac kontener z docker-compose z modulem Mavena opartym na Spring Boot */
public final class ServiceDetector {

    public List<DetectedService> detect(Path repoRoot, Path composeFilePath, ComposeFile compose) {
        Path baseDir = composeFilePath.toAbsolutePath().normalize().getParent();
        Path root = repoRoot.toAbsolutePath().normalize();
        List<Path> modules = springBootModules(root);

        List<DetectedService> detected = new ArrayList<>();
        for (ComposeService service : compose.services()) {
            moduleOf(service, baseDir, modules).ifPresent(module -> detected.add(new DetectedService(service.name(),
                module, service.evidence(), SpringBootPomDetector.springBootEvidence(root, module.resolve("pom.xml")))));
        }
        return detected;
    }

    private static Optional<Path> moduleOf(ComposeService service, Path baseDir, List<Path> modules) {
        if (service.buildContext() != null) {
            Path context = baseDir.resolve(service.buildContext()).normalize();
            Optional<Path> dockerfileDir = Optional.ofNullable(service.dockerfile())
                .map(d -> context.resolve(d).normalize().getParent());
            Optional<Path> built = dockerfileDir.filter(modules::contains)
                .or(() -> Optional.of(context).filter(modules::contains));
            if (built.isPresent() || service.image() == null) {
                return built;
            }
        }
        String image = service.image().replaceFirst("[:@][^/]*$", "");
        String imageName = image.substring(image.lastIndexOf('/') + 1);
        return only(modules, m -> isNamed(m, imageName))
            .or(() -> only(modules, m -> isNamed(m, service.name())));
    }

    private static boolean isNamed(Path module, String name) {
        return module.getFileName().toString().equalsIgnoreCase(name)
            || SpringBootPomDetector.artifactId(module.resolve("pom.xml")).filter(name::equalsIgnoreCase).isPresent();
    }

    private static Optional<Path> only(List<Path> modules, Predicate<Path> condition) {
        List<Path> matching = modules.stream().filter(condition).toList();
        return matching.size() == 1 ? Optional.of(matching.get(0)) : Optional.empty();
    }

    private static List<Path> springBootModules(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> p.getFileName().toString().equals("pom.xml"))
                .filter(SpringBootPomDetector::isSpringBoot)
                .map(Path::getParent).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
