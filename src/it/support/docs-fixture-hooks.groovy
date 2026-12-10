import com.sun.net.httpserver.HttpServer
import groovy.json.JsonOutput
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

// Generate local artifacts, not copies of a released framework. Both bundles use the same index schema.
def scenario = basedir.name

def versions = [
    'docs-embedded': '7.1.0-SNAPSHOT',
    'docs-no-bundle': '7.0.0',
    'docs-with-testkit': '7.1.11',
    'docs-unreachable': '7.1.12',
    'docs-maven-offline': '7.1.13',
    'docs-maven-offline-cached': '7.1.14',
    'docs-download-disabled': '7.1.15',
    'docs-skip': '7.1.16',
    'docs-version-change': '7.1.17'
]
def version = versions[scenario]
assert version != null
String indexPrefix = 'META-INF/ultitools-docs/'
def frameworkFiles = ['README.md': 'Framework reference\r\n', 'migration/migrations.json': '{"formatVersion":1,"migrations":[]}\n']
def testkitFiles = ['README.md': 'Test kit reference\n', 'testing/basic.md': 'Test kit basics\n']
def guide = 'Full English guide\n'
def output = new File(basedir, (scenario == 'docs-with-testkit' ? 'out' : 'target') + '/ultitools-docs')
def cache = new File(localRepositoryPath, ".cache/ultitools-docs/${version}/llms-full.txt")
def outputGuide = new File(output, 'guide/llms-full.txt')

def nextVersion = '7.2.17'
def nextFrameworkFiles = ['README.md': 'Updated framework reference\n']
def indexed = { Map files, String bundleVersion = version ->
    JsonOutput.toJson([frameworkVersion: bundleVersion, formatVersion: 1,
                       files: (files.keySet().toList() + ['index.json']).sort()]) + '\n'
}

def installFixture = { String artifact, Map files, String fixtureVersion = version ->
    def path = new File(localRepositoryPath, "com/ultikits/${artifact}/${fixtureVersion}")
    path.mkdirs()
    new File(path, "${artifact}-${fixtureVersion}.pom").setText("""\
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion><groupId>com.ultikits</groupId>
    <artifactId>${artifact}</artifactId><version>${fixtureVersion}</version>
</project>
""", 'UTF-8')
    new JarOutputStream(new FileOutputStream(new File(path, "${artifact}-${fixtureVersion}.jar"))).withCloseable { jar ->
        def entries = files == null ? ['legacy.txt': 'No documentation index.'] :
                (files + ['index.json': indexed(files, fixtureVersion), 'unlisted.md': 'Do not extract this.']).collectEntries { k, v ->
                    [(indexPrefix + k): v]
                }
        entries.each { name, text ->
            jar.putNextEntry(new JarEntry(name))
            jar.write(text.getBytes('UTF-8'))
            jar.closeEntry()
        }
    }
}

if (stage == 'setup') {
    output.deleteDir()
    cache.delete()
    new File(cache.parentFile, 'llms-full.txt.failure').delete()
    installFixture('UltiTools-API', scenario == 'docs-no-bundle' ? null : frameworkFiles)
    if (scenario in ['docs-with-testkit', 'docs-version-change']) {
        installFixture('ultitools-testkit', testkitFiles)
    }
    if (scenario == 'docs-version-change') {
        installFixture('UltiTools-API', nextFrameworkFiles, nextVersion)
    }
    if (scenario == 'docs-skip') {
        output.mkdirs()
        new File(output, 'VERSION').setText('previous version\n', 'UTF-8')
    }
    if (scenario == 'docs-maven-offline-cached') {
        cache.parentFile.mkdirs()
        cache.setText(guide, 'UTF-8')
    }

    def requests = Collections.synchronizedList([])
    def stub = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
    stub.createContext('/') { exchange ->
        requests.add("${exchange.requestMethod} ${exchange.requestURI}".toString())
        if (scenario == 'docs-unreachable') {
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        } else {
            byte[] body = guide.getBytes('UTF-8')
            exchange.responseHeaders.set('Content-Type', 'text/plain; charset=UTF-8')
            exchange.sendResponseHeaders(200, body.length)
            exchange.responseBody.withCloseable { it.write(body) }
        }
    }
    // 分派线程继承守护状态；子构建失败也不会阻止 JVM 退出。
    Thread.startDaemon { stub.start() }.join()
    int port = stub.address.port
    context.put('docsStub', stub)
    context.put('docsRequests', requests)
    def config = new File(basedir, '.mvn/maven.config')
    config.parentFile.mkdirs()
    config.setText("-Dultitools.docs.siteUrl=http://127.0.0.1:${port}\n", 'UTF-8')
    return true
}

try {
    def log = new File(basedir, 'build.log').getText('UTF-8')
    def fetchesGuide = scenario in ['docs-embedded', 'docs-no-bundle', 'docs-version-change', 'docs-unreachable']
    def expectedRequests = fetchesGuide ? ["GET /v${version}/llms-full.txt".toString()] : []
    def actualRequests = context.get('docsRequests')
    assert actualRequests == expectedRequests
    println "Guide HTTP requests for ${scenario}: ${actualRequests.size()}"
    if (scenario == 'docs-skip') {
        assert output.list().toList() == ['VERSION']
        assert new File(output, 'VERSION').getText('UTF-8') == 'previous version\n'
        assert !cache.exists()
        return true
    }

    if (scenario == 'docs-version-change') {
        assert new File(output, 'VERSION').getText('UTF-8') == nextVersion + '\n'
        assert new File(output, 'README.md').getText('UTF-8') == nextFrameworkFiles['README.md']
        assert new File(output, 'index.json').getText('UTF-8') == indexed(nextFrameworkFiles, nextVersion)
        assert cache.getText('UTF-8') == guide
        def stale = ['guide', 'migration', 'testkit'].findAll { new File(output, it).exists() }
        assert stale.empty : "Stale files after upgrading ${version} to ${nextVersion}: ${stale}"
        println "Replaced ${version} with ${nextVersion}; no old guide, pages, or testkit"
        return true
    }

    assert new File(output, 'VERSION').getText('UTF-8') == version + '\n'
    def assertBundle = { File dir, Map files ->
        (files + ['index.json': indexed(files)]).each { path, text ->
            assert new File(dir, path).getText('UTF-8') == text
        }
        assert !new File(dir, 'unlisted.md').exists()
    }
    if (scenario == 'docs-no-bundle') {
        assert !new File(output, 'index.json').exists()
        assert log.count("No embedded UltiTools documentation bundle in UltiTools-API:${version}") == 1
    } else {
        assertBundle(output, frameworkFiles)
        if (scenario == 'docs-with-testkit') {
            assertBundle(new File(output, 'testkit'), testkitFiles)
            assert !new File(basedir, 'target/ultitools-docs').exists()
        } else {
            assert !new File(output, 'testkit').exists()
        }
    }
    if (scenario in ['docs-embedded', 'docs-no-bundle', 'docs-maven-offline-cached']) {
        assert outputGuide.getText('UTF-8') == guide
        assert cache.getText('UTF-8') == guide
    } else {
        assert !outputGuide.exists()
        assert !cache.exists()
    }
    if (scenario == 'docs-unreachable') {
        assert log.count("Could not download the UltiTools guide for ${version}") == 1
    } else if (scenario == 'docs-maven-offline') {
        assert log.count("Maven is offline and there is no cached UltiTools guide for ${version}") == 1
    }
    return true
} finally {
    context.get('docsStub')?.stop(0)
}
