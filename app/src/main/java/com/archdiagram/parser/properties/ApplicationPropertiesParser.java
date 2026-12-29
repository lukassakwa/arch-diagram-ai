package com.archdiagram.parser.properties;

import com.archdiagram.model.DataStore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Odczytuje bazy danych mikroserwisu z jego konfiguracji ({@link SpringConfig}), bez LLM. */
public final class ApplicationPropertiesParser {

    private static final Pattern JDBC_URL = Pattern.compile(
        "jdbc:(\\w+):[^/@]*(?://|@(?://)?)([\\w.-]+)(?::\\d+)?(?:[/:;]([^?;]*))?.*");
    private static final Pattern MONGO_URI = Pattern.compile(
        "mongodb(?:\\+srv)?://(?:[^@/]*@)?([\\w.-]+)(?::\\d+)?[^/]*(?:/([^?]*))?.*");
    private static final Pattern REDIS_URL = Pattern.compile("rediss?://(?:[^@/]*@)?([\\w.-]+).*");

    public List<DataStore> parse(Path repoRoot, Path moduleDir) {
        return parse(SpringConfig.load(repoRoot, moduleDir, List.of()));
    }

    public List<DataStore> parse(SpringConfig config) {
        List<DataStore> stores = new ArrayList<>();
        for (String key : List.of("spring.datasource.url", "spring.datasource.hikari.jdbc-url", "spring.r2dbc.url")) {
            Optional<ConfigProperty> url = config.find(key);
            Matcher jdbc = JDBC_URL.matcher(url.map(p -> p.value().replaceFirst("^r2dbc:", "jdbc:")).orElse(""));
            if (jdbc.matches()) {
                stores.add(new DataStore(jdbc.group(1), jdbc.group(2), nullToEmpty(jdbc.group(3)), url.get().evidence()));
                break;
            }
        }
        for (String prefix : List.of("spring.data.mongodb", "spring.mongodb")) {
            fromUriOrHost(config, prefix, "uri", MONGO_URI, "mongodb", config.value(prefix + ".database").orElse(""))
                .ifPresent(stores::add);
        }
        for (String prefix : List.of("spring.data.redis", "spring.redis")) {
            fromUriOrHost(config, prefix, "url", REDIS_URL, "redis", "").ifPresent(stores::add);
        }
        return stores;
    }

    private static Optional<DataStore> fromUriOrHost(SpringConfig config, String prefix, String uriKey, Pattern pattern,
                                                     String type, String database) {
        Optional<ConfigProperty> uri = config.find(prefix + "." + uriKey);
        Matcher matcher = pattern.matcher(uri.map(ConfigProperty::value).orElse(""));
        if (matcher.matches()) {
            String fromUri = matcher.groupCount() > 1 ? nullToEmpty(matcher.group(2)) : "";
            return Optional.of(new DataStore(type, matcher.group(1), fromUri.isEmpty() ? database : fromUri,
                uri.get().evidence()));
        }
        return config.find(prefix + ".host").map(h -> new DataStore(type, h.value(), database, h.evidence()));
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text;
    }
}
