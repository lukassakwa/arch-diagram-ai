package com.archdiagram.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Ukrywa hasla i klucze, zanim tresc plikow trafi do dostawcy LLM. */
public final class SecretMasker {

    public static final String MASK = "***";

    private static final String NAME =
        "[\\w.\\-]*(?:password|passwd|passphrase|pwd|secret|api[_.\\-]?key|access[_.\\-]?key|private[_.\\-]?key|token|credential)[\\w.\\-]*";
    private static final Pattern SENSITIVE_NAME = Pattern.compile("(?i)" + NAME);

    private static final Pattern CONFIG_ASSIGNMENT = Pattern.compile("(?i)(" + NAME + "[\"']?\\s*[:=]\\s*)(\\S.*)$");
    private static final Pattern PLACEHOLDER_ONLY = Pattern.compile("[\"']?\\$\\{[\\w.\\-]+}[\"']?,?\\s*");

    private static final Pattern CODE_LITERAL = Pattern.compile(
        "(?i)(" + NAME + "[\"']?\\s*(?:[:=(,]|\\.equals\\()\\s*)\"(?:[^\"\\\\]|\\\\.)*\"");

    private static final Pattern XML_ELEMENT = Pattern.compile("(?i)(<(" + NAME + ")(?:\\s[^>]*)?>)[^<]+");
    private static final Pattern XML_ATTRIBUTE = Pattern.compile("(?i)(name=\"" + NAME + "\"\\s+value=\")[^\"]*");
    private static final Pattern URL_CREDENTIALS = Pattern.compile("(://[^\\s:/@]*:)[^\\s/]+(@)");
    private static final Pattern SQL_PASSWORD = Pattern.compile("(?i)((?:password|identified\\s+by)\\s+)'[^']*'");
    private static final Pattern CLI_OPTION = Pattern.compile("(?i)(--" + NAME + "\\s+)\\S+");
    private static final Pattern KNOWN_TOKEN = Pattern.compile(
        "AKIA[0-9A-Z]{16}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9_\\-]{20,}|xox[abprs]-[A-Za-z0-9\\-]{10,}");

    private SecretMasker() {
    }

    public static List<String> maskLines(String fileName, List<String> lines) {
        List<String> masked = new ArrayList<>(lines.size());
        boolean insideKey = false;
        for (String line : lines) {
            if (insideKey) {
                insideKey = !line.contains("-----END");
                masked.add(insideKey ? MASK : line);
            } else {
                insideKey = line.contains("-----BEGIN") && line.contains("PRIVATE KEY") && !line.contains("-----END");
                masked.add(maskLine(fileName, line));
            }
        }
        return masked;
    }

    public static String maskLine(String fileName, String line) {
        String result = KNOWN_TOKEN.matcher(line).replaceAll(MASK);
        result = URL_CREDENTIALS.matcher(result).replaceAll("$1" + MASK + "$2");
        result = SQL_PASSWORD.matcher(result).replaceAll("$1'" + MASK + "'");
        result = XML_ELEMENT.matcher(result).replaceAll("$1" + MASK);
        result = XML_ATTRIBUTE.matcher(result).replaceAll("$1" + MASK);
        if (isSourceCode(fileName)) {
            return CODE_LITERAL.matcher(result).replaceAll("$1\"" + MASK + "\"");
        }
        result = CLI_OPTION.matcher(result).replaceAll("$1" + MASK);
        Matcher assignment = CONFIG_ASSIGNMENT.matcher(result);
        if (assignment.find() && !PLACEHOLDER_ONLY.matcher(assignment.group(2)).matches()) {
            return result.substring(0, assignment.start(2)) + MASK;
        }
        return result;
    }

    public static JsonNode maskJson(JsonNode node) {
        if (node instanceof TextNode text) {
            return TextNode.valueOf(maskLine("", text.textValue()));
        }
        if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                array.set(i, maskJson(array.get(i)));
            }
        } else if (node instanceof ObjectNode object) {
            boolean sensitivePair = object.path("key").isTextual()
                && SENSITIVE_NAME.matcher(object.path("key").textValue()).matches();
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                boolean secretValue = sensitivePair && field.getKey().equals("value");
                field.setValue(secretValue ? TextNode.valueOf(MASK) : maskJson(field.getValue()));
            }
        }
        return node;
    }

    private static boolean isSourceCode(String fileName) {
        String name = fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".java") || name.endsWith(".kt") || name.endsWith(".groovy") || name.endsWith(".js")
            || name.endsWith(".ts");
    }
}
