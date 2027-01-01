#!/usr/bin/env kotlin

@file:DependsOn("io.github.typesafegithub:github-workflows-kt:4.0.0")


@file:Repository("https://repo.maven.apache.org/maven2/")
@file:Repository("https://bindings.krzeminski.it")

@file:DependsOn("actions:checkout:v7")
@file:DependsOn("actions:cache:v6")
@file:DependsOn("actions:cache__restore:v6")
@file:DependsOn("actions:setup-java:v6")


import io.github.typesafegithub.workflows.actions.actions.Cache
import io.github.typesafegithub.workflows.actions.actions.CacheRestore
import io.github.typesafegithub.workflows.actions.actions.Checkout
import io.github.typesafegithub.workflows.actions.actions.SetupJava
import io.github.typesafegithub.workflows.domain.Concurrency
import io.github.typesafegithub.workflows.domain.RunnerType
import io.github.typesafegithub.workflows.domain.actions.CustomAction
import io.github.typesafegithub.workflows.domain.triggers.PullRequest
import io.github.typesafegithub.workflows.domain.triggers.Push
import io.github.typesafegithub.workflows.dsl.JobBuilder
import io.github.typesafegithub.workflows.dsl.expressions.Contexts
import io.github.typesafegithub.workflows.dsl.expressions.expr
import io.github.typesafegithub.workflows.dsl.workflow
import io.github.typesafegithub.workflows.yaml.ConsistencyCheckJobConfig

// Compile and install all (or the selected) modules without running any tests.
// Note: since failsafe 3.7.0, -DskipTests no longer skips integration tests, so -DskipITs is required.
// The turbo builder (see .mvn/extensions.xml) together with -T1C builds independent modules in parallel.
val COMPILE_ONLY = "./mvnw -B install -DskipTests -DskipITs -T1C -b turbo"

val CHECKOUT_TIMEOUT_MINUTES = 1

val MAVEN_CACHE_PATH = listOf("~/.m2/repository")
val MAVEN_CACHE_KEY = "${'$'}{{ runner.os }}-maven-${'$'}{{ hashFiles('**/pom.xml') }}"
val MAVEN_CACHE_RESTORE_KEYS = listOf("${'$'}{{ runner.os }}-maven-")

// The Maven distribution downloaded by ./mvnw lives in ~/.m2/wrapper. It gets its own cache (instead of adding
// the path above), so that the repository cache stays valid; without it every job downloads Maven from
// Maven Central, which answered with HTTP 429 when ~10 jobs started at once.
val MAVEN_WRAPPER_CACHE_PATH = listOf("~/.m2/wrapper")
val MAVEN_WRAPPER_CACHE_KEY = "${'$'}{{ runner.os }}-maven-wrapper-${'$'}{{ hashFiles('.mvn/wrapper/maven-wrapper.properties') }}"

// 15 is the default postgres version (see pom.xml); all integration tests run against it.
// Only factcast-store talks to Postgres directly, so only that module is additionally checked against
// further versions for compatibility.
val DEFAULT_POSTGRES_VERSION = "15"
val COMPATIBILITY_POSTGRES_VERSIONS = listOf("16","17","18")

// Integration tests are split into shards that run in parallel. Each shard first builds just what it needs
// (no tests), then runs "verify -DskipUnitTests" on its modules only, resolving everything else from ~/.m2.
// Any module not explicitly listed falls into the "other" shard, so new modules are covered automatically.
val STORE_SHARD = mapOf(
    "shard" to "store",
    "buildScope" to "-pl factcast-store -am",
    "testScope" to "factcast-store",
)
// Each factcast-itests module runs in its own shard.
val ITEST_GROUPS = mapOf(
    "itests-factus" to listOf("factus"),
    "itests-server" to listOf("server"),
).mapValues { (_, names) -> names.joinToString(",") { "factcast-itests/factcast-itests-$it" } }
val IT_SHARDS = ITEST_GROUPS.map { (shard, modules) ->
    mapOf(
        "shard" to shard,
        "buildScope" to "-pl $modules -am",
        "testScope" to modules,
    )
} + STORE_SHARD + mapOf(
    "shard" to "other",
    "buildScope" to "",
    "testScope" to (listOf("factcast-store") + ITEST_GROUPS.values.flatMap { it.split(",") })
        .joinToString(",") { "!$it" },
)
val IT_MATRIX = IT_SHARDS.map { it + ("postgresVersion" to DEFAULT_POSTGRES_VERSION) }
val COMPATIBILITY_MATRIX = COMPATIBILITY_POSTGRES_VERSIONS.map { STORE_SHARD + ("postgresVersion" to it) }

// shards are independent, so let all of them finish to get the complete picture
fun shardStrategy(matrix: List<Map<String, String>>) = mapOf(
    "strategy" to mapOf(
        "fail-fast" to false,
        "matrix" to mapOf("include" to matrix),
    ),
)

val IT_JOB_NAME = "Integration Tests (${expr("matrix.shard")}, Postgres ${expr("matrix.postgresVersion")})"

// Checkout usually takes ~10 s, but has been seen to stall (once for 9 minutes). Each attempt is
// limited to CHECKOUT_TIMEOUT_MINUTES; if the first one fails, a second attempt runs.
fun JobBuilder<*>.checkoutWithRetry(fetchDepth: Checkout.FetchDepth? = null) {
    val firstAttempt = uses(
        name = "Checkout",
        action = Checkout(fetchDepth = fetchDepth),
        timeoutMinutes = CHECKOUT_TIMEOUT_MINUTES,
        continueOnError = true,
    )
    uses(
        name = "Checkout (retry)",
        action = Checkout(fetchDepth = fetchDepth),
        timeoutMinutes = CHECKOUT_TIMEOUT_MINUTES,
        condition = expr("steps.${firstAttempt.id}.outcome == 'failure'"),
    )
}

fun JobBuilder<*>.integrationTestSteps() {
    checkoutWithRetry()
    // restore only: shards build a subset of modules and must not save an incomplete repository
    uses(
        name = "Cache - Maven Repository",
        action = CacheRestore(
            path = MAVEN_CACHE_PATH,
            key = MAVEN_CACHE_KEY,
            restoreKeys = MAVEN_CACHE_RESTORE_KEYS,
        ),
    )
    uses(
        name = "Cache - Maven Wrapper",
        action = CacheRestore(
            path = MAVEN_WRAPPER_CACHE_PATH,
            key = MAVEN_WRAPPER_CACHE_KEY,
        ),
    )
    setupJdk()

    run(
        name = "Build with Maven, no testing",
        command = "$COMPILE_ONLY ${expr("matrix.buildScope")}",
    )

    run(
        name = "Test - Integration",
        command = "./mvnw -B -Dpostgres.version=${expr("matrix.postgresVersion")} verify -DskipUnitTests -pl '${expr("matrix.testScope")}'",
    )
}

fun JobBuilder<*>.setupJdk(version: String = "21") = uses(
    name = "JDK $version",
    action = SetupJava(
        distribution = SetupJava.Distribution.Corretto,
        javaVersion = version,
    ),
)

workflow(
    name = "Maven",
    on = listOf(
        PullRequest(),
        Push(
            branches = listOf("main"),
        ),
    ),
    sourceFile = __FILE__,
    consistencyCheckJobConfig = ConsistencyCheckJobConfig.Disabled,
    // cancel superseded runs of the same PR; pushes to main get a unique group and are never cancelled
    concurrency = Concurrency(
        group = "${'$'}{{ github.workflow }}-${'$'}{{ github.event_name == 'pull_request' && github.head_ref || github.run_id }}",
        cancelInProgress = true,
    ),
) {

    val SONAR_2026 by Contexts.secrets
    val SONAR_TOKEN by Contexts.env

    job(
        id = "unit-tests",
        name = "Base Unit Tests & Sonar",
        runsOn = RunnerType.UbuntuLatest,
    ) {
        // full history for Sonar blame information
        checkoutWithRetry(Checkout.FetchDepth.Infinite)
        // this job builds all modules, so it is the one that saves the Maven repository cache
        uses(
            name = "Cache - Maven Repository",
            action = Cache(
                path = MAVEN_CACHE_PATH,
                key = MAVEN_CACHE_KEY,
                restoreKeys = MAVEN_CACHE_RESTORE_KEYS,
            ),
        )
        uses(
            name = "Cache - Maven Wrapper",
            action = Cache(
                path = MAVEN_WRAPPER_CACHE_PATH,
                key = MAVEN_WRAPPER_CACHE_KEY,
            ),
        )
        uses(
            name = "Cache - Sonar cache",
            action = Cache(
                path = listOf(
                    "~/.sonar/cache",
                ),
                key = "${'$'}{{ runner.os }}-sonar-${'$'}{{ hashFiles('**/pom.xml') }}",
                restoreKeys = listOf(
                    "${'$'}{{ runner.os }}-sonar-",
                ),
            ),
        )
        // Keep Maven and compilation on JDK 21. Only the second Factus test JVM needs JDK 25.
        val jdk25 = setupJdk("25")
        setupJdk()

        run(
            name = "Build & Test - Unit",
            // One Maven run builds all modules and runs their unit tests. "install" (not just "test") so that the
            // saved Maven repository cache contains all plugins the other jobs need.
            // Modules are built two at a time; within a module, surefire already runs test classes in parallel.
            // The turbo builder lets downstream modules compile while upstream tests are still running.
            command = "./mvnw -B install -DskipITs -T2 -b turbo",
        )

        // The archetype tests generate standalone projects. Build them after install so their
        // BOM and FactCast dependencies resolve to the artifacts from this checkout.
        listOf("client", "server").forEach { role ->
            run(
                name = "Verify generated FactCast $role",
                command = "./mvnw -B -f factcast-archetype/factcast-archetype-$role/target/test-classes/projects/basic/project/demo-$role/pom.xml verify",
            )
        }

        // Reuse the JDK 21 bytecode so JaCoCo can combine both runtimes in the same XML report.
        run(
            name = "Factus Unit Tests (JDK 25)",
            command = "./mvnw -B -pl factcast-factus -Djvm=${expr { jdk25.outputs.path }}/bin/java -Djacoco.append=true test",
        )

        run(
            name = "Sonar upload",
            env = mapOf(SONAR_TOKEN to expr { SONAR_2026 }),
            command = "./mvnw -B org.sonarsource.scanner.maven:sonar-maven-plugin:sonar -Dsonar.projectKey=factcast -Dsonar.organization=factcast -Dsonar.host.url=https://sonarcloud.io "
        )
    }

    val uiTests = job(
        id = "ui-tests",
        name = "UI Tests",
        runsOn = RunnerType.UbuntuLatest,
    ) {
        checkoutWithRetry(Checkout.FetchDepth.Infinite)
        // restore only: this job builds a subset of modules and must not save an incomplete repository
        uses(
            name = "Cache - Maven Repository",
            action = CacheRestore(
                path = MAVEN_CACHE_PATH,
                key = MAVEN_CACHE_KEY,
                restoreKeys = MAVEN_CACHE_RESTORE_KEYS,
            ),
        )
        uses(
            name = "Cache - Maven Wrapper",
            action = CacheRestore(
                path = MAVEN_WRAPPER_CACHE_PATH,
                key = MAVEN_WRAPPER_CACHE_KEY,
            ),
        )
        setupJdk()

        run(
            name = "Build with Maven, no testing",
            // only build what the UI module needs
            command = "$COMPILE_ONLY -pl factcast-server-ui -am",
        )

        run(
            name = "Test - UI",
            command = "cd factcast-server-ui ; ../mvnw -B -Dui verify",
        )

        uses(
            name = "Commit vaadin changes",
            action = CustomAction(
                actionOwner = "stefanzweifel",
                actionName = "git-auto-commit-action",
                actionVersion = "778341af668090896ca464160c2def5d1d1a3eb0", // v6.0.1
                inputs = mapOf(
                    "commit_message" to "Update vaadin files",
                    "file_pattern" to "factcast-server-ui/src/main/bundles/prod.bundle factcast-server-ui/package.json"
                )
            ),
        )
    }

    job(
        id = "integration-tests",
        name = IT_JOB_NAME,
        runsOn = RunnerType.UbuntuLatest,
        _customArguments = shardStrategy(IT_MATRIX),
    ) {
        integrationTestSteps()
    }

    // Lower priority than the other jobs: only start once the (short) UI tests are done, so the compatibility
    // shards never compete for runners with the unit tests that publish the Sonar report.
    // Run even if the UI tests failed, as the results are independent.
    job(
        id = "postgres-compatibility",
        name = IT_JOB_NAME,
        runsOn = RunnerType.UbuntuLatest,
        needs = listOf(uiTests),
        condition = expr("!cancelled()"),
        _customArguments = shardStrategy(COMPATIBILITY_MATRIX),
    ) {
        integrationTestSteps()
    }
}
