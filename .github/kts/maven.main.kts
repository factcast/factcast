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
    "testFilter" to "",
)
// Each factcast-itests module runs in its own shard. factcast-itests-factus is the slowest one, so it is
// split by a failsafe class filter: the snapshot cache tests (Oracle, MySQL, Mongo, JDBC, Redisson, local)
// run separately from all other Factus client tests.
val ITESTS_FACTUS = "factcast-itests/factcast-itests-factus"
val SNAPSHOT_CACHE_TESTS = "*SnapshotCache*"
fun itestShard(shard: String, module: String, testFilter: String = "") = mapOf(
    "shard" to shard,
    "buildScope" to "-pl $module -am",
    "testScope" to module,
    "testFilter" to testFilter,
)
val ITEST_SHARDS = listOf(
    itestShard("itests-factus", ITESTS_FACTUS, "-Dit.test='!$SNAPSHOT_CACHE_TESTS'"),
    itestShard("itests-factus-snapshotcache", ITESTS_FACTUS, "-Dit.test='$SNAPSHOT_CACHE_TESTS'"),
    itestShard("itests-store", "factcast-itests/factcast-itests-store"),
    itestShard("itests-server", "factcast-itests/factcast-itests-server"),
)
val IT_SHARDS = ITEST_SHARDS + STORE_SHARD + mapOf(
    "shard" to "other",
    "buildScope" to "",
    "testScope" to (listOf("factcast-store") + ITEST_SHARDS.map { it.getValue("testScope") }.distinct())
        .joinToString(",") { "!$it" },
    "testFilter" to "",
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
    setupJdk()

    run(
        name = "Build with Maven, no testing",
        command = "$COMPILE_ONLY ${expr("matrix.buildScope")}",
    )

    run(
        name = "Test - Integration",
        command = "./mvnw -B -Dpostgres.version=${expr("matrix.postgresVersion")} verify -DskipUnitTests -pl '${expr("matrix.testScope")}' ${expr("matrix.testFilter")}",
    )
}

fun JobBuilder<*>.setupJdk() = uses(
    name = "JDK 21",
    action = SetupJava(
        distribution = SetupJava.Distribution.Corretto,
        javaVersion = "21",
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
        setupJdk()

        run(
            name = "Build with Maven, no testing",
            command = COMPILE_ONLY,
        )

        run(
            name = "Test - Unit",
            // modules are tested two at a time; within a module, surefire already runs test classes in parallel
            command = "./mvnw -B test -T2",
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
