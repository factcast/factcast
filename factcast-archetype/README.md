# FactCast Maven archetypes

Both archetypes generate standalone Spring Boot applications using the Java, Spring Boot
and FactCast versions from this checkout.

* `factcast-archetype-client` injects `Factus` and prints the server time on startup.
  It connects over gRPC without credentials and publishes no facts.
* `factcast-archetype-server` runs the FactCast gRPC server against an existing PostgreSQL
  database. It includes the JDBC driver and leaves database provisioning to you.

Run `mvn-lite verify` in this directory to test project generation for both archetypes.

## Install from source

From the repository root, install the archetypes and the snapshot dependencies needed
to build generated projects outside the reactor. If you have already installed this
checkout, only the second command is needed. It registers the archetypes serially
because the Maven plugin writes both entries to the same local catalog.

```sh
mvn-lite -pl :factcast-archetype-client,:factcast-archetype-server,:factcast-bom,:factcast-internal-dep,:factcast-internal-dep-boot,:factcast-spring-boot-autoconfigure,:factcast-factus,:factcast-client-grpc,:factcast-server-grpc,:factcast-store -am -DskipTests -DskipITs install
mvn-lite -T1 -pl :factcast-archetype-client,:factcast-archetype-server archetype:update-local-catalog
```

## Generate a project

Run this in a separate Git workspace with no parent POM.
Set `role=client` or `role=server`. Run once for each role to try them together.

```sh
role=client
mvn-lite -B org.apache.maven.plugins:maven-archetype-plugin:3.4.1:generate \
  -DarchetypeCatalog=local -DarchetypeGroupId=org.factcast \
  -DarchetypeArtifactId=factcast-archetype-$role \
  -DgroupId=org.example -DartifactId=clinic-$role \
  -Dversion=1.0-SNAPSHOT -Dpackage=org.example.$role
```

## Run the pair

Create a PostgreSQL database named `factcast` and give the application user permission
to create objects in it. Set `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD`
in the server environment. The default JDBC URL is `jdbc:postgresql://localhost:5432/factcast`.
Override it with `SPRING_DATASOURCE_URL` if needed.

Start the server with `mvn-lite --full spring-boot:run` in `clinic-server`. Once it is listening,
run `mvn-lite --full spring-boot:run` in `clinic-client`. The client prints the server time and exits.
Change `spring.grpc.client.channel.factstore.target` to connect to another server.

The server listens on `127.0.0.1:9090` with authentication disabled for local use.
Before exposing it to a network, configure authentication and TLS. For production,
also configure a schema registry to validate published facts.
