# Geiger Segnale

App Android che ti porta da un dispositivo Bluetooth o WiFi: lo scegli da un elenco, una **freccia**
ti dice da che parte andare e i **clic da contatore Geiger** accelerano mentre ti avvicini.
È pensata per trovare **telefoni, smartwatch e auricolari usati durante una verifica**.

## Come si usa

1. **Scegli** dall'elenco: ci sono tutti i dispositivi sentiti, Bluetooth e WiFi insieme (volendo si filtra).
   I più vicini stanno in alto; chi sparisce non viene tolto, scende in fondo in grigio.
2. **Cammina** una decina di passi tenendo il telefono davanti a te: compare la freccia.
   Il colore dice quanto fidarsi: contorno grigio = incerta, ambra = probabile, **verde = sicura**.
3. **Segui la freccia**: più ti avvicini, più i clic sono fitti. Dai 4 m in giù il telefono
   vibra, sempre più spesso. Sotto ~0,8 m appare **QUI**, con allarme e vibrazione forte; sui Nothing con la
   Glyph Matrix (Phone (3) e Phone (4a) Pro) lampeggiano anche le luci sul retro
   (Nothing OS le tiene spente quando il telefono è appoggiato a schermo in su).

**Cammina in avanti, dalla parte in cui punta il telefono**: l'app conta i passi ma non sa se vai indietro o di
lato, e quei passi mandano la freccia fuori strada. Diventa verde solo dopo almeno 15 passi.

Se la freccia resta incerta, svolta di lato: camminando sempre dritto, destra e sinistra danno lo stesso segnale.
*Azzera freccia* ricomincia da capo (utile se il dispositivo si è spostato). *Calibra 1 m*: mettiti a 1 m dal
dispositivo e premi, le distanze diventano più precise. *Segna come aula vuota*: i dispositivi fissi
(proiettore, LIM...) restano in elenco ma in fondo (tieni premuto per annullare).

## Come fa la freccia

Un'antenna sola misura quanto è forte il segnale, non da dove arriva. L'app però conta i tuoi passi
(accelerometro) e sa quanto giri (giroscopio), quindi ha misure prese in punti diversi: prova 504 posizioni
possibili della fonte e tiene quelle che spiegano meglio tutte le letture, compreso il segnale che cala quando
il tuo corpo fa da schermo (`SourceLocator.kt`).

In 160 aule **simulate** la freccia verde era giusta entro 45° nel 98% dei casi. L'errore tipico è circa 30°
dopo 8-15 passi, 20° dopo 15-30, 10° oltre i 30. Se le letture si contraddicono la freccia perde sicurezza. Dal vivo dipende da muri, persone e da come tieni il telefono.

**Il WiFi è più lento**: Android concede 4 scansioni ogni 2 minuti, quindi una lettura ogni 30 secondi circa.
Fa eccezione la rete a cui sei connesso, letta ogni 3 secondi. Per il resto conviene seguire il Bluetooth.

## Cosa riesce a capire (e cosa no)

| Dispositivo | Visibile? | Note |
|---|---|---|
| iPhone con Bluetooth attivo | Sì, quasi sempre | Il messaggio Apple *Nearby Info* rivela **schermo acceso**, uso recente, chiamata, video. Spegnere il BT dal Centro di Controllo **non** lo ferma. |
| Apple Watch, AirPods | Sì | AirPods soprattutto con la custodia aperta. |
| Samsung Galaxy (tel/watch/buds) | Spesso | Dati costruttore Samsung (0x0075): non distingue telefono da auricolari. |
| Altri Android | Poco | Un telefono Android di solito ascolta e non trasmette; si vedono meglio gli accessori collegati. |
| Hotspot personale | Sì (WiFi) | Una rete col nome di un telefono è quasi sempre un hotspot. |
| Telefono in modalità aereo con BT spento | **No** | Nessuna app lo può vedere: servono rilevatori RF per le bande cellulari. |

L'RSSI è "ballerino" (±5 dB, e il corpo umano attenua parecchio): la distanza è una stima, utile per
dire "caldo/freddo", non per misurare. I telefoni cambiano indirizzo Bluetooth ogni ~15 minuti:
l'app prova a riagganciare il bersaglio quando succede.

## Privacy e regole

L'app ascolta solo pacchetti che i dispositivi trasmettono a tutti, non si collega a niente, non salva
nulla sui dispositivi altrui, tranne gli indirizzi di quelli fissi dell'aula (se premi *Segna come aula vuota*)
e un diario tecnico delle ultime ricerche (al massimo 1 MB), che resta nella memoria privata dell'app.
Disturbare le comunicazioni (jammer) è invece vietato. Conviene comunque avvisare la classe che durante
le verifiche si usa un rilevatore.

## Compilazione

Ogni push fa partire la GitHub Action *Costruisci APK*. Dagli artefatti dell'esecuzione si scaricano
`geiger-segnale-colleghi` (la versione da distribuire) e `geiger-segnale-apk` (debug, per leggere il diario).
Sono firmati con la stessa chiave, tenuta nei segreti del repository, quindi gli aggiornamenti si installano sopra.

La compilazione scarica il [kit Glyph Matrix di Nothing](https://github.com/Nothing-Developer-Programme/GlyphMatrix-Developer-Kit)
dalla fonte ufficiale e ne controlla l'impronta. Non è in questo repository perché la sua licenza vieta di
ridistribuirlo; la stessa licenza vieta l'**uso commerciale** dell'app senza il permesso scritto di Nothing.

## Fonti

- [furiousMAC/continuity](https://github.com/furiousMAC/continuity): formato dei messaggi Apple Continuity (Nearby Info, Handoff…)
- Martin et al., [Handoff All Your Privacy](https://arxiv.org/abs/1904.10600), PETS 2019
- Celosia & Cunche, [Discontinued Privacy](https://crysp.petsymposium.org/popets/2020/popets-2020-0003.pdf), PETS 2020
- Apple, [Usare Bluetooth e Wi‑Fi nel Centro di Controllo](https://support.apple.com/102412)
- [Bluetooth Framework: Continuity](https://www.btframework.com/continuity.htm)
- [Rilevamento BLE negli esami (Data, 2024)](https://mdpi.com/2306-5729/9/4/49)
