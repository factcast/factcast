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
package org.factcast.store.registry.validation.jsonschema.upgrade;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import lombok.NonNull;

/**
 * Translates the schemas we have (draft-04, draft-06 and draft-07, as understood by everit) to
 * draft 2020-12, so that they can be used with a library that knows current drafts only. Does not
 * depend on any JSON Schema library.
 *
 * <p>The result is a new document that is as simple as possible:
 *
 * <ul>
 *   <li>It is self-contained: referenced schemas (including those in other documents, which are
 *       downloaded) are part of "$defs", and every "$ref" is a pointer to one of them. There are no
 *       identifiers or anchors.
 *   <li>It contains only the keywords everit evaluates for the given draft, and only schemas that
 *       are actually used.
 *   <li>Everything is well-formed. As with everit, malformed keywords lead to an exception, unless
 *       they are part of a schema that is not used.
 *   <li>Integers beyond the range of a long are floating point numbers.
 * </ul>
 *
 * <p>What everit does is not always what the specification says. In case of doubt, this class
 * follows org.everit.json.schema.loader.SchemaLoader and ReferenceLookup of everit 1.14.6.
 */
public final class SchemaUpgrader {

  /** Defines how a format is represented within the upgraded schema. */
  @FunctionalInterface
  public interface FormatWriter {
    /**
     * @param schema an upgraded schema (that may have a "pattern"), to which the format is added
     */
    void write(@NonNull ObjectNode schema, @NonNull LegacyFormat format);
  }

  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

  private static final Set<String> TYPES =
      Set.of("array", "boolean", "integer", "null", "number", "object", "string");

  private final SchemaDocument document;
  private final FormatWriter formatWriter;

  private final ObjectNode definitions = JSON.objectNode();

  /** absolute reference to upgraded reference */
  private final Map<String, String> references = new HashMap<>();

  private record DocumentKey(URI uri, Dialect dialect) {}

  private final Map<DocumentKey, SchemaDocument> otherDocuments = new HashMap<>();

  private record Definition(String name, SchemaLocation location) {}

  private final Deque<Definition> pendingDefinitions = new ArrayDeque<>();

  private SchemaUpgrader(SchemaDocument document, FormatWriter formatWriter) {
    this.document = document;
    this.formatWriter = formatWriter;
  }

  /**
   * @throws IOException if the schema is not a JSON object, or a referenced document cannot be
   *     loaded
   * @throws IllegalArgumentException if the schema is malformed
   */
  public static ObjectNode upgrade(@NonNull String schemaJson, @NonNull FormatWriter formatWriter)
      throws IOException {
    return new SchemaUpgrader(SchemaDocument.parse(schemaJson), formatWriter).run();
  }

  private ObjectNode run() throws IOException {
    ObjectNode result = (ObjectNode) schema(document.root());
    while (!pendingDefinitions.isEmpty()) {
      Definition definition = pendingDefinitions.poll();
      definitions.set(definition.name(), schema(definition.location()));
    }
    if (!definitions.isEmpty()) {
      result.set("$defs", definitions);
    }
    return result;
  }

  private JsonNode schema(SchemaLocation schema) throws IOException {
    if (schema.node().isBoolean()) {
      return schema.node();
    }
    schema.require(schema.node().isObject(), "a schema");
    checkAnnotations(schema);

    ObjectNode result = JSON.objectNode();
    SchemaLocation reference = schema.optional("$ref");
    if (reference != null) {
      // everything else is ignored
      return result.put("$ref", reference(schema, reference.string()));
    }
    addType(schema, result);
    addCombinations(schema, result);
    addConst(schema, result);
    addEnum(schema, result);
    addArrayKeywords(schema, result);
    addObjectKeywords(schema, result);
    addNumberKeywords(schema, result);
    addStringKeywords(schema, result);
    return result;
  }

  /** not relevant for validation, but everit refuses to load the schema if these are malformed */
  private static void checkAnnotations(SchemaLocation schema) {
    for (String keyword : new String[] {schema.draft().idKeyword(), "title", "description"}) {
      if (schema.has(keyword)) {
        schema.child(keyword).string();
      }
    }
    if (schema.draft() == LegacyDraft.DRAFT_7) {
      schema.optionalBoolean("readOnly");
      schema.optionalBoolean("writeOnly");
    }
  }

  private static void addType(SchemaLocation schema, ObjectNode result) {
    SchemaLocation type = schema.optional("type");
    if (type == null) {
      return;
    }
    if (type.node().isArray()) {
      for (int i = 0; i < type.node().size(); i++) {
        checkType(type.child(i));
      }
    } else {
      checkType(type);
    }
    result.set("type", type.node());
  }

  private static void checkType(SchemaLocation type) {
    type.require(TYPES.contains(type.string()), "a known type");
  }

  private void addCombinations(SchemaLocation schema, ObjectNode result) throws IOException {
    for (String keyword : new String[] {"allOf", "anyOf", "oneOf"}) {
      if (schema.has(keyword)) {
        result.set(keyword, schemas(schema.child(keyword).array()));
      }
    }
    addSchema(schema, "not", result);
    if (schema.draft().isAtLeast(LegacyDraft.DRAFT_7)) {
      addSchema(schema, "if", result);
      addSchema(schema, "then", result);
      addSchema(schema, "else", result);
    }
  }

  private static void addConst(SchemaLocation schema, ObjectNode result) {
    if (!schema.draft().isAtLeast(LegacyDraft.DRAFT_6)) {
      return;
    }
    SchemaLocation value = schema.optional("const");
    if (value != null) {
      addLiterals(LiteralSchemas.forConst(value.node()), "const", result);
    }
  }

  private static void addEnum(SchemaLocation schema, ObjectNode result) {
    SchemaLocation values = schema.optional("enum");
    if (values == null) {
      return;
    }
    values.array();
    for (int i = 0; i < values.node().size(); i++) {
      // everit considers each value to be a schema, so it fails if there is an invalid identifier
      values.child(i);
    }
    addLiterals(LiteralSchemas.forEnum((ArrayNode) values.node()), "enum", result);
  }

  /** Has to be called after {@link #addCombinations}, which would replace "allOf". */
  private static void addLiterals(ObjectNode literals, String keyword, ObjectNode result) {
    if (literals.has(keyword)) {
      result.setAll(literals);
    } else {
      // not to be mixed up with the other keywords of the schema
      result.withArray("allOf").add(literals);
    }
  }

  private void addArrayKeywords(SchemaLocation schema, ObjectNode result) throws IOException {
    addLimits(schema, "minItems", "maxItems", result);
    if (schema.optionalBoolean("uniqueItems")) {
      result.put("uniqueItems", true);
    }
    addItems(schema, result);
    if (schema.draft().isAtLeast(LegacyDraft.DRAFT_6)) {
      addSchema(schema, "contains", result);
    }
  }

  private void addItems(SchemaLocation schema, ObjectNode result) throws IOException {
    SchemaLocation additionalItems = schema.optional("additionalItems");
    // has to be well-formed, even if it is not used
    JsonNode upgraded = additionalItems == null ? null : schema(additionalItems);
    SchemaLocation items = schema.optional("items");
    if (items == null || (items.node().isArray() && items.node().isEmpty())) {
      return;
    }
    if (items.node().isArray()) {
      result.set("prefixItems", schemas(items));
    } else {
      requireSchemaOrArray(items);
      upgraded = schema(items);
    }
    if (upgraded != null) {
      result.set("items", upgraded);
    }
  }

  private static void requireSchemaOrArray(SchemaLocation location) {
    location.require(
        location.node().isObject() || location.draft() != LegacyDraft.DRAFT_4,
        "an object or an array");
  }

  private void addObjectKeywords(SchemaLocation schema, ObjectNode result) throws IOException {
    addLimits(schema, "minProperties", "maxProperties", result);
    addProperties(schema, result);
    addPatternProperties(schema, result);
    addSchema(schema, "additionalProperties", result);
    SchemaLocation required = schema.optional("required");
    if (required != null) {
      result.set("required", strings(required.array()));
    }
    SchemaLocation dependencies = schema.optional("dependencies");
    if (dependencies != null) {
      addDependencies(dependencies.object(), result);
    }
    if (schema.draft().isAtLeast(LegacyDraft.DRAFT_6)) {
      addSchema(schema, "propertyNames", result);
    }
  }

  private void addProperties(SchemaLocation schema, ObjectNode result) throws IOException {
    SchemaLocation properties = schema.optional("properties");
    if (properties == null) {
      return;
    }
    ObjectNode upgraded = result.putObject("properties");
    for (String name : properties.object().names()) {
      SchemaLocation property = properties.child(name);
      // everit considers this to be the identifier of a schema, even though it is not
      if (!name.equals(schema.draft().idKeyword()) || property.node().isObject()) {
        upgraded.set(name, schema(property));
      }
    }
  }

  private void addPatternProperties(SchemaLocation schema, ObjectNode result) throws IOException {
    SchemaLocation properties = schema.optional("patternProperties");
    if (properties == null) {
      return;
    }
    ObjectNode upgraded = result.putObject("patternProperties");
    for (String pattern : properties.object().names()) {
      upgraded.set(pattern, schema(properties.child(pattern)));
    }
  }

  private void addDependencies(SchemaLocation dependencies, ObjectNode result) throws IOException {
    ObjectNode dependentRequired = JSON.objectNode();
    ObjectNode dependentSchemas = JSON.objectNode();
    for (String name : dependencies.names()) {
      SchemaLocation dependency = dependencies.child(name);
      if (dependency.node().isArray()) {
        dependentRequired.set(name, strings(dependency));
      } else {
        requireSchemaOrArray(dependency);
        dependentSchemas.set(name, schema(dependency));
      }
    }
    if (!dependentRequired.isEmpty()) {
      result.set("dependentRequired", dependentRequired);
    }
    if (!dependentSchemas.isEmpty()) {
      result.set("dependentSchemas", dependentSchemas);
    }
  }

  private static void addNumberKeywords(SchemaLocation schema, ObjectNode result) {
    addNumberLimit(schema, "minimum", "exclusiveMinimum", result);
    addNumberLimit(schema, "maximum", "exclusiveMaximum", result);
    SchemaLocation multipleOf = schema.optional("multipleOf");
    if (multipleOf != null) {
      multipleOf.require(
          multipleOf.node().isNumber() && multipleOf.node().doubleValue() != 0,
          "a number other than 0");
      // everit does not care about the sign, but only positive numbers are allowed
      JsonNode value = LiteralSchemas.scalar(multipleOf.node());
      result.set(
          "multipleOf",
          value.doubleValue() > 0 ? value : DecimalNode.valueOf(value.decimalValue().negate()));
    }
  }

  private static void addNumberLimit(
      SchemaLocation schema, String inclusive, String exclusive, ObjectNode result) {
    boolean isExclusive = false;
    if (schema.draft() == LegacyDraft.DRAFT_4) {
      // just a flag that modifies the meaning of the inclusive limit
      isExclusive = schema.optionalBoolean(exclusive);
    } else if (schema.has(exclusive)) {
      result.set(exclusive, number(schema.child(exclusive)));
    }
    if (schema.has(inclusive)) {
      result.set(isExclusive ? exclusive : inclusive, number(schema.child(inclusive)));
    }
  }

  private void addStringKeywords(SchemaLocation schema, ObjectNode result) {
    addLimits(schema, "minLength", "maxLength", result);
    SchemaLocation pattern = schema.optional("pattern");
    if (pattern != null) {
      result.put("pattern", pattern.string());
    }
    SchemaLocation formatName = schema.optional("format");
    if (formatName != null) {
      LegacyFormat format = schema.dialect().formats().get(formatName.string());
      if (format != null) {
        formatWriter.write(result, format);
      }
    }
  }

  /** Negative limits are not allowed, but everit accepts them. */
  private static void addLimits(SchemaLocation schema, String min, String max, ObjectNode result) {
    int lower = schema.has(min) ? schema.child(min).integer() : 0;
    int upper = schema.has(max) ? schema.child(max).integer() : Integer.MAX_VALUE;
    if (upper < 0) {
      // never valid
      upper = 0;
      lower = Math.max(1, lower);
    }
    if (lower > 0) {
      result.put(min, lower);
    }
    if (upper < Integer.MAX_VALUE) {
      result.put(max, upper);
    }
  }

  private void addSchema(SchemaLocation schema, String keyword, ObjectNode result)
      throws IOException {
    if (schema.has(keyword)) {
      result.set(keyword, schema(schema.child(keyword)));
    }
  }

  private ArrayNode schemas(SchemaLocation array) throws IOException {
    ArrayNode result = JSON.arrayNode();
    for (int i = 0; i < array.node().size(); i++) {
      result.add(schema(array.child(i)));
    }
    return result;
  }

  private static ArrayNode strings(SchemaLocation array) {
    ArrayNode result = JSON.arrayNode();
    for (int i = 0; i < array.node().size(); i++) {
      result.add(array.child(i).string());
    }
    return result;
  }

  private static JsonNode number(SchemaLocation number) {
    number.require(number.node().isNumber(), "a number");
    return LiteralSchemas.scalar(number.node());
  }

  private String reference(SchemaLocation from, String ref) throws IOException {
    String absolute = SchemaLocation.resolve(from.scope(), ref);
    String known = references.get(absolute);
    if (known != null) {
      return known;
    }
    SchemaLocation target = find(from, ref, absolute);
    if (target.node() == document.root().node()) {
      references.put(absolute, "#");
      return "#";
    }
    String name = String.valueOf(references.size());
    String upgraded = "#/$defs/" + name;
    references.put(absolute, upgraded);
    pendingDefinitions.add(new Definition(name, target));
    return upgraded;
  }

  private SchemaLocation find(SchemaLocation from, String ref, String absolute) throws IOException {
    SchemaLocation target = from.document().findById(absolute);
    if (target != null) {
      return target;
    }
    if (ref.startsWith("#")) {
      // contrary to the specification, this does not depend on the closest "$id"
      return from.document().find(ref);
    }
    int hash = absolute.indexOf('#');
    URI uri = URI.create(hash < 0 ? absolute : absolute.substring(0, hash));
    SchemaDocument other = otherDocument(uri, from.dialect());
    target = hash < 0 ? other.root() : other.find(absolute.substring(hash));
    // only now everit considers the draft of the other document, but no surrounding identifiers
    Dialect dialect = from.dialect().forReferenceTo(other.root().node());
    return new SchemaLocation(target.node(), other, dialect, target.pointer(), uri);
  }

  private SchemaDocument otherDocument(URI uri, Dialect dialect) throws IOException {
    DocumentKey key = new DocumentKey(uri, dialect);
    if (!otherDocuments.containsKey(key)) {
      otherDocuments.put(key, SchemaDocument.load(uri, dialect));
    }
    return otherDocuments.get(key);
  }
}
