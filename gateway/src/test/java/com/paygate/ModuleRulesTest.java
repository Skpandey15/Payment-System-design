package com.paygate;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Who may call whom (docs/04-LLD.md, section 2). */
class ModuleRulesTest {

    static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.paygate");

    @Test
    void theClassesWereFound() {
        assertThat(CLASSES).isNotEmpty();   // otherwise every rule below passes for nothing
    }

    @Test
    void modulesAreCalledOnlyByThoseAllowedTo() {
        layeredArchitecture().consideringOnlyDependenciesInLayers()
                .withOptionalLayers(true)
                .layer("api").definedBy("com.paygate.api..")
                .layer("payments").definedBy("com.paygate.payments..")
                .layer("provider").definedBy("com.paygate.provider..")
                .layer("ledger").definedBy("com.paygate.ledger..")
                .layer("webhooks").definedBy("com.paygate.webhooks..")
                .layer("settlement").definedBy("com.paygate.settlement..")
                .whereLayer("api").mayNotBeAccessedByAnyLayer()
                .whereLayer("payments").mayOnlyBeAccessedByLayers("api", "ledger", "webhooks", "settlement")
                .whereLayer("provider").mayOnlyBeAccessedByLayers("api", "payments", "settlement")
                .whereLayer("ledger").mayOnlyBeAccessedByLayers("api", "settlement")
                .whereLayer("webhooks").mayOnlyBeAccessedByLayers("api")
                .whereLayer("settlement").mayOnlyBeAccessedByLayers("api")
                .check(CLASSES);
    }

    @ParameterizedTest
    @ValueSource(strings = {"api", "payments", "provider", "ledger", "webhooks", "settlement"})
    void internalPackagesArePrivate(String module) {
        noClasses().that().resideOutsideOfPackage("com.paygate." + module + "..")
                .should().dependOnClassesThat().resideInAPackage("com.paygate." + module + ".internal..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }

    @Test
    void sharedCodeDependsOnNoModule() {
        noClasses().that().resideInAPackage("com.paygate.shared..")
                .should().dependOnClassesThat().resideInAnyPackage("com.paygate.api..", "com.paygate.payments..",
                        "com.paygate.provider..", "com.paygate.ledger..", "com.paygate.webhooks..",
                        "com.paygate.settlement..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }
}
