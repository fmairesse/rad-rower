# Contexte du projet

Dernière mise à jour : 2026-12-02.

## Objectif

Créer une application Android pour piloter un rameur d’intérieur ProForm
Sport RL via Bluetooth LE. On explore d’abord le protocole sous Linux avec
Python et Bleak (`bleak/`), avant de l’utiliser dans `android/`.

## Étape actuelle

The Android home screen consumes a Room aggregate of completed workouts rather
than the detailed workout list; partial completed workouts are included, and
interrupted workouts remain visible in history but are excluded from totals.
Negative distances and durations count as zero. The history list is observed
only while its screen is active; summary and history read errors are independent.
Local SQLite checks with
synthetic data cover the aggregate's empty and mixed-value cases. Android
instrumented tests were compiled but could not be run because device inspection
was not authorized. Run the new `WorkoutPersistenceTest` and
`HistoryListScreenTest` cases on an authorized isolated emulator when available.

On 2026-11-30, `android/tools/backup-db.sh` exported the phone database to
`android/radrower.sqlite` with user approval. SQLite integrity and foreign keys
passed: 15 workouts are present, including one 10,009 m workout with 1,996
samples; the other 14 have no samples. The backup contains personal workout
data and is intended for Git at the user's request.

`android/tools/import-intervals-csv.py` now reconstructs workout summaries from
validated Intervals.icu CSV files using the current Room schema. Paris local
dates are converted to UTC; ends are estimated from moving time. Imported
workouts are completed, non-partial and marked exported, with no fabricated
samples or segments. Generation is local by default; optional deployment backs
up the phone database and refuses nonempty or incompatible databases.
The reconstruction was opened successfully on an isolated Android 16 emulator,
then deployed to the connected phone after installing the current debug build
with user approval (the package was absent). The app displayed the reconstructed
history count and aggregate distance/time without a storage error. SQLite
integrity, source mappings and byte-for-byte deployment were verified; the
15 focused importer tests passed. The empty pre-deployment database was retained
outside the repository. No workout
was started and existing Health Connect data was not modified. Keep future
recordings backed up; the original samples and pause timing remain unavailable.

On 2026-11-30, the user chose to reset the pre-release Room schema to version 1
with the current entities. Historical migrations, their tests and old schema
exports were removed. Earlier databases (including the old version 1) and
backups are incompatible without conversion; back up before explicitly clearing
app storage or reinstalling. No destructive migration fallback is enabled and
no phone data was cleared as part of this change. App and instrumented-test
builds passed; all 23 remaining `WorkoutPersistenceTest` tests passed on an
isolated Android 16 emulator, including recording and reopening the database.

On 2026-12-01, Android source was reorganized into feature and shared Kotlin
packages (`core`, `home`, `workout`, `history/list`, `export` and `navigation`)
within the existing `:app` Gradle module. The Room class is now
`RadRowerDatabase`; the CSV importer reads its updated schema path. Unit tests
and Android-test compilation pass. See `android/README.md`.

Android history allows confirmed deletion of local workouts and their samples
and segments; recording workouts are hidden and protected from deletion.
Health Connect records remain untouched, and an export already in progress may
still write records. The history and persistence tests passed on an Android 16
emulator; device behavior remains to be verified. See `HistoryListScreenTest.kt`,
`WorkoutPersistenceTest.kt` and `android/README.md`.

Android now uses a foreground service for the BLE connection and workout
recording, with bounded reconnection and segments separated at connection gaps.
The current sample schema has no gap marker. Earlier persistence
tests passed on an Android 16 emulator. Distance export
interpolates across gaps and may misrepresent the distribution. The activity
no longer disconnects when stopped. Unit tests cover reconnection timing and
distance export; instrumented tests cover Room continuity on an
Android 16 emulator. The service lifecycle, permissions, reconnection and stop
commands have not yet been validated on a real device and rower. See D012,
`RowerTrackingTest.kt`, `WorkoutPersistenceTest.kt` and `android/README.md`.
`android/tools/backup-db.sh` now creates a validated, standalone SQLite backup
from a connected phone; it requires a debuggable build and force-stops the app,
so it must only be run when no workout is active. Device execution succeeded
on 2026-11-30.

On 2026-11-29, the Android instrumented suite passed on an isolated Android 16
emulator at two display densities: 37 tests passed and three opt-in Health
Connect tests were skipped. The grid alignment and history navigation tests
were corrected, before the later schema reset removed the historical migration tests.
See `RowerScreenTest.kt`, `HistoryListScreenTest.kt`, and
`WorkoutPersistenceTest.kt`.

Android implementation started on 2026-11-16. The Compose dashboard now scans
automatically for `I_RW` in the foreground, shows live metrics and offers
start, pause, resume and stop controls. `android/app/src/main/java/io/radrower/core/bluetooth/RowerConnection.kt`
uses the protocol in `RowerProtocol.kt`, checks the age of the rower state and
waits for confirmations. Unit tests cover protocol frames and command sequencing;
simulated Compose UI tests pass on an Android 16 emulator. On 2026-11-16 the
user reported that the Android application worked perfectly in a test; the
phone and exact test conditions were not specified.
Workouts and timestamped samples are now stored locally in Room/SQLite, with
interrupted-workout recovery and storage errors displayed in the dashboard.
On 2026-11-19, the sample JSON payload was replaced by typed columns with
unit-bearing names; schema version 1 was reset before release. Rower-reported
`averageWatts` is saved as `averagePowerW` on the workout rather than in
sample data. Rower-reported `averagePace` and the derived `caloriesPerHour`
are saved in workout columns as well; rower average pace remains distinct from
pace calculated using cumulative distance and elapsed time. The old flexible
sample JSON is no longer stored. The reset version 1 schema contains all three
summary columns and typed sample fields. Android also decodes average heart rate from
telemetry offset 18 and stores its latest positive value as
`workouts.averageHeartRateBpm`; zero does not overwrite a measured value. Room
schema version 1 includes this nullable column. The Bluetooth layer always
provides a numeric resistance level (default 1, then the last valid level) and
normalizes rower state 10 to `IDLE`. The same unit-bearing metric names and
Bluetooth normalization are now used by the web application.
The dashboard links to a separate workout history listing all saved sessions
with start date/time, rower-reported elapsed time, distance, calories and status.
Average speed and pace use the rower's cumulative distance and active elapsed
time, and are omitted for partial or incomplete measurements. An observed idle
state distinguishes an app-started workout from a session first detected in
progress.
The Android screen-on flag follows the last reported active session state
while streaming, and is cleared on pause, stop or disconnection. Stale readings
do not release it before the connection is lost or another state arrives.
Android and the web interface now assume resistance level 1 when a telemetry message reports raw
resistance byte 0; fully unavailable telemetry and unknown nonzero encodings
remain distinct. Linux experimentation tools continue to report raw values.
The persistence and UI tests pass with simulated data on an Android 16
emulator; the recording has not yet been tested on the real rower. Completed,
non-partial workouts are exported to Health Connect as an
indoor rowing session with active calories, distance records based on
accumulated active counter readings, and timestamped power measurements
and speed measurements from active samples. Exercise laps are not exported.
At launch, the app requests Bluetooth permissions and, when Health Connect is
available, all six Health Connect write permissions. Missing permissions can
requested again on reopening, and local recording remains independent. The
startup permission flow has not yet been validated on a device.
A previous production layout was inserted and removed synthetically on an
emulator; the current layout and permission UX still need device validation.
See `android/README.md` for operation and limitations.

Android now queues completed, non-partial workouts with valid times for
background Health Connect export using WorkManager. The historical version 1
to 2 migration marked existing workouts exported; it was removed in the reset.
The history shows export status; pending exports are retried and are queued
again when the app opens. Permissions still require foreground user interaction.
See `WorkoutPersistenceTest.kt`, `HealthConnectExportTest.kt`, and
`android/README.md`; real-workout and device behavior remain to be verified.
On completion, a workout with a rower-reported active duration below 60 seconds
is deleted with its samples and segments instead of being exported; a toast
reports the deletion. Unknown durations and interrupted workouts are retained.

Android workouts now persist rowing and pause segments at observed session-state
transitions, closing them on completion, disconnection or recovery. Completed
workouts export these as Health Connect exercise segments; zero-duration
segments are omitted. The pre-release Room schema version 1 was reset again
without migration, so existing app databases must be cleared or reinstalled.
Real-rower timing and downstream handling of pause segments remain unverified;
the persistence and export tests pass with simulated data on an Android 16
emulator, and the local export conversion tests pass. See
`WorkoutPersistenceTest.kt` and `HealthConnectExportTest.kt`.

The current production Health Connect export writes active-calorie records,
distance records based on cumulative counter deltas within active stretches,
and active power and speed samples. A distance record is emitted when its
accumulated distance is strictly greater than 50 m after more than two samples;
it contains the full observed distance and sample timestamps, so it may exceed
50 m. The remaining positive distance is exported at the end of each active
stretch when it spans at least two samples. Counter decreases and pause
readings are ignored. This accumulation limits the number of distance records
and uses observed sample times rather than extrapolated boundaries. Speed
samples are converted from km/h to m/s and filtered to the active workout time
range. Focused local conversion tests cover
distance accumulation, pauses, counter resets and speed sample
conversion/filtering. The current Health Connect layout still needs device and
downstream-app validation.

Workout history now has a persistent Health Connect export switch, enabled by
default. Disabling it cancels scheduled exports where possible; already written
records remain, and unfinished exports stay pending. Re-enabling queues eligible
pending workouts. Local recording and the permission flow remain independent.
See `ExportSettingsTest.kt`, `HistoryListScreenTest.kt` and
`android/README.md`; real-device behavior remains to be verified.

On 2026-11-28, the user confirmed that doubled distances in Strava and
Intervals.icu were caused by Google Fit writing back records read from Health
Connect; revoking Google Fit's write permissions resolved the issue. For the
affected workout, RadRower's local total and the Health Connect aggregate agreed,
while Strava's original FIT contained a doubled total. Health Connect
[deduplicates overlapping activity data in aggregates](https://developer.android.com/health-and-fitness/health-connect/aggregate-data#aggregate-data-affected-by-user-selected-apps-priorities),
so a correct aggregate does not rule out duplicate records from different apps.
Synthetic exports with and without heart rate did not reproduce the doubling.

The user no longer wants to tailor Health Connect exports to Strava and reports
that the earlier D2 speed-series experiment worked with Intervals.icu. On
2026-11-19, synthetic I1 was inserted on the connected phone as a 10-minute
rowing session with power and speed series and a total distance. The user's
Intervals.icu screenshot shows increasing pace and power curves, 2.09 km and
9:58 for the 2,098.5 m, 10:00 test; the small summary differences remain
unexplained. The opt-in experiment at
`android/app/src/androidTest/java/io/radrower/HealthSyncExperimentTest.kt`
inserts a synthetic rowing session with pause segments, power samples and
individual distance records; it is separate from the production export.
On 2026-11-30, two synthetic Health Connect experiments on the connected
Pixel 3a sent cadence samples aligned with power samples: first as
`CyclingPedalingCadenceRecord`, then as `StepsCadenceRecord`. Neither
Intervals.icu nor Strava displayed the cadence sent in either experiment, so
neither record type provided a usable rowing-stroke cadence trace in those
downstream apps. This is an observation about downstream display, not proof
that Health Connect did not store the records. The synthetic cadence records
remain in Health Connect; the experiment does not delete existing records.
Before re-exporting an old workout, remove its old RadRower data in Health
Connect to avoid retaining old distance records.

`bleak/02-connection.py` maintient la connexion avec le rameur (validé par
l’utilisateur le 2026-11-14) : initialisation de 25 écritures puis poll
alternant des messages complets `17`/`19`, sans confirmation ni commande de
résistance. Les trames viennent de QZ (qdomyos-zwift, branche Sport RL) et ont
été comparées octet par octet. Sans messages complets, le rameur coupe la
liaison environ 10 s après le dernier. Détails, historique des essais et
limites : [notes de protocole BLE](protocole-ble.md).

`bleak/03-telemetry.py` (réutilise `bleak/rower.py`) réassemble les
notifications en messages et décode les métriques. Validés par l’utilisateur
le 2026-11-14 après un essai réel : puissance (W), distance (m), résistance
(`unset` tant qu’elle n’a pas été réglée), cadence
(coups/min), nombre de coups, allure (s/500 m) et vitesse (trame `ff 11`).
Le log réel `bugreport/bleak-202611242249.log` confirme fortement que les
octets 15–16 de `ff 11` sont l’allure moyenne : plusieurs relevés concordent
avec `500 × temps écoulé / distance`. La console n’affiche pas cette valeur ;
les deux types de messages BLE arrivent à des instants distincts.

`web/` propose un tableau de bord Vue 3 (CDN, sans projet Node.js), installable
comme PWA avec cache du shell hors ligne après une première visite en ligne.
Le service worker met en cache Vue depuis le CDN au mieux ; Bluetooth exige
toujours un navigateur compatible et HTTPS/localhost. L'application utilise
Web Bluetooth : même init et poll, toutes les métriques décodées par
`03-telemetry.py`, commandes start/pause/reprise/arrêt, déconnexion manuelle
et signalement des valeurs non actualisées. Les tests JavaScript comparent les
écritures à `bleak/rower.py` et simulent les transitions de séance en GATT.
Un verrou d'écran est demandé pendant une séance active, avec libération en
pause ou à la déconnexion ; les transitions sont testées avec des simulations.
L’affichage a été vérifié dans un navigateur avec des notifications simulées,
y compris l’absence de Web Bluetooth, l’échec du CDN et les valeurs périmées.
Le 2026-11-24, l’utilisateur a confirmé que la valeur de l’offset 17 affichée
par le web était correcte ; les autres aspects de la connexion web au rameur
restent à vérifier.
Conditions de lancement et limites : [guide web](../web/README.md).
L’application web affiche l’octet 17 du message de 50 octets comme rythme
cardiaque en bpm, sans l’enregistrer ni l’exporter. L’utilisateur a validé
cette interprétation ; la signification de la valeur 0 reste inconnue et
l’affichage signale cette incertitude.
Elle affiche également l’octet 18 comme fréquence cardiaque moyenne, sans
l’enregistrer ni l’exporter. L’utilisateur a validé cette interprétation après
un essai le 2026-11-30 ; la signification de 0 et le calcul exact restent à
établir. L’interface conserve pour l’instant son avertissement provisoire.

`bleak/04-start-session.py` rejoue le démarrage de session d’iFit (message `17`
puis `0d` état 2) d’après l’analyse de `btsnoop_hci-start.log`. Par défaut c’est
un essai à blanc (lit l’état du rameur, octet 25 du message de 50 octets) ; il
n’envoie rien sans `--send`, et refuse de démarrer si le rameur n’est pas au
repos. **Essai réel du 2026-11-14 : validé** (bip, chrono démarré, état 1 → 2
dans le message de 50 octets, octet 25 avec notre poll ; depuis la pause, le
chrono reprend sans remise à zéro). Après correction de l’octet d’état,
`--send` sans `--force` depuis le repos démarre le chrono (confirmé le soir
même) ; `--force` n’est plus nécessaire.

`bleak/05-start-pause-stop.py` enchaîne start, pause 10 s plus tard, reprise
10 s plus tard, puis arrêt (pause, `0d` état 4, retour au repos) 10 s plus
tard, en confirmant chaque état avant de continuer. **Cycle complet validé par
l’utilisateur le 2026-11-14 sur le rameur** : chrono démarré, mis en pause à
11 s, repris, arrêté avec 3 bips de fin de session ; états 2, 3, 2, 3, 4, 1 lus
à l’octet 25 du message de 50 octets. Détails : notes de protocole.
`03-telemetry.py` et `04` partagent désormais
l’assembleur de messages de `bleak/rower.py`.

`bleak/08-set-resistance.py` reprend la table QZ Sport RL des niveaux 1 à 24,
avec dry-run par défaut, garde-fou sur l’état repos et confirmation par
télémétrie. **Niveau 12 validé sur le rameur le 2026-11-15** : la résistance
était initialement non réglée (`raw=0x00`); après l’envoi, la télémétrie a
rapporté `raw=0x13`, soit le niveau 12. Le premier essai avait échoué au scan
car le rameur était éteint; aucune écriture n’avait alors été faite. Détails :
notes de protocole.

## Acquis vérifiés

- `web/sessions.js` enregistre les séances et les échantillons horodatés dans
  IndexedDB, avec `synced: false`, pauses/reprises, fin et interruption.
  Le résumé conserve les maxima des compteurs cumulatifs, la puissance moyenne
  rapportée, la cadence moyenne échantillonnée et l’allure/vitesse calculées;
  les trames de fin remettant les compteurs à zéro ne les écrasent pas.
  Les échantillons temps réel conservent notamment le taux calorique dérivé et
  `averagePace` dans leurs métriques flexibles. L’interprétation d’`averagePace`
  est fortement appuyée par la télémétrie ; la console ne l’affiche pas. Les
  moyennes calculées sont omises pour les séances partielles.
  `web/sessions.test.js` couvre le cycle et les erreurs de stockage. IndexedDB,
  la persistance après rechargement et `synced` ont été vérifiés dans le navigateur
  avec des données et réponses Google simulées.
- `web/google-health.js` exporte les séances achevées vers Google Health v4 :
  totaux, durée active, pauses/reprises et statistiques supplémentaires en notes.
  Connexion optionnelle Google Identity Services ; jeton en mémoire, renouvelé
  par clic après expiration, sans secret ni refresh token côté navigateur.
  Les séries brutes restent locales (écriture non prise en charge par Google).
  **Consentement et envoi réel non validés** ; configurer les origines JavaScript
  OAuth et révoquer les secrets exposés dans les fichiers locaux. Sources,
  prérequis et limites : `web/README.md`, tests : `web/google-health.test.js`.
- `web/intervals-icu.js` exporte les séances terminées comme activités manuelles
  `Rowing` : horodatage local, durée écoulée/active, distance, calories,
  puissance/cadence moyennes et autres métriques en description. L’identifiant
  externe RadRower sert à retrouver une activité après un envoi ambigu ; les
  échecs distants ne suppriment pas la séance locale. Clé API saisie à la demande
  et gardée en mémoire seulement; Google et intervals.icu ont des états de
  synchronisation séparés. Les échantillons bruts restent locaux. Tests simulés :
  `web/intervals-icu.test.js`. **Clé réelle, CORS et envoi réel non validés**;
  la clé est sensible et doit être utilisée uniquement sur un navigateur/appareil
  de confiance. Voir `web/README.md` et `docs/decisions.md`.
  Les 36 tests JavaScript web passent.

- Environnement : adaptateur Bluetooth et `bluetoothctl` 5.72 disponibles ;
  Bleak fonctionne (`poetry` dans `bleak/`) ; le rameur s’annonce `I_RW`.
- Services GATT, UUID, cadrage des messages (`fe 02 …` / `00 12` / `ff …`) et
  poll d’iFit : voir les notes de protocole.
- Sans session démarrée, les polls renvoient déjà les métriques validées
  ci-dessus (offsets dans les notes de protocole).

## Hypothèses et inconnues

- Le sens des échanges d’init (`08`, `0a`, `2c`, `17`) est inconnu.
- Champs non décodés ou de sens incertain : offsets 16 et 19–20 du corps de 50 octets,
  offsets 38–39 et 42 (constants), messages
  `0c` et délai avant l’état 10. Les octets 15–16 de `ff 11` sont interprétés
  comme l’allure moyenne et fortement confirmés par le log du 2026-11-24. Les
  offsets 46–48 du message de 50 octets (coups, cadence du 750R chez QZ) restent
  à 0 avec le poll `17`/`19`.
- L’état du rameur suit les écritures `ff 0d …` d’iFit : 1 repos, 2 en cours,
  3 pause, 4 terminé (octet 21 du message de 50 octets avec le poll d’iFit,
  octet 25 avec le nôtre). Start, pause, reprise, fin et retour au repos ont été envoyés par `05-start-pause-stop.py` et validés.
- Cadence minimale de poll tolérée, utilité de chaque échange d’init et état
  du voyant iFit pendant la connexion : à vérifier.

## Blocages

Aucun.

## Prochaine étape

Distance : décodage confirmé en direct (`07-distance.py`) ; l’écart de 1,6 des relevés de
`session-4` correspond à 1,609 (km → miles) : console en miles à ce moment
(confirmé). L’allure moyenne de `ff 11` est fortement confirmée par le log du
2026-11-24 en la comparant au temps et à la distance BLE ; la console ne l’affiche
pas. Les valeurs cardiaques des offsets 17 et 18 ont été validées par
l’utilisateur ; étudier le sens de 0 et le calcul exact de la moyenne.
`03-telemetry.py` affiche les autres champs
qui restent à vérifier en direct sur le rameur (temps, calories, cals/hr
calculées, puissance moyenne, durée de pause). Restent inconnus : offsets 16 et
19–20 du corps de 50 octets, offsets 38–39 et 42 (constants), messages `0c`,
durée d’inactivité avant l’état 10 (probable fin automatique de session).
Ensuite, chercher à simplifier l’init
et les messages par essais, puis intégrer dans l’application Android et tester
la connexion, les métriques et les commandes de `web/` sur le vrai rameur.
Ne pas envoyer de commande modifiant le rameur
(résistance, start/stop) sans accord explicite.

## Documents associés

- [Guide de scan avec bluetoothctl](../bluetoothctl/README.md) : procédure
  documentée en anglais, pas encore testée avec le rameur.
- [Notes de protocole BLE](protocole-ble.md)
- [Décisions du projet](decisions.md)
- [Tableau de bord Web Bluetooth](../web/README.md)
