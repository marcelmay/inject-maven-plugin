# AGENTS.md

Guidance for coding agents working in `inject-maven-plugin`.

## Project Overview

`de.m3y.maven:inject-maven-plugin` is a Maven plugin that injects Maven build properties (such as `${project.version}`, `${maven.build.timestamp}`, or SCM metadata from `buildnumber-maven-plugin`) directly into compiled Java bytecode during the `process-classes` lifecycle phase using [ByteBuddy](https://bytebuddy.net/).

- **Packaging:** `maven-plugin` (Apache 2.0)
- **Goals:** `inject` (`MavenInjectMojo`) and auto-generated `help` (via `maven-plugin-plugin:helpmojo`)

## Requirements & Compatibility

- **Maven:** 3.9+ (enforced by `maven-enforcer-plugin`). Prefer the checked-in Maven Wrapper (`./mvnw`, pinned to Maven 3.10.3 in `.mvn/wrapper/maven-wrapper.properties`).
- **Java:**
  - `src/main/java` compiles with `<maven.compiler.release>8</maven.compiler.release>` — **strictly use Java 8 language features and standard library APIs** in production code.
  - `src/test/java` compiles with `<maven.compiler.testRelease>11</maven.compiler.testRelease>` and depends on JUnit Jupiter 6.
  - CI tests against Zulu JDK **11, 17, 21, and 25** (`.github/workflows/ci.yml`). Run builds with JDK 11+.
  - `maven-compiler-plugin` enables `-Xlint`; avoid introducing compiler warnings.

## Build & Test Commands

```bash
# Full build and integration test verification (matches CI)
./mvnw --batch-mode -V --fail-at-end --errors verify

# Clean build and install to local repository (default goal is install)
./mvnw clean install

# Inspect bytecode after integration tests
javap -p -constants -c -s -cp ./target/it/inject/target/classes de.m3y.maven.inject.it.ExampleInjection

# Build Maven site documentation locally
./mvnw clean site -Psite
```

Do **not** run release, deploy, or `scm-publish` commands (`-Prelease`, `release:*`, `deploy`, `scm-publish:publish-scm`) unless explicitly requested.

## Repository Structure

```text
pom.xml                                             Root plugin POM, profiles (site, release)
.github/workflows/ci.yml                            GitHub Actions CI (JDK 11/17/21/25)
src/main/java/de/m3y/maven/inject/
  MavenInjectMojo.java                              `inject` Mojo implementation
  Injection.java                                    Maven configuration POJO (value, pointCut, pointCuts)
src/it/inject/                                      Maven Invoker integration test project
  pom.xml                                           IT POM (filtered via @injectMavenPluginVersion@)
  src/main/java/de/m3y/maven/inject/it/
    ExampleInjection.java                           Fields, constants, methods, and inner class targets
    BuildInfo.java                                  Enum singleton target example
  src/test/java/de/m3y/maven/inject/it/
    InjectionTest.java                              JUnit 5 assertions verifying injected bytecode
src/test/resources/MavenInjectMojoTest-pom.xml      Legacy test resource POM (no src/test/java tests currently)
src/site/                                           Maven site (site.xml, apt/index.apt.vm, apt/usage.apt.vm)
```

## Architecture & Key Details

### How Injection Works

1. `MavenInjectMojo` runs in `LifecyclePhase.PROCESS_CLASSES` with `requiresDependencyResolution = ResolutionScope.COMPILE` and `threadSafe = true`.
2. Each configured `Injection` has a required non-null `value` and either a single `pointCut`, an array of `pointCuts`, or both.
3. Pointcuts follow `<fully.qualified.ClassName>.<fieldOrMethodName>` (split on `lastIndexOf('.')`). Inner classes use `$` notation (e.g., `de.m3y.maven.inject.it.ExampleInjection$InnerClass.VERSION`).
4. `MavenInjectMojo.createClassLoader()` builds a `URLClassLoader` over `project.getCompileClasspathElements()` with `ByteBuddy.class.getClassLoader()` as parent.
5. For each pointcut, `handleInject` loads the target `Class<?>`, creates `new ByteBuddy().redefine(clazz)`, and writes the resulting class file back to `outputDirectory` (`${project.build.directory}/classes`):
   - **Field match first** (`clazz.getDeclaredField`): sets the field value via `builder.field(named(...)).value(value)`. Logs a warning for non-final, non-static fields because constructor initialization overrides field default values.
   - **Method match fallback** (`clazz.getDeclaredMethods` filtered by name): requires **exactly one** matching method (overloads or missing methods throw `MojoFailureException`), then intercepts with `FixedValue.value(value)`.

### Important Caveats

- **Java compiler inlining:** `javac` inlines compile-time constants (`static final String`) into referencing expressions and inlines field initializers into constructors. Accessor methods (e.g., on an `enum` singleton like `BuildInfo`) are the preferred, least-surprising injection targets.
- **Repeated redefinitions of the same class:** Multiple pointcuts can target different members of the same class in one execution. ByteBuddy reads the `.class` bytes via the `ClassLoader` and overwrites the file in `outputDirectory` on each step — verify multi-pointcut behavior on the same class when modifying classloading or ByteBuddy usage.
- **Thread safety:** The Mojo declares `threadSafe = true`; avoid mutable static state.
- **Javadoc quality:** Parameter Javadoc on `MavenInjectMojo` feeds `maven-plugin-plugin` (`helpmojo` and site goal docs), and the `release` profile runs `maven-javadoc-plugin` (which fails on malformed Javadoc HTML). Keep Javadoc valid and properly escaped.

## Testing Guidelines

- **Primary test suite is Maven Invoker (`src/it/`):** `maven-invoker-plugin` clones `src/it/*` into `target/it/`, filters `@injectMavenPluginVersion@`, installs the built plugin, and executes Maven in each IT project during `verify`.
- When an integration test fails, inspect `target/it/inject/build.log`.
- Add new end-to-end test cases in `src/it/inject/` (or a new directory under `src/it/` with a `pom.xml`) for behavioral changes, and add JUnit Jupiter unit tests under `src/test/java` when testing pure logic or error handling in isolation.
- Note that `src/it/inject/pom.xml` pins its own compiler/Surefire/JUnit/buildnumber plugin versions independently of the root `pom.xml`.
