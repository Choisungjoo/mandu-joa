package com.example.mandujoa

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.library.Architectures.layeredArchitecture
import org.junit.jupiter.api.Test

/**
 * Layer dependency rules from ADR 0003:
 *
 *     api ──▶ application ──▶ persistence
 *     job ──▶ application ──▶ provider (interfaces)
 *
 * `config` may be used by any layer. The root package (the Spring Boot application class) is not a layer.
 */
class ArchitectureTest {

    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.DoNotIncludeTests())
        .importPackages("com.example.mandujoa")

    @Test
    fun `layers only depend downwards`() {
        layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("api").definedBy("com.example.mandujoa.api..")
            .layer("job").definedBy("com.example.mandujoa.job..")
            .layer("application").definedBy("com.example.mandujoa.application..")
            .layer("persistence").definedBy("com.example.mandujoa.persistence..")
            // Empty until the provider ticket.
            .optionalLayer("provider").definedBy("com.example.mandujoa.provider..")
            .layer("config").definedBy("com.example.mandujoa.config..")
            .whereLayer("api").mayNotBeAccessedByAnyLayer()
            .whereLayer("job").mayNotBeAccessedByAnyLayer()
            .whereLayer("application").mayOnlyBeAccessedByLayers("api", "job")
            .whereLayer("persistence").mayOnlyBeAccessedByLayers("application")
            .whereLayer("provider").mayOnlyBeAccessedByLayers("application")
            .check(classes)
    }
}
