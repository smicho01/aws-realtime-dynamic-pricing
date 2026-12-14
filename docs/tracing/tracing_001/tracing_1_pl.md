# X-Ray Trace Map, zrzut 1 (po kroku 21f)

![X-Ray Trace Map po kroku 21f](tracing-001-14-Dec-2026.jpg)

Opis mapy Trace Map w stanie po kroku 21f: API i obie funkcje Lambda są śledzone, ale ich trace'y
nie są jeszcze połączone przez Kinesisa. Na koniec projektu dojdzie nowy zrzut z własnym opisem,
bo pojawią się nowe elementy.

## Cała historia w jednym zdaniu

Klient sklepu ogląda i kupuje produkty, API to zapisuje (ciąg 1), demand-counter liczy, jak duże
jest zainteresowanie każdym produktem (ciąg 3), a funkcja pricing co minutę zmienia na tej
podstawie ceny (ciąg 2).

Na mapie ciągi mają numery 1, 2, 3 od góry do dołu, ale **w rzeczywistości dane płyną w kolejności
1 → 3 → 2**: zdarzenie wchodzi, popyt zostaje policzony, cena się zmienia.

## Jak czytać mapę

- Mapy nikt nie rysuje ręcznie. X-Ray składa ją sam z zebranych trace'ów. Kółko pojawia się
  dopiero wtedy, gdy przyjdzie pierwszy trace, w którym ono występuje.
- **Kółko (węzeł)** to coś, co wykonało pracę albo zostało wywołane. **Strzałka A → B** znaczy
  „A wywołało B”.
- X-Ray układa kółka w **kolumnach**, więc ciąg nie biegnie jednym poziomym wierszem, a linie się
  przecinają. Trzeba iść za strzałkami, nie w poziomie, i patrzeć na podpis pod kółkiem
  (`np-api`, `np-pricing`, `nd-counter`): ten sam podpis to ten sam ciąg.
- Kliknięcie kółka podświetla tylko jego strzałki wejściowe i wyjściowe oraz pokazuje liczbę
  wywołań na minutę, średni czas i procent błędów. Kolor obwódki: zielony to OK, żółty to błędy
  4xx (np. 401), czerwony to błędy 5xx. Kliknięcie strzałki pokazuje, ile trwają wywołania na tym
  odcinku.

Rodzaje węzłów:

| Ikona | Znaczenie |
| --- | --- |
| Ludzik, „Client” | Ten, kto zaczął pracę, spoza naszego kodu. W każdym ciągu ktoś inny. |
| λ „Lambda Context” | Usługa AWS Lambda przyjmuje wywołanie. |
| λ „Lambda Function” | Środowisko funkcji: start JVM albo przywrócenie snapshotu SnapStart. |
| Zębatka | Nasz własny kod. Nazwa pochodzi z nazwy usługi ustawionej w naszym tracingu. |
| Kinesis, DynamoDB | Usługi AWS wywołane przez nasz kod (jeden span na każde wywołanie AWS SDK). |

## Ciąg 1: API przyjmuje zdarzenia od sklepu

`Client → np-api → Kinesis`

Na mapie: górny Client → zębatka `np-api` (góra, 2. kolumna) → długa linia w dół → **Kinesis**
(dół środkowej kolumny).

**Po co:** to drzwi wejściowe systemu. Sklep (u nas generator ruchu albo demo UI) mówi nam, co
robią klienci.

**Kto woła (Client):** generator ruchu, demo UI (przyciski View, Cart, Buy) albo sonda zdrowia.

**Krok po kroku:**

1. Przychodzi `POST /events` z paczką od 1 do 500 zdarzeń. Każde zdarzenie mówi: „sesja X,
   produkt p-007, typ view/cart/order, eventId Y”.
2. **Spring Security** sprawdza token JWT z Cognito: czy jest prawdziwy, czy nie wygasł, czy ma
   uprawnienie `events.write`. W pojedynczym trace'ie to kroki `authorize request` i
   `secured request`. Bez dobrego tokenu kończy się na 401 i nic dalej się nie dzieje.
3. API sprawdza poprawność zdarzeń (typ, produkt, pola).
4. API **niczego samo nie liczy**. Wrzuca zdarzenia do strumienia Kinesis (`PutRecords`, to
   strzałka do Kinesisa). Kluczem jest `productId`, więc zdarzenia jednego produktu trafiają zawsze
   w to samo miejsce strumienia i zachowują kolejność.
5. Jeśli Kinesis odrzuci część rekordów, API ponawia tylko te.
6. API odpowiada sklepowi, że przyjęło zdarzenia.

**Dlaczego tak:** API ma być szybkie i proste. Liczenie odbywa się dalej, asynchronicznie. Jeśli
liczenie się zatnie, sklep dalej może wysyłać zdarzenia, bo strumień je przechowa.

Gdy otwarte jest demo UI, API czyta też produkty, ceny i dane do wykresów z DynamoDB i na mapie
pojawia się strzałka `np-api → DynamoDB`.

## Ciąg 3: demand-counter liczy popyt

`Client → counter:live (Lambda Context) → nd-counter (Lambda Function) → nd-counter (zębatka) → DynamoDB`

Na mapie: dolny Client → λ `counter:live` Lambda Context (dół, 2. kolumna) → w górę do
λ `nd-counter` Lambda Function (środek, 3. kolumna) → w górę do zębatki `nd-counter`
(prawa góra) → **DynamoDB**.

**Po co:** zamienia surowe zdarzenia ze strumienia na liczniki: ile razy produkt był oglądany,
dodany do koszyka i kupiony w danej minucie.

**Kto woła (Client):** nie człowiek, tylko poller usługi Lambda. AWS sam czyta strumień Kinesis i,
gdy są nowe rekordy, wywołuje naszą funkcję z paczką (batch) rekordów.

**Węzły:**

- **Lambda Context `counter:live`**: AWS przyjmuje wywołanie. `live` to alias wskazujący aktualną
  wersję funkcji.
- **Lambda Function**: środowisko funkcji. Przy pierwszym wywołaniu przywraca gotową JVM ze
  snapshotu SnapStart, dlatego Java startuje tu szybko.
- **Zębatka `nd-counter`**: nasz kod, `DemandCounterHandler`.

**Co robi nasz kod dla każdego rekordu w paczce:**

1. Odczytuje zdarzenie. Pomija `price_changed` (to nie popyt, tylko ogłoszenie zmiany ceny z
   ciągu 2). Pomija też uszkodzone rekordy, żeby jeden zły rekord nie blokował strumienia.
2. Robi **jedną transakcję w DynamoDB** (strzałka do DynamoDB):
   - zapisuje „eventId Y już policzony” w tabeli `processed-events`, **tylko jeśli go tam jeszcze
     nie ma**,
   - i w tym samym ruchu dodaje 1 do licznika w tabeli `demand` (produkt + minuta: views, carts,
     orders).

   Jeśli to samo zdarzenie przyjdzie drugi raz (sklep ponowił wysyłkę), transakcja się nie wykona
   i nic nie zostanie policzone podwójnie. To jest nasze „dokładnie raz”.
3. Jeśli coś się nie uda (np. DynamoDB przyhamuje), funkcja zgłasza, od którego rekordu powtórzyć.
   AWS ponawia do 3 razy, a potem odkłada rekord do kolejki DLQ (jest na to alarm z kroku 21a).

Liczniki popytu wygasają po 2 godzinach, a znaczniki „policzone” po 24 godzinach, więc tabele nie
rosną w nieskończoność.

## Ciąg 2: pricing zmienia ceny co minutę

`Client → np-pricing (Lambda Context) → np-pricing (Lambda Function) → np-pricing (zębatka) → DynamoDB i Kinesis`

Na mapie: środkowy Client → λ `np-pricing` Lambda Context (środek, 2. kolumna) → w górę do
λ `np-pricing` Lambda Function (góra, 3. kolumna) → skosem w dół do zębatki `np-pricing`
(prawy dół) → dwie strzałki: do **DynamoDB** (zapis ceny) i do **Kinesis** (`price_changed`).

**Po co:** to serce systemu. Patrzy na popyt i ustala nowe ceny.

**Kto woła (Client):** EventBridge Scheduler, czyli budzik AWS, który co minutę uruchamia funkcję.

**Węzły:** Lambda Context i Lambda Function znaczą to samo co w ciągu 3. Zębatka to nasz kod,
`PricingHandler`.

**Co robi nasz kod przy każdym uruchomieniu:**

1. Czyta wszystkie produkty z DynamoDB (cena bazowa, aktualna, minimum, maksimum, wersja).
2. Dla każdego produktu czyta popyt z ostatnich minut (to, co policzył ciąg 3) i liczy **wynik
   popytu**: view = 1 punkt, koszyk = 3, zakup = 10.
3. Porównuje ten wynik z normalnym poziomem popytu produktu:
   - popyt wyższy niż normalnie → cena w górę,
   - niższy albo brak → cena powoli w dół.
4. Pilnuje zasad: najwyżej 10 % w jednym kroku (tryb demo w np), nigdy poniżej minimum ani
   powyżej maksimum, i nie częściej niż raz na minutę dla jednego produktu.
5. Gdy cena się zmienia, robi **transakcję w DynamoDB**: zapisuje nową cenę i wpis do historii cen.
   Zapis przechodzi tylko wtedy, gdy nikt inny w międzyczasie nie zmienił produktu (sprawdzenie
   numeru wersji, optimistic locking).
6. Po zmianie wysyła do Kinesisa zdarzenie **`price_changed`** (strzałka do Kinesisa). Może je
   czytać sklep, żeby pokazać nową cenę, a Firehose zapisuje je do data lake w S3 dla Athena.
7. Przy okazji zapisuje wynik popytu, z którego API buduje listę „trending”.

Zaraz po deployu strzałki do Kinesisa może jeszcze nie być: pojawia się przy pierwszej zmianie ceny.

## Jak ciągi się łączą (prawdziwa kolejność 1 → 3 → 2)

1. Klient klika w sklepie → **ciąg 1** wrzuca zdarzenie do Kinesisa.
2. Po sekundzie lub dwóch **ciąg 3** zabiera je ze strumienia i podbija licznik w DynamoDB.
3. W najbliższej pełnej minucie **ciąg 2** widzi większy popyt i podnosi cenę. Demo UI pokazuje to
   na pomarańczowo.
4. `price_changed` z ciągu 2 trafia do tego samego strumienia, ale ciąg 3 go ignoruje, więc pętli
   nie ma.

## Czego ten zrzut jeszcze nie pokazuje

Ciągi 1 i 3 są na mapie osobno, każdy z własnym Clientem, bo X-Ray nie wie, że rekord wrzucony
przez API do strumienia to ten sam, który potem liczy Lambda. Krok 21g przenosi identyfikator
trace'a wewnątrz każdego rekordu Kinesis, więc `POST /events` i paczka, która go liczy, utworzą
jeden trace i jedną połączoną ścieżkę na mapie.
