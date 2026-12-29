package com.archdiagram.parser.java;

import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Metody, ktore Spring wola po zdarzeniu: swoim wlasnym (np. start aplikacji) albo wyslanym przez {@code
 * publishEvent}.
 */
final class EventListeners {

    private static final String SPRING = "org.springframework.";

    record Listener(MethodDeclaration method, List<Type> events, String condition) {
    }

    private final List<Listener> all;

    EventListeners(JavaTypes types) {
        all = types.all().stream().flatMap(t -> t.getMethods().stream()).flatMap(m -> annotation(m)
            .map(a -> new Listener(m, events(m, a), condition(a))).stream()).toList();
    }

    List<Listener> all() {
        return all;
    }

    static boolean isStart(MethodDeclaration method) {
        return annotation(method).filter(a -> {
            List<Type> events = events(method, a);
            return events.isEmpty() || events.stream().anyMatch(e -> e instanceof ClassOrInterfaceType named
                && JavaTypes.isFrom(SPRING, named));
        }).isPresent();
    }

    private static Optional<AnnotationExpr> annotation(MethodDeclaration method) {
        return method.getAnnotationByName("EventListener").or(() -> method.getAnnotationByName("TransactionalEventListener"));
    }

    private static List<Type> events(MethodDeclaration method, AnnotationExpr annotation) {
        List<Type> declared = annotation.findAll(ClassExpr.class).stream().map(ClassExpr::getType).toList();
        return !declared.isEmpty() ? declared : method.getParameters().stream().limit(1).map(p -> p.getType()).toList();
    }

    private static String condition(AnnotationExpr annotation) {
        return Stream.of(annotation).filter(AnnotationExpr::isNormalAnnotationExpr)
            .flatMap(a -> a.asNormalAnnotationExpr().getPairs().stream())
            .filter(p -> p.getNameAsString().equals("condition")).map(MemberValuePair::getValue)
            .map(v -> v.isStringLiteralExpr() ? v.asStringLiteralExpr().asString() : v.toString()).findFirst().orElse(null);
    }
}
