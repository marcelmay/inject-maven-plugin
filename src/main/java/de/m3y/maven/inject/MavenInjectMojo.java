package de.m3y.maven.inject;

import net.bytebuddy.ByteBuddy;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.implementation.FixedValue;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static net.bytebuddy.matcher.ElementMatchers.named;

/**
 * Injects properties into compiled Java code, as constant or method return value.
 */
@Mojo(name = "inject",
        defaultPhase = LifecyclePhase.PROCESS_CLASSES,
        requiresProject = true,
        requiresDependencyResolution = ResolutionScope.COMPILE,
        threadSafe = true)
public class MavenInjectMojo extends AbstractMojo {

    /**
     * Configures the version injection target.
     * <p>
     * Example:
     * <pre>
     * &lt;injection&gt;
     *   &lt;value>${maven.build.timestamp}&lt;/value&gt;
     *   &lt;pointCut>de.m3y.maven.inject.it.ExampleInjection.getBuildTimeStamp&lt;/pointCut&gt;
     *   &lt;pointCuts&gt;
     *     &lt;pointCut>de.m3y.maven.inject.it.ExampleInjection.getBuildTimeStampAgain&lt;/pointCut&gt;
     *     &lt;pointCut>de.m3y.maven.inject.it.ExampleInjection.getBuildTimeStampAgainAgain&lt;/pointCut&gt;
     *     ...
     *   &lt;/pointCuts&gt;
     * &lt;/injection&gt;
     * </pre>
     */
    @Parameter(required = true)
    private Injection[] injections;

    /**
     * The current Maven project.
     * <p>
     * Used for building classpath of classes to patch.
     */
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    /**
     * Configures the output directory of compiled Java class files.
     * <p>
     * Usually you do not need to configure this.
     */
    @Parameter(defaultValue = "${project.build.directory}/classes")
    private File outputDirectory;

    void setInjections(Injection[] injections) {
        this.injections = injections;
    }

    void setProject(MavenProject project) {
        this.project = project;
    }

    void setOutputDirectory(File outputDirectory) {
        this.outputDirectory = outputDirectory;
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (injections == null || injections.length == 0) {
            getLog().warn("No injections configured");
            return;
        }
        try (URLClassLoader classLoader = createClassLoader()) {
            for (Injection injection : injections) {
                doInject(classLoader, injection);
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to close class loader", e);
        }
    }

    private void doInject(ClassLoader classLoader, Injection injection) throws MojoFailureException {
        if (injection == null) {
            throw new MojoFailureException("Injection configuration entry is null");
        }
        String value = injection.getValue();
        if (value == null) {
            throw new MojoFailureException("Value is null for injection " + injection);
        }

        boolean hasPointCut = false;

        // Single injection?
        if (injection.getPointCut() != null) {
            hasPointCut = true;
            handleInject(classLoader, injection.getPointCut(), value);
        }

        // Bulk injections?
        if (injection.getPointCuts() != null) {
            for (String pointcut : injection.getPointCuts()) {
                hasPointCut = true;
                handleInject(classLoader, pointcut, value);
            }
        }

        if (!hasPointCut) {
            throw new MojoFailureException("No pointCut or pointCuts configured for injection " + injection);
        }
    }

    private void handleInject(ClassLoader classLoader, String pointcut, String value) throws MojoFailureException {
        SourceTarget sourceTarget = parseSourceTarget(pointcut);
        getLog().info("Injecting value '" + value + "' into " + sourceTarget);
        try {
            final Class<?> clazz = classLoader.loadClass(sourceTarget.clazzName);
            DynamicType.Builder<?> builder = new ByteBuddy().redefine(clazz);
            Optional<Field> maybeField = findField(clazz, sourceTarget.attribute);
            if (maybeField.isPresent()) {
                final Field field = maybeField.get();
                if (getLog().isDebugEnabled()) {
                    getLog().debug("Found field " + field);
                }
                builder = builder.field(named(sourceTarget.attribute)).value(value);
                final int modifiers = field.getModifiers();
                if (!Modifier.isFinal(modifiers) && !Modifier.isStatic(modifiers)) {
                    getLog().warn("Non-final variable " + sourceTarget +
                            " initialization conflicts with default-constructor-based initialisation. " +
                            "Make variable final for expected behaviour.");
                }
            } else {
                final List<Method> declaredMethods = findMethodCandidates(clazz, sourceTarget.attribute);
                if (declaredMethods.isEmpty()) {
                    throw new MojoFailureException("Can not find field or method '" + sourceTarget.attribute +
                            "' in class " + sourceTarget.clazzName);
                } else if (declaredMethods.size() > 1) {
                    throw new MojoFailureException("Found more than one target for method '" + sourceTarget.attribute +
                            "' in class " + sourceTarget.clazzName + ": " + declaredMethods);
                }
                Method method = declaredMethods.get(0);
                if (getLog().isDebugEnabled()) {
                    getLog().debug("Found method " + method);
                }
                builder = builder.method(named(sourceTarget.attribute)).intercept(FixedValue.value(value));
            }
            try (final DynamicType.Unloaded<?> dynamicType = builder.make()) {
                dynamicType.saveIn(outputDirectory);
            }
        } catch (MojoFailureException e) {
            throw e;
        } catch (ClassNotFoundException e) {
            throw new MojoFailureException("Can not load " + sourceTarget.clazzName, e);
        } catch (Exception e) {
            throw new MojoFailureException("Can not inject value " + value + " into " + sourceTarget, e);
        }
    }

    private static List<Method> findMethodCandidates(Class<?> clazz, String methodName) {
        return Arrays.stream(clazz.getDeclaredMethods())
                .filter(m -> m.getName().equals(methodName))
                .collect(Collectors.toList());
    }

    private static Optional<Field> findField(Class<?> clazz, String fieldName) {
        return Arrays.stream(clazz.getDeclaredFields())
                .filter(f -> f.getName().equals(fieldName))
                .findFirst();
    }

    SourceTarget parseSourceTarget(String target) throws MojoFailureException {
        if (target == null) {
            throw new MojoFailureException("Pointcut must not be null. " +
                    "Expected pattern <FULL_CLASS_NAME>.<ATTRIBUTE|METHOD> like foo.Bar.MY_VERSION or foo.Bar.getSomeValue");
        }
        String trimmed = target.trim();
        int idx = trimmed.lastIndexOf('.');
        if (idx <= 0 || idx == trimmed.length() - 1) {
            throw new MojoFailureException("Can not parse '" + target +
                    "' into pattern <FULL_CLASS_NAME>.<ATTRIBUTE|METHOD>. Expected pattern like foo.Bar.MY_VERSION or foo.Bar.getSomeValue");
        }
        String clazzName = trimmed.substring(0, idx).trim();
        String attribute = trimmed.substring(idx + 1).trim();
        if (clazzName.isEmpty() || attribute.isEmpty()) {
            throw new MojoFailureException("Can not parse '" + target +
                    "' into pattern <FULL_CLASS_NAME>.<ATTRIBUTE|METHOD>. Expected pattern like foo.Bar.MY_VERSION or foo.Bar.getSomeValue");
        }
        SourceTarget sourceTarget = new SourceTarget(clazzName, attribute);
        if (getLog().isDebugEnabled()) {
            getLog().debug("Extract class " + sourceTarget.clazzName + " and attribute/method " + sourceTarget.attribute);
        }
        return sourceTarget;
    }

    static final class SourceTarget {
        final String clazzName;
        final String attribute;

        SourceTarget(String clazzName, String attribute) {
            this.clazzName = clazzName;
            this.attribute = attribute;
        }

        @Override
        public String toString() {
            return clazzName + "." + attribute;
        }
    }

    private URLClassLoader createClassLoader() throws MojoExecutionException {
        try {
            Set<Path> paths = new LinkedHashSet<>();
            if (outputDirectory != null) {
                paths.add(outputDirectory.toPath().toAbsolutePath().normalize());
            }
            if (project != null) {
                for (String element : project.getCompileClasspathElements()) {
                    paths.add(Paths.get(element).toAbsolutePath().normalize());
                }
            }
            List<URL> urls = new ArrayList<>(paths.size());
            for (Path path : paths) {
                if (getLog().isDebugEnabled()) {
                    getLog().debug("Adding " + path + " to classpath");
                }
                urls.add(path.toUri().toURL());
            }
            return new URLClassLoader(urls.toArray(new URL[0]), ByteBuddy.class.getClassLoader());
        } catch (DependencyResolutionRequiredException e) {
            throw new MojoExecutionException("Can not load project compile classpath", e);
        } catch (MalformedURLException e) {
            throw new MojoExecutionException("Invalid classpath entry URL", e);
        }
    }
}
