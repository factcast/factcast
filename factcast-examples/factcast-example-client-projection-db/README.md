# External projection databases with Factus

This module contains independent Spring Boot clients for DynamoDB and MongoDB.
Each client connects to FactCast on `localhost:9090` and uses only its own projection database.
The examples publish sample facts in the `users` namespace. Start with a fresh disposable FactCast
server when switching databases because the two examples use different user IDs.

## Choose a client

Follow the guide for the database you want to run, then start the corresponding main class in your IDE.

| Guide | Main class | Scenario |
| --- | --- | --- |
| [DynamoDB](../../factcast-docs/src/main/asciidoc/modules/ROOT/pages/Usage/factus/projections/example/example-dynamodb.adoc) | `ExampleDynamoClient` | A managed projection resumes from its saved position. |
| [MongoDB](../../factcast-docs/src/main/asciidoc/modules/ROOT/pages/Usage/factus/projections/example/example-mongodb.adoc) | `ExampleMongoDbManagedClient` | Two workers update the same managed projection. |
| MongoDB | `ExampleMongoDbSubscribedClient` | A subscribed projection follows the fact stream. |
| MongoDB | `ExampleMongoDbManagedTxClient` | A managed projection saves user changes and the stream position in one transaction. |

The [connection settings](src/main/resources/application.properties) are shared.
The [DynamoDB configuration](src/main/java/org/factcast/example/client/dynamo/hello/Config.java)
uses DynamoDB Local on port 8000. The [MongoDB configuration](src/main/java/org/factcast/example/client/mongodb/hello/Config.java)
uses port 27017. The transactional client requires a replica set.

## Run the packaged clients

Build the module from the repository root.

```sh
mvn-lite -pl :factcast-example-client-projection-db -am -DskipTests package
cd factcast-examples/factcast-example-client-projection-db
```

Choose one of the following commands. The default entry point runs the managed MongoDB example.

```sh
java -jar target/projection-db.jar
java -Dloader.main=org.factcast.example.client.mongodb.ExampleMongoDbSubscribedClient -jar target/projection-db.jar
java -Dloader.main=org.factcast.example.client.mongodb.ExampleMongoDbManagedTxClient -jar target/projection-db.jar
java -Dloader.main=org.factcast.example.client.dynamo.ExampleDynamoClient -jar target/projection-db.jar
```
