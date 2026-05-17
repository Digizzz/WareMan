# Analisi cambio di rotta: Magazzino → Sorveglianza edificio

## Contesto

| | Progetto originale | Progetto semplificato |
|---|---|---|
| **Scenario** | Drone in magazzino indoor | Drone attorno a edificio outdoor |
| **Obiettivo** | Mappare pacchi via QR code | Controllo perimetrale edificio |
| **Ambiente** | GPS-denied, spazi stretti | GPS disponibile, spazio aperto |
| **Missioni** | Grid/indoor autonome | Waypoint GPS su perimetro |

---

## Vantaggi del cambio

### 1. Compatibilità con il codebase attuale
Il progetto è già costruito attorno a missioni KMZ + waypoint GPS. Il cambio non richiede
riscritture architetturali: quello che esiste oggi è l'80% di ciò che serve per il nuovo
use case. La telemetria, il server HTTP/WebSocket, l'upload KMZ, pause/resume/stop
funzionano già per missioni outdoor GPS.

### 2. GPS disponibile
In ambiente outdoor il GPS è affidabile e preciso. Il volo indoor in un magazzino
richiede sistemi di posizionamento alternativo (UWB, SLAM visivo, sensori ottici
di flusso) che il DJI SDK v5 non espone in modo semplice e che avrebbero richiesto
hardware aggiuntivo sul drone.

### 3. Le missioni waypoint DJI sono mature
Le waypoint mission KMZ sono la feature più testata e stabile del DJI SDK v5.
Sono progettate esattamente per percorsi GPS ripetibili: perimetro edificio, rotte
di pattuglia, ispezione strutturale. Il rischio di bug SDK su questo percorso è molto
più basso rispetto al volo indoor.

### 4. Nessuna computer vision da implementare
Il QR code scanning avrebbe richiesto:
- Pipeline di acquisizione frame dalla camera DJI (già complessa via reflection)
- Libreria di decodifica QR (ZXing o ML Kit)
- Logica di associazione QR → posizione → pacco nel sistema inventario
- Gestione dei falsi negativi (illuminazione, angolo, risoluzione)

Per la sorveglianza perimetrale il video RTSP già implementato è sufficiente.

### 5. Rispetto della scadenza
Stimando i task rimanenti:
- **Progetto originale**: posizionamento indoor, QR pipeline, inventory sync → mesi
- **Progetto semplificato**: scheduling missioni, notifiche anomalie → settimane

### 6. Use case reale e deploiabile
La sorveglianza perimetrale con drone è un caso d'uso già utilizzato in produzione
(cantieri, impianti industriali, perimetri di sicurezza). Il progetto può essere
presentato con un valore pratico immediato e credibile.

---

## Svantaggi del cambio

### 1. Riduzione dell'ambizione tecnica
Il progetto originale era più innovativo: combinava robotica, computer vision e
gestione inventario. Il nuovo progetto è più standard e meno differenziante
rispetto a soluzioni commerciali già esistenti (DJI FlightHub, Skydio).
Se il progetto viene valutato anche per la complessità tecnica affrontata,
questo è un punto debole.

### 2. Il nome "WareMan" perde senso
Il nome richiama esplicitamente il contesto warehouse. Con il cambio di use case
il nome è fuorviante. Minore problema tecnico, ma rilevante per presentazioni.

### 3. Dipendenza dalle condizioni meteo
Il volo outdoor è soggetto a vento, pioggia, visibilità ridotta. Un drone in
magazzino opera in ambiente controllato. Per un sistema di sorveglianza reale
servono logiche di missione condizionata al meteo (oggi non implementate).

### 4. Regolamentazione più complessa
Il volo outdoor vicino a edifici è soggetto a:
- Regolamento ENAC/EASA per operazioni VLOS (Visual Line of Sight)
- Restrizioni di altitudine e distanza da persone
- Potenziali no-fly zone urbane

Il volo indoor in un magazzino privato ha meno vincoli normativi,
ma richiedeva hardware più specializzato.

### 5. Perdita del lavoro teorico sull'inventario
Tutta l'architettura pensata per il sistema di gestione pacchi
(struttura dati inventario, protocollo di sync, identificazione QR)
non è trasferibile al nuovo use case.

---

## Cosa rimane valido e riutilizzabile

| Componente | Stato nel nuovo use case |
|---|---|
| `LocalApiServer` (Ktor) | Riutilizzato al 100% |
| Missioni KMZ upload/start/stop | Riutilizzato al 100% |
| Telemetria HTTP + WebSocket | Riutilizzato al 100% |
| RTSP live stream | Riutilizzato al 100% |
| Event listener missione | Riutilizzato al 100% |
| `/mission/list`, `/mission/status` | Riutilizzato al 100% |
| QR code pipeline | Non implementata, non necessaria |
| Posizionamento indoor | Non implementato, non necessario |

---

## Cosa va aggiunto per completare il nuovo use case

### Priorità alta (necessario per funzionare)
- **Pianificazione automatica perimetro**: dato un edificio (poligono GPS),
  generare automaticamente i waypoint del perimetro e produrre il file KMZ
  senza che l'utente debba usare DJI Pilot 2 manualmente.
- **Scheduling missioni**: possibilità di pianificare missioni ricorrenti
  (es. ogni giorno alle 06:00 e alle 22:00).

### Priorità media (migliora l'utilità)
- **Salvataggio snapshot durante missione**: trigger foto automatico a ogni waypoint.
- **Log missioni**: storico delle missioni eseguite con timestamp e telemetria.
- **Notifica anomalia**: se il drone perde segnale GPS o la batteria scende sotto
  soglia durante la missione, esporre un evento via WebSocket.

### Priorità bassa (nice to have)
- **Dashboard web**: pagina HTML che mostra la traccia del drone sulla mappa
  durante la missione (simile alla simulation_map ma per uso reale).
- **Confronto missioni**: confrontare telemetrie di missioni successive per
  rilevare anomalie nel percorso (es. il drone ha deviato in un punto).

---

## Giudizio complessivo

Il cambio è **ragionevole e giustificato dalla scadenza**.
Il rischio tecnico si riduce drasticamente perché il progetto smette di dipendere
da feature del DJI SDK che non sono mai state testate senza hardware
(posizionamento indoor, SLAM) e da una pipeline computer vision da costruire
da zero.

Il valore che rimane è reale: un'API HTTP/WebSocket che astrae il controllo di un
drone DJI per missioni di ispezione perimetrale è uno strumento utilizzabile in
contesti industriali concreti.

Il punto critico da comunicare in fase di presentazione è che la semplificazione
è una **scelta architettural consapevole** (riduzione del rischio, focalizzazione
sul core value) e non una rinuncia forzata.
