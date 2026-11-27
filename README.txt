SKRZYNKI v2 - plugin (Paper 1.21.4+, Java 21)
=============================================
Jak to dziala
- SKRZYNKA (np. starbox) to definicja nagrod. MODEL to postawiony w swiecie model 3D skrzynki.
- PPM na modelu otwiera GUI skrzynki: nagrody + przyciski (pomaranczowy = bez animacji,
  zielony = z animacja losowania, tabliczka = informacja o kluczach).
- Domyslnie stworzone skrzynki (puste, dodajesz nagrody sam):
    zwierzaki = zielona, starbox = fioletowa, kostiumy = rozowa,
    epicbox = niebieska, firebox = czerwona, luckyblok = Lucky Block

Szybki start
  /skrzynia                              lista wszystkich komend
  /skrzynia edytuj starbox               wloz itemy-nagrody, zamknij GUI = zapis
  /skrzynia szansa starbox 1 5           waga nagrody w slocie 1
  /skrzynia postaw starbox 45            stawia model pod katem 45 st. tam, gdzie patrzysz
  /skrzynia klucz dac Nick starbox 3     dajesz 3 klucze
  (klucze w sklepie /portfel: w komendzie sklepu wpisz  skrzynia klucz dac %player% starbox 1)

Komendy (uprawnienie skrzynki.admin)
  /skrzynia stworz <nazwa> [kolor] [kat]   tworzy skrzynke; z kolorem od razu stawia model
  /skrzynia usun <nazwa>
  /skrzynia lista | info <nazwa> | podglad <nazwa>
  /skrzynia edytuj <nazwa>
  /skrzynia szansa <nazwa> <slot 1-27> <waga>
  /skrzynia nagroda <nazwa> <slot> komenda <komenda>   (%player% = nick)
  /skrzynia nagroda <nazwa> <slot> czysc | item <true|false>
  /skrzynia skin <nazwa> <kolor>
  /skrzynia postaw <nazwa> [kat] | obroc <kat> | zdejmij | czysc potwierdz
  /skrzynia klucz dac|zabierz <gracz> <skrzynka> [ilosc] | klucz sprawdz <gracz>
  /skrzynia reload
  /klucze            (gracz) pokazuje jego klucze
Kolory: zielona fioletowa czerwona zolta rozowa niebieska lucky

config.yml: cykl otwierania modeli, skoki Lucky Blocka, odbijanie, klucze, tempo animacji losowania.

BUDOWANIE: JDK 21 + Maven -> mvn package -> target/Skrzynki.jar do plugins/
(albo GitHub Actions - workflow z poprzedniej instrukcji)
