package de.m3y.maven.inject.it;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class SkipInjectionTest {
    @Test
    public void testInjectionSkipped() {
        assertEquals("original", SkipTarget.VERSION);
        assertEquals("original", new SkipTarget().getVersion());
    }
}
