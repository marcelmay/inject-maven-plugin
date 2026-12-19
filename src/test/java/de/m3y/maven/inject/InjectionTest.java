package de.m3y.maven.inject;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InjectionTest {

    @Test
    void testGetAllPointCutsEmptyWhenUnset() {
        Injection injection = new Injection();
        assertTrue(injection.getAllPointCuts().isEmpty());
        assertNull(injection.getPointCuts());
    }

    @Test
    void testGetAllPointCutsCombinesSingleAndBulkInOrder() {
        Injection injection = new Injection();
        injection.setPointCut("com.example.A.first");
        injection.setPointCuts(List.of("com.example.A.second", "com.example.A.third"));

        List<String> all = injection.getAllPointCuts();
        assertEquals(List.of("com.example.A.first", "com.example.A.second", "com.example.A.third"), all);
        assertThrows(UnsupportedOperationException.class, () -> all.add("com.example.A.fourth"));
    }

    @Test
    void testPointCutsDefensivelyCopiedAndUnmodifiable() {
        List<String> mutable = new ArrayList<>();
        mutable.add("com.example.A.one");

        Injection injection = new Injection();
        injection.setPointCuts(mutable);

        mutable.add("com.example.A.two");
        assertEquals(List.of("com.example.A.one"), injection.getPointCuts());
        assertThrows(UnsupportedOperationException.class, () -> injection.getPointCuts().add("com.example.A.three"));
    }

    @Test
    void testToStringIncludesFields() {
        Injection injection = new Injection();
        injection.setValue("1.2.3");
        injection.setPointCut("com.example.A.getVersion");
        injection.setPointCuts(List.of("com.example.A.VERSION"));

        assertEquals(
                "Injection{value='1.2.3', pointCut='com.example.A.getVersion', pointCuts=[com.example.A.VERSION]}",
                injection.toString()
        );
    }
}
