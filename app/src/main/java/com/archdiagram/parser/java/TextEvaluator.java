package com.archdiagram.parser.java;

import com.archdiagram.parser.properties.SpringConfig;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LiteralStringValueExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.stmt.ReturnStmt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Odtwarza tekst wyrazenia Javy, zwykle adresu URL, bez uruchamiania kodu: laczy literaly, stale, pola, zmienne
 * lokalne, {@code String.format}, metody pomocnicze tej samej klasy i {@code @Value} z konfiguracji.
 */
final class TextEvaluator {

    static final String UNKNOWN = "{}";

    private static final int MAX_DEPTH = 12;
    private static final Pattern FORMAT_SPECIFIER = Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]");
    private static final Set<String> TRANSPARENT = Set.of("toUriString", "toUri", "toString", "build", "buildAndExpand",
        "encode", "expand", "queryParam", "queryParams", "queryParamIfPresent", "trim", "strip", "uriVariables");
    private static final Set<String> FROM_ARGUMENT = Set.of("create", "fromHttpUrl", "fromUriString", "fromUri", "valueOf",
        "requireNonNull");

    private final Map<String, ClassOrInterfaceDeclaration> typesByName;
    private final SpringConfig config;

    TextEvaluator(Map<String, ClassOrInterfaceDeclaration> typesByName, SpringConfig config) {
        this.typesByName = typesByName;
        this.config = config;
    }

    String evaluate(Expression expression) {
        return config.resolve(evaluate(expression, 0));
    }

    private String evaluate(Expression e, int depth) {
        if (depth > MAX_DEPTH) {
            return UNKNOWN;
        }
        int next = depth + 1;
        if (e instanceof StringLiteralExpr text) {
            return text.asString();
        }
        if (e instanceof TextBlockLiteralExpr block) {
            return block.asString();
        }
        if (e instanceof LiteralStringValueExpr literal) {
            return literal.getValue();
        }
        if (e instanceof EnclosedExpr enclosed) {
            return evaluate(enclosed.getInner(), next);
        }
        if (e instanceof CastExpr cast) {
            return evaluate(cast.getExpression(), next);
        }
        if (e instanceof BinaryExpr sum && sum.getOperator() == BinaryExpr.Operator.PLUS) {
            return evaluate(sum.getLeft(), next) + evaluate(sum.getRight(), next);
        }
        if (e instanceof ConditionalExpr choice) {
            return best(List.of(choice.getThenExpr(), choice.getElseExpr()), next);
        }
        if (e instanceof NameExpr name) {
            return variable(name, name.getNameAsString(), next);
        }
        if (e instanceof FieldAccessExpr access) {
            if (access.getScope().isThisExpr()) {
                return enclosingType(access).map(t -> field(t, access.getNameAsString(), next)).orElse(UNKNOWN);
            }
            String owner = access.getScope().toString().replaceFirst("^.*\\.", "");
            return Optional.ofNullable(typesByName.get(owner))
                .map(t -> field(t, access.getNameAsString(), next)).orElse(UNKNOWN);
        }
        return e instanceof MethodCallExpr call ? call(call, next) : UNKNOWN;
    }

    private String call(MethodCallExpr call, int depth) {
        String name = call.getNameAsString();
        List<Expression> arguments = call.getArguments();
        Optional<Expression> scope = call.getScope();
        if (name.equals("format") && !arguments.isEmpty() && scope.map(Object::toString).orElse("").equals("String")) {
            return format(evaluate(arguments.get(0), depth), arguments.subList(1, arguments.size()), depth);
        }
        if (name.equals("formatted") && scope.isPresent()) {
            return format(evaluate(scope.get(), depth), arguments, depth);
        }
        if ((name.equals("concat") || name.equals("path") || name.equals("pathSegment")) && scope.isPresent()) {
            StringBuilder text = new StringBuilder(evaluate(scope.get(), depth));
            for (Expression argument : arguments) {
                text.append(name.equals("pathSegment") ? "/" : "").append(evaluate(argument, depth));
            }
            return text.toString();
        }
        if (FROM_ARGUMENT.contains(name) && scope.isPresent() && !arguments.isEmpty()) {
            return evaluate(arguments.get(0), depth);
        }
        if (TRANSPARENT.contains(name) && scope.isPresent()) {
            return evaluate(scope.get(), depth);
        }
        if (scope.isEmpty() || scope.get().isThisExpr()) {
            return enclosingType(call).stream()
                .flatMap(type -> type.getMethodsByName(name).stream())
                .filter(method -> method.getParameters().size() == arguments.size())
                .findFirst()
                .map(method -> best(method.findAll(ReturnStmt.class).stream()
                    .flatMap(r -> r.getExpression().stream()).toList(), depth))
                .orElse(UNKNOWN);
        }
        return UNKNOWN;
    }

    private String format(String pattern, List<Expression> arguments, int depth) {
        int[] index = {0};
        return FORMAT_SPECIFIER.matcher(pattern).replaceAll(m -> Matcher.quoteReplacement(
            index[0] < arguments.size() ? evaluate(arguments.get(index[0]++), depth) : UNKNOWN));
    }

    private String best(List<Expression> candidates, int depth) {
        String best = UNKNOWN;
        for (Expression candidate : candidates) {
            String value = evaluate(candidate, depth);
            int difference = unknowns(best) - unknowns(value);
            if (best.equals(UNKNOWN) || difference > 0 || difference == 0 && value.length() > best.length()) {
                best = value;
            }
        }
        return best;
    }

    private static int unknowns(String text) {
        return text.split(Pattern.quote(UNKNOWN), -1).length - 1;
    }

    private String variable(Node usage, String name, int depth) {
        Optional<CallableDeclaration<?>> callable = enclosingCallable(usage);
        if (callable.isPresent()) {
            List<Expression> values = new ArrayList<>();
            boolean local = false;
            for (VariableDeclarator v : callable.get().findAll(VariableDeclarator.class)) {
                if (v.getNameAsString().equals(name)) {
                    local = true;
                    v.getInitializer().ifPresent(values::add);
                }
            }
            for (Parameter p : callable.get().getParameters()) {
                if (p.getNameAsString().equals(name)) {
                    return injected(p).orElse(UNKNOWN);
                }
            }
            if (local) {
                values.addAll(assignments(callable.get(), name));
                return best(values, depth);
            }
        }
        return enclosingType(usage).filter(t -> declares(t, name)).map(t -> field(t, name, depth))
            .orElseGet(() -> typesByName.values().stream()
                .filter(t -> name.equals(name.toUpperCase()) && declares(t, name))
                .findFirst().map(t -> field(t, name, depth)).orElse(UNKNOWN));
    }

    private static boolean declares(ClassOrInterfaceDeclaration type, String field) {
        return type.getFieldByName(field).isPresent();
    }

    private String field(ClassOrInterfaceDeclaration type, String name, int depth) {
        Optional<FieldDeclaration> field = type.getFieldByName(name);
        if (field.isEmpty()) {
            return UNKNOWN;
        }
        Optional<String> injected = injected(field.get());
        if (injected.isPresent()) {
            return injected.get();
        }
        List<Expression> values = new ArrayList<>();
        field.get().getVariables().stream().filter(v -> v.getNameAsString().equals(name))
            .forEach(v -> v.getInitializer().ifPresent(values::add));
        values.addAll(assignments(type, "this." + name));
        type.getConstructors().stream()
            .filter(c -> c.getParameters().stream().noneMatch(p -> p.getNameAsString().equals(name)))
            .forEach(c -> values.addAll(assignments(c, name)));
        return best(values, depth);
    }

    private static List<Expression> assignments(Node scope, String target) {
        return scope.findAll(AssignExpr.class).stream()
            .filter(a -> a.getOperator() == AssignExpr.Operator.ASSIGN && a.getTarget().toString().equals(target))
            .map(AssignExpr::getValue).toList();
    }

    private Optional<String> injected(NodeWithAnnotations<?> node) {
        return node.getAnnotationByName("Value")
            .filter(AnnotationExpr::isSingleMemberAnnotationExpr)
            .map(a -> ((SingleMemberAnnotationExpr) a).getMemberValue())
            .filter(StringLiteralExpr.class::isInstance)
            .map(v -> config.resolve(((StringLiteralExpr) v).asString()))
            .map(v -> v.contains("${") || v.contains("#{") ? UNKNOWN : v);
    }

    private static Optional<ClassOrInterfaceDeclaration> enclosingType(Node node) {
        return node.findAncestor(ClassOrInterfaceDeclaration.class);
    }

    @SuppressWarnings("unchecked")
    private static Optional<CallableDeclaration<?>> enclosingCallable(Node node) {
        return node.findAncestor(CallableDeclaration.class).map(c -> (CallableDeclaration<?>) c);
    }

    static Optional<MethodDeclaration> enclosingMethod(Node node) {
        return node.findAncestor(MethodDeclaration.class);
    }
}
