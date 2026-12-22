package de.m3y.maven.inject;

import net.bytebuddy.ByteBuddy;
import net.bytebuddy.description.field.FieldDescription;
import net.bytebuddy.description.field.FieldList;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.description.method.MethodList;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.ClassFileLocator;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.implementation.FixedValue;
import net.bytebuddy.pool.TypePool;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private static final TypeDescription STRING_TYPE = TypeDescription.ForLoadedType.of(String.class);

    /**
     * Configures the version injection target.
     * <p>
     * Example:
     * <pre>
     * &lt;injection&gt;
     *   &lt;value&gt;${maven.build.timestamp}&lt;/value&gt;
     *   &lt;pointCut&gt;de.m3y.maven.inject.it.ExampleInjection.getBuildTimeStamp&lt;/pointCut&gt;
     *   &lt;pointCuts&gt;
     *     &lt;pointCut&gt;de.m3y.maven.inject.it.ExampleInjection.getBuildTimeStampAgain&lt;/pointCut&gt;
     *     &lt;pointCut&gt;de.m3y.maven.inject.it.ExampleInjection.getBuildTimeStampAgainAgain&lt;/pointCut&gt;
     *     ...
     *   &lt;/pointCuts&gt;
     * &lt;/injection&gt;
     * </pre>
     */
    @Parameter(required = true)
    private List<Injection> injections;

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

    /**
     * Skip execution of the inject goal.
     *
     * @since 1.11
     */
    @Parameter(property = "inject.skip", defaultValue = "false")
    private boolean skip;

    void setInjections(List<Injection> injections) {
        this.injections = injections;
    }

    void setProject(MavenProject project) {
        this.project = project;
    }

    void setOutputDirectory(File outputDirectory) {
        this.outputDirectory = outputDirectory;
    }

    void setSkip(boolean skip) {
        this.skip = skip;
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping injection");
            return;
        }
        if (injections == null || injections.isEmpty()) {
            getLog().warn("No injections configured");
            return;
        }

        Map<String, List<MemberInjection>> injectionsByClass = collectInjectionsByClass();
        ByteBuddy byteBuddy = new ByteBuddy();

        try (ClassFileLocator classFileLocator = createClassFileLocator()) {
            TypePool typePool = TypePool.Default.of(classFileLocator);
            for (Map.Entry<String, List<MemberInjection>> entry : injectionsByClass.entrySet()) {
                injectIntoClass(byteBuddy, classFileLocator, typePool, entry.getKey(), entry.getValue());
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to close class file locator", e);
        }
    }

    private Map<String, List<MemberInjection>> collectInjectionsByClass() throws MojoFailureException {
        Map<String, List<MemberInjection>> byClass = new LinkedHashMap<>();
        for (Injection injection : injections) {
            if (injection == null) {
                throw new MojoFailureException("Injection configuration entry is null");
            }
            String value = injection.getValue();
            if (value == null) {
                throw new MojoFailureException("Value is null for injection " + injection);
            }

            List<String> pointCuts = injection.getAllPointCuts();
            if (pointCuts.isEmpty()) {
                throw new MojoFailureException("No pointCut or pointCuts configured for injection " + injection);
            }
            for (String pointcut : pointCuts) {
                addMemberInjection(byClass, pointcut, value);
            }
        }
        return byClass;
    }

    private void addMemberInjection(Map<String, List<MemberInjection>> byClass, String pointcut, String value)
            throws MojoFailureException {
        SourceTarget sourceTarget = parseSourceTarget(pointcut);
        byClass.computeIfAbsent(sourceTarget.clazzName(), k -> new ArrayList<>())
                .add(new MemberInjection(sourceTarget, value));
    }

    private void injectIntoClass(ByteBuddy byteBuddy,
                                 ClassFileLocator classFileLocator,
                                 TypePool typePool,
                                 String clazzName,
                                 List<MemberInjection> memberInjections)
            throws MojoExecutionException, MojoFailureException {
        TypePool.Resolution resolution = typePool.describe(clazzName);
        if (!resolution.isResolved()) {
            throw new MojoFailureException("Can not load " + clazzName);
        }
        TypeDescription typeDescription = resolution.resolve();

        // Deduplicate repeated pointcuts targeting the same member, keeping the last configured value
        Map<String, MemberInjection> deduplicated = new LinkedHashMap<>();
        for (MemberInjection memberInjection : memberInjections) {
            MemberInjection previous = deduplicated.put(memberInjection.target().attribute(), memberInjection);
            if (previous != null) {
                getLog().warn("Duplicate injection target " + memberInjection.target() +
                        "; overriding previous value '" + previous.value() + "' with '" + memberInjection.value() + "'");
            }
        }

        DynamicType.Builder<?> builder = byteBuddy.redefine(typeDescription, classFileLocator);
        for (MemberInjection memberInjection : deduplicated.values()) {
            builder = applyMemberInjection(typeDescription, builder, memberInjection);
        }

        DynamicType.Unloaded<?> dynamicType;
        try {
            dynamicType = builder.make(typePool);
        } catch (RuntimeException e) {
            throw new MojoFailureException("Can not inject into class " + clazzName, e);
        }

        try (dynamicType) {
            dynamicType.saveIn(outputDirectory);
        } catch (IOException | IllegalArgumentException e) {
            throw new MojoExecutionException("Failed to write redefined class " + clazzName + " to " + outputDirectory, e);
        }
    }

    private DynamicType.Builder<?> applyMemberInjection(TypeDescription typeDescription,
                                                        DynamicType.Builder<?> builder,
                                                        MemberInjection memberInjection)
            throws MojoFailureException {
        SourceTarget target = memberInjection.target();
        String value = memberInjection.value();
        getLog().info("Injecting value '" + value + "' into " + target);

        FieldList<FieldDescription.InDefinedShape> matchingFields =
                typeDescription.getDeclaredFields().filter(named(target.attribute()));
        if (!matchingFields.isEmpty()) {
            FieldDescription.InDefinedShape field = matchingFields.getOnly();
            if (getLog().isDebugEnabled()) {
                getLog().debug("Found field " + field);
            }
            if (!field.getType().asErasure().represents(String.class)) {
                throw new MojoFailureException("Field '" + target + "' has incompatible type " +
                        field.getType().getTypeName() + "; expected java.lang.String");
            }
            if (!field.isFinal() && !field.isStatic()) {
                getLog().warn("Non-final variable " + target +
                        " initialization conflicts with default-constructor-based initialisation. " +
                        "Make variable final for expected behaviour.");
            }
            return builder.field(named(target.attribute())).value(value);
        }

        MethodList<MethodDescription.InDefinedShape> matchingMethods =
                typeDescription.getDeclaredMethods().filter(named(target.attribute()));
        if (matchingMethods.isEmpty()) {
            throw new MojoFailureException("Can not find field or method '" + target.attribute() +
                    "' in class " + target.clazzName());
        }
        if (matchingMethods.size() > 1) {
            throw new MojoFailureException("Found more than one target for method '" + target.attribute() +
                    "' in class " + target.clazzName() + ": " + matchingMethods);
        }

        MethodDescription.InDefinedShape method = matchingMethods.getOnly();
        if (getLog().isDebugEnabled()) {
            getLog().debug("Found method " + method);
        }
        if (!method.getParameters().isEmpty()) {
            throw new MojoFailureException("Method '" + target + "' must not declare parameters: " + method);
        }
        TypeDescription returnType = method.getReturnType().asErasure();
        if (!STRING_TYPE.isAssignableTo(returnType)) {
            throw new MojoFailureException("Method '" + target + "' has incompatible return type " +
                    returnType.getTypeName() + "; expected a type assignable from java.lang.String");
        }
        return builder.method(named(target.attribute())).intercept(FixedValue.value(value));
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
            getLog().debug("Extract class " + sourceTarget.clazzName() + " and attribute/method " + sourceTarget.attribute());
        }
        return sourceTarget;
    }

    record SourceTarget(String clazzName, String attribute) {
        @Override
        public String toString() {
            return clazzName + "." + attribute;
        }
    }

    private record MemberInjection(SourceTarget target, String value) {
    }

    private ClassFileLocator createClassFileLocator() throws MojoExecutionException {
        List<ClassFileLocator> locators = new ArrayList<>();
        try {
            Set<Path> addedPaths = new LinkedHashSet<>();
            if (outputDirectory != null) {
                Path outPath = outputDirectory.toPath().toAbsolutePath().normalize();
                if (Files.isDirectory(outPath)) {
                    if (getLog().isDebugEnabled()) {
                        getLog().debug("Adding output directory " + outPath + " to class file locator");
                    }
                    locators.add(new ClassFileLocator.ForFolder(outPath.toFile()));
                    addedPaths.add(outPath);
                }
            }
            if (project != null) {
                for (String element : project.getCompileClasspathElements()) {
                    Path path = Path.of(element).toAbsolutePath().normalize();
                    if (!addedPaths.add(path)) {
                        continue;
                    }
                    if (Files.isDirectory(path)) {
                        if (getLog().isDebugEnabled()) {
                            getLog().debug("Adding directory " + path + " to class file locator");
                        }
                        locators.add(new ClassFileLocator.ForFolder(path.toFile()));
                    } else if (Files.isRegularFile(path)) {
                        if (getLog().isDebugEnabled()) {
                            getLog().debug("Adding archive " + path + " to class file locator");
                        }
                        locators.add(ClassFileLocator.ForJarFile.of(path.toFile()));
                    } else if (getLog().isDebugEnabled()) {
                        getLog().debug("Skipping non-existent classpath entry " + path);
                    }
                }
            }
            locators.add(ClassFileLocator.ForClassLoader.ofPlatformLoader());
            return new ClassFileLocator.Compound(locators);
        } catch (DependencyResolutionRequiredException e) {
            closeQuietly(locators);
            throw new MojoExecutionException("Can not load project compile classpath", e);
        } catch (IOException e) {
            closeQuietly(locators);
            throw new MojoExecutionException("Failed to open classpath archive", e);
        }
    }

    private void closeQuietly(List<ClassFileLocator> locators) {
        for (ClassFileLocator locator : locators) {
            try {
                locator.close();
            } catch (IOException e) {
                getLog().debug("Ignoring error while closing class file locator", e);
            }
        }
    }
}
