package com.archdiagram.parser.java;

import com.archdiagram.flow.StartKind;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.TopicUse;
import com.archdiagram.parser.java.CodeAction.Kind;
import com.archdiagram.parser.java.JavaFactsParser.SourceFile;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.expr.TypePatternExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.nodeTypes.SwitchNode;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.BreakStmt;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.ContinueStmt;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt;
import com.github.javaparser.ast.stmt.LocalRecordDeclarationStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Buduje {@link CodeIndex} jednego serwisu. */
final class CodeIndexBuilder {

    private static final Set<String> COMPONENTS = Set.of("Component", "Service", "Repository", "Controller",
        "RestController", "ControllerAdvice", "RestControllerAdvice", "Configuration", "SpringBootApplication");
    private static final String SPRING_AI = "org.springframework.ai.";
    private static final Comparator<Evidence> BY_PLACE = Comparator.comparing(Evidence::file).thenComparing(Evidence::line);
    private static final Set<String> OBJECT_METHODS = Set.of("equals", "hashCode", "toString", "getClass");

    record Connections(Map<Node, HttpCall> http, Map<Node, TopicUse> publishes,
        Map<Node, Map<Node, HttpCall>> feign, Map<Node, Unrecognized> unrecognized) {

        Connections() {
            this(new IdentityHashMap<>(), new IdentityHashMap<>(), new IdentityHashMap<>(), new IdentityHashMap<>());
        }
    }

    record Unrecognized(String label, Evidence evidence) {
    }

    private static final Set<String> SENDING = Set.of("retrieve", "exchange", "exchangeToMono", "exchangeToFlux",
        "exchangeForRequiredValue");
    private static final Set<String> WITH_ELEMENT = Set.of("forEach", "forEachOrdered", "map", "mapToInt", "mapToLong",
        "mapToDouble", "mapToObj", "flatMap", "filter", "peek", "anyMatch", "allMatch", "noneMatch", "ifPresent",
        "ifPresentOrElse", "removeIf", "takeWhile", "dropWhile");
    private static final Set<String> SAME_ELEMENT = Set.of("stream", "parallelStream", "filter", "sorted", "distinct",
        "limit", "skip", "peek", "takeWhile", "dropWhile", "toList", "findFirst", "findAny", "parallel", "sequential");

    private final EventListeners events;
    private final JavaTypes types;
    private final Connections connections;
    private final Map<Node, SourceFile> files = new IdentityHashMap<>();
    private final Map<Node, String> ids = new IdentityHashMap<>();
    private final Set<Object> used = Collections.newSetFromMap(new IdentityHashMap<>());
    private CodeIndex index;

    CodeIndexBuilder(List<SourceFile> sources, Connections connections) {
        this.types = new JavaTypes(sources.stream().map(SourceFile::unit).toList());
        this.events = new EventListeners(types);
        this.connections = connections;
        sources.forEach(f -> files.put(f.unit(), f));
    }

    CodeIndex build() {
        for (TypeDeclaration<?> type : types.all()) {
            String name = type.getFullyQualifiedName().orElseThrow();
            type.getMethods().forEach(m -> ids.put(m, name + "." + m.getNameAsString() + parameters(m)));
            type.getConstructors().forEach(c -> ids.put(c, name + ".<init>" + parameters(c)));
            if (type.getConstructors().isEmpty()) {
                ids.put(type, name + ".<init>()");
            }
        }
        Map<String, CodeMethod> methods = new LinkedHashMap<>();
        Map<String, List<String>> starts = new LinkedHashMap<>();
        for (TypeDeclaration<?> type : types.all()) {
            List<String> before = modelAttributes(type);
            for (MethodDeclaration method : type.getMethods()) {
                method.getBody().ifPresent(body -> put(methods, ids.get(method), new BodyReader().read(body), before));
                starts.put(CodeIndex.startKey(file(method).label(), signature(method)), withBody(type, List.of(method)));
            }
            type.getConstructors().forEach(c -> put(methods, ids.get(c), readConstructor(type, c), List.of()));
            if (type.getConstructors().isEmpty()) {
                put(methods, ids.get(type), readConstructor(type, null), List.of());
            }
            springConstructor(type).ifPresent(c -> starts.put(CodeIndex.startKey(file(type).label(),
                constructorSignature(type, c)), List.of(ids.get(c))));
        }
        List<String> tools = types.all().stream().flatMap(t -> t.getMethods().stream())
            .filter(m -> m.getBody().isPresent() && m.getAnnotationByName("Tool").isPresent()).map(ids::get).toList();
        index = new CodeIndex(methods, starts, tools, outsideMethods(), connections.feign().values().stream()
            .flatMap(client -> client.values().stream()).filter(call -> !used.contains(call))
            .sorted(Comparator.comparing(HttpCall::evidence, BY_PLACE)).toList());
        return index;
    }

    private List<CodeAction> outsideMethods() {
        Stream<CodeAction> http = connections.http().values().stream().filter(c -> !used.contains(c))
            .map(c -> new CodeAction(Kind.HTTP, null, c, null, List.of(), null, false, c.evidence(), null));
        Stream<CodeAction> topics = connections.publishes().values().stream().filter(t -> !used.contains(t))
            .map(t -> new CodeAction(Kind.PUBLISH, t.topic(), null, null, List.of(), null, false, t.evidence(), null));
        Stream<CodeAction> unknown = connections.unrecognized().values().stream().filter(u -> !used.contains(u))
            .map(u -> new CodeAction(Kind.UNRECOGNIZED, u.label(), null, null, List.of(), null, false, u.evidence(), null));
        return Stream.of(http, topics, unknown).flatMap(s -> s).sorted(Comparator.comparing(CodeAction::evidence, BY_PLACE)).toList();
    }

    private static void put(Map<String, CodeMethod> methods, String id, List<CodeAction> actions, List<String> before) {
        methods.put(id, new CodeMethod(id, actions, before));
    }

    private static String parameters(CallableDeclaration<?> callable) {
        return callable.getParameters().stream().map(Parameter::getTypeAsString).collect(Collectors.joining(", ", "(", ")"));
    }

    static String signature(MethodDeclaration method) {
        return JavaTypes.enclosing(method).map(t -> t.getNameAsString() + ".").orElse("")
            + method.getNameAsString() + parameters(method);
    }

    private SourceFile file(Node node) {
        return files.get(node.findCompilationUnit().orElseThrow());
    }

    private Evidence evidence(Node node) {
        return file(node).evidence(node);
    }

    List<JavaStart> creationStarts() {
        List<JavaStart> result = new ArrayList<>();
        for (TypeDeclaration<?> type : types.all()) {
            springConstructor(type).filter(c -> index.leadsToCall(ids.get(c))).ifPresent(c -> result.add(new JavaStart(
                StartKind.STARTUP, null, null, constructorSignature(type, c), evidence(
                    c instanceof ConstructorDeclaration declared ? declared.getName() : type.getName()))));
            type.getMethods().stream()
                .filter(m -> m.getAnnotationByName("Bean").isPresent() && index.leadsToCall(ids.get(m)))
                .forEach(m -> result.add(new JavaStart(StartKind.STARTUP, null, null, signature(m), evidence(m.getName()))));
        }
        return result;
    }

    private static String constructorSignature(TypeDeclaration<?> type, Node constructor) {
        return "new " + type.getNameAsString()
            + (constructor instanceof ConstructorDeclaration declared ? parameters(declared) : "()");
    }

    private static Optional<Node> springConstructor(TypeDeclaration<?> type) {
        if (!(type instanceof ClassOrInterfaceDeclaration c) || c.isInterface() || c.isAbstract()
            || COMPONENTS.stream().noneMatch(a -> type.getAnnotationByName(a).isPresent())) {
            return Optional.empty();
        }
        List<ConstructorDeclaration> all = type.getConstructors();
        if (all.isEmpty()) {
            return Optional.of(type);
        }
        return all.size() == 1 ? Optional.of(all.getFirst())
            : all.stream().filter(k -> k.getAnnotationByName("Autowired").isPresent()).findFirst()
                .or(() -> all.stream().filter(k -> k.getParameters().isEmpty()).findFirst()).map(k -> k);
    }

    private List<String> modelAttributes(TypeDeclaration<?> type) {
        return types.hierarchy(type).stream().flatMap(t -> t.getMethods().stream())
            .filter(m -> m.getAnnotationByName("ModelAttribute").isPresent() && m.getBody().isPresent() && !isMapped(m))
            .map(ids::get).toList();
    }

    private static boolean isMapped(NodeWithAnnotations<?> method) {
        return method.getAnnotations().stream().anyMatch(a -> a.getNameAsString().endsWith("Mapping"));
    }

    private List<CodeAction> readConstructor(TypeDeclaration<?> type, ConstructorDeclaration constructor) {
        BodyReader reader = new BodyReader();
        List<Statement> statements = constructor == null ? List.of() : constructor.getBody().getStatements();
        ExplicitConstructorInvocationStmt explicit = statements.isEmpty() ? null
            : statements.getFirst().toExplicitConstructorInvocationStmt().orElse(null);
        if (explicit != null) {
            reader.visit(explicit);
        } else {
            superclass(type).ifPresent(parent -> reader.addConstructor(parent, List.of(),
                constructor == null ? type.getName() : constructor.getName()));
        }
        if (explicit == null || !explicit.isThis()) {
            for (BodyDeclaration<?> member : type.getMembers()) {
                if (member instanceof FieldDeclaration f && !f.isStatic()
                    || member instanceof InitializerDeclaration i && !i.isStatic()) {
                    reader.visit(member);
                }
            }
        }
        statements.stream().filter(s -> s != explicit).forEach(reader::visit);
        return reader.actions;
    }

    private Optional<TypeDeclaration<?>> superclass(TypeDeclaration<?> type) {
        return type instanceof ClassOrInterfaceDeclaration c && !c.isInterface() && !c.getExtendedTypes().isEmpty()
            ? types.find(c.getExtendedTypes(0)) : Optional.empty();
    }

    private List<String> withBody(TypeDeclaration<?> receiver, List<MethodDeclaration> found) {
        Set<String> result = new LinkedHashSet<>();
        for (MethodDeclaration method : found) {
            if (method.getBody().isPresent()) {
                result.add(ids.get(method));
                continue;
            }
            types.all().stream().filter(t -> isConcrete(t) && types.isSubtype(t, receiver))
                .flatMap(t -> overriding(t, method).stream()).map(ids::get).forEach(result::add);
        }
        return List.copyOf(result);
    }

    private static boolean isConcrete(TypeDeclaration<?> type) {
        return !(type instanceof ClassOrInterfaceDeclaration c) || !c.isInterface() && !c.isAbstract();
    }

    private List<MethodDeclaration> overriding(TypeDeclaration<?> type, MethodDeclaration declared) {
        List<MethodDeclaration> found = types.hierarchy(type).stream()
            .flatMap(t -> t.getMethodsByName(declared.getNameAsString()).stream())
            .filter(m -> m.getBody().isPresent() && m.getParameters().size() == declared.getParameters().size()).toList();
        return found.stream().filter(m -> parameters(m).equals(parameters(declared))).findFirst()
            .or(() -> found.stream().findFirst()).stream().toList();
    }

    private <T extends CallableDeclaration<?>> List<T> narrow(List<T> found, List<Expression> arguments) {
        if (found.size() < 2) {
            return found;
        }
        List<String> known = arguments.stream().map(this::typeName).toList();
        int best = 0;
        List<T> result = found;
        for (T callable : found) {
            int score = 0;
            for (int i = 0; i < Math.min(known.size(), callable.getParameters().size()); i++) {
                score += erased(callable.getParameter(i).getType()).equals(known.get(i)) ? 1 : 0;
            }
            if (score > best) {
                best = score;
                result = List.of(callable);
            } else if (score == best && best > 0) {
                result = Stream.concat(result.stream(), Stream.of(callable)).toList();
            }
        }
        return result;
    }

    private String typeName(Expression e) {
        if (e.isStringLiteralExpr() || e.isTextBlockLiteralExpr()) {
            return "String";
        }
        if (e.isIntegerLiteralExpr()) {
            return "int";
        }
        if (e instanceof ObjectCreationExpr created) {
            return erased(created.getType());
        }
        if (e instanceof CastExpr cast) {
            return erased(cast.getType());
        }
        return e instanceof NameExpr name
            ? variable(name.getNameAsString(), name).map(v -> v.type()).map(CodeIndexBuilder::erased).orElse("") : "";
    }

    private static String erased(Type type) {
        return type instanceof ClassOrInterfaceType named ? named.getNameAsString() : type.asString();
    }

    private record Receiver(TypeDeclaration<?> type, List<MethodDeclaration> methods) {
    }

    private Optional<Receiver> receiver(MethodCallExpr call) {
        String name = call.getNameAsString();
        int count = call.getArguments().size();
        if (call.getScope().isPresent()) {
            return typeOf(call.getScope().get()).map(t -> new Receiver(t, narrow(types.methods(t, name, count), call.getArguments())));
        }
        Optional<TypeDeclaration<?>> own = JavaTypes.enclosing(call);
        for (Optional<TypeDeclaration<?>> t = own; t.isPresent(); t = JavaTypes.enclosing(t.get())) {
            List<MethodDeclaration> found = types.methods(t.get(), name, count);
            if (!found.isEmpty()) {
                return Optional.of(new Receiver(t.get(), narrow(found, call.getArguments())));
            }
        }
        Optional<Receiver> imported = JavaTypes.imports(call).stream()
            .filter(i -> i.isStatic() && (i.isAsterisk() || i.getName().getIdentifier().equals(name)))
            .flatMap(i -> types.find(i.isAsterisk() ? i.getNameAsString()
                : i.getName().getQualifier().map(q -> q.asString()).orElse(""), call).stream())
            .map(t -> new Receiver(t, narrow(types.methods(t, name, count), call.getArguments())))
            .filter(r -> !r.methods().isEmpty()).findFirst();
        return imported.or(() -> own.map(t -> new Receiver(t, List.of())));
    }

    private Optional<TypeDeclaration<?>> typeOf(Expression e) {
        if (e instanceof EnclosedExpr enclosed) {
            return typeOf(enclosed.getInner());
        }
        if (e instanceof CastExpr cast) {
            return types.find(cast.getType());
        }
        if (e instanceof ObjectCreationExpr created) {
            return types.find(created.getType());
        }
        if (e instanceof ConditionalExpr choice) {
            return typeOf(choice.getThenExpr());
        }
        if (e instanceof ThisExpr self) {
            return self.getTypeName().map(n -> types.find(n.asString(), e)).orElseGet(() -> JavaTypes.enclosing(e));
        }
        if (e instanceof SuperExpr parent) {
            return parent.getTypeName().map(n -> types.find(n.asString(), e))
                .orElseGet(() -> JavaTypes.enclosing(e).flatMap(this::superclass));
        }
        if (e instanceof NameExpr name) {
            return named(name.getNameAsString(), name);
        }
        if (e instanceof TypeExpr type) {
            return named(type.getType().asString(), type);
        }
        if (e instanceof FieldAccessExpr access) {
            Optional<TypeDeclaration<?>> owner = typeOf(access.getScope());
            return owner.isPresent() ? owner.flatMap(t -> field(t, access.getNameAsString())).flatMap(this::typeOf)
                : types.find(access.toString(), access);
        }
        if (e instanceof MethodCallExpr call) {
            return receiver(call).filter(r -> r.methods().size() == 1)
                .flatMap(r -> types.find(r.methods().getFirst().getType()));
        }
        return Optional.empty();
    }

    private Optional<TypeDeclaration<?>> named(String name, Node usage) {
        Optional<Variable> variable = variable(name, usage);
        return variable.isPresent() ? typeOf(variable.get()) : types.find(name, usage);
    }

    private Optional<TypeDeclaration<?>> typeOf(Variable variable) {
        return variable.type().isVarType() && variable.initializer() != null
            ? typeOf(variable.initializer()) : types.find(variable.type());
    }

    private record Variable(Type type, Expression initializer) {

        static Variable of(VariableDeclarator v) {
            return new Variable(v.getType(), v.getInitializer().orElse(null));
        }

        static Variable of(Parameter p) {
            return new Variable(p.getType(), null);
        }
    }

    private Optional<Variable> variable(String name, Node usage) {
        Node child = usage;
        for (Node n = usage.getParentNode().orElse(null); n != null; child = n, n = n.getParentNode().orElse(null)) {
            Optional<Variable> found = declaredIn(n, child, name);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private Optional<Variable> declaredIn(Node scope, Node child, String name) {
        if (scope instanceof BlockStmt block) {
            return local(block.getStatements(), child, name);
        }
        if (scope instanceof SwitchEntry entry) {
            return local(entry.getStatements(), child, name);
        }
        if (scope instanceof ForStmt loop) {
            return declarators(loop.getInitialization(), name);
        }
        if (scope instanceof ForEachStmt loop) {
            return child == loop.getIterable() ? Optional.empty() : declarators(List.of(loop.getVariable()), name)
                .map(v -> v.type().isVarType() ? elementOf(loop.getIterable(), v) : v);
        }
        if (scope instanceof TryStmt attempt) {
            return declarators(attempt.getResources(), name);
        }
        if (scope instanceof CatchClause caught) {
            return parameter(List.of(caught.getParameter()), name);
        }
        if (scope instanceof LambdaExpr lambda) {
            return parameter(lambda.getParameters(), name)
                .map(v -> v.type().isUnknownType() || v.type().isVarType() ? elementOf(lambda, v) : v);
        }
        if (scope instanceof CallableDeclaration<?> callable) {
            return parameter(callable.getParameters(), name).or(() -> callable.findAll(TypePatternExpr.class).stream()
                .filter(p -> p.getNameAsString().equals(name)).findFirst().map(p -> new Variable(p.getType(), null)));
        }
        if (scope instanceof ObjectCreationExpr created) {
            return created.getAnonymousClassBody().stream().flatMap(List::stream)
                .filter(FieldDeclaration.class::isInstance).flatMap(f -> ((FieldDeclaration) f).getVariables().stream())
                .filter(v -> v.getNameAsString().equals(name)).findFirst().map(Variable::of);
        }
        return scope instanceof TypeDeclaration<?> type ? field(type, name) : Optional.empty();
    }

    private Variable elementOf(Expression iterable, Variable variable) {
        return elementType(iterable).map(t -> new Variable(t, null)).orElse(variable);
    }

    private Variable elementOf(LambdaExpr lambda, Variable variable) {
        return lambda.getParameters().size() == 1 && lambda.getParentNode().orElse(null) instanceof MethodCallExpr call
            && WITH_ELEMENT.contains(call.getNameAsString()) && call.getScope().isPresent()
            && call.getArguments().getFirst().filter(a -> a == lambda).isPresent()
            ? elementOf(call.getScope().get(), variable) : variable;
    }

    private Optional<Type> elementType(Expression e) {
        if (e instanceof EnclosedExpr enclosed) {
            return elementType(enclosed.getInner());
        }
        if (e instanceof MethodCallExpr call) {
            if (call.getScope().isPresent() && SAME_ELEMENT.contains(call.getNameAsString())
                && typeOf(call.getScope().get()).isEmpty()) {
                return elementType(call.getScope().get());
            }
            return receiver(call).filter(r -> r.methods().size() == 1).flatMap(r -> elementType(r.methods().getFirst().getType()));
        }
        Optional<Variable> variable = e instanceof NameExpr name ? variable(name.getNameAsString(), name)
            : e instanceof FieldAccessExpr access
                ? typeOf(access.getScope()).flatMap(t -> field(t, access.getNameAsString())) : Optional.empty();
        return variable.flatMap(v -> v.type().isVarType() && v.initializer() != null
            ? elementType(v.initializer()) : elementType(v.type()));
    }

    private Optional<Type> elementType(Type type) {
        if (type.isArrayType()) {
            return Optional.of(type.asArrayType().getComponentType());
        }
        return Optional.of(type).filter(t -> types.find(t).isEmpty())
            .filter(ClassOrInterfaceType.class::isInstance).flatMap(t -> ((ClassOrInterfaceType) t).getTypeArguments())
            .filter(arguments -> arguments.size() == 1).map(arguments -> (Type) arguments.get(0))
            .flatMap(t -> t.isWildcardType() ? t.asWildcardType().getExtendedType().map(x -> (Type) x) : Optional.of(t));
    }

    private static Optional<Variable> local(List<Statement> statements, Node usage, String name) {
        Optional<Variable> found = Optional.empty();
        for (Statement statement : statements) {
            if (statement == usage) {
                break;
            }
            if (statement.isExpressionStmt()) {
                Optional<Variable> here = declarators(List.of(statement.asExpressionStmt().getExpression()), name);
                found = here.isPresent() ? here : found;
            }
        }
        return found;
    }

    private static Optional<Variable> declarators(List<? extends Expression> declarations, String name) {
        return declarations.stream().filter(VariableDeclarationExpr.class::isInstance)
            .flatMap(d -> ((VariableDeclarationExpr) d).getVariables().stream())
            .filter(v -> v.getNameAsString().equals(name)).findFirst().map(Variable::of);
    }

    private static Optional<Variable> parameter(List<Parameter> parameters, String name) {
        return parameters.stream().filter(p -> p.getNameAsString().equals(name)).findFirst().map(Variable::of);
    }

    private Optional<Variable> field(TypeDeclaration<?> type, String name) {
        for (TypeDeclaration<?> t : types.hierarchy(type)) {
            Optional<Variable> found = t.getFieldByName(name).flatMap(f -> f.getVariables().stream()
                .filter(v -> v.getNameAsString().equals(name)).findFirst()).map(Variable::of);
            if (found.isEmpty() && t instanceof RecordDeclaration r) {
                found = parameter(r.getParameters(), name);
            }
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private boolean isChatClient(Expression e) {
        Optional<Variable> variable = e instanceof NameExpr name ? variable(name.getNameAsString(), name)
            : e instanceof FieldAccessExpr access && access.getScope().isThisExpr()
                ? JavaTypes.enclosing(e).flatMap(t -> field(t, access.getNameAsString())) : Optional.empty();
        return variable.filter(v -> v.type() instanceof ClassOrInterfaceType type
            && type.getNameAsString().equals("ChatClient") && JavaTypes.isFrom(SPRING_AI, type)).isPresent();
    }

    private final class BodyReader {

        private final List<CodeAction> actions = new ArrayList<>();
        private ActionConditions conditions = new ActionConditions(List.of());
        private boolean onError;
        private final Map<Node, HttpCall> waiting = new IdentityHashMap<>();

        List<CodeAction> read(Node body) {
            visit(body);
            return actions;
        }

        private void visit(Node node) {
            switch (node) {
                case LocalClassDeclarationStmt ignored -> { }
                case LocalRecordDeclarationStmt ignored -> { }
                case IfStmt choice -> visitIf(choice);
                case ConditionalExpr choice -> {
                    visit(choice.getCondition());
                    String condition = text(choice.getCondition());
                    conditions.inBranch(condition, () -> visit(choice.getThenExpr()));
                    conditions.inBranch(ActionConditions.not(condition), () -> visit(choice.getElseExpr()));
                }
                case SwitchNode choice -> visitSwitch(choice);
                case ForStmt loop -> {
                    loop.getInitialization().forEach(this::visit);
                    conditions.inLoop(() -> {
                        loop.getCompare().ifPresent(this::visit);
                        visit(loop.getBody());
                        loop.getUpdate().forEach(this::visit);
                    });
                }
                case ForEachStmt loop -> {
                    visit(loop.getIterable());
                    conditions.inLoop(() -> visit(loop.getBody()));
                }
                case WhileStmt loop -> conditions.inLoop(() -> visitChildren(loop));
                case DoStmt loop -> conditions.inLoop(() -> visitChildren(loop));
                case BreakStmt ignored -> conditions.brokeOut();
                case ContinueStmt ignored -> conditions.brokeOut();
                case ReturnStmt end -> {
                    visitChildren(end);
                    conditions.returned();
                }
                case TryStmt attempt -> {
                    attempt.getResources().forEach(this::visit);
                    visit(attempt.getTryBlock());
                    attempt.getCatchClauses().forEach(this::visitCatch);
                    attempt.getFinallyBlock().ifPresent(this::visit);
                }
                case LambdaExpr lambda -> inOwnScope(() -> visit(lambda.getBody()));
                case MethodCallExpr call -> {
                    call.getScope().ifPresent(this::visit);
                    call.getArguments().forEach(this::visit);
                    addCall(call);
                }
                case MethodReferenceExpr reference -> {
                    visit(reference.getScope());
                    typeOf(reference.getScope()).ifPresent(t -> addInvocation(t,
                        types.methods(t, reference.getIdentifier(), -1), reference.getIdentifier(), reference));
                }
                case ObjectCreationExpr created -> {
                    created.getArguments().forEach(this::visit);
                    types.find(created.getType()).ifPresent(t -> addConstructor(t, created.getArguments(), created));
                    created.getAnonymousClassBody().ifPresent(members ->
                        members.forEach(m -> inOwnScope(() -> visitChildren(m))));
                }
                case ExplicitConstructorInvocationStmt call -> {
                    call.getArguments().forEach(this::visit);
                    Optional<TypeDeclaration<?>> own = JavaTypes.enclosing(call);
                    (call.isThis() ? own : own.flatMap(CodeIndexBuilder.this::superclass))
                        .ifPresent(t -> addConstructor(t, call.getArguments(), call));
                }
                default -> visitChildren(node);
            }
        }

        private void visitChildren(Node node) {
            node.getChildNodes().stream()
                .sorted(Comparator.comparing(n -> n.getBegin().orElse(null), Comparator.nullsFirst(Comparator.naturalOrder())))
                .forEach(this::visit);
        }

        private void visitCatch(CatchClause caught) {
            boolean before = onError;
            onError = true;
            inOwnScope(() -> conditions.inBranch("po błędzie " + caught.getParameter().getTypeAsString(),
                () -> visit(caught.getBody())));
            onError = before;
        }

        private void inOwnScope(Runnable body) {
            ActionConditions outer = conditions;
            conditions = new ActionConditions(outer.current());
            body.run();
            conditions = outer;
        }

        private void visitIf(IfStmt choice) {
            String condition = text(choice.getCondition());
            boolean thenThrows = alwaysThrows(choice.getThenStmt());
            boolean elseThrows = choice.getElseStmt().filter(CodeIndexBuilder::alwaysThrows).isPresent();
            visit(choice.getCondition());
            if (thenThrows || elseThrows) {
                add(Kind.CHECK, condition, null, null, List.of(), evidence(choice), null);
            }
            conditions.inBranch(elseThrows && !thenThrows ? null : condition, () -> visit(choice.getThenStmt()));
            choice.getElseStmt().ifPresent(other -> conditions.inBranch(
                thenThrows && !elseThrows ? null : ActionConditions.not(condition), () -> visit(other)));
        }

        private void visitSwitch(SwitchNode choice) {
            visit(choice.getSelector());
            String selector = text(choice.getSelector());
            conditions.inLoop(() -> {
                for (SwitchEntry entry : choice.getEntries()) {
                    String labels = entry.getLabels().isEmpty() ? "default"
                        : entry.getLabels().stream().map(CodeIndexBuilder::text).collect(Collectors.joining(", "));
                    conditions.inLoop(() -> conditions.inBranch(selector + " = " + labels,
                        () -> entry.getStatements().forEach(this::visit)));
                }
            });
        }

        private void addCall(MethodCallExpr call) {
            HttpCall http = connections.http().get(call);
            TopicUse topic = connections.publishes().get(call);
            Optional<Node> sending = http == null ? Optional.empty() : sending(call);
            if (sending.isPresent()) {
                waiting.put(sending.get(), http);
            } else if (http != null || waiting.containsKey(call)) {
                HttpCall sent = http != null ? http : waiting.remove(call);
                used.add(sent);
                add(Kind.HTTP, null, sent, null, List.of(), sent.evidence(), null);
            } else if (connections.unrecognized().containsKey(call)) {
                addUnrecognized(connections.unrecognized().get(call));
            } else if (topic != null) {
                used.add(topic);
                add(Kind.PUBLISH, topic.topic(), null, null, List.of(), topic.evidence(), null);
            } else if (call.getNameAsString().equals("prompt") && call.getScope().filter(CodeIndexBuilder.this::isChatClient).isPresent()) {
                add(Kind.MODEL, null, null, null, List.of(), evidence(call.getScope().get()), null);
            } else {
                Optional<Receiver> receiver = receiver(call);
                if (call.getNameAsString().equals("publishEvent") && call.getArguments().size() == 1
                    && receiver.filter(r -> !r.methods().isEmpty()).isEmpty()) {
                    addEvent(call);
                } else {
                    receiver.ifPresent(r -> addInvocation(r.type(), r.methods(), call.getNameAsString(), call.getName()));
                }
            }
        }

        private Optional<Node> sending(MethodCallExpr uri) {
            Node current = uri;
            while (uri.getNameAsString().equals("uri") && current.getParentNode().orElse(null) instanceof MethodCallExpr next
                && next.getScope().orElse(null) == current) {
                if (SENDING.contains(next.getNameAsString())) {
                    return Optional.of(next);
                }
                current = next;
            }
            return Optional.empty();
        }

        private void addUnrecognized(Unrecognized call) {
            used.add(call);
            add(Kind.UNRECOGNIZED, call.label(), null, null, List.of(), call.evidence(), null);
        }

        private void addEvent(MethodCallExpr call) {
            Expression event = call.getArgument(0);
            Optional<TypeDeclaration<?>> type = typeOf(event);
            String name = typeName(event);
            if (type.isEmpty() && (name.isEmpty() || name.equals("var"))) {
                if (!events.all().isEmpty()) {
                    add(Kind.UNRECOGNIZED, "zdarzenie nieustalonego typu: " + text(event), null, null, List.of(), evidence(call.getName()), null);
                }
                return;
            }
            for (EventListeners.Listener listener : events.all()) {
                if (listener.events().stream().anyMatch(e -> receives(e, type, name))) {
                    conditions.inBranch(listener.condition(), () -> addTargets(JavaTypes.enclosing(listener.method())
                        .map(t -> withBody(t, List.of(listener.method()))).orElse(List.of()), call.getName()));
                }
            }
        }

        private boolean receives(Type listened, Optional<TypeDeclaration<?>> published, String name) {
            Optional<TypeDeclaration<?>> expected = types.find(listened);
            return expected.isPresent() ? published.filter(p -> types.isSubtype(p, expected.get())).isPresent()
                : erased(listened).equals("Object") || published.isEmpty() && erased(listened).equals(name);
        }

        private void addInvocation(TypeDeclaration<?> type, List<MethodDeclaration> found, String name, Node place) {
            if (connections.unrecognized().containsKey(type)) {
                Unrecognized client = connections.unrecognized().get(type);
                used.add(client);
                add(Kind.UNRECOGNIZED, client.label(), null, null, List.of(), evidence(place), null);
                return;
            }
            Map<Node, HttpCall> client = connections.feign().get(type);
            if (client != null && found.size() == 1 && client.containsKey(found.getFirst())) {
                HttpCall http = client.get(found.getFirst());
                used.add(http);
                add(Kind.HTTP, null, http, null, List.of(), http.evidence(), evidence(place));
                return;
            }
            Optional<String> springData = types.springDataBase(type);
            if (springData.isPresent() && found.stream().noneMatch(m -> m.getBody().isPresent())) {
                if (!OBJECT_METHODS.contains(name)) {
                    add(Kind.DATABASE, type.getNameAsString() + "." + name, null, springData.get(), List.of(),
                        evidence(place), null);
                }
                return;
            }
            addTargets(withBody(type, found), place);
        }

        private void addConstructor(TypeDeclaration<?> type, List<Expression> arguments, Node place) {
            addTargets(type.getConstructors().isEmpty() ? List.of(ids.get(type))
                : narrow(JavaTypes.accepting(type.getConstructors(), arguments.size()), arguments).stream()
                    .map(ids::get).toList(), place);
        }

        private void addTargets(List<String> targets, Node place) {
            if (!targets.isEmpty()) {
                add(Kind.METHOD, null, null, null, targets, evidence(place), null);
            }
        }

        private void add(Kind kind, String label, HttpCall http, String storeType, List<String> targets,
                         Evidence evidence, Evidence callSite) {
            List<String> current = conditions.current();
            actions.add(new CodeAction(kind, label, http, storeType, targets,
                current.isEmpty() ? null : ActionConditions.and(current), onError, evidence, callSite));
        }
    }

    private static boolean alwaysThrows(Statement statement) {
        return statement instanceof ThrowStmt || statement instanceof BlockStmt block
            && block.getStatements().getLast().filter(CodeIndexBuilder::alwaysThrows).isPresent();
    }

    private static String text(Node node) {
        return node.toString().replaceAll("\\s+", " ").strip();
    }
}
