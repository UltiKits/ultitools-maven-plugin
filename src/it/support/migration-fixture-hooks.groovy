import groovy.json.JsonOutput
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

String scenario = basedir.name
String tablePath = 'migration/migrations.json'
String anchorPath = 'migration/api.md'
String version = 'fixture-' + scenario
String removed = 'old.framework.LegacyType'
String deprecatedClass = 'old.framework.OldType'
String deprecatedAnnotation = 'old.framework.OldMark'
String mainRoot = scenario == 'migration-custom-roots' ? 'custom/main' : 'src/main/java'
String testRoot = scenario == 'migration-custom-roots' ? 'custom/test' : 'src/test/java'
String removedDiagnostic = mainRoot + '/example/Sample.java:2: ' + removed +
        ' was removed in 7.0.0 | How to migrate: Use NewType | Read: target/ultitools-docs/migration/api.md#legacy'
String deprecatedTypeHint = deprecatedClass +
        ' was deprecated in 7.1.0 | How to migrate: Use NewType | Read: target/ultitools-docs/migration/api.md#type'
String deprecatedClassDiagnostic = testRoot + '/example/ExampleTest.java:2: ' + deprecatedTypeHint
String deprecatedAnnotationDiagnostic = testRoot + '/example/ExampleTest.java:4: ' + deprecatedAnnotation +
        ' was deprecated in 7.1.0 | How to migrate: Use @NewMark | Read: target/ultitools-docs/migration/api.md#mark'

if (stage == 'setup') {
    def row = { name, simple, kind, severity, replacement, since, anchor ->
        [oldQualifiedName: name, oldSimpleName: simple, kind: kind, severity: severity,
         replacement: replacement, since: since, migrationAnchor: anchorPath + '#' + anchor]
    }
    def entries = [
        row(removed, 'LegacyType', 'class', 'removed', 'Use NewType', '7.0.0', 'legacy'),
        row(deprecatedClass, 'OldType', 'class', 'deprecated', 'Use NewType', '7.1.0', 'type'),
        row(deprecatedAnnotation, 'OldMark', 'annotation', 'deprecated', 'Use @NewMark', '7.1.0', 'mark'),
        row('old.framework.Other#oldCall', 'oldCall', 'method', 'removed', 'Use newCall', '7.0.0', 'method'),
        row('old.framework.oldKey', 'oldKey', 'config-key', 'removed', 'Use newKey', '7.0.0', 'key')
    ]
    def files = [(anchorPath): '# Fixture migration reference\n']
    if (scenario != 'migration-no-table') {
        files[tablePath] = JsonOutput.toJson([
            formatVersion: scenario == 'migration-unknown-format' ? 2 : 1,
            migrations: scenario == 'migration-no-type-rows' ? entries.findAll { it.kind in ['method', 'config-key'] } : entries
        ])
    }
    files['index.json'] = JsonOutput.toJson([
        frameworkVersion: version, formatVersion: 1, files: (files.keySet().toList() + 'index.json').sort()
    ])
    def artifactDir = new File(localRepositoryPath, "com/ultikits/UltiTools-API/${version}")
    artifactDir.mkdirs()
    new File(artifactDir, "UltiTools-API-${version}.pom").setText("""\
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion><groupId>com.ultikits</groupId>
  <artifactId>UltiTools-API</artifactId><version>${version}</version>
</project>
""", 'UTF-8')
    new JarOutputStream(new FileOutputStream(new File(artifactDir, "UltiTools-API-${version}.jar"))).withCloseable { jar ->
        files.each { name, contents ->
            jar.putNextEntry(new JarEntry('META-INF/ultitools-docs/' + name))
            jar.write(contents.getBytes('UTF-8'))
            jar.closeEntry()
        }
    }
    def write = { String path, String source, String encoding = 'UTF-8' ->
        def file = new File(basedir, path)
        file.parentFile.mkdirs()
        file.setText(source, encoding)
    }
    def clean = '''\
package example;
// import old.framework.LegacyType;
/* @OldMark @old.framework.OldMark old.framework.LegacyType */
class Sample {
    String name = "old.framework.LegacyType @OldMark";
    String text = """
        @OldMark old.framework.LegacyType
        """;
    void oldCall() { oldCall(); }
    int oldKey, LegacyType;
}
'''
    String mainSource = mainRoot + '/example/Sample.java'
    if (scenario == 'migration-default-encoding') {
        write(mainSource, '// \u4e2d\u6587\nimport ' + deprecatedClass + ';\nclass Sample {}\n', 'GBK')
    } else {
        write(mainSource, scenario in ['migration-clean', 'migration-deprecated'] ? clean :
                'package example;\nimport ' + removed + ';\nclass Sample {}\n')
    }
    if (scenario in ['migration-deprecated', 'migration-custom-roots']) {
        write(testRoot + '/example/ExampleTest.java',
                'package example;\nimport ' + deprecatedClass + ';\nimport old.framework.*;\n@OldMark\nclass ExampleTest {}\n')
    }
    return true
}

String log = new File(basedir, 'build.log').getText('UTF-8')
assert log.contains(':check-migration (default) @ ' + scenario)
assert !new File(basedir, 'target/ultitools-docs').exists()
switch (scenario) {
    case 'migration-removed':
        assert log.count('[ERROR] ' + removedDiagnostic) == 1
        assert log.contains('UltiTools migration check found 1 reference(s) to removed APIs')
        break
    case 'migration-deprecated':
        assert log.count('[WARNING] ' + deprecatedClassDiagnostic) == 1
        assert log.count('[WARNING] ' + deprecatedAnnotationDiagnostic) == 1
        break
    case 'migration-skip-property':
    case 'migration-skip-config':
        assert log.count('[INFO] UltiTools migration check skipped') == 1
        break
    case 'migration-unknown-format':
        assert log.count('[WARNING] Skipping UltiTools migration check for UltiTools-API:' + version +
                ': Unsupported migration table formatVersion') == 1
        break
    case 'migration-no-table':
        assert log.count('[INFO] No embedded UltiTools migration table in UltiTools-API:' + version) == 1
        break
    case 'migration-clean':
        assert log.contains('[INFO] Checked 1 Java file(s) against 3 class/annotation migration row(s)')
        break
    case 'migration-default-encoding':
        assert log.count('[WARNING] ' + mainRoot + '/example/Sample.java:2: ' + deprecatedTypeHint) == 1
        assert log.contains('[INFO] Checked 1 Java file(s) against 3 class/annotation migration row(s)')
        break
    case 'migration-custom-roots':
        assert log.count('[ERROR] ' + removedDiagnostic) == 1
        assert log.count('[WARNING] ' + deprecatedClassDiagnostic) == 1
        assert log.count('[WARNING] ' + deprecatedAnnotationDiagnostic) == 1
        assert log.contains('[INFO] Checked 2 Java file(s) against 3 class/annotation migration row(s)')
        break
    case 'migration-no-type-rows':
        assert log.contains('[INFO] Checked 0 Java file(s) against 0 class/annotation migration row(s)')
        break
    default:
        assert false : 'Unknown migration scenario: ' + scenario
}
def diagnostics = log.readLines().findAll { it.contains(' | How to migrate: ') }
assert diagnostics.size() == (['migration-removed': 1, 'migration-deprecated': 2,
        'migration-default-encoding': 1, 'migration-custom-roots': 3][scenario] ?: 0)
return true
