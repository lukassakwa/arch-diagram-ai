package com.archdiagram.chat;

/** Mowi, kogo system wlasnie pyta. */
@FunctionalInterface
public interface ChatListener {

    void asking(String who, String question);
}
