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
package org.factcast.example.petclinic;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.type;
import static com.tngtech.archunit.core.importer.ImportOption.Predefined.DO_NOT_INCLUDE_TESTS;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.Generated;
import lombok.NonNull;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.factus.SimplePublisher;
import org.factcast.factus.projection.Projection;
import org.junit.jupiter.api.Test;

class PetClinicArchitectureTest {
  private static final String BASE = PetClinicApplication.class.getPackageName();
  private static final String DOMAIN = BASE + ".domain..";
  private static final String HELPERS = BASE + ".helpers..";
  private static final String VIEWS = BASE + ".service.views..";
  private static final String LOOKUPS = BASE + ".projections";
  private static final String AGGREGATES = BASE + ".projections.aggregates..";
  private static final String EVENTS = BASE + ".events..";
  private static final String WEB = BASE + ".web..";

  private static final JavaClasses PRODUCTION =
      new ClassFileImporter()
          .withImportOption(DO_NOT_INCLUDE_TESTS)
          .importPackagesOf(PetClinicApplication.class);

  @Test
  void dependenciesFollowTheApplicationLayers() {
    // Match the parent packages exactly so views and aggregates have their own boundaries.
    layeredArchitecture()
        .consideringOnlyDependenciesInAnyPackage(BASE + "..")
        .layer("Web")
        .definedBy(WEB)
        .layer("Services")
        .definedBy(BASE + ".service")
        .layer("Views")
        .definedBy(VIEWS)
        .layer("Lookups")
        .definedBy(LOOKUPS)
        .layer("Helpers")
        .definedBy(HELPERS)
        .layer("Aggregates")
        .definedBy(AGGREGATES)
        .layer("Domain")
        .definedBy(DOMAIN)
        .layer("Events")
        .definedBy(EVENTS)
        .whereLayer("Web")
        .mayOnlyAccessLayers("Services", "Views", "Domain")
        .whereLayer("Services")
        .mayOnlyAccessLayers("Lookups", "Aggregates", "Events", "Views", "Domain")
        .whereLayer("Lookups")
        .mayOnlyAccessLayers("Events", "Views", "Domain", "Helpers")
        .whereLayer("Helpers")
        .mayOnlyBeAccessedByLayers("Lookups")
        .whereLayer("Helpers")
        .mayNotAccessAnyLayer()
        .whereLayer("Aggregates")
        .mayOnlyAccessLayers("Events", "Domain")
        .whereLayer("Events")
        .mayNotAccessAnyLayer()
        .ensureAllClassesAreContainedInArchitectureIgnoring(type(PetClinicApplication.class))
        .check(PRODUCTION);
  }

  @Test
  void domainValuesAreIndependentOfApplicationCodeAndFrameworks() {
    // The project's lombok.config adds FindBugs annotations to generated code.
    classes()
        .that()
        .resideInAPackage(DOMAIN)
        .should()
        .onlyDependOnClassesThat(
            resideInAnyPackage(DOMAIN, "java..")
                .or(type(NonNull.class))
                .or(type(Generated.class))
                .or(type(SuppressFBWarnings.class)))
        .check(PRODUCTION);
  }

  @Test
  void viewsDependOnlyOnOtherViewsDomainValuesAndJava() {
    classes()
        .that()
        .resideInAPackage(VIEWS)
        .should()
        .onlyDependOnClassesThat()
        .resideInAnyPackage(VIEWS, DOMAIN, "java..")
        .check(PRODUCTION);
  }

  @Test
  void webUsesApplicationServicesToAccessTheEventStore() {
    noClasses()
        .that()
        .resideInAPackage(WEB)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("org.factcast.core..", "org.factcast.factus..")
        .check(PRODUCTION);
  }

  @Test
  void aggregatesLeaveLockingAndPublicationToTheCommandService() {
    noClasses()
        .that()
        .resideInAPackage(AGGREGATES)
        .should()
        .dependOnClassesThat(
            resideInAnyPackage("org.factcast.factus.lock..", "org.factcast.core.lock..")
                .or(assignableTo(SimplePublisher.class)))
        .check(PRODUCTION);
  }

  @Test
  void lookupProjectionsAreIndependentOfEachOther() {
    // Projections can share helpers such as VisitRecords. The query service combines their results.
    var lookup = resideInAnyPackage(LOOKUPS).and(assignableTo(Projection.class));
    noClasses().that(lookup).should().dependOnClassesThat(lookup).check(PRODUCTION);
  }

  @Test
  void queriesReadLookupProjectionsWithoutLoadingAggregatesOrHandlingEvents() {
    noClasses()
        .that()
        .areAssignableTo(PetClinicQueries.class)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(AGGREGATES, EVENTS)
        .check(PRODUCTION);
  }
}
