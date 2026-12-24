import javax.tools.ToolProvider
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

// Fixture releases: 7.6.0 adds Api.added760() and the hook Base.onAdded760(). 7.0.5 is never published.
def releases = ['7.0.0', '7.3.0', '7.6.0', '7.9.0']
def current = '7.10.0-SNAPSHOT'
String scenario = basedir.name - 'api-version-'
def levels = ['too-low': '700', 'sufficient': "'760' # quoted", 'not-a-level': '7100', 'unpublished': '705',
              'external-plugin': "'26.1'", 'external-undeclared': "'26.1'", 'ignored': '700', 'skip': '700']

def compile = { File output, List<File> classpath, Map<String, String> sources ->
    output.mkdirs()
    def files = sources.collect { name, source ->
        def file = new File(output.parentFile, output.name + '-src/' + name + '.java')
        file.parentFile.mkdirs()
        file.setText(source, 'UTF-8')
        file.path
    }
    def arguments = ['-proc:none', '-nowarn', '-g', '-d', output.path, '-cp', classpath.join(File.pathSeparator)] + files
    assert ToolProvider.systemJavaCompiler.run(null, null, null, arguments as String[]) == 0
}

if (stage == 'setup') {
    def module = new File(localRepositoryPath, 'com/ultikits/UltiTools-API')
    File newest = null
    (releases + current).each { version ->
        boolean added = !(version in ['7.0.0', '7.3.0'])
        def classes = new File(basedir, 'framework/' + version)
        compile(classes, [], [
            Api: 'package com.ultikits.ultitools; public class Api { public static void old() {}' +
                    (added ? ' public static void added760() {}' : '') + ' }',
            Base: 'package com.ultikits.ultitools; public class Base {' +
                    (added ? ' protected void onAdded760() {}' : '') + ' }'
        ])
        def directory = new File(module, version)
        directory.mkdirs()
        new File(directory, "UltiTools-API-${version}.pom").setText("""\
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion><groupId>com.ultikits</groupId>
  <artifactId>UltiTools-API</artifactId><version>${version}</version>
</project>
""", 'UTF-8')
        newest = new File(directory, "UltiTools-API-${version}.jar")
        new JarOutputStream(new FileOutputStream(newest)).withCloseable { jar ->
            ['Api', 'Base'].each { name ->
                String path = 'com/ultikits/ultitools/' + name + '.class'
                jar.putNextEntry(new JarEntry(path))
                jar.write(new File(classes, path).bytes)
                jar.closeEntry()
            }
        }
    }
    new File(module, 'maven-metadata.xml').setText('<metadata><groupId>com.ultikits</groupId>' +
            '<artifactId>UltiTools-API</artifactId><versioning><versions>' +
            releases.collect { "<version>${it}</version>" }.join('') +
            '</versions></versioning></metadata>', 'UTF-8')
    def output = new File(basedir, 'target/classes')
    compile(output, [newest], [App: '''\
package example;
import com.ultikits.ultitools.*;
public class App extends Base {
    void run() {
        Api.old();
        Api.added760();
    }
    @Override protected void onAdded760() {}
}
'''])
    new File(output, 'plugin.yml').setText('name: Example\napi-version: ' + levels[scenario] + '\n', 'UTF-8')
    return true
}

String log = new File(basedir, 'build.log').getText('UTF-8')
assert log.contains(':check-api-version (default) @ ' + basedir.name)
def missing = log.readLines().findAll { it.startsWith('[ERROR] Not in UltiTools-API ') }
switch (scenario) {
    case 'too-low':
    case 'external-plugin':
        assert missing == [
            '[ERROR] Not in UltiTools-API 7.0.0: com.ultikits.ultitools.Api#added760(): void | used by example.App.run(App.java:6)',
            '[ERROR] Not in UltiTools-API 7.0.0: com.ultikits.ultitools.Base#onAdded760(): void | overridden by example.App.onAdded760(App.java:8)'
        ]
        assert log.contains('api-version: 700 is too low: UltiTools-API 7.0.0 lacks 2 framework member(s)')
        assert log.contains('The lowest version that has them all is 7.6.0: declare api-version: 760')
        break
    case 'sufficient':
        assert log.contains('[INFO] Checked 1 class(es): UltiTools-API 7.6.0 has every framework member they use (api-version: 760)')
        break
    case 'ignored':
        assert log.contains('[INFO] Checked 1 class(es): UltiTools-API 7.0.0 has every framework member they use (api-version: 700)')
        break
    case 'not-a-level':
        assert log.contains('api-version: 7100 is not the level of any UltiTools version')
        break
    case 'unpublished':
        assert log.contains('Could not resolve com.ultikits:UltiTools-API:7.0.5, the version api-version: 705 stands for')
        break
    case 'external-undeclared':
        assert log.contains('has no integer api-version')
        assert log.contains('-Dultitools.apiVersion')
        break
    case 'skip':
        assert log.contains('[INFO] UltiTools api-version check skipped')
        break
    default:
        assert false : 'Unknown scenario: ' + scenario
}
assert missing.size() == (scenario in ['too-low', 'external-plugin'] ? 2 : 0)
return true
