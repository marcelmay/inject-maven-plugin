package de.m3y.maven.inject.it;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class InjectionTest {
    @Test
    public void testInject() {
        String expectedVersion = System.getProperty("expected.version");
        String expectedBranch = System.getProperty("expected.branch");
        String expectedBuildTime = System.getProperty("expected.build.time");
        String expectedScmVersion = System.getProperty("expected.scm.version");

        // Constants
        assertEquals(expectedVersion, ExampleInjection.VERSION);
        assertEquals("To be replaced", ExampleInjection.VERSION2);
        // Methods
        ExampleInjection exampleInjection = new ExampleInjection();
        assertEquals(expectedVersion, exampleInjection.getVersionAsString());
        assertEquals(expectedVersion, ExampleInjection.getVersionAsStringStatic());
        // Inner class
        assertEquals(expectedVersion, ExampleInjection.InnerClass.VERSION);
        assertEquals(expectedVersion, new ExampleInjection.InnerClass().getVersionAsString());
        assertEquals(expectedVersion, ExampleInjection.InnerClass.getVersionAsStringStatic());
        // Build time
        assertEquals("NOT REPLACED", // Last initialization in constructor wins, which is the original one
                exampleInjection.buildTimeDefault);

        assertEquals("To be replaced", // Last initialization in constructor wins, which is the original one
                exampleInjection.buildTimePublic);
        assertEquals(expectedBuildTime, // Works because declared as final
                exampleInjection.buildTimePublicFinal);
        assertEquals("To be replaced", //  Last initialization in constructor wins, which is the original one
                exampleInjection.getBuildTimePublicFinal());
        assertEquals(expectedBuildTime, exampleInjection.getBuildTime());
        assertEquals("NOT REPLACED", exampleInjection.getBuildTimePrivateForTest());
        assertEquals("NOT REPLACED", exampleInjection.getBUILD_TIMEForTest());
        // Build branch
        assertEquals(expectedBranch, exampleInjection.getScmBranch());
        // SCM Version
        assertEquals(expectedScmVersion, exampleInjection.getScmVersion());

        assertEquals(expectedVersion, BuildInfo.INSTANCE.getProjectVersion());
    }
}
