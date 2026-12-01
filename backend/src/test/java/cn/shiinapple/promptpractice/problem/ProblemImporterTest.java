package cn.shiinapple.promptpractice.problem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import cn.shiinapple.promptpractice.PromptPracticeApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProblemImporterTest {
    private static final Path CONTENT = Path.of("../content/problems");

    @TempDir
    Path directory;

    private ConfigurableApplicationContext context;

    @BeforeEach
    void start() {
        context = new SpringApplicationBuilder(PromptPracticeApplication.class)
                .web(WebApplicationType.NONE)
                .run("--prompt-practice.database.path=" + directory.resolve("db/problems.sqlite3"),
                        "--spring.main.banner-mode=off");
    }

    @AfterEach
    void stop() {
        context.close();
    }

    @Test
    void servesEveryBundledVersionFromTheDatabase() {
        var catalog = context.getBean(ProblemCatalog.class);
        var bundled = new ProblemPackages(new DefaultResourceLoader());
        for (var expected : bundled.loadReleasedVersions()) {
            var actual = catalog.loadVersion(expected.problemId(), expected.version());
            assertThat(actual.contentHash()).isEqualTo(expected.contentHash());
            assertThat(actual.problem()).isEqualTo(expected.problem());
            assertThat(actual.schema()).isEqualTo(expected.schema());
            assertThat(actual.translations()).isEqualTo(expected.translations());
            assertThat(actual.cases()).isEqualTo(expected.cases());
        }
        assertThat(catalog.loadPublished()).extracting(ProblemPackages.ProblemPack::problemId,
                ProblemPackages.ProblemPack::version).containsExactly(
                org.assertj.core.groups.Tuple.tuple("001", 1), org.assertj.core.groups.Tuple.tuple("002", 2),
                org.assertj.core.groups.Tuple.tuple("004", 1), org.assertj.core.groups.Tuple.tuple("005", 1),
                org.assertj.core.groups.Tuple.tuple("006", 1), org.assertj.core.groups.Tuple.tuple("007", 1),
                org.assertj.core.groups.Tuple.tuple("008", 1));
    }

    @Test
    void reimportingTheSameContentIsANoOp() {
        var result = context.getBean(ProblemImporter.class).importDirectory(CONTENT);
        assertThat(result.added()).isZero();
        assertThat(result.versions()).isEqualTo(8);
    }

    @Test
    void addsANewProblemWithoutRebuildingTheApplication() throws IOException {
        Path root = copyContent();
        copyTree(root.resolve("002/v2"), root.resolve("003/v1"));
        Path problem = root.resolve("003/v1/problem.json");
        Files.writeString(problem, Files.readString(problem)
                .replace("\"problemId\": \"002\"", "\"problemId\": \"003\"")
                .replace("\"version\": 2", "\"version\": 1"));
        String hash = new ProblemPackages(new DefaultResourceLoader(), root.toUri().toString())
                .loadVersion("003", 1).contentHash();
        Files.writeString(root.resolve("releases.json"), "{\"001\": 1, \"002\": 2, \"003\": 1}");
        String hashes = Files.readString(root.resolve("hashes.json")).trim();
        Files.writeString(root.resolve("hashes.json"), hashes.substring(0, hashes.length() - 1)
                + ", \"003\": {\"1\": \"" + hash + "\"}}");

        var result = context.getBean(ProblemImporter.class).importDirectory(root);

        assertThat(result.added()).isEqualTo(1);
        var pack = context.getBean(ProblemCatalog.class).loadPublished("003");
        assertThat(pack.contentHash()).isEqualTo(hash);
        assertThat(pack.cases()).hasSize(2);
    }

    @Test
    void rejectsChangedBytesForAPublishedVersion() throws IOException {
        Path root = copyContent();
        Path translation = root.resolve("002/v1/i18n/en.json");
        Files.writeString(translation, Files.readString(translation).replace("\"title\"", "\"title\" ").trim() + "\n");
        String hash = new ProblemPackages(new DefaultResourceLoader(), root.toUri().toString())
                .loadVersion("002", 1).contentHash();
        Path hashes = root.resolve("hashes.json");
        String original = new ProblemPackages(new DefaultResourceLoader()).loadVersion("002", 1).contentHash();
        Files.writeString(hashes, Files.readString(hashes).replace(original, hash));

        assertThatThrownBy(() -> context.getBean(ProblemImporter.class).importDirectory(root))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("002/v1");
        assertThat(context.getBean(ProblemCatalog.class).loadVersion("002", 1).contentHash()).isEqualTo(original);
    }

    @Test
    void databaseRefusesToChangeOrDeletePublishedContent() {
        var jdbc = context.getBean(JdbcClient.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE problem_versions SET schema_json = '{}' WHERE problem_id = '002'")
                .update()).hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.sql("UPDATE problem_cases SET definition_json = '{}' WHERE problem_id = '002'")
                .update()).hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.sql("UPDATE problem_version_texts SET text_json = '{}'")
                .update()).hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM problem_versions WHERE problem_id = '001'")
                .update()).hasMessageContaining("cannot be deleted");
    }

    @Test
    void unknownProblemsAndFutureVersionsAreNotServed() {
        var catalog = context.getBean(ProblemCatalog.class);
        assertThatThrownBy(() -> catalog.loadPublished("404")).isInstanceOf(ProblemPackages.UnknownProblem.class);
        assertThatThrownBy(() -> catalog.readPublished("002", 3)).isInstanceOf(ProblemPackages.UnknownProblem.class);
        assertThatThrownBy(() -> catalog.readPublished("002", 0)).isInstanceOf(ProblemPackages.UnknownProblem.class);
        assertThat(catalog.readPublished("002", 1).publishedVersion()).isEqualTo(2);
    }

    private Path copyContent() throws IOException {
        Path root = directory.resolve("content");
        copyTree(CONTENT, root);
        return root;
    }

    private static void copyTree(Path from, Path to) throws IOException {
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(from)) {
            paths = new ArrayList<>(walk.toList());
        }
        for (Path source : paths) {
            Path target = to.resolve(from.relativize(source).toString());
            if (Files.isDirectory(source)) Files.createDirectories(target);
            else Files.copy(source, target);
        }
    }
}
