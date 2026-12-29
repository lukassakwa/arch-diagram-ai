package com.archdiagram.ui;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Link wklejony przez uzytkownika. */
record GitHubUrl(String owner, String repo, String commit) {

    private static final Pattern URL = Pattern.compile(
        "(?:https?://)?(?:www\\.)?github\\.com/([\\w.\\-]+)/([\\w.\\-]+?)(?:\\.git)?(?:/(?:(?:tree|commit)/([0-9a-fA-F]{7,40}))?)?/?");

    static Optional<GitHubUrl> parse(String text) {
        Matcher m = URL.matcher(text.strip());
        return m.matches() ? Optional.of(new GitHubUrl(m.group(1), m.group(2), m.group(3))) : Optional.empty();
    }

    String cloneUrl() {
        return "https://github.com/" + owner + "/" + repo;
    }
}
