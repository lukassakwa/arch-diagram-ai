package com.archdiagram.agent;

import com.archdiagram.model.Evidence;

/** Odpowiedz agenta-wlasciciela na pytanie linkera, kto publikuje dany topik. */
public record PublishGapAnswer(boolean resolved, String payloadType, Evidence evidence) {

    public static final PublishGapAnswer UNRESOLVED = new PublishGapAnswer(false, null, null);
}
