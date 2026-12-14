package com.recruitment.applicationservice;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packages = "com.recruitment.applicationservice", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureRulesTest {

    @ArchTest
    static final ArchRule controllers_do_not_access_repositories =
            noClasses().that().resideInAPackage("..controller..")
                    .should().dependOnClassesThat().resideInAPackage("..repository..");

    @ArchTest
    static final ArchRule domain_does_not_depend_on_application_layers =
            noClasses().that().resideInAPackage("..domain..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "..controller..", "..service..", "..client..", "..repository..", "..security..", "..config..");

    @ArchTest
    static final ArchRule clients_do_not_access_repositories =
            noClasses().that().resideInAPackage("..client..")
                    .should().dependOnClassesThat().resideInAPackage("..repository..");

    @ArchTest
    static final ArchRule only_clients_and_http_config_call_other_services =
            noClasses().that().resideOutsideOfPackages("..client..", "..config..")
                    .should().dependOnClassesThat().resideInAPackage("org.springframework.web.client..");
}
