import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Builds dist/Tiwanaku.apk from server/target/tiwanaku.jar. Run from the repository root with
 * {@code java packaging/android/BuildApk.java} (build-apk.cmd does this).
 *
 * <p>The APK embeds an Android (aarch64) Java runtime made with jlink from the Termux OpenJDK
 * packages, starts the unchanged game JAR on 127.0.0.1 and shows it in a WebView. Downloads
 * (Android build tools, platform, Termux packages) are checksum-verified and cached in
 * %LOCALAPPDATA%\TiwanakuAndroidBuild, together with the signing key that updates require.
 */
public final class BuildApk {
    private static final int MIN_SDK = 29;
    private static final int TARGET_SDK = 35;
    private static final String GOOGLE = "https://dl.google.com/android/repository/";
    private static final String BUILD_TOOLS_ZIP = "build-tools_r35_windows.zip";
    private static final String BUILD_TOOLS_SHA1 = "af059bb67cf7786f45ee0db85e2d24985df1b4b6";
    private static final String PLATFORM_ZIP = "platform-35_r02.zip";
    private static final String PLATFORM_SHA1 = "0bb560a90a7a2cbd0dd8348224d518b638fe7949";
    private static final String TERMUX = "https://packages.termux.dev/apt/termux-main/";
    private static final String TERMUX_INDEX = TERMUX + "dists/stable/main/binary-aarch64/Packages";
    private static final String TERMUX_PREFIX = "data/data/com.termux/files/usr";
    private static final String JDK_IN_DEB = TERMUX_PREFIX + "/lib/jvm/java-25-openjdk";
    /** Validated with the full end-to-end suite on a runtime linked with exactly these modules. */
    private static final String MODULES = String.join(",",
            "java.base", "java.desktop", "java.instrument", "java.logging", "java.management",
            "java.naming", "java.net.http", "java.prefs", "java.scripting", "java.security.jgss",
            "java.sql", "java.transaction.xa", "java.xml", "jdk.crypto.ec", "jdk.management",
            "jdk.unsupported", "jdk.zipfs", "jdk.charsets", "jdk.localedata", "jdk.net");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private static final Path JDK_BIN = Path.of(System.getProperty("java.home"), "bin");

    private BuildApk() {
    }

    public static void main(String[] args) throws Exception {
        Path repo = Path.of("").toAbsolutePath();
        Path jar = repo.resolve("server/target/tiwanaku.jar");
        Path app = repo.resolve("packaging/android");
        if (!Files.isRegularFile(jar)) fail("Game JAR not found: " + jar + " (run build-fast.cmd first).");
        for (String tool : List.of("jlink", "javac", "keytool")) {
            if (!Files.exists(tool(tool))) fail(tool + " not found in " + JDK_BIN + " (a full JDK 25 is required).");
        }
        Path cache = cacheDirectory();
        Path work = repo.resolve("server/target/android-apk");
        deleteRecursively(work);
        Files.createDirectories(work);
        System.out.println("Cache: " + cache);

        System.out.println("[1/7] Android build tools (Android SDK license: https://developer.android.com/studio/terms)");
        Path buildTools = unpack(download(GOOGLE + BUILD_TOOLS_ZIP, cache.resolve(BUILD_TOOLS_ZIP), "SHA-1", BUILD_TOOLS_SHA1),
                cache.resolve("build-tools-35"));
        Path platform = unpack(download(GOOGLE + PLATFORM_ZIP, cache.resolve(PLATFORM_ZIP), "SHA-1", PLATFORM_SHA1),
                cache.resolve("platform-35"));
        Path aapt2 = find(buildTools, "aapt2.exe");
        Path zipalign = find(buildTools, "zipalign.exe");
        Path d8 = find(buildTools, "d8.jar");
        Path apksigner = find(buildTools, "apksigner.jar");
        Path androidJar = find(platform, "android.jar");

        System.out.println("[2/7] Android Java runtime packages (Termux, aarch64)");
        Map<String, Path> debs = termuxPackages(cache.resolve("termux"),
                List.of("openjdk-25", "openjdk-25-x", "libandroid-spawn", "libc++", "zlib"));

        System.out.println("[3/7] Linking the reduced runtime");
        Path runtime = work.resolve("runtime");
        Path jdk = debs.get("openjdk-25").resolve(JDK_IN_DEB);
        Path jdkX = debs.get("openjdk-25-x").resolve(JDK_IN_DEB);
        run(work, tool("jlink").toString(),
                "--module-path", jdk.resolve("jmods") + java.io.File.pathSeparator + jdkX.resolve("jmods"),
                "--add-modules", MODULES, "--include-locales", "en,fr",
                "--strip-debug", "--no-header-files", "--no-man-pages", "--output", runtime.toString());
        deleteRecursively(runtime.resolve("bin"));
        deleteRecursively(runtime.resolve("legal"));
        replaceWithStripped(runtime.resolve("lib"), jdk.resolve("lib"), jdkX.resolve("lib"));
        Path lib = runtime.resolve("lib");
        Files.copy(debs.get("libandroid-spawn").resolve(TERMUX_PREFIX + "/lib/libandroid-spawn.so"),
                lib.resolve("libandroid-spawn.so"));
        Files.copy(debs.get("libc++").resolve(TERMUX_PREFIX + "/lib/libc++_shared.so"), lib.resolve("libc++_shared.so"));
        Files.copy(realZlib(debs.get("zlib").resolve(TERMUX_PREFIX + "/lib")), lib.resolve("libz.so.1"));
        Files.copy(jar, runtime.resolve("tiwanaku.jar"));
        Path runtimeZip = work.resolve("runtime.zip");
        zipDirectory(runtime, runtimeZip);
        System.out.printf("    runtime.zip: %d MB%n", Files.size(runtimeZip) >> 20);

        System.out.println("[4/7] Resources and manifest");
        Path res = work.resolve("res");
        copyTree(app.resolve("res"), res);
        for (String density : List.of("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")) {
            Path icon = repo.resolve("legacy/android/res/mipmap-" + density + "/ic_launcher.png");
            Files.createDirectories(res.resolve("mipmap-" + density));
            Files.copy(icon, res.resolve("mipmap-" + density + "/ic_launcher.png"));
        }
        Path compiled = work.resolve("compiled.zip");
        run(work, aapt2.toString(), "compile", "--dir", res.toString(), "-o", compiled.toString());
        LocalDateTime now = LocalDateTime.now();
        // Minutes since 2020: always increasing, so every new APK installs over the previous one.
        int versionCode = (int) ((System.currentTimeMillis() / 60_000L) - 26_297_280L);
        String versionName = now.format(DateTimeFormatter.ofPattern("yyyy.MM.dd.HHmm"));
        Path base = work.resolve("base.apk");
        run(work, aapt2.toString(), "link", "-o", base.toString(), "-I", androidJar.toString(),
                "--manifest", app.resolve("AndroidManifest.xml").toString(),
                "--min-sdk-version", String.valueOf(MIN_SDK), "--target-sdk-version", String.valueOf(TARGET_SDK),
                "--version-code", String.valueOf(versionCode), "--version-name", versionName,
                compiled.toString());

        System.out.println("[5/7] Compiling the Android launcher");
        Path classes = work.resolve("classes");
        Files.createDirectories(classes);
        List<String> javac = new ArrayList<>(List.of(tool("javac").toString(), "--release", "17", "-nowarn",
                "-encoding", "UTF-8", "-cp", androidJar.toString(), "-d", classes.toString()));
        try (Stream<Path> sources = Files.walk(app.resolve("src"))) {
            sources.filter(p -> p.toString().endsWith(".java")).forEach(p -> javac.add(p.toString()));
        }
        run(work, javac);
        Path dex = work.resolve("dex");
        Files.createDirectories(dex);
        List<String> d8Command = new ArrayList<>(List.of(tool("java").toString(), "-cp", d8.toString(),
                "com.android.tools.r8.D8", "--release", "--min-api", String.valueOf(MIN_SDK),
                "--lib", androidJar.toString(), "--output", dex.toString()));
        try (Stream<Path> files = Files.walk(classes)) {
            files.filter(p -> p.toString().endsWith(".class")).forEach(p -> d8Command.add(p.toString()));
        }
        run(work, d8Command);

        System.out.println("[6/7] Assembling the APK");
        Path unsigned = work.resolve("unsigned.apk");
        Map<String, Path> extra = new HashMap<>();
        extra.put("classes.dex", dex.resolve("classes.dex"));
        // Android only lets apps execute files from their native library directory, hence the lib*.so name.
        extra.put("lib/arm64-v8a/libtiwanaku_java.so", jdk.resolve("bin/java"));
        extra.put("assets/runtime.zip", runtimeZip);
        assemble(base, extra, unsigned);
        Path aligned = work.resolve("aligned.apk");
        run(work, zipalign.toString(), "-f", "-p", "4", unsigned.toString(), aligned.toString());

        System.out.println("[7/7] Signing");
        Path keystore = Path.of(env("TIWANAKU_KEYSTORE", cache.resolve("tiwanaku-release.keystore").toString()));
        String password = env("TIWANAKU_KEYSTORE_PASS", "tiwanaku-local");
        if (!Files.exists(keystore)) {
            System.out.println("    New signing key: " + keystore + " (keep it: updates must be signed with the same key)");
            run(work, tool("keytool").toString(), "-genkeypair", "-keystore", keystore.toString(),
                    "-storepass", password, "-keypass", password, "-alias", "tiwanaku", "-keyalg", "RSA",
                    "-keysize", "3072", "-validity", "36500", "-dname", "CN=Tiwanaku");
        }
        Path output = repo.resolve("dist/Tiwanaku.apk");
        Files.createDirectories(output.getParent());
        run(work, tool("java").toString(), "-jar", apksigner.toString(), "sign", "--ks", keystore.toString(),
                "--ks-pass", "pass:" + password, "--ks-key-alias", "tiwanaku", "--out", output.toString(),
                aligned.toString());
        run(work, tool("java").toString(), "-jar", apksigner.toString(), "verify", output.toString());
        Files.deleteIfExists(repo.resolve("dist/Tiwanaku.apk.idsig"));
        System.out.printf("Done: %s (%d MB, version %s)%n", output, Files.size(output) >> 20, versionName);
    }

    // ---------------------------------------------------------------- Downloads

    private static Path cacheDirectory() throws IOException {
        String configured = System.getenv("TIWANAKU_ANDROID_CACHE");
        String local = System.getenv("LOCALAPPDATA");
        Path cache = configured != null ? Path.of(configured)
                : local != null ? Path.of(local, "TiwanakuAndroidBuild")
                : Path.of(System.getProperty("user.home"), ".tiwanaku-android-build");
        return Files.createDirectories(cache);
    }

    private static Path download(String url, Path target, String algorithm, String expected) throws Exception {
        if (Files.isRegularFile(target) && digest(target, algorithm).equalsIgnoreCase(expected)) return target;
        System.out.println("    Downloading " + url);
        Path partial = target.resolveSibling(target.getFileName() + ".part");
        Files.createDirectories(target.getParent());
        HttpResponse<Path> response = HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofFile(partial));
        if (response.statusCode() != 200) fail("HTTP " + response.statusCode() + " for " + url);
        String actual = digest(partial, algorithm);
        if (!actual.equalsIgnoreCase(expected)) {
            Files.deleteIfExists(partial);
            fail(algorithm + " mismatch for " + url + ": expected " + expected + ", got " + actual);
        }
        return Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String digest(Path file, String algorithm) throws Exception {
        MessageDigest digest = MessageDigest.getInstance(algorithm);
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int read; (read = in.read(buffer)) > 0; ) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static Path unpack(Path zip, Path directory) throws IOException {
        Path done = directory.resolve(".unpacked-" + zip.getFileName());
        if (Files.exists(done)) return directory;
        deleteRecursively(directory);
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : java.util.Collections.list(file.entries())) {
                Path target = directory.resolve(entry.getName()).normalize();
                if (!target.startsWith(directory)) fail("Bad zip entry " + entry.getName());
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (InputStream in = file.getInputStream(entry)) {
                    Files.copy(in, target);
                }
            }
        }
        Files.createFile(done);
        return directory;
    }

    /** Resolves the current file names from the Termux index (old versions leave the pool) and extracts them. */
    private static Map<String, Path> termuxPackages(Path cache, List<String> names) throws Exception {
        Files.createDirectories(cache);
        HttpResponse<String> index = HTTP.send(HttpRequest.newBuilder(URI.create(TERMUX_INDEX)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (index.statusCode() != 200) fail("HTTP " + index.statusCode() + " for " + TERMUX_INDEX);
        Map<String, String[]> available = new HashMap<>();
        for (String stanza : index.body().split("\\n\\s*\\n")) {
            String name = null;
            String filename = null;
            String sha256 = null;
            for (String line : stanza.split("\\n")) {
                if (line.startsWith("Package: ")) name = line.substring(9).trim();
                else if (line.startsWith("Filename: ")) filename = line.substring(10).trim();
                else if (line.startsWith("SHA256: ")) sha256 = line.substring(8).trim();
            }
            if (name != null && filename != null && sha256 != null) available.put(name, new String[] {filename, sha256});
        }
        Map<String, Path> extracted = new HashMap<>();
        for (String name : names) {
            String[] entry = available.get(name);
            if (entry == null) fail("Termux package " + name + " not found in " + TERMUX_INDEX);
            String file = entry[0].substring(entry[0].lastIndexOf('/') + 1);
            Path deb = download(TERMUX + entry[0], cache.resolve(file), "SHA-256", entry[1]);
            Path directory = cache.resolve(file.replaceAll("\\.deb$", ""));
            Path done = directory.resolve(".extracted");
            if (!Files.exists(done)) {
                deleteRecursively(directory);
                Files.createDirectories(directory.resolve("data"));
                run(directory, "tar", "-xf", deb.toString());
                Path data;
                try (Stream<Path> files = Files.list(directory)) {
                    data = files.filter(p -> p.getFileName().toString().startsWith("data.tar")).findFirst()
                            .orElseThrow(() -> new IOException("No data.tar in " + deb));
                }
                // Windows cannot create the packages' symbolic links; none of them is needed.
                runIgnoringExit(directory.resolve("data"), "tar", "-xf", data.toString());
                Files.createFile(done);
            }
            extracted.put(name, directory.resolve("data"));
        }
        return extracted;
    }

    // ---------------------------------------------------------------- Runtime

    /** jlink copies the unstripped libraries from the jmods; the packages ship stripped ones. */
    private static void replaceWithStripped(Path lib, Path... packaged) throws IOException {
        List<Path> libraries;
        try (Stream<Path> files = Files.walk(lib)) {
            libraries = files.filter(p -> p.toString().endsWith(".so")).toList();
        }
        for (Path library : libraries) {
            Path relative = lib.relativize(library);
            for (Path source : packaged) {
                Path candidate = source.resolve(relative.toString());
                if (Files.isRegularFile(candidate) && Files.size(candidate) < Files.size(library)) {
                    Files.copy(candidate, library, StandardCopyOption.REPLACE_EXISTING);
                    break;
                }
            }
        }
    }

    private static Path realZlib(Path lib) throws IOException {
        try (Stream<Path> files = Files.list(lib)) {
            return files.filter(p -> p.getFileName().toString().matches("libz\\.so\\.1\\.[0-9.]+"))
                    .filter(Files::isRegularFile).findFirst()
                    .orElseThrow(() -> new IOException("libz.so.1.x not found in " + lib));
        }
    }

    private static void zipDirectory(Path directory, Path zip) throws IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(directory)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        }
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.setLevel(9);
            for (Path file : files) {
                String name = directory.relativize(file).toString().replace('\\', '/');
                if (name.endsWith(".jar")) {
                    out.putNextEntry(stored(name, Files.readAllBytes(file)));
                    Files.copy(file, out);
                } else {
                    out.putNextEntry(new ZipEntry(name));
                    Files.copy(file, out);
                }
                out.closeEntry();
            }
        }
    }

    // ---------------------------------------------------------------- APK

    /** Copies aapt2's APK (keeping each entry's compression, e.g. stored resources.arsc) and adds files. */
    private static void assemble(Path base, Map<String, Path> extra, Path apk) throws IOException {
        try (ZipFile in = new ZipFile(base.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(apk))) {
            for (ZipEntry entry : java.util.Collections.list(in.entries())) {
                byte[] bytes;
                try (InputStream data = in.getInputStream(entry)) {
                    bytes = data.readAllBytes();
                }
                out.putNextEntry(entry.getMethod() == ZipEntry.STORED ? stored(entry.getName(), bytes)
                        : new ZipEntry(entry.getName()));
                out.write(bytes);
                out.closeEntry();
            }
            for (Map.Entry<String, Path> file : extra.entrySet()) {
                byte[] bytes = Files.readAllBytes(file.getValue());
                // Already compressed, and stored lets the app stream it straight from the APK.
                out.putNextEntry(file.getKey().endsWith(".zip") ? stored(file.getKey(), bytes)
                        : new ZipEntry(file.getKey()));
                out.write(bytes);
                out.closeEntry();
            }
        }
    }

    private static ZipEntry stored(String name, byte[] bytes) {
        ZipEntry entry = new ZipEntry(name);
        CRC32 crc = new CRC32();
        crc.update(bytes);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(bytes.length);
        entry.setCompressedSize(bytes.length);
        entry.setCrc(crc.getValue());
        return entry;
    }

    // ---------------------------------------------------------------- Helpers

    private static Path tool(String name) {
        Path windows = JDK_BIN.resolve(name + ".exe");
        return Files.exists(windows) ? windows : JDK_BIN.resolve(name);
    }

    private static Path find(Path directory, String name) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(p -> p.getFileName().toString().equals(name)).findFirst()
                    .orElseThrow(() -> new IOException(name + " not found in " + directory));
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void run(Path directory, String... command) throws IOException, InterruptedException {
        run(directory, List.of(command));
    }

    private static void run(Path directory, List<String> command) throws IOException, InterruptedException {
        int exit = start(directory, command);
        if (exit != 0) fail("Command failed (" + exit + "): " + String.join(" ", command));
    }

    private static void runIgnoringExit(Path directory, String... command) throws IOException, InterruptedException {
        start(directory, List.of(command));
    }

    private static int start(Path directory, List<String> command) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        Process process = builder.start();
        try (InputStream in = process.getInputStream()) {
            String output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            output.lines()
                    .filter(line -> !line.contains("JAVA_TOOL_OPTIONS") && !line.contains("Can't create")
                            && !line.contains("Error exit delayed")
                            && !line.contains("Aternity") && !line.startsWith("WARNING: "))
                    .forEach(line -> System.out.println("    " + line));
        }
        return process.waitFor();
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                Path destination = target.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(destination);
                else Files.copy(file, destination);
            }
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (Stream<Path> files = Files.walk(path)) {
            files.sorted(Comparator.reverseOrder()).forEach(file -> {
                try {
                    file.toFile().setWritable(true);
                    Files.delete(file);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
        }
    }

    private static void fail(String message) {
        System.err.println("ERROR: " + message);
        System.exit(1);
    }
}
