# DynamoDB key storage for FactCast

Use `org.factcast:factcast-factus-shred-keys-dynamo` on the side that owns key storage. On the FactCast server, set `factcast.factus.cryptoshred.cloud.aws.dynamo.tablename` to the existing CryptoShred table name. Supply a `DynamoDbClient` for the same AWS account and region (and endpoint, if customized).

The DynamoDB module takes precedence over the built-in PostgreSQL key store. Without a custom store, both the table name and client are required at startup. Spring registers a `CryptoKeyStore` and uses `JDKCryptoKeyGenerator` unless you supply a `CryptoKeyGenerator` bean. Outside Spring, construct `DynamoDBCryptoKeyStore` with a key generator, client, metrics, and table name.

The store requires DynamoDB `GetItem` and `UpdateItem` permissions on that table. Reads use the UUID string in the `subjectId` partition key. Each key occupies a binary attribute named for its algorithm and bit size, such as `AES256`. Conditional updates allow direct CryptoShred clients and FactCast to share the table during a rolling migration. Existing rows need no conversion.

For operator permissions, deletion by subject and verification, see [Shredding keys](../factcast-docs/src/main/asciidoc/modules/ROOT/pages/Setup/shredding-keys.adoc).

The FactCast key server needs no initialization vector. Clients encrypt and decrypt payloads locally. The JDK engine stores the IV alongside `enc` in both modes. Keep `factcast.factus.cryptoshred.legacyInitVector` or its fallback `cryptoshred.initVector` for legacy data without an IV.

During migration, `factcast.factus.cryptoshred.useRandomInitVector` defaults to `false`. Writers use the shared legacy IV so older readers can decrypt the data. Once all readers support stored IVs, set it to `true` to generate a fresh IV for each write. The legacy IV then applies only to historical reads.
