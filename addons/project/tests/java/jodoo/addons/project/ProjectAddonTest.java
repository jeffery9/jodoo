package jodoo.addons.project;

import jodoo.core.module.AddonPackage;
import jodoo.core.test.Test;

import static jodoo.core.test.Assert.*;

/** Addon-owned Java regression case discovered through the project [tests] manifest. */
public class ProjectAddonTest {
    @Test("Given the project addon; when its [tests] declaration is read; then it declares its Java tests, project management BDD feature and JavaScript test")
    public void projectDeclaresOwnTests() {
        isTrue(AddonPackage.tests("project").java()
                .contains("tests/java/jodoo/addons/project/ProjectAddonTest.java"));
        isTrue(AddonPackage.tests("project").java()
                .contains("tests/java/jodoo/addons/project/ProjectManagementBddTest.java"));
        isTrue(AddonPackage.tests("project").js().contains("tests/js/project.test.js"));
        isTrue(AddonPackage.tests("project").features()
                .contains("tests/features/project_management.feature"));
    }
}
