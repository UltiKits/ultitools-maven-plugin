package com.ultikits.migration;

import junit.framework.TestCase;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class SourceScannerTest extends TestCase {
    private static final MigrationTable.Entry CLASS = new MigrationTable.Entry("old.api.Legacy", "Legacy",
            false, true, "NewApi", "7.0.0", "migration/api.md#legacy");
    private static final MigrationTable.Entry ANNOTATION = new MigrationTable.Entry("old.api.OldMark", "OldMark",
            true, false, "NewMark", "7.1.0", "migration/api.md#mark");
    private final SourceScanner scanner = new SourceScanner(Arrays.asList(CLASS, ANNOTATION));

    public void testImportsAndQualifiedReferences() {
        assertHits("import old.api.Legacy;\r\n"
                        + "import static old.api.Legacy.member;\r"
                        + "import static old.api.Legacy.*;\n"
                        + "import old.api.*;\n"
                        + "class Sample { old /* gap */ . api.Legacy.Nested a; }\n"
                        + "class Child extends\nold.api.Legacy {}\n"
                        + "class Twice { old.api.Legacy a, b = new old.api.Legacy(); }\n",
                "1:Legacy", "2:Legacy", "3:Legacy", "5:Legacy", "7:Legacy", "8:Legacy");
    }

    public void testAnnotationNames() {
        assertHits("import old.api.OldMark;\n@OldMark\n@old.api.OldMark\n@ /* gap */\n OldMark\n"
                        + "@another.OldMark\n@OldMarkMore\n@Legacy\nOldMark bare;\n",
                "1:OldMark", "2:OldMark", "3:OldMark", "5:OldMark");
    }

    public void testMovedAnnotationDoesNotMatch() {
        assertHits("import new.api.OldMark;\n@OldMark\nclass Sample {}\n");
    }

    public void testAuthorAnnotationDoesNotMatch() {
        assertHits("import author.annotations.OldMark;\n@OldMark(\"sample\")\nclass Sample {}\n");
        assertHits("package author.annotations;\n@interface OldMark {}\n@OldMark class Sample {}\n");
    }

    public void testWildcardImportBindsSimpleNames() {
        assertHits("import old /* gap */ .api.*;\n@OldMark\nclass Sample extends Legacy {}\n"
                        + "class NestedUse { Legacy.Nested value; }\n",
                "2:OldMark", "3:Legacy", "4:Legacy");
    }

    public void testSamePackageBindsSimpleNames() {
        assertHits("\uFEFFpackage old.api;\n@OldMark\nclass Sample extends Legacy {}\n",
                "2:OldMark", "3:Legacy");
    }

    public void testSingleTypeImportsTakePrecedenceOverWildcardAndSamePackage() {
        assertHits("package old.api;\nimport old.api.*;\nimport another.OldMark;\nimport another.Legacy;\n"
                        + "@OldMark\nclass Sample extends Legacy {}\n@old.api.OldMark class Direct {}\n",
                "7:OldMark");
    }

    public void testSingleTypeImportBindsSimpleClassName() {
        assertHits("import old.api.Legacy;\nclass Sample extends Legacy {}\n", "1:Legacy", "2:Legacy");
    }

    public void testStaticImportsDoNotBindOrdinarySimpleNames() {
        assertHits("import static old.api.Legacy.member;\nclass Sample { Legacy value; }\n", "1:Legacy");
    }

    public void testNameBoundariesAndPackageDeclaration() {
        assertHits("package old.api.Legacy;\nclass Legacy {}\nLegacy value;\n"
                + "longer.old.api.Legacy a; old.api.LegacySuffix b; old.api.Legacy$Extra c;\n"
                + "éold.api.Legacy d; old.api.Legacy𐐀 e;\n");
    }

    public void testCommentsAndLiteralsAreIgnoredWithoutMovingLineNumbers() {
        assertHits("package old.api; // old.api.Legacy @OldMark\r\n"
                        + "/* old.api.Legacy\r\n @OldMark */\n"
                        + "String value = \"escaped \\\" old.api.Legacy @OldMark\";\n"
                        + "char quote = '\\\''; /* old.api.Legacy */\n"
                        + "String block = \"\"\"\n @OldMark old.api.Legacy\n"
                        + " \\\"\"\" old.api.Legacy\n \"\"\"; @OldMark\n"
                        + "old.api.Legacy actual; // \"\n",
                "9:OldMark", "10:Legacy");
    }

    public void testUnclosedCommentAndTextBlockDoNotLeakHits() {
        assertHits("/* @OldMark\nold.api.Legacy");
        assertHits("\"\"\"\n@OldMark\nold.api.Legacy");
    }

    public void testNoEntries() {
        new SourceScanner(Collections.emptyList()).scan("old.api.Legacy @OldMark", (line, entry) -> fail());
    }

    private void assertHits(String source, String... expected) {
        List<String> hits = new ArrayList<>();
        scanner.scan(source, (line, entry) -> hits.add(line + ":" + entry.simpleName));
        assertEquals(Arrays.asList(expected), hits);
    }
}
