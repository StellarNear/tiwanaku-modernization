// Single-file Windows launcher: the jpackage app-image (game + Java runtime) is embedded
// as a zip resource, extracted once to %LOCALAPPDATA%\Tiwanaku and started in this console.
// Compiled by build-exe.cmd with the csc.exe shipped with Windows (C# 5 syntax only).
using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;

[assembly: AssemblyTitle("Tiwanaku")]
[assembly: AssemblyProduct("Tiwanaku")]

internal static class TiwanakuLauncher
{
    private const string Resource = "app.zip";
    private const string GameUrl = "http://localhost:8080";
    private const int CtrlCExit = unchecked((int)0xC000013A);

    private static int Main()
    {
        Console.OutputEncoding = Encoding.UTF8;
        Console.Title = "Tiwanaku";
        try
        {
            if (AlreadyRunning())
            {
                Console.WriteLine("Tiwanaku est déjà lancé : ouverture du navigateur.");
                Process.Start(GameUrl);
                return 0;
            }
            string game = Install();
            Console.WriteLine("Démarrage de Tiwanaku... le jeu va s'ouvrir dans votre navigateur.");
            Console.WriteLine("Fermez cette fenêtre pour quitter le jeu.");
            Console.WriteLine();
            return Run(game);
        }
        catch (Exception failure)
        {
            Console.WriteLine();
            Console.WriteLine("Impossible de lancer Tiwanaku : " + failure.Message);
            Pause();
            return 1;
        }
    }

    private static bool AlreadyRunning()
    {
        try
        {
            HttpWebRequest request = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:8080/api/v1/bootstrap");
            request.Proxy = null;
            request.Timeout = 1500;
            using (WebResponse response = request.GetResponse())
            using (StreamReader reader = new StreamReader(response.GetResponseStream()))
            {
                return reader.ReadToEnd().Contains("requestToken");
            }
        }
        catch (WebException)
        {
            return false;
        }
    }

    private static string Install()
    {
        Assembly self = Assembly.GetExecutingAssembly();
        string version;
        using (Stream zip = OpenResource(self))
        using (SHA256 sha = SHA256.Create())
        {
            version = BitConverter.ToString(sha.ComputeHash(zip)).Replace("-", "").Substring(0, 16).ToLowerInvariant();
        }
        string root = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Tiwanaku");
        string target = Path.Combine(root, "app-" + version);
        string game = Path.Combine(target, "Tiwanaku", "Tiwanaku.exe");
        if (!File.Exists(game))
        {
            Console.WriteLine("Première utilisation : installation du jeu (quelques secondes)...");
            Directory.CreateDirectory(root);
            string staging = Path.Combine(root, "tmp-" + Guid.NewGuid().ToString("N"));
            using (Stream zip = OpenResource(self))
            using (ZipArchive archive = new ZipArchive(zip, ZipArchiveMode.Read))
            {
                archive.ExtractToDirectory(staging);
            }
            try
            {
                Directory.Move(staging, target);
            }
            catch (IOException)
            {
                // Another launcher finished the same extraction first.
                TryDelete(staging);
                if (!File.Exists(game)) throw;
            }
            RemoveOldVersions(root, target);
        }
        return game;
    }

    private static Stream OpenResource(Assembly self)
    {
        Stream stream = self.GetManifestResourceStream(Resource);
        if (stream == null) throw new InvalidOperationException("contenu du jeu introuvable dans l'exécutable.");
        return stream;
    }

    private static void RemoveOldVersions(string root, string current)
    {
        foreach (string directory in Directory.GetDirectories(root))
        {
            string name = Path.GetFileName(directory);
            if (!string.Equals(directory, current, StringComparison.OrdinalIgnoreCase)
                && (name.StartsWith("app-") || name.StartsWith("tmp-")))
            {
                TryDelete(directory);
            }
        }
    }

    private static void TryDelete(string directory)
    {
        try
        {
            Directory.Delete(directory, true);
        }
        catch (IOException)
        {
        }
        catch (UnauthorizedAccessException)
        {
        }
    }

    private static int Run(string game)
    {
        // Ctrl+C reaches the game too; keep waiting so its shutdown output stays visible.
        Console.CancelKeyPress += delegate(object sender, ConsoleCancelEventArgs e) { e.Cancel = true; };
        ProcessStartInfo start = new ProcessStartInfo(game, "--tiwanaku.open-browser=true");
        start.UseShellExecute = false;
        start.WorkingDirectory = Path.GetDirectoryName(game);
        using (Process process = Process.Start(start))
        {
            process.WaitForExit();
            int code = process.ExitCode;
            if (code != 0 && code != 130 && code != CtrlCExit)
            {
                Console.WriteLine();
                Console.WriteLine("Tiwanaku s'est arrêté avec une erreur (code " + code + ").");
                Console.WriteLine("Le port 8080 est peut-être déjà utilisé par un autre programme.");
                Pause();
            }
            return code;
        }
    }

    private static void Pause()
    {
        Console.WriteLine("Appuyez sur Entrée pour fermer cette fenêtre.");
        Console.ReadLine();
    }
}
