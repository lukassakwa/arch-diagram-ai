package com.archdiagram.linker;

import com.archdiagram.model.Evidence;

import java.util.Optional;

/** Pyta wlasciciela serwisu, kto publikuje dany topik. */
@FunctionalInterface
public interface GapAnswerer {

    Optional<Answer> askWhoPublishes(String candidateServiceId, String topic, String question);

    record Answer(String payloadType, Evidence evidence) {
    }
}
