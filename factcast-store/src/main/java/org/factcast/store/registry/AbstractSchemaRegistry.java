/*
 * Copyright © 2017-2020 factcast.org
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
package org.factcast.store.registry;

import com.google.common.base.Stopwatch;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.NonNull;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.everit.json.schema.Schema;
import org.factcast.store.StoreConfigurationProperties;
import org.factcast.store.registry.http.ValidationConstants;
import org.factcast.store.registry.metrics.RegistryMetrics;
import org.factcast.store.registry.transformation.Transformation;
import org.factcast.store.registry.transformation.TransformationConflictException;
import org.factcast.store.registry.transformation.TransformationKey;
import org.factcast.store.registry.transformation.TransformationSource;
import org.factcast.store.registry.transformation.TransformationStore;
import org.factcast.store.registry.transformation.TransformationStoreListener;
import org.factcast.store.registry.validation.schema.SchemaConflictException;
import org.factcast.store.registry.validation.schema.SchemaKey;
import org.factcast.store.registry.validation.schema.SchemaSource;
import org.factcast.store.registry.validation.schema.SchemaStore;

@Slf4j
public abstract class AbstractSchemaRegistry implements SchemaRegistry {
  @NonNull protected final IndexFetcher indexFetcher;

  @NonNull protected final RegistryFileFetcher registryFileFetcher;

  @NonNull protected final SchemaStore schemaStore;

  @NonNull protected final TransformationStore transformationStore;

  @NonNull protected final RegistryMetrics registryMetrics;
  @NonNull protected final StoreConfigurationProperties storeConfigurationProperties;
  @NonNull protected final LockProvider lockProvider;

  protected final Object mutex = new Object();

  final CacheLoader<SchemaKey, Optional<Schema>> schemaLoader =
      new CacheLoader<>() {

        // optional is necessary because null as a return from load is not allowed by API
        @Override
        public @NonNull Optional<Schema> load(@NonNull SchemaKey key) {
          return schemaStore.get(key).map(ValidationConstants.jsonString2SchemaV7());
        }
      };

  private final LoadingCache<SchemaKey, Optional<Schema>> schemaNearCache =
      CacheBuilder.newBuilder().maximumSize(10000).build(schemaLoader);

  public AbstractSchemaRegistry(
      @NonNull IndexFetcher indexFetcher,
      @NonNull RegistryFileFetcher registryFileFetcher,
      @NonNull SchemaStore schemaStore,
      @NonNull TransformationStore transformationStore,
      @NonNull RegistryMetrics registryMetrics,
      @NonNull StoreConfigurationProperties storeConfigurationProperties,
      @NonNull LockProvider lockProvider) {
    this.indexFetcher = indexFetcher;
    this.registryFileFetcher = registryFileFetcher;
    this.schemaStore = schemaStore;
    this.transformationStore = transformationStore;
    this.registryMetrics = registryMetrics;
    this.storeConfigurationProperties = storeConfigurationProperties;
    this.lockProvider = lockProvider;
  }

  @Override
  public void fetchInitial() {
    if (storeConfigurationProperties.isPersistentRegistry()) {
      log.info("Acquiring lock for registry update");
      LockConfiguration lockConfig =
          new LockConfiguration(
              Instant.now(),
              SchemaRegistry.LOCK_NAME,
              Duration.ofMinutes(1),
              Duration.ofSeconds(2));
      Optional<SimpleLock> lock = lockProvider.lock(lockConfig);
      if (lock.isPresent()) {
        try {
          doFetchInitial();
        } finally {
          lock.get().unlock();
        }
      } else {
        log.warn("lock already exists, skipping initial schema-registry update");
      }
    } else {
      doFetchInitial();
    }
  }

  private void doFetchInitial() {
    synchronized (mutex) {
      Stopwatch sw = Stopwatch.createStarted();
      log.info("Registry update started");
      try {
        fetchAndProcessIndex();
        log.info("Registry update finished in {}ms", sw.stop().elapsed(TimeUnit.MILLISECONDS));
      } catch (Throwable e) {
        log.warn("While fetching initial state of registry", e);
        registryMetrics.count(RegistryMetrics.EVENT.SCHEMA_UPDATE_FAILURE);
        log.info("Registry update failed in {}ms", sw.stop().elapsed(TimeUnit.MILLISECONDS));

        if (!storeConfigurationProperties.isPersistentRegistry()) {
          // while starting with a stale registry might be ok, we cannot start with a non-existant
          // (empty) registry.
          throw new InitialRegistryFetchFailed("While fetching initial state of registry", e);
        }
      }
    }
  }

  @Override
  public void refresh() {
    synchronized (mutex) {
      registryMetrics.timed(
          RegistryMetrics.OP.REFRESH_REGISTRY,
          () -> {
            try {
              fetchAndProcessIndex();
            } catch (Throwable e) {
              registryMetrics.count(RegistryMetrics.EVENT.SCHEMA_UPDATE_FAILURE);
              throw e;
            }
          });
    }
  }

  private void fetchAndProcessIndex() {
    indexFetcher
        .fetchIndex()
        .ifPresent(
            index -> {
              try {
                process(index);
              } catch (RuntimeException | Error e) {
                // A 304 must not hide an index that has only been partially applied.
                indexFetcher.invalidate();
                throw e;
              }
            });
  }

  protected void process(RegistryIndex index) {
    updateSchemes(index);
    updateTransformations(index);
    // clearNearCache();
  }

  public void clearNearCache() {
    schemaNearCache.invalidateAll();
  }

  public void invalidateNearCache(SchemaKey key) {
    schemaNearCache.invalidate(key);
  }

  private void updateSchemes(RegistryIndex index) {
    List<SchemaSource> sources = index.schemes();
    if (sources.isEmpty()) {
      return;
    }
    // check against the store first, so that unchanged schemes are not fetched again
    List<SchemaSource> toFetch = sources.stream().filter(this::needsUpdate).toList();
    log.info(
        "SchemaStore checked {} {}, {} to fetch.",
        sources.size(),
        sources.size() == 1 ? "schema" : "schemes",
        toFetch.size());
    toFetch.forEach(
        source -> {
          try {
            String schema = registryFileFetcher.fetchSchema(source);
            schemaStore.register(source, schema);
            // In-memory stores do not emit the database notification that clears this cache.
            invalidateNearCache(source.toKey());
          } catch (IOException e) {
            throw new SchemaRegistryUnavailableException(e);
          }
        });
  }

  private boolean needsUpdate(SchemaSource source) {
    try {
      return !schemaStore.contains(source);
    } catch (SchemaConflictException e) {
      if (storeConfigurationProperties.isAllowSchemaReplace()) {
        return true;
      }
      throw e;
    }
  }

  private void updateTransformations(RegistryIndex index) {
    List<TransformationSource> sources = index.transformations();
    if (sources.isEmpty()) {
      return;
    }
    // check against the store first, so that unchanged transformations are not fetched again
    List<TransformationSource> toFetch = sources.stream().filter(this::needsUpdate).toList();
    log.info(
        "TransformationStore checked {} {}, {} to fetch.",
        sources.size(),
        sources.size() == 1 ? "transformation" : "transformations",
        toFetch.size());
    toFetch.forEach(
        source -> {
          try {
            String transformationCode = null;
            if (!source.isSynthetic()) {
              transformationCode = registryFileFetcher.fetchTransformation(source);
            }
            transformationStore.store(source, transformationCode);
          } catch (IOException e) {
            throw new SchemaRegistryUnavailableException(e);
          }
        });
  }

  private boolean needsUpdate(TransformationSource source) {
    try {
      return !transformationStore.contains(source);
    } catch (TransformationConflictException e) {
      if (storeConfigurationProperties.isAllowSchemaReplace()) {
        return true;
      }
      throw e;
    }
  }

  @SneakyThrows
  @Override
  public Optional<Schema> get(@NonNull SchemaKey key) {
    return schemaNearCache.get(key);
  }

  @Override
  public List<Transformation> get(@NonNull TransformationKey key) {
    return transformationStore.get(key);
  }

  @Override
  public void register(@NonNull TransformationStoreListener listener) {
    transformationStore.register(listener);
  }

  /**
   * This method queries the schema store directly for all the SchemaKeys and doesn't use the
   * schemaNearCache
   *
   * @return the set of all namespaces
   */
  @Override
  public Set<String> enumerateNamespaces() {
    return schemaStore.getAllSchemaKeys().stream().map(SchemaKey::ns).collect(Collectors.toSet());
  }

  /**
   * This method queries the schema store directly for all the SchemaKeys and doesn't use the
   * schemaNearCache
   *
   * @param ns to query types for
   * @return the set of all types for the given Namespace
   */
  @Override
  public Set<String> enumerateTypes(String ns) {
    return schemaStore.getAllSchemaKeys().stream()
        .filter(sk -> ns.equals(sk.ns()))
        .map(SchemaKey::type)
        .collect(Collectors.toSet());
  }

  /**
   * This method queries the schema store directly for all the SchemaKeys and doesn't use the
   * schemaNearCache
   *
   * @param ns to filter keys for
   * @param type to filter keys for
   * @return the set of all versions for the given Namespace and Type
   */
  @Override
  public Set<Integer> enumerateVersions(String ns, String type) {
    return schemaStore.getAllSchemaKeys().stream()
        .filter(sk -> ns.equals(sk.ns()) && type.equals(sk.type()))
        .map(SchemaKey::version)
        .collect(Collectors.toSet());
  }
}
