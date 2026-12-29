package com.archdiagram.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Uzycie topiku brokera wiadomosci - publikacja albo konsumpcja, w zaleznosci od kontekstu. */
public record TopicUse(String topic, String payloadType, Evidence evidence,
                       @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean pattern) {

    public TopicUse(String topic, String payloadType, Evidence evidence) {
        this(topic, payloadType, evidence, false);
    }

    public boolean receives(String name) {
        return receives(topic, pattern, name);
    }

    public static boolean receives(String listened, boolean pattern, String name) {
        if (listened.equals(name) || !pattern) {
            return listened.equals(name);
        }
        try {
            return Pattern.matches(listened, name);
        } catch (PatternSyntaxException e) {
            return false;
        }
    }
}
