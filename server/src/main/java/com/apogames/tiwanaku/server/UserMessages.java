package com.apogames.tiwanaku.server;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Translates the English user-facing server messages for the current HTTP request.
 * Messages stay English everywhere else (logs, persisted state, tests); unknown messages pass through unchanged.
 */
final class UserMessages {
    private static final Map<String, String> FRENCH = Map.ofEntries(
            // ApiExceptionHandler
            Map.entry("Invalid JSON request: check required fields, types and unsupported properties.",
                    "Requête JSON invalide : vérifiez les champs obligatoires, les types et les propriétés non prises en charge."),
            Map.entry("Local storage failed. No successful save is acknowledged. Check free disk space/permissions and preserve the data directory; reconnect to reconcile any uncertain action.",
                    "Échec du stockage local. Aucune sauvegarde n'est confirmée. Vérifiez l'espace disque et les permissions, conservez le dossier de données, puis reconnectez-vous pour vérifier toute action incertaine."),
            // AttemptService
            Map.entry("The request ID was already used with a different payload",
                    "Cet identifiant de requête a déjà été utilisé avec un contenu différent"),
            Map.entry("Choose exactly one generation job, restart or puzzle code",
                    "Choisissez exactement une génération, une partie à relancer ou un code de grille"),
            Map.entry("Invalid puzzle code", "Code de grille invalide ou endommagé"),
            Map.entry("Puzzle code must have one verified solution; invalid board or verification budget exceeded",
                    "La grille doit avoir une solution unique vérifiée : grille invalide ou limite de vérification dépassée"),
            Map.entry("Invalid starting clue count", "Nombre d'indices de départ invalide"),
            Map.entry("Puzzle code does not match history metadata", "Le code de grille ne correspond pas aux informations du résultat"),
            Map.entry("The command ID was already used with a different payload",
                    "Cet identifiant de commande a déjà été utilisé avec un contenu différent"),
            Map.entry("This tab no longer owns the active editor lease",
                    "Cet onglet ne contrôle plus la partie en cours"),
            Map.entry("The editor lease expired or belongs to another tab",
                    "Le contrôle de la partie a expiré ou appartient à un autre onglet"),
            Map.entry("The attempt revision changed; reload the latest snapshot",
                    "La partie a changé ; rechargez la dernière version"),
            Map.entry("Only a playing attempt accepts timing heartbeats",
                    "Seule une partie en cours peut mettre à jour son chronomètre"),
            Map.entry("A heartbeat requires a timing sequence and elapsed proposal",
                    "La mise à jour du chronomètre exige une séquence et une durée écoulée"),
            Map.entry("Completed attempts cannot be paused", "Une partie terminée ne peut pas être mise en pause"),
            Map.entry("Only a ready or suspended attempt can be resumed",
                    "Seule une partie prête ou en pause peut être reprise"),
            Map.entry("Completed games cannot be edited", "Une partie terminée ne peut plus être modifiée"),
            Map.entry("Invalid scratch notes", "Notes invalides"),
            Map.entry("Completed games cannot be saved", "Une partie terminée ne peut pas être sauvegardée"),
            Map.entry("The attempt changed; reload before saving", "La partie a changé ; rechargez-la avant de sauvegarder"),
            Map.entry("Invalid save ID", "Identifiant de sauvegarde invalide"),
            Map.entry("Saved game not found", "Sauvegarde introuvable"),
            Map.entry("Unfinished game not found or already completed", "Partie non terminée introuvable ou déjà terminée"),
            Map.entry("Completed games cannot be permanently deleted from the unfinished leaderboard",
                    "Les parties terminées ne peuvent pas être supprimées définitivement depuis cet onglet"),
            Map.entry("Permanent unfinished game deletion requires confirmation",
                    "La suppression définitive d'une partie non terminée exige une confirmation"),
            Map.entry("Unfinished games exceed the 10000-record management limit; preserve a physical backup.",
                    "Les parties non terminées dépassent la limite de 10 000 entrées ; conservez une sauvegarde complète."),
            Map.entry("Current game not found", "Partie en cours introuvable"),
            Map.entry("No completed result exists for this attempt", "Aucun résultat terminé pour cette partie"),
            Map.entry("No committed receipt exists for this command", "Aucune trace enregistrée pour cette commande"),
            Map.entry("This tab does not own the active editor lease", "Cet onglet ne contrôle pas la partie en cours"),
            Map.entry("This attempt is not accepting board edits", "Cette partie n'accepte pas de modification de la grille"),
            Map.entry("Attempt was not found", "Partie introuvable"),
            Map.entry("Puzzle was not found", "Grille introuvable"),
            // BackupController
            Map.entry("Confirm creation of a physical backup", "Confirmez la création d'une sauvegarde complète"),
            Map.entry("Physical backups require file-mode storage",
                    "Les sauvegardes complètes nécessitent un stockage sur fichier"),
            // GameProgress
            Map.entry("Timing sequence and cumulative elapsed milliseconds are required together",
                    "La séquence du chronomètre et la durée écoulée doivent être fournies ensemble"),
            Map.entry("The timer lease changed; resume the saved game", "Le chronomètre a changé ; reprenez la partie sauvegardée"),
            Map.entry("The elapsed proposal decreased; reload the saved timer",
                    "La durée écoulée a diminué ; rechargez le chronomètre sauvegardé"),
            Map.entry("Elapsed proposal exceeds active server-observed time plus 1000 ms tolerance",
                    "La durée écoulée dépasse le temps mesuré par le serveur (tolérance de 1000 ms)"),
            Map.entry("Cycle direction must be 1 or -1", "Le sens de défilement doit être 1 ou -1"),
            Map.entry("The value exceeds this region's size", "La valeur dépasse la taille de cette région"),
            Map.entry("Clear the cell before editing manual notes", "Videz la case avant de modifier ses notes"),
            Map.entry("The note exceeds this region's size", "La note dépasse la taille de cette région"),
            Map.entry("There is no move to undo", "Aucun coup à annuler"),
            Map.entry("There is no move to redo", "Aucun coup à rétablir"),
            Map.entry("No checkpoint has been saved", "Aucun point de sauvegarde n'a été enregistré"),
            Map.entry("Conflict display must be 0 or 1", "L'affichage des conflits doit valoir 0 ou 1"),
            Map.entry("No completely empty cell is available for a hint",
                    "Aucune case entièrement vide n'est disponible pour un indice"),
            Map.entry("Not a board command", "Ce n'est pas une action de grille"),
            Map.entry("A valid cell is required", "Une case valide est requise"),
            Map.entry("Fixed clues cannot be changed", "Les indices fixes ne peuvent pas être modifiés"),
            Map.entry("Highlighted cells contain duplicate values, not necessarily every wrong answer.",
                    "Les cases surlignées contiennent des doublons, pas forcément toutes les erreurs."),
            Map.entry("All entered values are correct. Empty cells have not been checked.",
                    "Toutes les valeurs saisies sont correctes. Les cases vides n'ont pas été vérifiées."),
            Map.entry("Highlighted entries are incorrect. The correct values are not revealed.",
                    "Les valeurs surlignées sont fausses. Les bonnes valeurs ne sont pas révélées."),
            Map.entry("A solution value was revealed as a fixed blue-ringed clue. This game is assisted.",
                    "Une valeur de la solution a été révélée (indice fixe cerclé de bleu). Cette partie est assistée."),
            Map.entry("Candidates are legal under visible entries, not a global solvability guarantee.",
                    "Les candidats respectent les valeurs visibles, sans garantir que la grille reste soluble."),
            Map.entry("Highlighted entries are incorrect. Fix them before looking for an obvious cell.",
                    "Les valeurs surlignées sont fausses. Corrigez-les avant de chercher une case évidente."),
            Map.entry("No obvious cell right now: every empty cell still has several possible values. Try a random hint.",
                    "Aucune case évidente pour le moment : chaque case vide a encore plusieurs valeurs possibles. Essayez un indice au hasard."),
            // DataController
            Map.entry("History deletion requires confirmation", "La suppression de l'historique doit être confirmée"),
            Map.entry("Preview and confirm the import first", "Prévisualisez puis confirmez d'abord l'import"),
            Map.entry("Confirm reading the known desktop preferences file",
                    "Confirmez la lecture du fichier de préférences de la version bureau"),
            Map.entry("No desktop TiwanakuScoreboard preferences file found",
                    "Aucun fichier de préférences TiwanakuScoreboard trouvé"),
            Map.entry("Desktop preferences file is too large", "Le fichier de préférences est trop volumineux"),
            // GenerationJobService
            Map.entry("Generation job capacity is full", "Trop de générations en cours"),
            Map.entry("Generation queue is full; retry later", "La file de génération est pleine ; réessayez plus tard"),
            Map.entry("Generation job was not found or has expired", "Génération introuvable ou expirée"),
            Map.entry("Only a successfully generated job can be accepted",
                    "Seule une génération réussie peut être acceptée"),
            // HistoryService
            Map.entry("Settings changed in another tab. Reload settings before saving.",
                    "Les paramètres ont changé dans un autre onglet. Rechargez-les avant d'enregistrer."),
            Map.entry("Unsupported history sort", "Tri de l'historique non pris en charge"),
            Map.entry("Unsupported assistance filter", "Filtre d'assistance non pris en charge"),
            Map.entry("Unsupported difficulty filter", "Filtre de difficulté non pris en charge"),
            Map.entry("Filtered elapsed sum exceeds the safe numeric range; narrow the filters",
                    "Le temps total filtré est trop grand ; affinez les filtres"),
            Map.entry("History exceeds the 10000-record management/export limit; preserve a physical backup.",
                    "L'historique dépasse la limite de 10000 entrées ; conservez une sauvegarde complète."),
            Map.entry("Player tag must be empty or 1-3 ASCII letters",
                    "Le joueur doit être vide ou faire 1 à 3 lettres non accentuées"),
            Map.entry("History record not found", "Entrée d'historique introuvable"),
            Map.entry("Logical export exceeds size limit; use a physical backup",
                    "L'export dépasse la taille maximale ; utilisez une sauvegarde complète"),
            Map.entry("Import source exceeds 4 million characters", "La source d'import dépasse 4 millions de caractères"),
            Map.entry("Choose legacy or logical import", "Choisissez un import ancien format ou JSON Tiwanaku"),
            Map.entry("Import source changed after preview", "La source d'import a changé depuis la prévisualisation"),
            Map.entry("This source was already imported with a different settings-restore choice. Reload saved settings; history was not duplicated.",
                    "Cette source a déjà été importée avec un autre choix de restauration des paramètres. Rechargez les paramètres ; l'historique n'a pas été dupliqué."),
            Map.entry("Only a logical archive contains settings", "Seule une archive JSON Tiwanaku contient des paramètres"),
            Map.entry("Import source not found", "Source d'import introuvable"),
            Map.entry("Unsupported archive version or checksum mismatch",
                    "Version d'archive non prise en charge ou somme de contrôle incorrecte"),
            Map.entry("Invalid archive entry count", "Nombre d'entrées de l'archive invalide"),
            Map.entry("Duplicate or missing archive ID", "Identifiant d'archive manquant ou en double"),
            Map.entry("Invalid archive record ID", "Identifiant d'entrée d'archive invalide"),
            Map.entry("Invalid archive record values", "Valeurs d'entrée d'archive invalides"),
            Map.entry("Invalid legacy click counters", "Compteurs de clics de l'ancien format invalides"),
            Map.entry("Legacy scoring fields are inconsistent", "Les champs de score de l'ancien format sont incohérents"),
            Map.entry("Direct-entry results require recorded time, entries and assistance",
                    "Les résultats à saisie directe exigent le temps, les saisies et l'assistance enregistrés"),
            Map.entry("Unrecorded results cannot claim direct-entry assistance",
                    "Un résultat non enregistré ne peut pas indiquer d'assistance par saisie directe"),
            Map.entry("Direct-entry results cannot contain legacy percentages",
                    "Les résultats à saisie directe ne peuvent pas contenir de pourcentages de l'ancien format"),
            Map.entry("Invalid assistance metadata", "Informations d'assistance invalides"),
            Map.entry("Invalid puzzle settings metadata", "Paramètres de grille invalides"),
            Map.entry("Invalid settings", "Paramètres invalides"),
            // LegacyScores / StoreJson
            Map.entry("At most 10000 legacy records are supported per import",
                    "Au plus 10000 scores de l'ancien format par import"),
            Map.entry("Internal XML entities are not supported", "Les entités XML internes ne sont pas prises en charge"),
            Map.entry("Expected libGDX Java properties XML", "Fichier XML de propriétés libGDX Java attendu"),
            Map.entry("Duplicate scoreboard_results entry", "Entrée scoreboard_results en double"),
            Map.entry("No scoreboard_results entry found", "Aucune entrée scoreboard_results trouvée"),
            Map.entry("Invalid legacy properties XML", "XML de propriétés de l'ancien format invalide"),
            Map.entry("Invalid import JSON: check required fields, types and unsupported properties",
                    "JSON d'import invalide : vérifiez les champs obligatoires, les types et les propriétés non prises en charge"));

    private static final Pattern OBVIOUS_SINGLE = Pattern.compile(
            "Obvious: the green cell must be (\\d+)\\. Its region of (\\d+) cells"
                    + "(?: already contains ([\\d, ]+?))?(, and)?(?: its neighbors contain ([\\d, ]+?))?, so \\d+ is the only value left\\.");
    private static final Pattern OBVIOUS_HIDDEN = Pattern.compile(
            "Obvious: the green cell must be (\\d+)\\. Its region of (\\d+) cells still needs a \\d+, "
                    + "and every other empty cell of that region touches a \\d+\\.");

    private UserMessages() { }

    /** Returns the message in the language requested by the current HTTP request, if supported. */
    static String localize(String message) {
        if (message == null || message.isEmpty() || !frenchRequested()) return message;
        return french(message);
    }

    static String french(String message) {
        String exact = FRENCH.get(message);
        if (exact != null) return exact;
        Matcher hidden = OBVIOUS_HIDDEN.matcher(message);
        if (hidden.matches()) {
            return "Évident : la case verte doit valoir " + hidden.group(1) + ". Sa région de " + hidden.group(2)
                    + " cases a encore besoin d'un " + hidden.group(1)
                    + ", et toutes les autres cases vides de cette région touchent déjà un " + hidden.group(1) + ".";
        }
        Matcher single = OBVIOUS_SINGLE.matcher(message);
        if (single.matches()) {
            StringBuilder text = new StringBuilder("Évident : la case verte doit valoir " + single.group(1)
                    + ". Sa région de " + single.group(2) + " cases");
            if (single.group(3) != null) text.append(" contient déjà ").append(single.group(3));
            else if (single.group(5) != null) text.append(" est encore vide");
            if (single.group(5) != null) text.append(", et ses voisines contiennent ").append(single.group(5));
            return text.append(", donc ").append(single.group(1)).append(" est la seule valeur possible.").toString();
        }
        return message;
    }

    private static boolean frenchRequested() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return false;
        String header = attributes.getRequest().getHeader("Accept-Language");
        if (header == null || header.isBlank()) return false;
        String primary = header.split(",", 2)[0].split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return primary.equals("fr") || primary.startsWith("fr-");
    }
}
