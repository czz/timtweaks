# timtweaks — APK dei tweak post-root per TIM Box

![timtweaks](banner.jpg)

Progetto a lato di `timbreak/` applica i
tweak software **sul box stesso**, senza pc — niente adb, niente script
host. Java puro: niente NDK, niente Gradle (javac+dx+aapt2 come
`timbreak/untethered`).

## Prerequisito: timroot

L'APK **non fa root** — usa il canale del demone `timroot` (package
`x.y`, vedi `timbreak/untethered`):

```
/dev/amp/m   fifo, chmod 666 — appare SOLO dopo il flip SELinux
             permissive: la sua esistenza e' il segnale "root presente"
/dev/amp/o   output dei comandi, terminato da END
```

Il servizio parte a `BOOT_COMPLETED` e aspetta il fifo **event-driven,
senza timeout**: `FileObserver` su `/dev/amp` si sveglia sul mknod di
`/dev/amp/m` (possibile solo a permissive gia' atterrato) + recheck di
sicurezza ogni 10s; poi verifica `id` -> `uid=0` e applica i tweak
abilitati. Se la chain timroot fallisce a un boot il servizio resta
semplicemente in attesa — scatta appena il demone torna su.
Ogni comando e' marcato con un token unico (`cmd;echo TWxxxx`) — uno
stale `END` di un comando precedente non puo' mai dare falsa
completamento. Mai scrivere su `/dev/amp/shm` (O_TRUNC = SIGBUS
allocator — vedi timbreak README).

## I tweak

| tweak | cosa fa | quando |
|---|---|---|
| telemetry | `iptables -I OUTPUT -p tcp --dport 8883 -j DROP` (Azure IoT Hub TIM) | ogni boot, le regole non sopravvivono al reboot |
| cpu boost | `scaling_governor=performance` + `scaling_max_freq=cpuinfo_max` su cpu0-3 — CPU sempre a 1200MHz (max DVFS, niente rampa) | ogni boot, volatile — NON e' overclock oltre il max hardware |
| animazioni off | `settings put global` delle 3 scale animazione (window/transition/animator) a 0 — UI istantanea su ogni launcher | persistente; ON applica, OFF ripristina scale=1 |
| tvfix | riassegna `package_name` dei canali DVB nel db del TvProvider a un owner a scelta | ogni boot (idempotente) — **va rilanciato dopo ogni scansione canali** (vedi sotto) |
| debloat | port di `debloat/xml-surgery.py`: `enabled="3"` sulle 16 foglie + BoxMainActivity in disabled-components + preferred HOME | solo se non gia' applicato; deploy + read-back verify + **reboot immediato** |

### tvfix (port on-box di `timbreak/tvfix/tvfix.sh`)

Stessa sequenza dello script, ma il db si modifica in-app con
`SQLiteDatabase` (niente python host):

1. root cp `tv.db*` (db+wal+shm) nei files dell'app + `chmod 666`
2. UPDATE `channels SET package_name=<owner> WHERE package_name=
   'com.technicolor.android.dtvinput'` + `wal_checkpoint(TRUNCATE)`
3. deploy: cp sul path vero + `rm wal/shm` + `chown uid:uid` (uid letto
   live da `dumpsys package`, mai hardcoded) + `chmod 660` — catena `&&`
   con conferma `DEPLOY-OK`
4. `kill -9` sul pid catturato prima del deploy, poi verifica che il pid
   sia cambiato entro 10s (il provider e' persistent: serve la righetta
   esatta del processo, non un force-stop)

**Watchdog scansioni**: il servizio registra un `ContentObserver` su
`TvContract.Channels` — il db viene riscritto riga per riga durante la
scansione; a **45s dall'ultima modifica** la scan e' considerata finita
e tvfix riparte da solo (se `auto: si`). Il servizio resta vivo in
foreground (notifica minima) per tenere l'observer registrato. Il
pulsante run resta per l'applicazione immediata.

### debloat (port di `debloat/xml-surgery.py`)

Stesse operazioni, stessi fail rumorosi, stessa verifica read-back prima
del reboot. Idempotente per costruzione: se la chirurgia risulta gia'
applicata l'output coincide con l'input → niente deploy, niente reboot.
Regole ereditate intatte: mai `enabled=3` su `timvision.launcher`
(player TV+middleware), mai toccare `timvision.telemetry` (rompe la
scansione), mai `providers.contacts/calendar` (BT PBAP crash-loop), mai
`pm uninstall`/`rm /data/app` (factory reset gia' successo).

## UI

L'activity `timtweaks` (icona nel launcher, anche LEANBACK) mostra:

- stato del canale root in tempo reale
- **una riga per tweak**, con pulsanti diversi per tipo:
  - `[Telemetry block — auto: si/no]` — solo toggle: ON = regola
    iptables riapplicata a ogni boot (abilitandolo la regola viene
    applicata anche subito)
  - `[CPU boost — auto: si/no]` — solo toggle: ON = governor
    performance + freq piantata al max su tutti i core, a ogni boot
    (abilitandolo si applica subito)
  - `[UI veloce — animazioni off — auto: si/no]` — solo toggle
    bidirezionale: ON azzera le 3 scale animazione, OFF le ripristina
  - `[Tvfix — canali DVB]` = esegui ora + `[auto: si/no]` = fix
    automatico **a fine scansione canali** (watchdog, vedi sotto) e
    a ogni boot
  - `[Debloat + launcher]` = solo esecuzione manuale (idempotente e
    persistente: non serve al boot)
- il pannello **"come funziona"** sotto — la spiegazione del tweak
  selezionato col D-pad
- riga **"launcher debloat"** che cicla tra tutte le app installate che
  dichiarano `HOME` (MATCH_ALL — include i componenti disabled, tipo
  l'alias `.HomeLauncher` di movian); la scelta e' salvata in
  `files/launcher`
- coda del log live (refresh 2s)

## Configurazione — file in `/data/data/x.t/files/`

| file | effetto |
|---|---|
| `no_tel`, `no_cpu`, `no_anim`, `no_tvfix`, `no_debloat` | comportamento automatico del tweak disabilitato (i pulsanti `auto` della UI scrivono/tolgono questi file) |
| `tvowner` | prima riga = package owner dei canali (default `com.moviango.mediaplayer`) |
| `launcher` | prima riga = `pkg/.Component` per HOME (default `com.moviango.mediaplayer/.HomeLauncher`) |
| `tweaks.log` | log del servizio (troncato all'uscita dalla UI) |

## Build / install

```sh
./build.sh                       # -> timtweaks.apk (keystore key.jks auto-generato)
adb install -r timtweaks.apk
# lanciare UNA volta l'icona "timtweaks" dal launcher (esce lo stato
# stopped e BOOT_COMPLETED viene consegnato ai boot successivi)
```

L'activity mostra stato del canale root, un pulsante per tweak
(esecuzione immediata), i toggle `auto`, il pannello "come funziona"
scrollabile col D-pad, la riga launcher-picker e il log live.

## Rimozione

`adb uninstall x.t` — niente tocca partizioni; i tweak applicati
restano (iptable al reboot sparisce, tvfix/debloat persistono su disco
finche' una scansione o un evento pm non li riscrive).
