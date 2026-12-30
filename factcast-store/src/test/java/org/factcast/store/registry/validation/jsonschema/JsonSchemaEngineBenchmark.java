/*
 * Copyright © 2017-2026 factcast.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.factcast.store.registry.validation.jsonschema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.factcast.store.StoreConfigurationProperties.ValidationStrategy;
import org.openjdk.jmh.annotations.*;

/**
 * Compares the {@link ValidationStrategy}s. Every invocation parses and validates one randomly
 * chosen fact, or compiles one schema, so results are per fact or per schema.
 *
 * <pre>
 * ./mvnw -pl factcast-store test-compile dependency:build-classpath \
 *   -Dmdep.includeScope=test -Dmdep.outputFile=target/test-cp.txt
 * cd factcast-store
 * java -cp target/test-classes:target/classes:$(cat target/test-cp.txt) \
 *   org.openjdk.jmh.Main JsonSchemaEngineBenchmark -prof gc
 * </pre>
 *
 * Add {@code -t 8} to use 8 threads. In order to use the schemas and examples of your own registry,
 * add {@code -p schemas=CORPUS -jvmArgsAppend
 * -Dfactcast.validation.corpus=/path/to/registry-source}.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 2, jvmArgs = "-Xmx2g")
@Warmup(iterations = 10, time = 1)
@Measurement(iterations = 5, time = 1)
public class JsonSchemaEngineBenchmark {

  private static final int GENERATED_SCHEMAS = 3000;

  public enum Schemas {
    /** many different schemas, as in a large registry */
    GENERATED,
    /** few schemas using a wide range of keywords, see {@link ValidationCorpus} */
    CORPUS
  }

  @Param Schemas schemas;

  @Param ValidationStrategy strategy;

  private record Fact(JsonSchema schema, String json) {}

  private JsonSchemaEngine engine;
  private final List<String> schemaJsons = new ArrayList<>();
  private final List<Fact> validFacts = new ArrayList<>();
  private final List<Fact> invalidFacts = new ArrayList<>();

  @Setup
  public void setup() {
    engine = JsonSchemaEngines.forStrategy(strategy);
    List<ValidationCorpus.Entry> entries =
        schemas == Schemas.CORPUS ? ValidationCorpus.load() : generate();
    entries.forEach(entry -> schemaJsons.add(entry.schema()));

    long before = usedMemory();
    List<JsonSchema> compiled = schemaJsons.stream().map(engine::compile).toList();
    System.out.printf(
        "%n%d schemas need %.1f MB%n", compiled.size(), (usedMemory() - before) / 1024.0 / 1024);

    for (int i = 0; i < compiled.size(); i++) {
      JsonSchema schema = compiled.get(i);
      entries.get(i).valid().forEach(json -> validFacts.add(new Fact(schema, json)));
      entries.get(i).invalid().forEach(json -> invalidFacts.add(new Fact(schema, json)));
    }
    // neighbours in the list should not be neighbours in memory
    Collections.shuffle(validFacts, new Random(1));
    Collections.shuffle(invalidFacts, new Random(1));
  }

  private static List<ValidationCorpus.Entry> generate() {
    return SchemaGenerator.generate(GENERATED_SCHEMAS).stream()
        .map(
            generated -> {
              JsonSchema everit =
                  JsonSchemaEngines.forStrategy(ValidationStrategy.EVERIT)
                      .compile(generated.schema());
              List<String> invalid =
                  new ArrayList<>(
                      JsonMutations.of(generated.validFacts().get(0), List.of("1", "\"x\"")));
              Collections.shuffle(invalid, new Random(1));
              return new ValidationCorpus.Entry(
                  "generated",
                  generated.schema(),
                  generated.validFacts(),
                  invalid.stream()
                      .filter(json -> !everit.validate(json).isEmpty())
                      .limit(3)
                      .toList());
            })
        .toList();
  }

  private static long usedMemory() {
    for (int i = 0; i < 3; i++) {
      System.gc();
    }
    return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
  }

  @Benchmark
  public List<String> validFact() {
    return validate(validFacts);
  }

  @Benchmark
  public List<String> invalidFact() {
    return validate(invalidFacts);
  }

  private static List<String> validate(List<Fact> facts) {
    Fact fact = facts.get(ThreadLocalRandom.current().nextInt(facts.size()));
    return fact.schema().validate(fact.json());
  }

  @Benchmark
  public JsonSchema compileSchema() {
    return engine.compile(schemaJsons.get(ThreadLocalRandom.current().nextInt(schemaJsons.size())));
  }
}
