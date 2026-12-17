// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package org.openintegrationengine.tools.derbytoh2;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Runs the built jar the way an admin does, java -jar with nothing else on the class path, from an
 * empty folder. A class or file the jar doesn't carry fails here, not on a user's server. Gradle
 * passes the jar and the version it was built with.
 */
public class StandaloneJarTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @BeforeClass
    public static void quietDerby() {
        DerbyToH2.discardDerbyLog();
    }

    @Test
    public void convertsWithNothingButTheJar() throws Exception {
        String toolJar = toolJar();
        String version = System.getProperty("oie.version");
        assertNotNull("Run through Gradle, which sets oie.version.", version);

        Path derby = temp.newFolder("appdata").toPath().resolve("mirthdb");
        try (DerbyFixture fixture = DerbyFixture.create(derby)) {
            fixture.addChannel(1, "6f1f3c1e-6a43-4c4e-9c35-3f5b5b8f0a01", Map.of("SOURCE", "String"));
            fixture.execute("INSERT INTO D_M1 (ID, SERVER_ID, PROCESSED) VALUES (1, 's', true)");
        }
        // An empty working folder, so that a derby.log the tool lets Derby write would show up.
        Path workingFolder = temp.newFolder("working").toPath();
        String[] convert = { "--from", derby.toString(), "--to", derby.toString(), "--timezone", "UTC" };

        Run help = run(toolJar, workingFolder, "--help");
        assertEquals(help.output, 0, help.exit);
        assertThat(help.output, containsString("derby-to-h2 " + version + ": "));
        assertThat(help.output, containsString("into a new H2 database for OIE " + version + "."));

        Run first = run(toolJar, workingFolder, convert);
        assertEquals(first.output, 0, first.exit);
        assertThat(first.output, containsString("The H2 database is ready"));

        Run again = run(toolJar, workingFolder, convert);
        assertEquals(again.output, 1, again.exit);
        assertThat(again.output, containsString("Conversion failed: The H2 database"));
        assertThat(again.output, containsString("already exists"));

        Run usage = run(toolJar, workingFolder, "--from", derby.toString());
        assertEquals(usage.output, 2, usage.exit);
        assertThat(usage.output, containsString("Both --from and --to are required."));

        assertFalse("derby.log was written", Files.exists(workingFolder.resolve("derby.log")));
    }

    /**
     * Derby and H2 both register a JDBC driver in the same service file, and the license files of
     * the bundled libraries share names, so the build merges and sorts them; this checks it did.
     */
    @Test
    public void carriesBothDriversAndTheLicenses() throws Exception {
        try (JarFile jar = new JarFile(toolJar())) {
            String drivers = new String(jar.getInputStream(jar.getEntry("META-INF/services/java.sql.Driver")).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertThat(drivers, containsString("org.apache.derby.jdbc.AutoloadedDriver"));
            assertThat(drivers, containsString("org.h2.Driver"));
            for (String entry : List.of("META-INF/LICENSE", "META-INF/THIRD-PARTY-NOTICES.txt",
                    "META-INF/third-party/APACHE-LICENSE-2.0.txt", "META-INF/third-party/MPL-2.0.txt",
                    "META-INF/third-party/EPL-1.0.txt")) {
                assertNotNull(entry, jar.getEntry(entry));
            }
            assertEquals("true", jar.getManifest().getMainAttributes().getValue("Multi-Release"));
        }
    }

    private static String toolJar() {
        String toolJar = System.getProperty("oie.toolJar");
        assertNotNull("Run through Gradle, which sets oie.toolJar.", toolJar);
        return toolJar;
    }

    private record Run(int exit, String output) {}

    /**
     * Runs the tool with its input closed and its output in a file, so a tool that waits for an
     * answer, or never ends, fails the test after two minutes instead of hanging the build.
     */
    private Run run(String toolJar, Path workingFolder, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-jar", toolJar));
        command.addAll(List.of(args));
        File output = temp.newFile();
        Process process = new ProcessBuilder(command).directory(workingFolder.toFile()).redirectErrorStream(true)
                .redirectOutput(output).start();
        process.getOutputStream().close();
        if (!process.waitFor(2, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            fail("the tool did not finish in two minutes: " + Files.readString(output.toPath()));
        }
        return new Run(process.exitValue(), Files.readString(output.toPath()));
    }
}
