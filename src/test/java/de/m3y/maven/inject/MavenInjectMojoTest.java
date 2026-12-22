package de.m3y.maven.inject;

import org.apache.maven.model.Build;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.project.MavenProject;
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
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MavenInjectMojoTest {

    @Test
    void testParseSourceTargetValidAndTrimmed() throws MojoFailureException {
        MavenInjectMojo mojo = new MavenInjectMojo();

        MavenInjectMojo.SourceTarget target = mojo.parseSourceTarget("  foo.bar.Baz$Inner.getVersion  ");
        assertEquals("foo.bar.Baz$Inner", target.clazzName());
        assertEquals("getVersion", target.attribute());
        assertEquals("foo.bar.Baz$Inner.getVersion", target.toString());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "NoDot", ".leadingDot", "trailingDot.", " .member", "foo.Bar. "})
    void testParseSourceTargetInvalidThrowsMojoFailureException(String invalidPointcut) {
        MavenInjectMojo mojo = new MavenInjectMojo();

        assertThrows(MojoFailureException.class, () -> mojo.parseSourceTarget(invalidPointcut));
    }

    @Test
    void testExecuteEmptyOrNullInjectionsIsNoOp(@TempDir Path tempDir) throws Exception {
        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());

        mojo.setInjections(null);
        mojo.execute();

        mojo.setInjections(List.of());
        mojo.execute();
    }

    @Test
    void testExecuteSkipDoesNotModifyTargetClass(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("2.3.4");
        injection.setPointCuts(List.of(
                "com.example.testfixture.SampleTarget.VERSION",
                "com.example.testfixture.SampleTarget.getVersion"
        ));

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));
        mojo.setSkip(true);
        mojo.execute();

        try (URLClassLoader verifyLoader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, null)) {
            Class<?> reloaded = verifyLoader.loadClass("com.example.testfixture.SampleTarget");
            assertEquals("original", reloaded.getField("VERSION").get(null));
            Object instance = reloaded.getDeclaredConstructor().newInstance();
            assertEquals("original", reloaded.getMethod("getVersion").invoke(instance));
        }
    }

    @Test
    void testExecuteSkipBypassesValidation(@TempDir Path tempDir) throws Exception {
        Injection invalidInjection = new Injection();
        invalidInjection.setPointCut("com.example.DoesNotExist.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(invalidInjection));
        mojo.setSkip(true);

        mojo.execute();
    }

    @Test
    void testExecuteNullInjectionEntryThrowsMojoFailureException(@TempDir Path tempDir) {
        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(Collections.singletonList(null));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("null"));
    }

    @Test
    void testExecuteNullValueThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setPointCut("com.example.Target.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Value is null"));
    }

    @Test
    void testExecuteMissingPointCutsThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("No pointCut or pointCuts configured"));
    }

    @Test
    void testExecuteEmptyPointCutsListThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCuts(List.of());

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("No pointCut or pointCuts configured"));
    }

    @Test
    void testExecuteNullPointCutInListThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCuts(Collections.singletonList(null));

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("must not be null"));
    }

    @Test
    void testExecuteMissingClassThrowsMojoFailureException(@TempDir Path tempDir) {
        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.DoesNotExist.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Can not load com.example.DoesNotExist"));
        assertNull(ex.getCause());
    }

    @Test
    void testExecuteMissingMethodReportsNotFoundWithoutDoubleWrapping(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.testfixture.SampleTarget.doesNotExist");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Can not find field or method 'doesNotExist'"),
                "Unexpected message: " + ex.getMessage());
        assertNull(ex.getCause(), "MojoFailureException should not be double-wrapped");
    }

    @Test
    void testExecuteOverloadedMethodReportsMultipleTargetsWithoutDoubleWrapping(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.testfixture.SampleTarget.overloaded");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("Found more than one target for method 'overloaded'"),
                "Unexpected message: " + ex.getMessage());
        assertNull(ex.getCause(), "MojoFailureException should not be double-wrapped");
    }

    @Test
    void testExecuteIncompatibleFieldTypeThrowsMojoFailureException(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("42");
        injection.setPointCut("com.example.testfixture.SampleTarget.INT_FIELD");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("incompatible type int"),
                "Unexpected message: " + ex.getMessage());
    }

    @Test
    void testExecuteMethodWithParametersThrowsMojoFailureException(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.testfixture.SampleTarget.withParameter");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("must not declare parameters"),
                "Unexpected message: " + ex.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"voidMethod", "intMethod"})
    void testExecuteIncompatibleReturnTypeThrowsMojoFailureException(String methodName, @TempDir Path tempDir)
            throws Exception {
        compileSampleClass(tempDir);

        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.testfixture.SampleTarget." + methodName);

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("incompatible return type"),
                "Unexpected message: " + ex.getMessage());
    }

    @Test
    void testExecuteBatchesMultipleInjectionsAndAssignableReturnTypes(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection versionInjection = new Injection();
        versionInjection.setValue("2.3.4");
        versionInjection.setPointCuts(List.of(
                "com.example.testfixture.SampleTarget.VERSION",
                "com.example.testfixture.SampleTarget.getVersion",
                "com.example.testfixture.SampleTarget.getAsCharSequence"
        ));

        Injection objectInjection = new Injection();
        objectInjection.setValue("obj-value");
        objectInjection.setPointCut("com.example.testfixture.SampleTarget.getAsObject");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(versionInjection, objectInjection));
        mojo.execute();

        try (URLClassLoader verifyLoader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, null)) {
            Class<?> reloaded = verifyLoader.loadClass("com.example.testfixture.SampleTarget");
            assertEquals("2.3.4", reloaded.getField("VERSION").get(null));

            Object instance = reloaded.getDeclaredConstructor().newInstance();
            assertEquals("2.3.4", reloaded.getMethod("getVersion").invoke(instance));
            assertEquals("2.3.4", reloaded.getMethod("getAsCharSequence").invoke(instance));
            assertEquals("obj-value", reloaded.getMethod("getAsObject").invoke(instance));
        }
    }

    @Test
    void testExecuteDuplicateTargetUsesLastValue(@TempDir Path tempDir) throws Exception {
        compileSampleClass(tempDir);

        Injection first = new Injection();
        first.setValue("first");
        first.setPointCut("com.example.testfixture.SampleTarget.getVersion");

        Injection second = new Injection();
        second.setValue("second");
        second.setPointCut("com.example.testfixture.SampleTarget.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(first, second));
        mojo.execute();

        try (URLClassLoader verifyLoader = new URLClassLoader(new URL[]{tempDir.toUri().toURL()}, null)) {
            Class<?> reloaded = verifyLoader.loadClass("com.example.testfixture.SampleTarget");
            Object instance = reloaded.getDeclaredConstructor().newInstance();
            Method getVersion = reloaded.getMethod("getVersion");
            assertEquals("second", getVersion.invoke(instance));
        }
    }

    @Test
    void testExecuteCustomOutputDirectoryPreservesAllBatchedInjections(@TempDir Path tempDir) throws Exception {
        Path compileClassesDir = Files.createDirectory(tempDir.resolve("compiled"));
        Path customOutputDir = Files.createDirectory(tempDir.resolve("custom-out"));
        compileSampleClass(compileClassesDir);

        MavenProject project = new MavenProject();
        Build build = new Build();
        build.setOutputDirectory(compileClassesDir.toString());
        project.setBuild(build);

        Injection versionInjection = new Injection();
        versionInjection.setValue("9.9.9");
        versionInjection.setPointCut("com.example.testfixture.SampleTarget.VERSION");

        Injection methodInjection = new Injection();
        methodInjection.setValue("custom-method");
        methodInjection.setPointCut("com.example.testfixture.SampleTarget.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setProject(project);
        mojo.setOutputDirectory(customOutputDir.toFile());
        mojo.setInjections(List.of(versionInjection, methodInjection));
        mojo.execute();

        // Both injections must be present in the single class file written to customOutputDir
        try (URLClassLoader verifyLoader = new URLClassLoader(new URL[]{customOutputDir.toUri().toURL()}, null)) {
            Class<?> reloaded = verifyLoader.loadClass("com.example.testfixture.SampleTarget");
            assertEquals("9.9.9", reloaded.getField("VERSION").get(null));
            Object instance = reloaded.getDeclaredConstructor().newInstance();
            assertEquals("custom-method", reloaded.getMethod("getVersion").invoke(instance));
        }
    }

    @Test
    void testExecuteIoFailureThrowsMojoExecutionException(@TempDir Path tempDir) throws Exception {
        Path compileClassesDir = Files.createDirectory(tempDir.resolve("compiled"));
        compileSampleClass(compileClassesDir);
        // Use a regular file as outputDirectory so saveIn() fails with IOException
        Path fileNotDir = Files.writeString(tempDir.resolve("not-a-directory"), "x");

        MavenProject project = new MavenProject();
        Build build = new Build();
        build.setOutputDirectory(compileClassesDir.toString());
        project.setBuild(build);

        Injection injection = new Injection();
        injection.setValue("1.0.0");
        injection.setPointCut("com.example.testfixture.SampleTarget.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setProject(project);
        mojo.setOutputDirectory(fileNotDir.toFile());
        mojo.setInjections(List.of(injection));

        assertThrows(MojoExecutionException.class, mojo::execute);
    }

    @Test
    void testExecuteDoesNotLoadTargetClassIntoJvm(@TempDir Path tempDir) throws Exception {
        Path sourceFile = tempDir.resolve("com/example/testfixture/FailingStaticInit.java");
        Files.createDirectories(sourceFile.getParent());
        String source = """
                package com.example.testfixture;
                public class FailingStaticInit {
                    static {
                        if (true) {
                            throw new AssertionError("Class must not be initialized during injection");
                        }
                    }
                    public static String getVersion() { return "original"; }
                }
                """;
        Files.writeString(sourceFile, source, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, compiler.run(null, null, null, "-d", tempDir.toString(), sourceFile.toString()));

        Injection injection = new Injection();
        injection.setValue("3.0.0");
        injection.setPointCut("com.example.testfixture.FailingStaticInit.getVersion");

        MavenInjectMojo mojo = new MavenInjectMojo();
        mojo.setOutputDirectory(tempDir.toFile());
        mojo.setInjections(List.of(injection));
        // Succeeds via ByteBuddy TypePool without loading or initializing the class in the JVM
        mojo.execute();
    }

    private static void compileSampleClass(Path outputDir) throws IOException {
        Path sourceFile = outputDir.resolve("com/example/testfixture/SampleTarget.java");
        Files.createDirectories(sourceFile.getParent());
        String source = """
                package com.example.testfixture;
                public class SampleTarget {
                    public static final String VERSION = "original";
                    public static final int INT_FIELD = 1;
                    public String getVersion() { return "original"; }
                    public CharSequence getAsCharSequence() { return "original"; }
                    public Object getAsObject() { return "original"; }
                    public String withParameter(String arg) { return arg; }
                    public void voidMethod() {}
                    public int intMethod() { return 0; }
                    public String overloaded() { return "a"; }
                    public String overloaded(String arg) { return arg; }
                }
                """;
        Files.writeString(sourceFile, source, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int result = compiler.run(null, null, null, "-d", outputDir.toString(), sourceFile.toString());
        assertEquals(0, result, "SampleTarget fixture failed to compile");
    }
}
