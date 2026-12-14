# Cerințe

DistFS este un sistem de fișiere distribuit: un coordonator ține metadatele, nodurile de stocare țin octeții, iar fiecare fișier are 2 copii pe noduri diferite. Clientul vorbește cu coordonatorul pentru metadate și direct cu nodurile pentru date.

## 1. Operații

Operațiile pe care le poate face un utilizator din client. Pașii interni (alocare, replicare, confirmare) sunt descriși în secțiunea 4.

| Operație | Comanda | Ce obține utilizatorul |
| --- | --- | --- |
| Încărcare | `put <name> <path>` | Fișierul local de la `<path>` este salvat în sistem sub numele `<name>`, în 2 copii. |
| Descărcare | `get <name\|id> <path>` | Fișierul este salvat local la `<path>`, identic cu cel încărcat. |
| Localizare | `locate <name\|id>` | Detaliile fișierului (ID, dimensiune, checksum) și nodurile care îl dețin. |
| Listare | `list [limit] [offset]` | Fișierele din sistem, câte `limit` pe pagină (implicit 100, de la 0). |
| Ștergere | `del <name\|id>` | Fișierul nu mai există în sistem. |
| Descoperire | `discover` | Nodurile din cluster, cu adresă, rol, stare (`ACTIV`/`SUSPECT`/`CAZUT`), spațiu liber și vechimea ultimului heartbeat. |

## 2. Modelul metadatelor

### Fișier

| Câmp | Tip | Observații |
| --- | --- | --- |
| `id` | UUID v7 | Generat la `ALLOC`; ordonat după timp, ca ID-urile de nod. |
| `name` | string UTF-8 | Unic în sistem; fără spații și fără `/`. |
| `size` | long | Dimensiunea în octeți. |
| `checksum` | SHA-256, hex | Calculat de client înainte de `PUT`, verificat de fiecare nod și la `GET`. |
| `replicas` | listă de ID-uri de nod | Exact 2 noduri distincte. |
| `status` | `PENDING` / `COMMITTED` | `PENDING` după `ALLOC`, `COMMITTED` după `COMMIT`. |
| `createdAt` | timestamp | Momentul `ALLOC`. |

Un fișier `PENDING` care nu primește `COMMIT` în 60 s este șters: coordonatorul verifică la fiecare 5 s, îl scoate din metadate (numele devine din nou liber) și trimite `DROP` nodurilor alocate, în caz că apucaseră să scrie octeții. Un `COMMIT` care sosește după aceea primește `ERROR`, iar nodul își șterge copia. Doar fișierele `COMMITTED` apar la `LIST` și `LOCATE`.

### Nod 

| Câmp | Tip | Observații |
| --- | --- | --- |
| `id` | UUID v7 | Generat la pornirea nodului (`NodeInfo`). |
| `host`, `tcpPort` | string, int | Adresa la care nodul primește conexiuni TCP. |
| `role` | `NODE` / `COORDINATOR` | Setat cu `--role` (implicit `NODE`). |
| `freeBytes` | long | Spațiul liber raportat în ultimul heartbeat. |
| `lastSeen` | timestamp | Momentul ultimului heartbeat primit. |
| `health` | `ACTIV` / `SUSPECT` / `CAZUT` | `SUSPECT` dacă tăcerea depășește pragul adaptiv (media + 4 × abaterea standard a ultimelor 100 de intervale; `--suspect` ms până la primele 10 intervale), `CAZUT` dacă `lastSeen` e mai vechi de `--fail` ms (implicit 6000). Orice heartbeat nou îl readuce `ACTIV`. |

### Stocare pe disc

Fiecare nod scrie fișierele în `data/<nodeId>/<fileId>`. Metadatele de la coordonator sunt ținute în memorie.

## 3. Cerințe nefuncționale

| Cerință | Obiectiv măsurabil | Cum se verifică |
| --- | --- | --- |
| Toleranță la defecte | `GET` reușește cu oricare un nod de stocare oprit. | În demo se oprește un nod care deține fișierul, apoi se face `get`. |
| Detectarea defectelor | Un nod oprit apare `CAZUT` la `discover` în maxim 6 s. | Se cronometrează de la Ctrl+C pe nod până la schimbarea stării. |
| Integritate | 100% din fișierele descărcate au același SHA-256 ca originalul. | Clientul compară checksum-ul; se verifică și cu `sha256sum`. |
| Performanță la transfer | `put` + `get` pentru un fișier de 10 MB pe localhost în sub 2 s fiecare. | Se măsoară timpul comenzilor în client. |
| Performanță la metadate | `list` cu 1000 de fișiere răspunde în sub 200 ms. | Se încarcă 1000 de fișiere mici și se măsoară `list`. |
| Scalare | Minim 5 noduri pornite pe aceeași mașină, pe porturi diferite. | `scripts/start-local.sh` pornește 5 noduri. |
| Consistență | Un fișier apare la `LIST` doar după ce ambele copii sunt scrise. | `COMMIT` se trimite doar după `STORED` de la al doilea nod. |

**În afara scopului:** coordonatorul este punct unic de defect; dacă se oprește, metadatele se pierd. Nu există autentificare sau criptare.

## 4. Protocol

### TCP (client ↔ coordonator, client ↔ nod, nod ↔ nod)

Fiecare cerere este o linie de text terminată cu `\n`: numele mesajului, apoi câmpurile separate prin spațiu. La `PUT`, `REPLICATE` și răspunsul la `GET`, linia este urmată de exact `size` octeți. O conexiune transportă o cerere și un răspuns.

| Mesaj | De la → către | Conținut | Răspuns |
| --- | --- | --- | --- |
| ALLOC | client → coordonator | nume, dimensiune | NODES cu ID-ul fișierului și 2 noduri, sau ERROR |
| PUT | client → nod | ID, nume, dimensiune, checksum, nodul pentru copie + octeții fișierului | STORED sau ERROR |
| REPLICATE | nod → nod | ca PUT, fără nodul următor | STORED sau ERROR |
| COMMIT | nod → coordonator | ID fișier, checksum, nodurile care îl dețin | OK, sau ERROR dacă fișierul nu (mai) e `PENDING` |
| LOCATE | client → coordonator | nume sau ID | LOCATIONS cu ID, nume, dimensiune, checksum și nodurile replicilor (ID, host, port TCP, health), sau NOT_FOUND |
| GET | client → nod | ID fișier | antet cu dimensiunea + octeții, sau NOT_FOUND |
| LIST | client → coordonator | limit (implicit 100, maxim 1000), offset (implicit 0) | FILES cu numărul total de fișiere, apoi ID, nume, dimensiune și momentul încărcării pentru fiecare fișier din pagină; doar fișierele `COMMITTED` |
| DEL | client → coordonator | nume sau ID | OK sau NOT_FOUND |
| DROP | coordonator → nod | ID fișier | OK sau NOT_FOUND |
| DISCOVER | client → coordonator | — | MEMBERS cu, pentru fiecare nod: ID, host, port TCP, rol, health, spațiu liber, ms de la ultimul heartbeat; sau ERROR |
| ELECTION | nod → nod (ID mai mare) | ID-ul inițiatorului | OK (dacă receptorul este activ și preia alegerea) |
| COORDINATOR | nod ales → toate nodurile | ID-ul noului coordonator | OK |

Exemplu de încărcare:

```
client → coordonator   ALLOC poze.zip 10485760
coordonator → client   NODES <fileId> <idA> 127.0.0.1:7001 <idB> 127.0.0.1:7002
client → nod A         PUT <fileId> poze.zip 10485760 <sha256> 127.0.0.1:7002\n<octeți>
nod A → nod B          REPLICATE <fileId> poze.zip 10485760 <sha256>\n<octeți>
nod B → nod A          STORED
nod A → coordonator    COMMIT <fileId> <sha256> <idA> <idB>
coordonator → nod A    OK
nod A → client         STORED
```

Dacă `REPLICATE` eșuează, nodul A răspunde clientului cu `ERROR` și nu trimite `COMMIT`. Dacă `COMMIT` eșuează (niciun coordonator `ACTIV`, sau fișierul nu a fost alocat ori a expirat), nodul A își șterge copia, îi trimite `DROP` nodului B pentru copia lui și răspunde clientului cu `ERROR`. Checksum-ul merge în `COMMIT` pentru că coordonatorul nu vede niciodată octeții, dar îl afișează la `LOCATE`.

Răspunsul la `DISCOVER` se numește `MEMBERS`, nu `NODES`, pentru că `NODES` este răspunsul la `ALLOC` și are altă formă. La `DEL`, coordonatorul scoate fișierul din metadate, răspunde `OK` și abia apoi trimite `DROP` fiecărui nod care are o copie, ca nodurile să șteargă octeții. Un nod `CAZUT` sau care nu răspunde păstrează o copie orfană, dar nicio metadată nu mai arată spre ea. `DROP` e separat de `DEL` pentru că și coordonatorul e nod de stocare: `DEL` trimis lui înseamnă mereu operația clientului.

Clientul află adresa coordonatorului din `--coordinator host:port` (implicit `localhost:7001`, primul nod din `scripts/start-local.sh`).

### UDP multicast (nod → toate nodurile)

Toate nodurile, inclusiv coordonatorul, intră în grupul multicast dat cu `--multicast-group`, pe portul dat cu `--udp-port`. Fiecare nod trimite la 2 s un heartbeat:

```
HEARTBEAT <nodeId> <host> <tcpPort> <role> <freeBytes>
```

Fiecare nod ascultă grupul și actualizează tabelul de noduri (membership), pe care îl verifică la fiecare 100 ms. Un nod trece prin trei stări:

- `ACTIV`: heartbeat-urile lui sosesc;
- `SUSPECT`: tăcerea depășește pragul adaptiv al nodului: media plus de 4 ori abaterea standard a ultimelor 100 de intervale dintre heartbeat-urile lui. Până se strâng 10 intervale se folosește pragul fix `--suspect` ms (implicit 4000, adică 2 heartbeat-uri pierdute). Un interval care s-a terminat în `CAZUT` nu intră în statistică, fiindcă e o pană, nu ritmul normal;
- `CAZUT`: nu a sosit niciun heartbeat de `--fail` ms (implicit 6000, adică 3 heartbeat-uri pierdute).

La oprirea normală (Ctrl+C), nodul încetează să trimită heartbeat-uri și trimite o singură dată în grup:

```
BYE <nodeId>
```

Celelalte noduri îl trec imediat în `CAZUT`, fără să mai aștepte `--fail` ms. Un `BYE` pierdut nu strică nimic: nodul ajunge oricum `CAZUT` după timeout.

### Alegerea coordonatorului (algoritmul Bully)

Când coordonatorul curent trece în `CAZUT` (prin `BYE` sau după `--fail` ms), nodurile rămase pornesc o alegere Bully pe baza ID-ului (`UUID`):

- Fiecare nod trimite `ELECTION <nodeId>` prin TCP tuturor nodurilor cunoscute cu ID mai mare care nu sunt `CAZUT`.
- Un nod activ care primește `ELECTION` răspunde `OK` și pornește propria alegere.
- Dacă niciun nod cu ID mai mare nu răspunde `OK`, nodul câștigă: pornește componenta `Coordinator`, își actualizează rolul în `COORDINATOR` (inclusiv în heartbeat-uri) și trimite `COORDINATOR <nodeId>` tuturor celorlalte noduri.
- Un nod care primește `COORDINATOR` de la alt ID renunță la rolul de coordonator dacă îl avea (evitând split-brain).

Orice heartbeat nou readuce nodul în `ACTIV`. Un nod repornit are alt ID, deci un nod `CAZUT` care revine cu același ID nu a căzut de fapt (a fost înghețat sau s-au pierdut pachete), iar declarația a fost greșită. Coordonatorul răspunde la `DISCOVER` din acest tabel și alege la `ALLOC` doar noduri `ACTIV` cu `freeBytes` cel puțin cât dimensiunea fișierului.

## 5. Scenariul demonstrației

1. Se pornesc coordonatorul și 3 noduri cu `scripts/start-local.sh`.
2. În client, `discover` arată cele 3 noduri `ACTIV`.
3. `put raport.pdf ./raport.pdf` încarcă un fișier; `list` îl arată.
4. `locate raport.pdf` arată cele 2 noduri care îl dețin.
5. Se oprește cu Ctrl+C unul dintre aceste noduri; imediat ce trece de pragul adaptiv (puțin peste 2 s pe localhost) `discover` îl arată `SUSPECT`, iar în maxim 6 s `CAZUT`.
6. `get raport.pdf ./copie.pdf` reușește de la nodul rămas; checksum-ul coincide.
7. `put` pentru un fișier nou alege doar noduri `ACTIV`.
8. `del raport.pdf`; `list` nu îl mai arată, iar `locate` întoarce `NOT_FOUND`.
