# AGENTS.md

Guidance for coding agents working in `inject-maven-plugin`.

## Project Overview

`de.m3y.maven:inject-maven-plugin` is a Maven plugin that injects Maven build properties (such as `${project.version}`, `${maven.build.timestamp}`, or SCM metadata from `buildnumber-maven-plugin`) directly into compiled Java bytecode during the `process-classes` lifecycle phase using [ByteBuddy](https://bytebuddy.net/).

- **Packaging:** `maven-plugin` (Apache 2.0)
- **Goals:** `inject` (`MavenInjectMojo`) and auto-generated `help` (via `maven-plugin-plugin:helpmojo`)

## Requirements & Compatibility

- **Maven:** 3.9+ (enforced by `maven-enforcer-plugin`). Prefer the checked-in Maven Wrapper (`./mvnw`, pinned to Maven 3.10.3 in `.mvn/wrapper/maven-wrapper.properties`).
- **Java:**
  - Compiles with `<maven.compiler.release>17</maven.compiler.release>` (enforced by `maven-enforcer-plugin`) — **JDK 17+** is the minimum supported version for both production and test code.
  - CI tests against Zulu JDK **17, 21, and 25** (`.github/workflows/ci.yml`).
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
.github/workflows/ci.yml                            GitHub Actions CI (JDK 17/21/25)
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
src/test/java/de/m3y/maven/inject/
  InjectionTest.java                                JUnit Jupiter unit tests for Injection
  MavenInjectMojoTest.java                          JUnit Jupiter unit tests for MavenInjectMojo
src/test/resources/MavenInjectMojoTest-pom.xml      Legacy test resource POM
src/site/                                           Maven site (site.xml, apt/index.apt.vm, apt/usage.apt.vm)
```

## Architecture & Key Details

### How Injection Works

1. `MavenInjectMojo` runs in `LifecyclePhase.PROCESS_CLASSES` with `requiresDependencyResolution = ResolutionScope.COMPILE` and `threadSafe = true`.
2. Each configured `Injection` has a required non-null `value` and either a single `pointCut`, a list of `pointCuts`, or both (combined via `Injection.getAllPointCuts()`).
3. Pointcuts follow `<fully.qualified.ClassName>.<fieldOrMethodName>` (split on `lastIndexOf('.')`). Inner classes use `$` notation (e.g., `de.m3y.maven.inject.it.ExampleInjection$InnerClass.VERSION`).
4. `MavenInjectMojo.createClassFileLocator()` builds a `ClassFileLocator.Compound` over `outputDirectory`, `project.getCompileClasspathElements()` (directories and JAR archives), and the platform class loader, paired with ByteBuddy's `TypePool.Default` so target classes are inspected and transformed purely at the bytecode level without being loaded into the Maven JVM.
5. Pointcuts are validated and grouped by target class name. Each target class is redefined once via `byteBuddy.redefine(typeDescription, classFileLocator)`, all member injections for that class are applied to a single `DynamicType.Builder`, and the modified `.class` file is written once to `outputDirectory` (`${project.build.directory}/classes`):
   - **Field match first:** validates that the field type is `java.lang.String`, sets the field value via `builder.field(named(...)).value(value)`, and logs a warning for non-final, non-static fields because constructor initialization overrides field default values.
   - **Method match fallback:** requires **exactly one** matching declared method with zero parameters and a return type assignable from `java.lang.String` (missing, overloaded, parameterized, or incompatible methods throw `MojoFailureException`), then intercepts with `FixedValue.value(value)`.

### Important Caveats

- **Java compiler inlining:** `javac` inlines compile-time constants (`static final String`) into referencing expressions and inlines field initializers into constructors. Accessor methods (e.g., on an `enum` singleton like `BuildInfo`) are the preferred, least-surprising injection targets.
- **Batched redefinitions per class:** Multiple pointcuts targeting different members of the same class are applied in a single ByteBuddy redefinition pass (duplicate targets for the same member log a warning and keep the last configured value). Keep `builder.make(typePool)` wired to the project `TypePool` when modifying ByteBuddy usage.
- **Thread safety:** The Mojo declares `threadSafe = true`; avoid mutable static state.
- **Javadoc quality:** Parameter Javadoc on `MavenInjectMojo` feeds `maven-plugin-plugin` (`helpmojo` and site goal docs), and the `release` profile runs `maven-javadoc-plugin` (which fails on malformed Javadoc HTML). Keep Javadoc valid and properly escaped.

## Testing Guidelines

- **Primary test suite is Maven Invoker (`src/it/`):** `maven-invoker-plugin` clones `src/it/*` into `target/it/`, filters `@injectMavenPluginVersion@`, installs the built plugin, and executes Maven in each IT project during `verify`.
- When an integration test fails, inspect `target/it/inject/build.log`.
- Add new end-to-end test cases in `src/it/inject/` (or a new directory under `src/it/` with a `pom.xml`) for behavioral changes, and add JUnit Jupiter unit tests under `src/test/java` when testing pure logic or error handling in isolation.
- Use standard Java camelCase for all method names, including test methods (no underscores).
- Note that `src/it/inject/pom.xml` pins its own compiler/Surefire/JUnit/buildnumber plugin versions independently of the root `pom.xml`.
