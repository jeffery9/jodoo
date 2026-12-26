package jodoo.addons.todo;

import jodoo.core.module.AddonPackage;
import jodoo.core.test.Test;

import static jodoo.core.test.Assert.*;

/** Addon-owned Java regression case discovered through the todo [tests] manifest. */
public class TodoAddonTest {
    @Test("Given the todo addon; when its [tests] declaration is read; then it declares this Java class and its JavaScript test")
    public void todoDeclaresOwnTests() {
        isTrue(AddonPackage.tests("todo").java()
                .contains("tests/java/jodoo/addons/todo/TodoAddonTest.java"));
        isTrue(AddonPackage.tests("todo").js().contains("tests/js/todo.test.js"));
    }
}
