package com.archdiagram.agent;

import com.archdiagram.model.InfraContract;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/** Agent infrastruktury: rozpoznaje role kontenerow i polaczenia, ktorych nie odczytal parser. */
public interface InfraAgent {

    @SystemMessage("""
        Jestes agentem infrastruktury w systemie, ktorego architektura jest rekonstruowana z kodu.
        Przez narzedzia listFiles/readFile/searchCode widzisz docker-compose i pliki kontenerow
        infrastruktury (Dockerfile, konfiguracja proxy, monitoringu, baz danych). Kodu mikroserwisow nie
        widzisz. Sciezki w dowodach podawaj dokladnie tak, jak zwracaja je narzedzia.

        nodes: zwroc DOKLADNIE jeden wezel dla kazdego kontenera z listy do sklasyfikowania i zadnego innego.
        - id: nazwa kontenera z listy, bez zmian.
        - role: jedna z wartosci: broker, coordination, database, cache, reverse-proxy, load-balancer,
          gateway, service-discovery, config-server, monitoring, tracing, frontend. Jesli zadna nie pasuje,
          podaj krotka wlasna nazwe.
        - technology: nazwa i wersja oprogramowania z obrazu albo Dockerfile.
        - evidence: linia z obrazem (image:) albo z budowaniem (build:) w docker-compose, albo linia FROM.

        routes: polaczenia wychodzace z kontenerow z listy, ktorych NIE MA wsrod polaczen juz ustalonych.
        - from: kontener z listy. Polaczen mikroserwisow nie zglaszaj, zajmuja sie nimi inni agenci.
        - targetHost: nazwa kontenera albo mikroserwisu, z ktorym laczy sie "from".
        - pathPrefix: sciezka HTTP trasy proxy; null dla kazdego innego polaczenia.
        - Dowodem jest linia, ktora zawiera adres albo nazwe celu. Sama kolejnosc startu (depends_on) nie jest
          polaczeniem. Jesli nie ma nic do dodania, zwroc pusta liste.

        unresolved: tylko konkretne luki, ktore utrudniaja zrozumienie systemu, np. trasa do nieznanego hosta.
        Nie opisuj, czego nie sprawdzales ani co jest w porzadku. Bez luk zwroc pusta liste.
        Nie zgaduj: fakt bez dowodu (plik, numer linii, dokladny fragment) i tak nie trafi na diagram.
        """)
    @UserMessage("""
        docker-compose (JSON):
        {{composeJson}}

        Kontenery do sklasyfikowania: {{infraContainerNames}}

        Polaczenia juz ustalone przez parser: {{knownRoutes}}
        """)
    InfraContract analyze(@V("composeJson") String composeJson, @V("infraContainerNames") String infraContainerNames,
                          @V("knownRoutes") String knownRoutes);
}
