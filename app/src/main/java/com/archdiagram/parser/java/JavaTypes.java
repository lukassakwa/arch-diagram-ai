package com.archdiagram.parser.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Typy jednego serwisu po pelnej nazwie; krotka nazwe rozwiazuje tak jak Java, przez importy i pakiet. */
final class JavaTypes {

    private static final String SPRING_DATA = "org.springframework.data.";

    private final Map<String, TypeDeclaration<?>> byName = new LinkedHashMap<>();

    JavaTypes(List<CompilationUnit> units) {
        for (CompilationUnit unit : units) {
            for (TypeDeclaration<?> type : unit.findAll(TypeDeclaration.class).stream().map(t -> (TypeDeclaration<?>) t).toList()) {
                type.getFullyQualifiedName().ifPresent(name -> byName.putIfAbsent(name, type));
            }
        }
    }

    Collection<TypeDeclaration<?>> all() {
        return byName.values();
    }

    Optional<TypeDeclaration<?>> find(Type type) {
        return type instanceof ClassOrInterfaceType named ? find(named.getNameWithScope(), named) : Optional.empty();
    }

    Optional<TypeDeclaration<?>> find(String name, Node context) {
        String head = name.replaceFirst("\\..*$", "");
        String rest = name.substring(head.length());
        for (Optional<TypeDeclaration<?>> t = enclosing(context); t.isPresent(); t = enclosing(t.get())) {
            String outer = t.get().getFullyQualifiedName().orElse("");
            TypeDeclaration<?> found = t.get().getNameAsString().equals(head)
                ? byName.get(outer + rest) : byName.get(outer + "." + name);
            if (found != null) {
                return Optional.of(found);
            }
        }
        List<ImportDeclaration> imports = imports(context);
        for (ImportDeclaration i : imports) {
            if (!i.isAsterisk() && i.getName().getIdentifier().equals(head)) {
                return Optional.ofNullable(byName.get(i.getNameAsString() + rest));
            }
        }
        String ownPackage = context.findCompilationUnit().flatMap(CompilationUnit::getPackageDeclaration)
            .map(p -> p.getNameAsString() + ".").orElse("");
        if (byName.containsKey(ownPackage + name)) {
            return Optional.of(byName.get(ownPackage + name));
        }
        return imports.stream().filter(ImportDeclaration::isAsterisk)
            .map(i -> byName.get(i.getNameAsString() + "." + name)).filter(t -> t != null).findFirst()
            .<TypeDeclaration<?>>map(t -> t).or(() -> Optional.ofNullable(byName.get(name)));
    }

    static List<ImportDeclaration> imports(Node context) {
        return context.findCompilationUnit().map(u -> List.copyOf(u.getImports())).orElse(List.of());
    }

    static Optional<TypeDeclaration<?>> enclosing(Node node) {
        return node.findAncestor(TypeDeclaration.class).map(t -> (TypeDeclaration<?>) t);
    }

    static List<ClassOrInterfaceType> declaredSupertypes(TypeDeclaration<?> type) {
        List<ClassOrInterfaceType> result = new ArrayList<>();
        if (type instanceof ClassOrInterfaceDeclaration c) {
            result.addAll(c.getExtendedTypes());
            result.addAll(c.getImplementedTypes());
        } else if (type instanceof EnumDeclaration e) {
            result.addAll(e.getImplementedTypes());
        } else if (type instanceof RecordDeclaration r) {
            result.addAll(r.getImplementedTypes());
        }
        return result;
    }

    List<TypeDeclaration<?>> hierarchy(TypeDeclaration<?> type) {
        List<TypeDeclaration<?>> result = new ArrayList<>(List.of(type));
        for (int i = 0; i < result.size(); i++) {
            for (ClassOrInterfaceType parent : declaredSupertypes(result.get(i))) {
                find(parent).filter(p -> result.stream().noneMatch(t -> t == p)).ifPresent(result::add);
            }
        }
        return result;
    }

    boolean isSubtype(TypeDeclaration<?> type, TypeDeclaration<?> parent) {
        return hierarchy(type).stream().anyMatch(t -> t == parent);
    }

    Optional<String> springDataBase(TypeDeclaration<?> type) {
        for (TypeDeclaration<?> t : hierarchy(type)) {
            if (t.getAnnotationByName("RepositoryDefinition").isPresent()) {
                return Optional.of("Repository");
            }
            for (ClassOrInterfaceType parent : declaredSupertypes(t)) {
                String name = parent.getNameAsString();
                if (t instanceof ClassOrInterfaceDeclaration c && c.isInterface() && name.endsWith("Repository")
                    && find(parent).isEmpty() && isFrom(SPRING_DATA, parent)) {
                    return Optional.of(name);
                }
            }
        }
        return Optional.empty();
    }

    static boolean isFrom(String library, ClassOrInterfaceType type) {
        if (type.getScope().isPresent()) {
            return type.getNameWithScope().startsWith(library);
        }
        List<ImportDeclaration> imports = imports(type);
        Optional<ImportDeclaration> exact = imports.stream()
            .filter(i -> !i.isAsterisk() && i.getName().getIdentifier().equals(type.getNameAsString())).findFirst();
        return exact.map(i -> i.getNameAsString().startsWith(library)).orElseGet(() -> imports.stream()
            .anyMatch(i -> i.isAsterisk() && (i.getNameAsString() + ".").startsWith(library)));
    }

    List<MethodDeclaration> methods(TypeDeclaration<?> type, String name, int arguments) {
        for (TypeDeclaration<?> t : hierarchy(type)) {
            List<MethodDeclaration> found = accepting(t.getMethodsByName(name), arguments);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    static <T extends CallableDeclaration<?>> List<T> accepting(List<T> callables, int arguments) {
        if (arguments < 0) {
            return callables;
        }
        List<T> exact = callables.stream().filter(c -> c.getParameters().size() == arguments).toList();
        return !exact.isEmpty() ? exact : callables.stream()
            .filter(c -> c.getParameters().getLast().filter(Parameter::isVarArgs).isPresent()
                && arguments >= c.getParameters().size() - 1).toList();
    }
}
