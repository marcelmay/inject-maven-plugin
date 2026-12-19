package de.m3y.maven.inject;

import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MavenInjectMojoTest {

    @Test
    void parseSourceTarget_validAndTrimmed() throws MojoFailureException {
        MavenInjectMojo mojo = new MavenInjectMojo();

        MavenInjectMojo.SourceTarget target = mojo.parseSourceTarget("  foo.bar.Baz$Inner.getVersion  ");
        assertEquals("foo.bar.Baz$Inner", target.clazzName);
        assertEquals("getVersion", target.attribute);
        assertEquals("foo.bar.Baz$Inner.getVersion", target.toString());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "NoDot", ".leadingDot", "trailingDot.", " .member", "foo.Bar. "})
    void parseSourceTarget_invalidThrowsMojoFailureException(String invalidPointcut) {
        MavenInjectMojo mojo = new MavenInjectMojo();

        assertThrows(MojoFailureException.class, () -> mojo.parseSourceTarget(invalidPointcut));
    }

    @Test
    void execute_emptyOrNullInjectionsIsNoOp(@TempDir Path tempDir) throws Exception {
        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());

        mojo.setInjections(null);
        mojo.execute();

        mojo.setInjections(new Injection[0]);
        mojo.execute();
    }

    @Test
    void execute_nullInjectionEntryThrowsMojoFailureException(@TempDir Path tempDir) {
        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{null});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("null"));
    }

    @Test
    void execute_nullValueThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setPointCut("com.example.Target.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Value is null"));
    }

    @Test
    void execute_missingPointCutsThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("No pointCut or pointCuts configured"));
    }

    @Test
    void execute_emptyPointCutsArrayThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCuts(new String[0]);

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("No pointCut or pointCuts configured"));
    }

    @Test
    void execute_nullPointCutInArrayThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCuts(new String[]{null});

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("must not be null"));
    }

    @Test
    void execute_missingClassThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.DoesNotExist.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Can not load com.example.DoesNotExist"));
        assertInstanceOf(ClassNotFoundException.class, ex.getCause());
    }

    @Test
    void execute_missingMethodReportsNotFoundWithoutDoubleWrapping(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.testfixture.SampleTarget.doesNotExist");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Can not find field or method 'doesNotExist'"),
                "Unexpected message: " + ex.getMessage());
        assertNull(ex.getCause(), "MojoFailureException should not be double-wrapped");
    }

    @Test
    void execute_overloadedMethodReportsMultipleTargetsWithoutDoubleWrapping(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.testfixture.SampleTarget.overloaded");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Found more than one target for method 'overloaded'"),
                "Unexpected message: " + ex.getMessage());
        assertNull(ex.getCause(), "MojoFailureException should not be double-wrapped");
    }

    @Test
    void execute_injectsFieldAndMethodIntoCompiledClass(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("2.3.4");
        injection.setPointCuts(new String[]{
                "com.example.testfixture.SampleTarget.VERSION",
                "com.example.testfixture.SampleTarget.getVersion"
        });

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(new Injection[]{injection});
        mojo.execute();

        try (URLClassLoader verifyLoader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, null)) {
            Class<?> reloaded = verifyLoader.loadClass("com.example.testfixture.SampleTarget");
            assertEquals("2.3.4", reloaded.getField("VERSION").get(null));

            Object instance = reloaded.getDeclaredConstructor().newInstance();
            Method getVersion = reloaded.getMethod("getVersion");
            assertEquals("2.3.4", getVersion.invoke(instance));
        }
    }

    private static void compileSampleClass(Path outputDir) throws IOException {
        Path sourceFile = outputDir.resolve("com/example/testfixture/SampleTarget.java");
        Files.createDirectories(sourceFile.getParent());
        String source = "package com.example.testfixture;\n"
                + "public class SampleTarget {\n"
                + "    public static final String VERSION = \"original\";\n"
                + "    public String getVersion() { return \"original\"; }\n"
                + "    public String overloaded() { return \"a\"; }\n"
                + "    public String overloaded(String arg) { return arg; }\n"
                + "}\n";
        Files.write(sourceFile, source.getBytes(StandardCharsets.UTF_8));

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int result = compiler.run(null, null, null, "-d", outputDir.toString(), sourceFile.toString());
        assertEquals(0, result, "SampleTarget fixture failed to compile");
    }
}
