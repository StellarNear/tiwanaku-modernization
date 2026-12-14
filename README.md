# Tiwanaku 2.0.0

Tiwanaku is a local Java 25 game with a Vue 3 interface served at
`http://localhost:8080`. The browser UI is bundled into the application JAR;
Node.js and an internet connection are not needed to run a built release.

## Requirements

- **Run:** Java 25 and a modern browser.
- **Build:** JDK 25, Node.js >=22.12, and npm. Set `JAVA_HOME` to your JDK 25
  installation before running Maven.

## Build the application

From the repository root, use one of these Windows command scripts. Close the
game first before building; Windows will not replace the launch JAR while
Tiwanaku is using it.

```cmd
build-fast.cmd
```

`build-fast.cmd` creates the release JAR without running Java or frontend unit
tests or the standalone-JAR smoke test. It still runs frontend type checking,
lint, formatting checks, and the production build.

For the full verification build, including Java and frontend tests and the
standalone-JAR smoke test, run:

```cmd
build.cmd
```

Both scripts use the release Maven profile and update `server\target\tiwanaku.jar`.
The first build may need internet access to obtain Maven/npm dependencies. Do
not use plain `mvn package` to update the game you launch: the default
incremental build writes under `server\target\p02-build` and may leave the
release JAR unchanged.

## Launch the game

From the repository root, run:

```cmd
launch-game.cmd
```

Open [http://localhost:8080](http://localhost:8080) while the Java process is
running. Stop it with Ctrl+C. For an orderly console shutdown instead:

```cmd
launch-game.cmd --console
```

Type `quit` and press Enter; closing standard input also stops console mode.
Only one Tiwanaku process may use a data directory at a time.

## Windows executable (Tiwanaku.exe)

To produce a single portable file for players who have nothing installed (no
Java, no Node.js), run from the repository root:

```cmd
build-exe.cmd
```

It runs `build-fast.cmd`, packages the JAR with its own Java runtime using
`jpackage` (from your JDK 25), then wraps everything into `dist\Tiwanaku.exe`
(about 70 MB) with the C# launcher in `packaging\windows`, compiled by the
`csc.exe` that ships with Windows' .NET Framework 4. Use
`build-exe.cmd --skip-build` to reuse an existing `server\target\tiwanaku.jar`.

Copy `dist\Tiwanaku.exe` anywhere and double-click it. A console window opens
and the game opens in the default browser; close that window to quit. The first
launch of each new build extracts the game to `%LOCALAPPDATA%\Tiwanaku` (a few
seconds); older extracted versions are removed automatically. Launching it
again while the game is running only reopens the browser. Saves remain in
`%USERPROFILE%\.tiwanaku`, shared with `launch-game.cmd`. The game uses port
8080, which must be free.

The executable is not code-signed, so Windows SmartScreen may show "Windows
protected your PC" on first launch: choose **More info**, then **Run anyway**.

## Android tablet (Tiwanaku.apk)

To produce an APK for Android 10 or later (64-bit ARM, which covers current
tablets), run from the repository root on Windows:

```cmd
build-apk.cmd
```

It runs `build-fast.cmd` (`--skip-build` reuses `server\target\tiwanaku.jar`),
then `packaging\android\BuildApk.java` with your JDK 25. No Android Studio or
Gradle is needed: the first run downloads, checks and caches the Android build
tools and an Android OpenJDK 25 (Termux packages) in
`%LOCALAPPDATA%\TiwanakuAndroidBuild` (about 250 MB). The result is
`dist\Tiwanaku.apk` (about 55 MB).

The APK runs the same game JAR with its own reduced Java runtime on
`127.0.0.1:47917` and shows it fullscreen in landscape, so every feature works
as on the desktop. On a touch screen, tap a cell to increase it and press and
hold to decrease it (the right click); the **Mode notes** button turns taps and
long presses into pencil notes instead of the mouse wheel. Exports and backups
are saved to the tablet's **Downloads** folder.

Installing: copy the APK to the tablet and open it, allowing installation from
that source when Android asks. The first launch unpacks the runtime and takes
longer (up to a minute); later launches only start the server. If the game
cannot start, the error and its log are shown on screen and copied to
Downloads as `tiwanaku-journal-*.txt`.

The APK must always be signed with the same key: Android only installs an
update over an existing install when it is (otherwise uninstall first, which
deletes the tablet's saves). That key is committed as
`packaging\android\tiwanaku-release.keystore`, encrypted with a password
(PKCS12, AES-256, PBKDF2 with 600,000 iterations) that is never stored in the
repository: `build-apk.cmd` asks for it in the terminal, or reads it from
`TIWANAKU_KEYSTORE_PASS`. Use a password of at least 8 characters and keep it in a
password manager; without it, no update can be built.

`build-apk.cmd --protect-key` sets a new password on the existing key (the same
key, so installed apps keep accepting updates) and writes it to
`packaging\android\tiwanaku-release.keystore`, ready to commit. It also
migrates the key that earlier builds created in
`%LOCALAPPDATA%\TiwanakuAndroidBuild` (password `tiwanaku-local`). When no key
exists at all, the build creates a new one there. `TIWANAKU_KEYSTORE` selects
another key file, and `TIWANAKU_ANDROID_CACHE` another cache directory.

## Language

The interface is in French by default; English can be chosen in **Paramètres**
(Settings) — the Deutsch option is only partially translated and falls back to
English. Existing installations switch to French once when
upgrading; the choice is then kept. Error messages from the Java server follow
the selected language (French or English). In French, the difficulty levels are
named **Facile**, **Normal**, **Difficile**, **Expert** and **Légendaire**
(Easy, Medium, Hard, Extreme and Godlike).

The choices made on the new-puzzle page (board, tiles, maximum region,
difficulty, player) are saved automatically and become the defaults the next
time the page opens; they are the same values as the defaults in **Paramètres**.
A new installation starts with **Moyen · 7 × 5** and **Normal** difficulty.

## Local data and logs

By default, game data and diagnostic logs are stored under
`%USERPROFILE%\.tiwanaku`. Set `TIWANAKU_DATA_DIR` to use another directory.
Keep this directory intact when updating the application; do not delete it to
troubleshoot a launch problem. Logs are written to its `logs` subdirectory.

## Generation and difficulty

Regions are connected through shared sides. The tile selector offers **Sides only**
and **Sides + corners** variants for squares and pentagons: equal numbers cannot
share an edge, and the latter also forbids touching at a corner. Numbers within a
region must still be distinct under either rule. Hexagons and triangles use shared
sides only. Existing square games retain sides + corners; existing pentagon games
retain sides only. The chosen variant is saved with each puzzle and shown in
settings, game information, history and the tile filter.

Random patch rebuilding changes region shapes without prescribing a
width or height, while preserving a valid complete filling. This is constrained
random generation, not a uniform draw from all mathematically possible maps.
Every generated puzzle is separately proved to have exactly one solution.
Existing saved puzzles are unchanged; seeds produce different layouts with the
new `organic-minimal-v2` generator.

- **Easy / Medium / Hard:** retain their existing clue-density targets. Uniqueness
  is verified, but a bounded human-style solving path is not guaranteed.
- **Extreme:** no density target. Each clue is tested for removal, preserving both
  uniqueness and a verified solving path using cell singles, region hidden singles,
  and contradiction checks with at most ten forced placements per hypothetical
  value. Hypotheses never nest.
- **Godlike:** no density target. Each clue is tested for removal while preserving
  uniqueness. Solving may require arbitrarily long or nested hypotheses.

For Extreme and Godlike, no remaining clue can be individually removed under the
mode's rules. This is an irreducible clue set, not necessarily the globally
smallest set, nor a guarantee that every puzzle demands the hardest allowed
technique. Extreme and Godlike can sometimes produce the same puzzle.

Generation automatically retries unsuccessful seeds, displaying elapsed time
against the total budget and the try number, without an estimated progress
percentage. Boards of up to
45 cells have a 45-second total search budget and a 15-second limit per try;
larger boards have a 120-second total budget and a 40-second limit per try.
Retries use new seeds without changing difficulty or other puzzle settings.
The search-node limits remain 600,000 per try, or 4,000,000 for Extreme/Godlike.
Cancellation and exhausted time/node budgets never
certify a partial result; failure is reported rather than weakening the guarantees.

## Playing and leaderboard

### Unfinished games

The **Unfinished / Non terminées** leaderboard lists games filled to **at least
20%** that have not been completed. Exactly 20% is included; this threshold
uses the cell counts, not a rounded percentage. It is calculated directly from
the saved attempts: no shutdown detection is needed. Old local
attempts are included too, even after another game replaced the automatic
current-game slot. There is still only one current game.

Only the latest snapshot of each game is listed, not a separate line for each
load. Completing any attempt of that game removes it from this list, even if
an older manual save remains. Restarting from its puzzle code creates a
separate game, starting from zero.

**Progress / Avancement** shows filled cells divided by initially empty cells,
excluding all starting clues. Notes do not fill a cell; later hints do. This is
not an answer check: incorrect values count as filled, so 100% does not prove
victory. No accuracy or error count is shown or returned by the unfinished-list
API.

Choose **Resume game / Reprendre la partie** to load the listed snapshot as a
paused playable copy, retaining its values, notes, elapsed time, player and
assistance history. It replaces the automatic current game, not manual saves.
Alternatively, use its puzzle code to start the same grid from scratch.
Unfinished progress is not included in logical history exports; preserve a
physical database backup to retain it.

The **cross** permanently deletes the selected unfinished game, all its resumed
copies, manual snapshots and command/creation receipts, after confirmation.
Deleting the current game also clears the automatic current-game slot. Its
immutable puzzle is removed only when no other attempt or manual snapshot
references it; completed games cannot be removed by this action.

At startup, older unfinished games below 20% are permanently cleaned up,
including never-played test grids. The **current automatic game is always
protected**, at any progress, as are **all manual saves** and completed games.
Protected games below 20% remain loadable from the save menu but are hidden in
the unfinished leaderboard. The cleanup uses each game's latest snapshot.
Deleted H2 storage becomes reusable; the database file need not immediately
shrink on disk.

The leaderboard and saved-game list show **Starting clues**: only the fixed
numbers present at generation, never hints requested or values entered later.
Older local games also expose this count and their puzzle code, recovered from
the immutable board already stored in the database. Imported score-only records
have neither board nor clues: these remain unknown (shown as a dash), not zero.

### Sharing a starting board

Open **Puzzle code** in the game sidebar, a saved-game entry, or a leaderboard
entry, and choose **Copy code**. On another installation, choose **Load game**
then **From a puzzle code**, paste it, and load. This starts a fresh attempt for
the selected player: time, notes, hints and moves are reset. It replaces the
automatic current game but leaves manual saves alone. The recipient does not
need the sender's database or the same generator version.

**Comment marche le code ?** Imagine une fiche qui décrit la grille de départ :
sa largeur et sa hauteur, la région de chaque case, et son chiffre initial
(0 signifie « vide »). Elle contient aussi les paramètres connus, notamment
la forme des cases et la règle de contact. On écrit cette fiche en JSON, puis
on transforme ses octets en caractères faciles à copier grâce à **Base64 URL** :
des lettres, des chiffres, `-` et `_`. Ce n'est pas du chiffrement, ni une
petite graine aléatoire : c'est la description complète de la grille, donc
le code s'allonge avec elle.

Le préfixe `TW1.` indique la version du format. À la fin, après un deuxième
point, 16 caractères issus de SHA-256 servent de somme de contrôle : ils
détectent une modification accidentelle lors du copier-coller (ce n'est pas
une signature anti-triche). Au chargement, le jeu vérifie ce contrôle, décode
la fiche et reconstruit les cases et leurs indices **sans relancer la génération**.
Il vérifie ensuite qu'une seule solution existe, avec une limite de 5 secondes
et 4 millions de nœuds de recherche. Si la vérification ne peut pas aboutir,
il refuse le code explicitement et conserve la partie courante.
La difficulté stockée est une étiquette d'origine, pas une nouvelle évaluation.
Le code n'inclut ni la solution, ni le nom du joueur, ni sa progression.

Les anciennes sauvegardes locales et les anciens résultats dont la grille est
encore en base peuvent eux aussi fournir ce code. Les nouveaux exports logiques
conservent le code et le nombre d'indices ; les anciens exports ne contenant
que des scores ne permettent pas de reconstruire une grille disparue.

Choose the player on the new-puzzle screen. **Save game** records or replaces
one manual snapshot for that game, including the player, board, notes, undo
history, checkpoint and elapsed time. The load menu lists manual snapshots and
the latest automatically saved current game, with dates and players; each entry
can be deleted. Loading creates a paused playable copy. Starting or loading a
game replaces the single current game, and completing it removes that automatic
entry without deleting its manual snapshot. The player can still be changed on
the victory screen. A logical history export does not include saved games; keep
the data directory or a physical database backup to preserve them.

The new-puzzle screen groups **Return to saved game** and **Load game** beside
its heading, separate from map creation. On desktop, map settings and difficulty
guidance appear side by side; narrow screens stack them above **Generate puzzle**.

The timer continues while the game page is open, including when switching browser
tabs or alt-tabbing. Use **Pause** to stop it deliberately. Leaving the play
page or closing/reloading still pauses the game; resume explicitly afterward.
Browser background throttling does not pause an otherwise active game.

**Pause / Resume** and **Clear notes** are available in fullscreen
as well as the normal board view. Clear notes removes the mouse-wheel scratch
notes for the current puzzle only; entered values and fixed clues are unchanged.
Scratch notes on polygon tiles are inset within the tile's inscribed circle.

**Undo / Redo** are available on the board, including fullscreen; **Ctrl+Z**
undoes the last cell edit and **Ctrl+Shift+Z** redoes it. Successive value changes
on the same cell are grouped: cycling 0 → 1 → 2 → 3 is undone directly to 0.
Editing another cell starts a new undo group; notes, checkpoints and undo/redo
also separate groups. Undo preserves accumulated clicks,
entries and elapsed time. **Verify** compares filled cells against the
saved solution on the server and highlights incorrect entries with the existing
animated red outlines, without revealing correct values or flagging empty cells.
The highlights clear or return to normal duplicate detection on the next board
action. The upper-right game information also shows the current local clock
(hours and minutes), independently of the active-game timer. Fullscreen uses
compact controls and game information, with zoom and overview controls hidden.
Outside fullscreen, the map viewport has a stable height and reserves scrollbar
space to avoid repeated resizing when scrollbars appear.

**Obvious hint**, next to **Verify** (also in fullscreen), first checks entered values against the
solution: if any are wrong, it highlights them exactly like Verify and
stops. Otherwise it frames in green one cell whose value follows directly from
the visible board (only one value left for the cell, or only one place left for
a value in its region) and explains the deduction in the help message. The frame
and message clear on the next board action; the cell is not filled.

**Random hint** fills one random completely empty cell (no entered value or
notes) with its solution value.
The new clue is locked and ringed in vivid blue; starting clues keep their red
rings. Hints survive undo, redo, checkpoints, saving and reloading.

Undo (including Ctrl+Z), redo, restoring a checkpoint, verifying entries,
Obvious hint or Random hint permanently marks the game as **assisted**. Notes
(including mouse-wheel notes) never do. The first assisted action shows a
"Busted!" popup (when that action also solves the puzzle, the same notice
appears inside the victory popup); the board does not display the status otherwise. This status
also applies to earlier manual saves and other loaded copies of the same game;
loading an older save cannot remove it. A fresh restart is a separate replay
attempt. Difficulty names are unchanged. **Hall of Fame** lists pure completed
games and remains selected by default; **Hall of Shame** lists assisted completed
games. **All board** combines both, including their total time and other statistics.
All three modes respect the selected filters. Assisted does not mean unsolved.
Existing games and old imports are considered pure by default. Logical
exports/imports preserve the status.

The leaderboard supports difficulty filtering, including **Unknown / legacy**
for results without saved difficulty metadata. Old **TITAN (legacy)** results
remain separate from modern **Titan · 20 × 12** results; their original data is
not changed or merged.

The **15 × 10** preset is named **Uber** throughout the interface, including
previously saved games and history. These records store dimensions rather than
the display name, so no data migration is needed.

## Legacy application and hosted page

The original libGDX desktop/Android/TeaVM source and Gradle wrapper are archived
under [`legacy/`](legacy/); the old project guide is
[`legacy/README.md`](legacy/README.md). Those targets are retained, not part of
the current Java/Vue build. The existing static legacy browser page under
[`docs/`](docs/) is intentionally left at its existing path; this repository
change does not alter or redeploy that hosted page.
