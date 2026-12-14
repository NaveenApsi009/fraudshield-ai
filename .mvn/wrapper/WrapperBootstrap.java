import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Properties;

// Use Java source-file mode so a JDK alone can obtain and start the official Apache Maven Wrapper.
public class WrapperBootstrap {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        Path wrapper = root.resolve(".mvn/wrapper");
        Path jar = wrapper.resolve("maven-wrapper.jar");
        var settings = new Properties();
        try (InputStream input = Files.newInputStream(wrapper.resolve("maven-wrapper.properties"))) {
            settings.load(input);
        }

        if (!Files.exists(jar)) {
            Path download = Files.createTempFile(wrapper, "wrapper-", ".tmp");
            try {
                var connection = URI.create(settings.getProperty("wrapperUrl")).toURL().openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                try (InputStream input = connection.getInputStream()) {
                    Files.copy(input, download, StandardCopyOption.REPLACE_EXISTING);
                }
                verify(download, settings.getProperty("wrapperSha256Sum"));
                Files.move(download, jar, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(download);
            }
        }
        verify(jar, settings.getProperty("wrapperSha256Sum"));

        System.setProperty("maven.multiModuleProjectDirectory", root.toString());
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()})) {
            Class<?> wrapperMain = loader.loadClass("org.apache.maven.wrapper.MavenWrapperMain");
            wrapperMain.getMethod("main", String[].class)
                    .invoke(null, (Object) Arrays.copyOfRange(args, 1, args.length));
        }
    }

    private static void verify(Path file, String expected) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        if (!HexFormat.of().formatHex(digest).equalsIgnoreCase(expected)) {
            throw new IllegalStateException("Incorrect Maven Wrapper checksum for " + file);
        }
    }
}
