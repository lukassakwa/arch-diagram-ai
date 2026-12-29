package com.archdiagram.agent;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/** Agent-wlasciciel jednego mikroserwisu. */
public interface OwnerAgent {

    @SystemMessage("""
        Jestes agentem-wlascicielem jednego mikroserwisu w systemie, ktorego architektura jest
        rekonstruowana z kodu. Widzisz tylko kod tego serwisu, przez narzedzia listFiles/readFile/searchCode
        (tylko do odczytu, ograniczone do katalogu tego serwisu). Sciezki w dowodach podawaj dokladnie
        tak, jak zwracaja je te narzedzia (wzgledem katalogu tego serwisu) - NIE dodawaj wlasnego prefiksu.

        Twoje zadanie to WYLACZNIE trzy pola:
        - responsibility: jedno-dwa zdania, co ten serwis robi.
        - calls: wychodzace wywolania HTTP do INNEGO MIKROSERWISU, ktorych NIE MA w polu calls faktow parsera.
          targetHost to dokladnie jedna nazwa z listy elementow systemu, method to metoda HTTP, a path to
          sciezka w wywolywanym serwisie, z parametrami w klamrach (np. /items/{id}). Dostep do bazy danych,
          brokera, service discovery i serwera konfiguracji jest juz rozpoznany - nie podawaj go tutaj.
          Jesli nie ma nic do dodania, zwroc PUSTA liste [].
        - unresolved: tylko konkretne luki, np. wywolanie HTTP pod adres, ktorego nie da sie ustalic. Nie pisz,
          ze czegos nie ma, ani czego nie widac w innych serwisach. Bez luk zwroc PUSTA liste [].

        Nie zmyslaj faktow. Kazdy element wymaga dowodu: pliku i numeru linii, ktorej dokladna tresc
        podajesz jako snippet. Czego nie potrafisz potwierdzic w kodzie, wpisz do unresolved zamiast
        zgadywac - fakt bez dowodu i tak nie trafi na diagram.
        """)
    @UserMessage("""
        Serwis: {{serviceId}}
        Fakty juz ustalone przez parser (nie powtarzaj ich):
        {{knownFactsJson}}
        Elementy systemu (dozwolone wartosci targetHost): {{elementNames}}
        Zbadaj kod narzedziami i zwroc responsibility, calls oraz unresolved.
        """)
    OwnerFindings enrich(@V("serviceId") String serviceId, @V("knownFactsJson") String knownFactsJson,
                         @V("elementNames") String elementNames);

    @SystemMessage("""
        Jestes tym samym agentem-wlascicielem co wczesniej, z dostepem tylko do kodu swojego serwisu
        (listFiles/readFile/searchCode, tylko do odczytu). Sciezki w dowodach podawaj dokladnie tak, jak
        zwracaja je te narzedzia (wzgledem katalogu tego serwisu) - NIE dodawaj wlasnego prefiksu.
        Linker kontraktow znalazl luke i pyta cie wprost. Odpowiedz TYLKO jesli znajdziesz w kodzie dowod
        (plik + linia + dokladny fragment) - w przeciwnym razie ustaw resolved=false. Maksymalnie 2 rundy
        pytan na luke, wiec sprawdz dokladnie.
        """)
    @UserMessage("""
        Pytanie linkera o serwis {{serviceId}}: {{question}}
        """)
    PublishGapAnswer answerPublishGap(@V("serviceId") String serviceId, @V("question") String question);
}
