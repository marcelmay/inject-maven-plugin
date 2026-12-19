package de.m3y.maven.inject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Defines the injection by one or more pointcut(s) and value.
 * <p>
 * Example pointcut: <code>de.m3y.maven.inject.it.ExampleInjection.getBuildTime</code>
 */
public class Injection {
    private String value;
    private String pointCut;
    private List<String> pointCuts;

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public String getPointCut() {
        return pointCut;
    }

    public void setPointCut(String pointCut) {
        this.pointCut = pointCut;
    }

    public List<String> getPointCuts() {
        return pointCuts == null ? null : Collections.unmodifiableList(pointCuts);
    }

    public void setPointCuts(List<String> pointCuts) {
        this.pointCuts = pointCuts == null ? null : new ArrayList<>(pointCuts);
    }

    /**
     * Returns all configured pointcuts in declaration order, combining {@link #getPointCut()} and
     * {@link #getPointCuts()}.
     *
     * @return an unmodifiable list of all configured pointcuts (empty if none are set)
     */
    public List<String> getAllPointCuts() {
        List<String> all = new ArrayList<>();
        if (pointCut != null) {
            all.add(pointCut);
        }
        if (pointCuts != null) {
            all.addAll(pointCuts);
        }
        return Collections.unmodifiableList(all);
    }

    @Override
    public String toString() {
        return "Injection{" +
                "value='" + value + '\'' +
                ", pointCut='" + pointCut + '\'' +
                ", pointCuts=" + pointCuts +
                '}';
    }
}
