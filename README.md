# Geiger Segnale

App Android che trasforma il telefono in un "contatore Geiger" per segnali Bluetooth LE e WiFi:
più clic = più vicino alla fonte. La versione 2 è pensata per trovare **telefoni, smartwatch e
auricolari usati durante una verifica**.

## Cosa si vede

- **Quadrante Geiger**: ago con inerzia, scala in CPM (clic al minuto), LED dei clic, spia "VICINO".
- **Radar**: in alto c'è la direzione verso cui guardi; il raggio è la distanza stimata (scala logaritmica).
  Colori: verde = poco sospetto, ambra = da controllare, rosso = telefono/smartwatch o schermo acceso.
  Una freccia dal centro indica la fonte, ma solo quando la direzione è stata stimata davvero (piena =
  sicura, vuota con spicchio = probabile); prima, la fonte seguita è un anello tratteggiato alla sua distanza. Gli archi sul bordo mostrano quanta parte del giro hai fatto.
- **Allarme "molto vicino"** (sotto ~0,8 m): bip acuto + vibrazione + bordo rosso. Col suono spento
  ("Solo vibra") resta solo la vibrazione, adatta all'aula.

## Come si usa in aula

1. **Ad aula vuota**: premi *Aula vuota*. Proiettore, LIM, il tuo telefono e i tuoi auricolari
   verranno ignorati (tieni premuto il pulsante per azzerare).
2. **Calibra 1 m** (una volta): tocca una fonte, mettila a 1 m dal telefono e premi il pulsante.
   Un beacon iBeacon/Eddystone non ne ha bisogno: dichiara da solo la sua potenza a 1 m.
3. Cammina tra i banchi: in **AUTO** il Geiger segue da solo il dispositivo sospetto più vicino.
   Tocca un puntino, la freccia o una riga della lista per seguirne uno preciso (ritocca per tornare ad AUTO).
4. **Direzione**: tieni il telefono davanti al petto (piatto o in piedi, va bene uguale) e gira piano
   su te stesso finché gli archi sul bordo non sono tutti verdi (~15 s). Il corpo scherma il segnale che
   arriva da dietro: l'app adatta una curva a tutte le letture e punta la freccia dove il segnale è massimo.
   La freccia resta ferma rispetto all'aula: girati finché punta in alto e cammina dritto.
   **Se tieni fermo il telefono e sposti la fonte, la direzione non si può ricavare**: con una sola
   antenna il telefono misura solo l'intensità del segnale (cioè la distanza), non da dove arriva.

## Cosa riesce a capire (e cosa no)

| Dispositivo | Visibile? | Note |
|---|---|---|
| iPhone con Bluetooth attivo | Sì, quasi sempre | Il messaggio Apple *Nearby Info* rivela **schermo acceso**, uso recente, chiamata, video. Spegnere il BT dal Centro di Controllo **non** lo ferma. |
| Apple Watch, AirPods | Sì | AirPods soprattutto con la custodia aperta. |
| Samsung Galaxy (tel/watch/buds) | Spesso | Dati costruttore Samsung (0x0075): non distingue telefono da auricolari. |
| Altri Android | Poco | Un telefono Android di solito ascolta e non trasmette; si vedono meglio gli accessori collegati. |
| Hotspot personale | Sì (modalità WiFi) | Una rete col nome di un telefono è quasi sempre un hotspot. |
| Telefono in modalità aereo con BT spento | **No** | Nessuna app lo può vedere: servono rilevatori RF per le bande cellulari. |

L'RSSI è "ballerino" (±5 dB, e il corpo umano attenua parecchio): la distanza è una stima, utile per
dire "caldo/freddo", non per misurare. I telefoni cambiano indirizzo Bluetooth ogni ~15 minuti:
l'app prova a riagganciare il bersaglio quando succede.

## Privacy e regole

L'app ascolta solo pacchetti che i dispositivi trasmettono a tutti, non si collega a niente, non salva
nulla sui dispositivi altrui (solo gli indirizzi di quelli fissi dell'aula, se premi *Aula vuota*).
Disturbare le comunicazioni (jammer) è invece vietato. Conviene comunque avvisare la classe che durante
le verifiche si usa un rilevatore.

## Compilazione

Ogni push fa partire la GitHub Action *Costruisci APK*: l'APK di debug si scarica dagli artefatti dell'esecuzione.

## Fonti

- [furiousMAC/continuity](https://github.com/furiousMAC/continuity): formato dei messaggi Apple Continuity (Nearby Info, Handoff…)
- Martin et al., [Handoff All Your Privacy](https://arxiv.org/abs/1904.10600), PETS 2019
- Celosia & Cunche, [Discontinued Privacy](https://crysp.petsymposium.org/popets/2020/popets-2020-0003.pdf), PETS 2020
- Apple, [Usare Bluetooth e Wi‑Fi nel Centro di Controllo](https://support.apple.com/102412)
- [Bluetooth Framework: Continuity](https://www.btframework.com/continuity.htm)
- [Rilevamento BLE negli esami (Data, 2024)](https://mdpi.com/2306-5729/9/4/49)
