package com.ultikits.apiversion;

import junit.framework.TestCase;

import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Compiles a project against a newer fixture framework and checks it against an older one. */
public class ApiVersionCheckTest extends TestCase {
    private static final String[] OLD = {
        "package fw; public abstract class Plugin extends lib.Host {"
                + " public String name() { return \"\"; } void hidden() {} }",
        "package fw; public class Store { public void insert(Integer row) {} public Store() {}"
                + " public Store(long id) {} }",
        "package fw; public class BigStore extends Store { public BigStore() {} public BigStore(int size) {} }",
        "package fw; public enum Mode { A }",
        "package fw; import java.lang.annotation.*; @Retention(RetentionPolicy.RUNTIME)"
                + " public @interface Timed { long period() default 0; }",
        "package fw; public interface Task { void run(); }",
        "package fw; public class Text { public static void send(Task task) {} }",
        "package fw; class Internal { public static void go() {} }",
        "package fw; public interface Contract { boolean register(); }",
        "package fw; public abstract class Base implements Contract { }",
        "package fw; public interface Steps { void run(); void done(); }",
        "package fw; public class Split { public Split() {} }"
    };
    private static final String[] NEW = {
        "package fw; public abstract class Plugin extends lib.Host {"
                + " public String name() { return \"\"; } public void hidden() {}"
                + " public String describe() { return \"\"; } protected void onPanel(Mode mode) {}"
                + " public String hostName() { return \"\"; } public String toString() { return \"\"; } }",
        "package fw; public class Store { public void insert(Number row) {} public Store() {} public Store(int size) {}"
                + " public Store(long id) {}"
                + " public int count; }",
        "package fw; public class BigStore extends Store { public BigStore() {} public BigStore(int size) {}"
                + " public BigStore(long id) {} }",
        "package fw; public enum Mode { A, B }",
        "package fw; import java.lang.annotation.*; @Retention(RetentionPolicy.RUNTIME)"
                + " public @interface Timed { long period() default 0; String config() default \"\"; }",
        "package fw; public interface Task { void run(); }",
        "package fw; public class Text { public static void send(Task task) {} public static void later() {} }",
        "package fw; public class Internal { public static void go() {} }",
        "package fw; import java.lang.annotation.*; @Retention(RetentionPolicy.RUNTIME)"
                + " public @interface Marker { Class<?> value(); }",
        "package fw; public class Fresh { public Fresh() {} public void use() {} }",
        "package fw; public abstract class FreshBase extends Plugin { }",
        "package fw; public interface Contract { boolean register(); }",
        "package fw; public abstract class Base implements Contract { public boolean register() { return true; } }",
        "package fw; public interface Steps { void run(); default void done() {} }",
        "package fw; public class Split extends Plugin { public Split() {} }"
    };

    private Path root;
    private File library;
    private File oldFramework;
    private File newFramework;

    @Override
    protected void setUp() throws Exception {
        root = Files.createTempDirectory("api-version-check");
        library = jar("library", "package lib; public class Host { public String hostName() { return \"\"; } }");
        oldFramework = jar("old", OLD);
        newFramework = jar("new", NEW);
    }

    @Override
    protected void tearDown() throws Exception {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                Files.delete(path);
            }
        }
    }

    public void testMembersBothVersionsHaveAreNotReported() throws Exception {
        assertMissing("package app; @fw.Timed(period = 5) public class App extends fw.Plugin {\n"
                + "  String all() { new fw.BigStore(3); fw.Text.send(() -> { }); return name() + hostName() + this; }\n"
                // The newer framework class declares these two itself; the older one inherits them.
                + "  public String hostName() { return super.hostName(); }\n"
                + "  public String toString() { return super.toString(); }\n"
                + "}");
    }

    public void testInheritedCallIsReportedWithTheDeclaringTypeAndLine() throws Exception {
        assertMissing("package app; public class App extends fw.Plugin {\n"
                        + "  String own() {\n"
                        + "    return describe();\n"
                        + "  }\n}",
                "fw.Plugin#describe(): java.lang.String | used by app.App.own(App.java:3)");
    }

    public void testChangedDescriptorIsMissing() throws Exception {
        assertMissing("package app; class App { void run(fw.Store store) { store.insert(1); } }",
                "fw.Store#insert(java.lang.Number): void | used by app.App.run(App.java:1)");
    }

    public void testNewConstructorIsNotSatisfiedByTheSuperclass() throws Exception {
        assertMissing("package app; class App { Object a = new fw.Store(1), b = new fw.BigStore(1), c = new fw.BigStore(1L); }",
                "fw.Store#<init>(int): void | used by app.App.<init>(App.java:1)",
                "fw.BigStore#<init>(long): void | used by app.App.<init>(App.java:1)");
    }

    public void testOverriddenHookIsReportedAlthoughNothingReferencesIt() throws Exception {
        assertMissing("package app; public class App extends fw.Plugin {\n"
                        + "  @Override protected void onPanel(fw.Mode mode) { }\n"
                        + "  @Override public String name() { return \"app\"; }\n"
                        + "  void unrelated() { }\n}",
                "fw.Plugin#onPanel(fw.Mode): void | overridden by app.App.onPanel(App.java:2)");
    }

    public void testOverrideThroughAProjectBaseClassIsReportedOnce() throws Exception {
        assertEquals(1, missing(Collections.<String>emptyList(),
                "package app; abstract class Base extends fw.Plugin { protected void onPanel(fw.Mode mode) { } }",
                "package app; class App extends Base { protected void onPanel(fw.Mode mode) { } }").size());
    }

    public void testMethodOnlyTheNewerFrameworkImplementsIsReported() throws Exception {
        assertMissing("package app; class App extends fw.Base { }",
                "fw.Base#register(): boolean | left abstract there and not implemented by app.App(App.java)");
        assertMissing("package app; class App extends fw.Base { public boolean register() { return false; } }");
        assertMissing("package app; abstract class App extends fw.Base { }");
    }

    public void testUnimplementedMethodIsReportedOnceForAProjectBaseClass() throws Exception {
        assertEquals(Collections.singletonList(
                "fw.Base#register(): boolean | left abstract there and not implemented by app.App(App.java)"),
                missing(Collections.<String>emptyList(),
                        "package app; abstract class Common extends fw.Base { }",
                        "package app; class App extends Common { }"));
        assertEquals(Collections.emptyList(), missing(Collections.<String>emptyList(),
                "package app; abstract class Common extends fw.Base { public boolean register() { return true; } }",
                "package app; class App extends Common { }"));
    }

    public void testLambdaForAnInterfaceThatHadMoreAbstractMethodsIsReported() throws Exception {
        assertMissing("package app; class App {\n  Object steps() { return (fw.Steps) () -> { }; }\n}",
                "fw.Steps#done(): void | left abstract there and not implemented by app.App.steps(App.java:2)");
    }

    public void testNewBaseTypeDoesNotHideMembersTheOlderVersionHas() throws Exception {
        String source = "package app; class App extends fw.FreshBase {\n"
                + "  public String name() { return super.name() + hostName() + describe(); }\n}";
        String describe = "fw.Plugin#describe(): java.lang.String | used by app.App.name(App.java:2)";
        assertMissing(source, "fw.FreshBase | used by app.App(App.java)", describe);
        assertEquals(Collections.singletonList(describe), missing(Collections.singletonList("fw.FreshBase"), source));
    }

    public void testMemberGainedThroughANewSupertypeIsReported() throws Exception {
        // Both versions have Split and Plugin#name(), but the older Split does not extend Plugin.
        assertMissing("package app; class App { Object run() { return new fw.Split().name(); } }",
                "fw.Plugin#name(): java.lang.String | used by app.App.run(App.java:1)");
    }

    public void testOverrideThatCallsSuperCountsAsOneMember() throws Exception {
        assertMissing("package app; class App extends fw.Plugin {\n"
                        + "  protected void onPanel(fw.Mode mode) { super.onPanel(mode); }\n}",
                "fw.Plugin#onPanel(fw.Mode): void | used by app.App.onPanel(App.java:2)");
    }

    public void testNewTypeIsReportedOnceWithoutItsMembers() throws Exception {
        assertMissing("package app; class App { void run() { new fw.Fresh().use(); new fw.Fresh().use(); } }",
                "fw.Fresh | used by app.App.run(App.java:1)");
    }

    public void testFieldsEnumConstantsAndMethodReferencesAreChecked() throws Exception {
        assertMissing("package app; class App {\n"
                        + "  int count(fw.Store store) { return store.count; }\n"
                        + "  Object mode() { return fw.Mode.B; }\n"
                        + "  fw.Task task() { return fw.Text::later; }\n}",
                "fw.Store#count: int | used by app.App.count(App.java:2)",
                "fw.Mode#B: fw.Mode | used by app.App.mode(App.java:3)",
                "fw.Text#later(): void | used by app.App.task(App.java:4)");
    }

    public void testAnnotationsAndTheirAttributesAreChecked() throws Exception {
        assertMissing("package app; class App {\n"
                        + "  @fw.Timed(period = 1, config = \"x\") void timed() { }\n"
                        + "  @fw.Marker(fw.Fresh.class) void marked() { }\n}",
                "fw.Marker | used by app.App.marked(App.java)",
                "fw.Fresh | used by app.App.marked(App.java)",
                "fw.Timed#config() | used by app.App.timed(App.java)");
    }

    public void testMembersThatWereNotAccessibleAreMissing() throws Exception {
        assertMissing("package app; class App extends fw.Plugin { void run() { hidden(); fw.Internal.go(); } }",
                "fw.Internal | used by app.App.run(App.java:1)",
                "fw.Plugin#hidden(): void | used by app.App.run(App.java:1)");
    }

    public void testCodeThatHandlesOlderFrameworksIsNotReported() throws Exception {
        // javac guards each case of an enum switch with a NoSuchFieldError handler.
        assertMissing("package app; class App {\n"
                + "  int mode(fw.Mode mode) { switch (mode) { case A: return 1; case B: return 2; default: return 0; } }\n"
                + "  void probe() { try { fw.Text.later(); } catch (NoSuchMethodError older) { } }\n}");
        assertMissing("package app; class App { void run() { try { fw.Text.later(); } catch (RuntimeException e) { } } }",
                "fw.Text#later(): void | used by app.App.run(App.java:1)");
    }

    public void testIgnoredMembersAreAcceptedByTypeAndByMember() throws Exception {
        assertEquals(Collections.singletonList("fw.Store#<init>(int): void | used by app.App.run(App.java:1)"),
                missing(Arrays.asList("fw.Fresh", "fw.Text#later"), "package app; class App {"
                        + " void run() { new fw.Fresh().use(); fw.Text.later(); new fw.Store(1); } }"));
    }

    private void assertMissing(String source, String... expected) throws Exception {
        assertEquals(String.join("\n", expected), String.join("\n", missing(Collections.<String>emptyList(), source)));
    }

    private List<String> missing(List<String> ignored, String... sources) throws Exception {
        Path classes = compile("app" + System.nanoTime(), Arrays.asList(library, newFramework), sources);
        try (ApiVersionCheck check = new ApiVersionCheck(classes, newFramework,
                Collections.singletonList(library), ignored)) {
            assertEquals(Collections.emptyList(), check.missingFrom(newFramework));
            return check.missingFrom(oldFramework);
        }
    }

    private File jar(String name, String... sources) throws Exception {
        Path classes = compile(name, library == null ? Collections.<File>emptyList()
                : Collections.singletonList(library), sources);
        File jar = root.resolve(name + ".jar").toFile();
        try (OutputStream output = Files.newOutputStream(jar.toPath());
             JarOutputStream entries = new JarOutputStream(output);
             Stream<Path> paths = Files.walk(classes)) {
            for (Path path : paths.filter(Files::isRegularFile).collect(Collectors.toList())) {
                entries.putNextEntry(new JarEntry(classes.relativize(path).toString().replace(File.separatorChar, '/')));
                Files.copy(path, entries);
                entries.closeEntry();
            }
        }
        return jar;
    }

    private Path compile(String name, List<File> classpath, String... sources) throws IOException {
        Path output = Files.createDirectories(root.resolve(name));
        Path sourceRoot = Files.createDirectories(root.resolve(name + "-src"));
        List<String> arguments = new ArrayList<>(Arrays.asList("-g", "-proc:none", "-nowarn", "-d", output.toString(),
                "-cp", classpath.stream().map(File::getPath).collect(Collectors.joining(File.pathSeparator))));
        for (String source : sources) {
            String type = source.replaceFirst("(?s)^.*?(?:class|interface|enum) (\\w+) .*$", "$1");
            Path file = sourceRoot.resolve(type + ".java");
            Files.write(file, source.getBytes(StandardCharsets.UTF_8));
            arguments.add(file.toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(new String[0])));
        return output;
    }
}
