#!/usr/bin/env kotlin

@file:DependsOn("io.github.typesafegithub:github-workflows-kt:4.0.0")


@file:Repository("https://repo.maven.apache.org/maven2/")
@file:Repository("https://bindings.krzeminski.it")

@file:DependsOn("actions:checkout:v7")
@file:DependsOn("actions:cache:v6")
@file:DependsOn("actions:cache__restore:v6")
@file:DependsOn("actions:setup-java:v6")
@file:DependsOn("codecov:codecov-action:v7")


import io.github.typesafegithub.workflows.actions.actions.Cache
import io.github.typesafegithub.workflows.actions.actions.CacheRestore
import io.github.typesafegithub.workflows.actions.actions.Checkout
import io.github.typesafegithub.workflows.actions.actions.SetupJava
import io.github.typesafegithub.workflows.actions.codecov.CodecovAction
import io.github.typesafegithub.workflows.domain.Concurrency
import io.github.typesafegithub.workflows.domain.RunnerType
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

val MAVEN_CACHE_PATH = listOf("~/.m2/repository")
val MAVEN_CACHE_KEY = "${'$'}{{ runner.os }}-maven-${'$'}{{ hashFiles('**/pom.xml') }}"
val MAVEN_CACHE_RESTORE_KEYS = listOf("${'$'}{{ runner.os }}-maven-")

// 15 is the default postgres version (see pom.xml); all integration tests run against it and upload to Codecov.
// Only factcast-store talks to Postgres directly, so only that module is additionally checked against
// further versions for compatibility.
val DEFAULT_POSTGRES_VERSION = "15"
val COMPATIBILITY_POSTGRES_VERSIONS = listOf("16")

// Integration tests are split into shards that run in parallel. Each shard first builds just what it needs
// (no tests), then runs "verify -DskipUnitTests" on its modules only, resolving everything else from ~/.m2.
// Any module not explicitly listed falls into the "other" shard, so new modules are covered automatically.
val STORE_SHARD = mapOf(
    "shard" to "store",
    "buildScope" to "-pl factcast-store -am",
    "testScope" to "factcast-store",
)
val IT_SHARDS = listOf(
    mapOf(
        "shard" to "factus",
        "buildScope" to "-pl factcast-itests/factcast-itests-factus -am",
        "testScope" to "factcast-itests/factcast-itests-factus",
    ),
    STORE_SHARD,
    mapOf(
        "shard" to "other",
        "buildScope" to "",
        "testScope" to "!factcast-store,!factcast-itests/factcast-itests-factus",
    ),
)
val IT_MATRIX =
    IT_SHARDS.map { it + ("postgresVersion" to DEFAULT_POSTGRES_VERSION) } +
        COMPATIBILITY_POSTGRES_VERSIONS.map { STORE_SHARD + ("postgresVersion" to it) }

fun JobBuilder<*>.setupJdk() = uses(
    name = "JDK 21",
    action = SetupJava(
        distribution = SetupJava.Distribution.Corretto,
        javaVersion = "21",
    ),
)

workflow(
    name = "Maven all in one",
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
        name = "Unit Tests & Sonar",
        runsOn = RunnerType.UbuntuLatest,
    ) {
        uses(
            name = "Checkout",
            // full history for Sonar blame information
            action = Checkout(fetchDepth = Checkout.FetchDepth.Infinite)
        )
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
            command = "./mvnw -B test",
        )

        run(
            name = "Sonar upload",
            env = mapOf(SONAR_TOKEN to expr { SONAR_2026 }),
            command = "./mvnw -B org.sonarsource.scanner.maven:sonar-maven-plugin:sonar -Dsonar.projectKey=factcast -Dsonar.organization=factcast -Dsonar.host.url=https://sonarcloud.io "
        )

        // Codecov merges all uploads for a commit, so unit and integration coverage end up combined.
        uses(
            name = "Codecov upload",
            action = CodecovAction(
                _customVersion = "671740ac38dd9b0130fbe1cec585b89eea48d3de",
                token = "${'$'}{{ secrets.CODECOV_TOKEN }}",
                flags = listOf("unit"),
            ),
        )
    }

    job(
        id = "integration-tests",
        name = "Integration Tests (${expr("matrix.shard")}, Postgres ${expr("matrix.postgresVersion")})",
        runsOn = RunnerType.UbuntuLatest,
        _customArguments = mapOf(
            "strategy" to mapOf(
                // shards are independent, so let all of them finish to get the complete picture
                "fail-fast" to false,
                "matrix" to mapOf(
                    "include" to IT_MATRIX,
                ),
            ),
        ),
    ) {
        uses(
            name = "Checkout",
            action = Checkout()
        )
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
            command = "./mvnw -B -Dpostgres.version=${expr("matrix.postgresVersion")} verify -DskipUnitTests -pl '${expr("matrix.testScope")}'",
        )

        uses(
            name = "Codecov upload",
            condition = expr("matrix.postgresVersion == '$DEFAULT_POSTGRES_VERSION'"),
            action = CodecovAction(
                _customVersion = "671740ac38dd9b0130fbe1cec585b89eea48d3de",
                token = "${'$'}{{ secrets.CODECOV_TOKEN }}",
                flags = listOf("integration"),
            ),
        )
    }
}
